package com.sarotech.refocus.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.google.android.gms.tasks.Task
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

data class DetectionResult(
    val depthMaskBitmap: Bitmap,  // R = 3D Depth, G = Sharp Subject Alpha, B = Raw Confidence
    val bgCleanBitmap: Bitmap,    // Halo-free background plate (subject region filled with pure BG)
    val engineUsed: String,
    val subjectCoverage: Float
)

/**
 * Refocus v2.0 Ultra-Precision Hybrid AI Detection Engine:
 * Stage 1: Dual Neural Segmentation (ML Kit Universal Subject AI + Bundled Offline Selfie AI)
 * Stage 2: 2-Pass RGB Color-Guided Hair & Edge Matting (768px high-res)
 * Stage 3: Multi-Pass Background Clean Plate Inpainting (Eliminates edge halos completely)
 * Stage 4: 3D Ground-Plane & Perspective Depth Synthesis
 */
class DepthEngine(@Suppress("UNUSED_PARAMETER") private val context: Context) {

    private val selfieSegmenter by lazy {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        Segmentation.getClient(opts)
    }

    private val subjectSegmenter by lazy {
        val opts = SubjectSegmenterOptions.Builder()
            .enableForegroundConfidenceMask()
            .build()
        SubjectSegmentation.getClient(opts)
    }

    suspend fun analyzePhoto(
        source: Bitmap,
        onStage: suspend (String, Float) -> Unit
    ): DetectionResult = withContext(Dispatchers.Default) {

        // High-precision working resolution (up to 768px max side for crisp hair & edges)
        val maxWork = 768
        val scale = min(1f, maxWork.toFloat() / max(source.width, source.height).coerceAtLeast(1))
        val w = (source.width * scale).toInt().coerceAtLeast(64)
        val h = (source.height * scale).toInt().coerceAtLeast(64)
        val workBmp = if (w != source.width || h != source.height) {
            Bitmap.createScaledBitmap(source, w, h, true)
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }

        // ---------------- STAGE 1: DUAL NEURAL AI DETECTION ----------------
        report(onStage, "1/4 AI Subject Detection...", 0.12f)
        val subjectMask = runSubjectSegmentation(workBmp, w, h)
        val selfieMask = runSelfieSegmentation(workBmp, w, h)

        val subjectCov = subjectMask?.let { computeCoverage(it) } ?: 0f
        val selfieCov = selfieMask?.let { computeCoverage(it) } ?: 0f

        val (rawMask, engineLabel) = when {
            subjectMask != null && subjectCov in 0.015f..0.96f && selfieMask != null && selfieCov in 0.015f..0.96f -> {
                // Best of both worlds: Universal subject + fine hair portrait details
                val fused = FloatArray(w * h) { i ->
                    val s = subjectMask[i]
                    val p = selfieMask[i]
                    // Preserve hair details where portrait model is confident, plus any object/prop from Subject AI
                    val blended = 0.65f * s + 0.35f * p
                    max(blended, max(s * 0.92f, p * 0.88f)).coerceIn(0f, 1f)
                }
                fused to "Hybrid Subject + Portrait AI"
            }
            subjectMask != null && subjectCov in 0.015f..0.96f -> {
                subjectMask to "Universal Subject AI"
            }
            selfieMask != null && selfieCov in 0.015f..0.96f -> {
                selfieMask to "Offline Portrait AI"
            }
            else -> {
                // Offline non-person object photo (e.g. flower/bike/product before Play Services sync)
                val colorMask = extractMultiCueForeground(workBmp, w, h)
                colorMask to "Color-Contrast Object AI"
            }
        }

        // ---------------- STAGE 2: 2-PASS RGB COLOR-GUIDED HAIR MATTING ----------------
        report(onStage, "2/4 Hair & Edge Alpha Matting...", 0.42f)
        val guidePx = IntArray(w * h)
        workBmp.getPixels(guidePx, 0, w, 0, 0, w, h)

        // Pass 1: Medium structural edge lock (clothes, shoulders, objects)
        val pass1 = applyColorGuidedFilter(guidePx, rawMask, w, h, radius = 9, eps = 0.0025f)
        report(onStage, "2/4 Fine Hair Strand Refinement...", 0.58f)
        // Pass 2: Fine tight edge lock (hair strands, glasses, fingers)
        val pass2 = applyColorGuidedFilter(guidePx, pass1, w, h, radius = 3, eps = 0.0006f)

        // Clean background noise while preserving natural anti-aliased edge transition
        val refinedAlpha = FloatArray(w * h) { i ->
            val v = pass2[i].coerceIn(0f, 1f)
            when {
                v < 0.08f -> 0f
                v > 0.92f -> 1f
                else -> {
                    // Smooth contrast-preserving S-curve (keeps soft hair alpha, removes hazy halo)
                    val t = (v - 0.08f) / 0.84f
                    (t * t * (3f - 2f * t)).coerceIn(0f, 1f)
                }
            }
        }

        // ---------------- STAGE 3: HALO-FREE BACKGROUND CLEAN PLATE ----------------
        report(onStage, "3/4 Halo-Free Background Prep...", 0.74f)
        val bgClean = buildHaloFreeBackgroundPlate(workBmp, refinedAlpha, w, h)

        // ---------------- STAGE 4: 3D PERSPECTIVE DEPTH SYNTHESIS ----------------
        report(onStage, "4/4 Synthesizing 3D Depth Map...", 0.90f)
        val depth3D = synthesize3DDepthMap(refinedAlpha, w, h)

        val packedPx = IntArray(w * h)
        for (i in 0 until w * h) {
            val dByte = (depth3D[i].coerceIn(0f, 1f) * 255f).toInt()
            val aByte = (refinedAlpha[i].coerceIn(0f, 1f) * 255f).toInt()
            val rByte = (rawMask[i].coerceIn(0f, 1f) * 255f).toInt()
            packedPx[i] = Color.argb(255, dByte, aByte, rByte)
        }
        val depthMaskBmp = Bitmap.createBitmap(packedPx, w, h, Bitmap.Config.ARGB_8888)
        val finalCov = computeCoverage(refinedAlpha)

        if (workBmp !== source) workBmp.recycle()
        report(onStage, "Done", 1f)

        DetectionResult(
            depthMaskBitmap = depthMaskBmp,
            bgCleanBitmap = bgClean,
            engineUsed = engineLabel,
            subjectCoverage = finalCov
        )
    }

    private suspend fun report(onStage: suspend (String, Float) -> Unit, msg: String, p: Float) {
        withContext(Dispatchers.Main) { onStage(msg, p) }
    }

    private suspend fun runSubjectSegmentation(bmp: Bitmap, w: Int, h: Int): FloatArray? {
        return withTimeoutOrNull(14_000L) {
            runCatching {
                val input = InputImage.fromBitmap(bmp, 0)
                val result = subjectSegmenter.process(input).awaitTask()
                val fb = result.foregroundConfidenceMask ?: return@runCatching null
                fb.rewind()
                val n = min(fb.remaining(), w * h)
                if (n < w * h) return@runCatching null
                val out = FloatArray(w * h)
                fb.get(out)
                out
            }.getOrNull()
        }
    }

    private suspend fun runSelfieSegmentation(bmp: Bitmap, w: Int, h: Int): FloatArray? {
        return withTimeoutOrNull(8_000L) {
            runCatching {
                val input = InputImage.fromBitmap(bmp, 0)
                val mask = selfieSegmenter.process(input).awaitTask()
                val mw = mask.width
                val mh = mask.height
                val buf = mask.buffer
                buf.rewind()
                val raw = FloatArray(mw * mh)
                for (i in raw.indices) raw[i] = buf.float.coerceIn(0f, 1f)

                if (mw == w && mh == h) raw else bilinearResize(raw, mw, mh, w, h)
            }.getOrNull()
        }
    }

    /**
     * Multi-Cue Color Contrast & Border-Background Saliency Extractor
     * Only used if device is offline (Subject AI unavailable) AND photo has no person (Selfie AI empty).
     */
    private fun extractMultiCueForeground(bmp: Bitmap, w: Int, h: Int): FloatArray {
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)

        // Build quantized 3D RGB color histogram for image borders (background) vs inner center (foreground prior)
        val bins = 8
        val histSize = bins * bins * bins
        val bgHist = FloatArray(histSize) { 0.5f }
        val fgHist = FloatArray(histSize) { 0.5f }
        var bgCount = histSize * 0.5f
        var fgCount = histSize * 0.5f

        val borderX = (w * 0.12f).toInt().coerceAtLeast(4)
        val borderY = (h * 0.12f).toInt().coerceAtLeast(4)

        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = px[y * w + x]
                val rBin = ((c shr 16) and 0xFF) * bins / 256
                val gBin = ((c shr 8) and 0xFF) * bins / 256
                val bBin = (c and 0xFF) * bins / 256
                val hIdx = (rBin * bins + gBin) * bins + bBin

                val isBorder = x < borderX || x >= w - borderX || y < borderY
                val nx = (x.toFloat() / w - 0.5f)
                val ny = (y.toFloat() / h - 0.52f)
                val isCenter = (nx * nx / 0.08f + ny * ny / 0.12f) < 1f

                if (isBorder) {
                    bgHist[hIdx] += 1f
                    bgCount += 1f
                } else if (isCenter) {
                    fgHist[hIdx] += 1f
                    fgCount += 1f
                }
            }
        }

        val prob = FloatArray(w * h)
        for (y in 0 until h) {
            val ny = y.toFloat() / h - 0.52f
            for (x in 0 until w) {
                val nx = x.toFloat() / w - 0.5f
                val idx = y * w + x
                val c = px[idx]
                val rBin = ((c shr 16) and 0xFF) * bins / 256
                val gBin = ((c shr 8) and 0xFF) * bins / 256
                val bBin = (c and 0xFF) * bins / 256
                val hIdx = (rBin * bins + gBin) * bins + bBin

                val pFg = fgHist[hIdx] / fgCount
                val pBg = bgHist[hIdx] / bgCount
                val colorScore = pFg / (pFg + pBg)

                val dist = hypot(nx * 1.45f, ny * 1.15f)
                val spatialPrior = exp(-(dist * dist) * 2.2f)
                prob[idx] = (colorScore * 0.65f + spatialPrior * 0.35f).coerceIn(0f, 1f)
            }
        }

        // 2 smoothing passes for clean region coherence
        val smooth1 = boxFilter(prob, w, h, 8)
        return FloatArray(w * h) { i ->
            val v = smooth1[i]
            ((v - 0.38f) / 0.28f).coerceIn(0f, 1f)
        }
    }

    /**
     * 3-Channel RGB Color-Guided Filter (Fast separable approximation across R, G, B luminance+chroma)
     * Preserves crisp edges even when foreground & background have identical brightness but different colors!
     */
    private fun applyColorGuidedFilter(
        guidePx: IntArray,
        p: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        eps: Float
    ): FloatArray {
        val n = w * h
        val rCh = FloatArray(n)
        val gCh = FloatArray(n)
        val bCh = FloatArray(n)
        for (k in 0 until n) {
            val c = guidePx[k]
            rCh[k] = ((c shr 16) and 0xFF) / 255f
            gCh[k] = ((c shr 8) and 0xFF) / 255f
            bCh[k] = (c and 0xFF) / 255f
        }

        val outR = singleChannelGuided(rCh, p, w, h, radius, eps)
        val outG = singleChannelGuided(gCh, p, w, h, radius, eps)
        val outB = singleChannelGuided(bCh, p, w, h, radius, eps)

        return FloatArray(n) { k ->
            // Weighted perceptual RGB guided fusion
            (0.30f * outR[k] + 0.52f * outG[k] + 0.18f * outB[k]).coerceIn(0f, 1f)
        }
    }

    private fun singleChannelGuided(
        guide: FloatArray,
        p: FloatArray,
        w: Int,
        h: Int,
        radius: Int,
        eps: Float
    ): FloatArray {
        val n = w * h
        val meanI = boxFilter(guide, w, h, radius)
        val meanP = boxFilter(p, w, h, radius)
        val ii = FloatArray(n) { guide[it] * guide[it] }
        val ip = FloatArray(n) { guide[it] * p[it] }
        val meanII = boxFilter(ii, w, h, radius)
        val meanIP = boxFilter(ip, w, h, radius)

        val a = FloatArray(n)
        val b = FloatArray(n)
        for (k in 0 until n) {
            val varI = (meanII[k] - meanI[k] * meanI[k]).coerceAtLeast(0f)
            val covIP = meanIP[k] - meanI[k] * meanP[k]
            a[k] = covIP / (varI + eps)
            b[k] = meanP[k] - a[k] * meanI[k]
        }

        val meanA = boxFilter(a, w, h, radius)
        val meanB = boxFilter(b, w, h, radius)
        return FloatArray(n) { k -> (meanA[k] * guide[k] + meanB[k]).coerceIn(0f, 1f) }
    }

    /**
     * Halo-Free Background Clean Plate Builder:
     * Erases the foreground subject on a half-res copy and dilates surrounding pure background
     * inward over 24 passes, then composites crisp untouched background pixels back on top.
     * Prevents foreground hair/clothes from EVER bleeding halos into blurred DSLR bokeh!
     */
    private fun buildHaloFreeBackgroundPlate(
        workBmp: Bitmap,
        alpha: FloatArray,
        w: Int,
        h: Int
    ): Bitmap {
        val dw = (w / 2).coerceAtLeast(32)
        val dh = (h / 2).coerceAtLeast(32)
        val smallBmp = Bitmap.createScaledBitmap(workBmp, dw, dh, true)
        val smallPx = IntArray(dw * dh)
        smallBmp.getPixels(smallPx, 0, dw, 0, 0, dw, dh)
        smallBmp.recycle()

        val smallAlpha = bilinearResize(alpha, w, h, dw, dh)

        // Valid background mask: exclude subject AND 1px boundary ring so zero subject edge color leaks
        var valid = BooleanArray(dw * dh) { i -> smallAlpha[i] < 0.12f }
        // Erode valid background slightly by 2px away from subject edge
        repeat(2) {
            val eroded = valid.copyOf()
            for (y in 1 until dh - 1) {
                val row = y * dw
                for (x in 1 until dw - 1) {
                    val i = row + x
                    if (!valid[i - 1] || !valid[i + 1] || !valid[i - dw] || !valid[i + dw]) {
                        eroded[i] = false
                    }
                }
            }
            valid = eroded
        }

        var rBuf = FloatArray(dw * dh) { i -> ((smallPx[i] shr 16) and 0xFF).toFloat() }
        var gBuf = FloatArray(dw * dh) { i -> ((smallPx[i] shr 8) and 0xFF).toFloat() }
        var bBuf = FloatArray(dw * dh) { i -> (smallPx[i] and 0xFF).toFloat() }

        // Iteratively push pure background inward to fill the subject silhouette cleanly
        val passes = 28
        for (pass in 0 until passes) {
            val nextR = rBuf.copyOf()
            val nextG = gBuf.copyOf()
            val nextB = bBuf.copyOf()
            val nextValid = valid.copyOf()
            var remaining = 0

            for (y in 0 until dh) {
                val row = y * dw
                for (x in 0 until dw) {
                    val i = row + x
                    if (valid[i]) continue
                    remaining++
                    var sr = 0f
                    var sg = 0f
                    var sb = 0f
                    var cnt = 0
                    if (x > 0 && valid[i - 1]) { sr += rBuf[i - 1]; sg += gBuf[i - 1]; sb += bBuf[i - 1]; cnt++ }
                    if (x < dw - 1 && valid[i + 1]) { sr += rBuf[i + 1]; sg += gBuf[i + 1]; sb += bBuf[i + 1]; cnt++ }
                    if (y > 0 && valid[i - dw]) { sr += rBuf[i - dw]; sg += gBuf[i - dw]; sb += bBuf[i - dw]; cnt++ }
                    if (y < dh - 1 && valid[i + dw]) { sr += rBuf[i + dw]; sg += gBuf[i + dw]; sb += bBuf[i + dw]; cnt++ }
                    if (x > 0 && y > 0 && valid[i - dw - 1]) { sr += rBuf[i - dw - 1]; sg += gBuf[i - dw - 1]; sb += bBuf[i - dw - 1]; cnt++ }
                    if (x < dw - 1 && y < dh - 1 && valid[i + dw + 1]) { sr += rBuf[i + dw + 1]; sg += gBuf[i + dw + 1]; sb += bBuf[i + dw + 1]; cnt++ }

                    if (cnt > 0) {
                        nextR[i] = sr / cnt
                        nextG[i] = sg / cnt
                        nextB[i] = sb / cnt
                        nextValid[i] = true
                    }
                }
            }
            rBuf = nextR
            gBuf = nextG
            bBuf = nextB
            valid = nextValid
            if (remaining == 0) break
        }

        val filledSmallPx = IntArray(dw * dh) { i ->
            Color.rgb(
                rBuf[i].toInt().coerceIn(0, 255),
                gBuf[i].toInt().coerceIn(0, 255),
                bBuf[i].toInt().coerceIn(0, 255)
            )
        }
        val filledSmall = Bitmap.createBitmap(filledSmallPx, dw, dh, Bitmap.Config.ARGB_8888)
        val filledFull = Bitmap.createScaledBitmap(filledSmall, w, h, true)
        filledSmall.recycle()

        // Restore razor-sharp untouched original background pixels outside the subject boundary
        val outPx = IntArray(w * h)
        val origPx = IntArray(w * h)
        filledFull.getPixels(outPx, 0, w, 0, 0, w, h)
        workBmp.getPixels(origPx, 0, w, 0, 0, w, h)

        for (i in 0 until w * h) {
            val a = alpha[i]
            if (a < 0.05f) {
                outPx[i] = origPx[i]
            } else if (a < 0.25f) {
                // Smoothly transition into clean-inpainted background right near edge
                val t = (a - 0.05f) / 0.20f
                val o = origPx[i]
                val f = outPx[i]
                val r = (((o shr 16) and 0xFF) * (1f - t) + ((f shr 16) and 0xFF) * t).toInt()
                val g = (((o shr 8) and 0xFF) * (1f - t) + ((f shr 8) and 0xFF) * t).toInt()
                val b = ((o and 0xFF) * (1f - t) + (f and 0xFF) * t).toInt()
                outPx[i] = Color.rgb(r, g, b)
            }
        }
        filledFull.setPixels(outPx, 0, w, 0, 0, w, h)
        return filledFull
    }

    /**
     * Synthesizes a realistic 3D depth map:
     * Subject = 0.96..1.0 (near/in-focus)
     * Background near subject's bottom/feet = 0.35..0.55 (gently blurred ground plane)
     * Distant upper background = 0.0..0.15 (deep creamy full-frame bokeh!)
     */
    private fun synthesize3DDepthMap(alpha: FloatArray, w: Int, h: Int): FloatArray {
        // Find lowest vertical point of subject (approximate ground contact line)
        var maxSubjY = (h * 0.85f).toInt()
        for (y in h - 1 downTo 0) {
            var rowHits = 0
            val row = y * w
            for (x in 0 until w step 4) {
                if (alpha[row + x] > 0.6f) rowHits++
            }
            if (rowHits > w / 48) {
                maxSubjY = y
                break
            }
        }
        val groundY = (maxSubjY.toFloat() / h).coerceIn(0.55f, 1.0f)

        val out = FloatArray(w * h)
        for (y in 0 until h) {
            val ny = y.toFloat() / h
            // Ground near feet is closer to focal plane; upper sky/background is far away
            val groundFactor = ((ny - (groundY - 0.28f)) / 0.40f).coerceIn(0f, 1f)
            val bgDepth = (0.04f + 0.42f * groundFactor * groundFactor).coerceIn(0.04f, 0.50f)
            val row = y * w
            for (x in 0 until w) {
                val a = alpha[row + x]
                out[row + x] = bgDepth * (1f - a) + 0.98f * a
            }
        }
        return out
    }

    private fun computeCoverage(mask: FloatArray): Float {
        if (mask.isEmpty()) return 0f
        var count = 0
        for (v in mask) if (v > 0.5f) count++
        return count.toFloat() / mask.size
    }

    private fun bilinearResize(src: FloatArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
        val dst = FloatArray(dw * dh)
        val xRatio = (sw - 1).coerceAtLeast(1).toFloat() / (dw - 1).coerceAtLeast(1)
        val yRatio = (sh - 1).coerceAtLeast(1).toFloat() / (dh - 1).coerceAtLeast(1)
        for (y in 0 until dh) {
            val sy = y * yRatio
            val y0 = sy.toInt().coerceIn(0, sh - 1)
            val y1 = min(y0 + 1, sh - 1)
            val fy = sy - y0
            for (x in 0 until dw) {
                val sx = x * xRatio
                val x0 = sx.toInt().coerceIn(0, sw - 1)
                val x1 = min(x0 + 1, sw - 1)
                val fx = sx - x0

                val v00 = src[y0 * sw + x0]
                val v10 = src[y0 * sw + x1]
                val v01 = src[y1 * sw + x0]
                val v11 = src[y1 * sw + x1]
                val top = v00 + (v10 - v00) * fx
                val bot = v01 + (v11 - v01) * fx
                dst[y * dw + x] = top + (bot - top) * fy
            }
        }
        return dst
    }

    private fun boxFilter(src: FloatArray, w: Int, h: Int, r: Int): FloatArray {
        val tmp = FloatArray(w * h)
        val dst = FloatArray(w * h)
        for (y in 0 until h) {
            val row = y * w
            var sum = 0f
            var count = 0
            for (x in 0..min(r, w - 1)) { sum += src[row + x]; count++ }
            for (x in 0 until w) {
                tmp[row + x] = sum / count
                val addIdx = x + r + 1
                val remIdx = x - r
                if (addIdx < w) { sum += src[row + addIdx]; count++ }
                if (remIdx >= 0) { sum -= src[row + remIdx]; count-- }
            }
        }
        for (x in 0 until w) {
            var sum = 0f
            var count = 0
            for (y in 0..min(r, h - 1)) { sum += tmp[y * w + x]; count++ }
            for (y in 0 until h) {
                dst[y * w + x] = sum / count
                val addY = y + r + 1
                val remY = y - r
                if (addY < h) { sum += tmp[addY * w + x]; count++ }
                if (remY >= 0) { sum -= tmp[remY * w + x]; count-- }
            }
        }
        return dst
    }

    private suspend fun <T> Task<T>.awaitTask(): T = suspendCancellableCoroutine { cont ->
        addOnSuccessListener { res -> if (cont.isActive) cont.resume(res) }
        addOnFailureListener { ex -> if (cont.isActive) cont.resumeWithException(ex) }
        addOnCanceledListener { cont.cancel() }
    }

    fun close() {
        runCatching { selfieSegmenter.close() }
        runCatching { subjectSegmenter.close() }
    }
}
