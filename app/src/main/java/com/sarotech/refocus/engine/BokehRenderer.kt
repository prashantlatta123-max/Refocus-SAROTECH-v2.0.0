package com.sarotech.refocus.engine

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES30
import android.opengl.GLUtils
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.Executors
import kotlin.math.min

class BokehRenderer {

    private val glExecutor = Executors.newSingleThreadExecutor()
    private val glDispatcher = glExecutor.asCoroutineDispatcher()

    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var maxTexSize = 4096
    private var initialized = false

    private val vertexData: FloatBuffer = ByteBuffer.allocateDirect(4 * 4 * 4)
        .order(ByteOrder.nativeOrder())
        .asFloatBuffer().apply {
            put(
                floatArrayOf(
                    -1f, -1f, 0f, 0f,
                     1f, -1f, 1f, 0f,
                    -1f,  1f, 0f, 1f,
                     1f,  1f, 1f, 1f
                )
            )
            position(0)
        }

    suspend fun render(
        source: Bitmap,
        bgClean: Bitmap,
        depthMask: Bitmap,
        params: RefocusParams,
        splitPos: Float = -1f // -1f = off, 0f..1f = live Before/After split position
    ): Bitmap = withContext(glDispatcher) {
        if (!initialized) initGl()
        if (program == 0) return@withContext source.copy(Bitmap.Config.ARGB_8888, false)

        val safeScale = min(1f, maxTexSize.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1))
        val workingSrc = if (safeScale < 1f) {
            Bitmap.createScaledBitmap(
                source,
                (source.width * safeScale).toInt().coerceAtLeast(1),
                (source.height * safeScale).toInt().coerceAtLeast(1),
                true
            )
        } else source

        val w = workingSrc.width
        val h = workingSrc.height

        val imgTex = uploadTexture(workingSrc)
        val bgTex = uploadTexture(bgClean)
        val maskTex = uploadTexture(depthMask)

        val fbo = IntArray(1)
        val outTex = IntArray(1)
        GLES30.glGenFramebuffers(1, fbo, 0)
        GLES30.glGenTextures(1, outTex, 0)

        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, outTex[0])
        GLES30.glTexImage2D(
            GLES30.GL_TEXTURE_2D, 0, GLES30.GL_RGBA, w, h, 0,
            GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, null
        )
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, fbo[0])
        GLES30.glFramebufferTexture2D(
            GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0,
            GLES30.GL_TEXTURE_2D, outTex[0], 0
        )
        GLES30.glViewport(0, 0, w, h)
        GLES30.glUseProgram(program)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, imgTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uImage"), 0)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, bgTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uBgClean"), 1)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE2)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, maskTex)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uDepthMask"), 2)

        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uTexelSize"), 1f / w, 1f / h)
        GLES30.glUniform2f(GLES30.glGetUniformLocation(program, "uFocusPos"), params.focusX, params.focusY)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uAperture"), params.currentFStop)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uBlurStrength"), params.blurStrength)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uBokehStyle"), params.bokehStyle.id)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uEffectAmount"), params.effectAmount)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uBladeMode"), params.bladeShape.id)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uBloom"), params.highlightBloom)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uLightThreshold"), params.lightThreshold)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uCatsEye"), params.catsEye)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uEdgeFeather"), params.edgeFeather)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uInvertFocus"), if (params.invertFocus) 1 else 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "uSplitPos"), splitPos)

        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, "uFgGrade"),
            params.fgGrade.exposure, params.fgGrade.contrast, params.fgGrade.warmth, params.fgGrade.saturation
        )
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, "uBgGrade"),
            params.bgGrade.exposure, params.bgGrade.contrast, params.bgGrade.warmth, params.bgGrade.saturation
        )
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(program, "uFilm"),
            params.filmGrain, params.vignette, params.halation, params.clarity
        )
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uShowDepth"), if (params.showDepthMap) 1 else 0)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uShowMaskOverlay"), if (params.showMaskOverlay) 1 else 0)

        vertexData.position(0)
        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 2, GLES30.GL_FLOAT, false, 16, vertexData)
        vertexData.position(2)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 2, GLES30.GL_FLOAT, false, 16, vertexData)

        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)

        val pixels = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder())
        GLES30.glReadPixels(0, 0, w, h, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, pixels)
        pixels.rewind()

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.copyPixelsFromBuffer(pixels)

        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glDeleteTextures(4, intArrayOf(imgTex, bgTex, maskTex, outTex[0]), 0)
        GLES30.glDeleteFramebuffers(1, fbo, 0)
        if (workingSrc !== source) workingSrc.recycle()
        result
    }

    private fun uploadTexture(bitmap: Bitmap): Int {
        val tex = IntArray(1)
        GLES30.glGenTextures(1, tex, 0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, tex[0])
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, bitmap, 0)
        return tex[0]
    }

    private fun initGl() {
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        EGL14.eglInitialize(eglDisplay, version, 0, version, 1)

        val configs = arrayOfNulls<EGLConfig>(1)
        val numConfigs = IntArray(1)
        val es3Attribs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8,
            EGL14.EGL_GREEN_SIZE, 8,
            EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, 0x0040,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
            EGL14.EGL_NONE
        )
        EGL14.eglChooseConfig(eglDisplay, es3Attribs, 0, configs, 0, 1, numConfigs, 0)
        if (numConfigs[0] == 0 || configs[0] == null) {
            val es2Fallback = intArrayOf(
                EGL14.EGL_RED_SIZE, 8,
                EGL14.EGL_GREEN_SIZE, 8,
                EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_NONE
            )
            EGL14.eglChooseConfig(eglDisplay, es2Fallback, 0, configs, 0, 1, numConfigs, 0)
        }
        val chosen = configs[0] ?: return

        val ctxAttribs = intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE)
        eglContext = EGL14.eglCreateContext(eglDisplay, chosen, EGL14.EGL_NO_CONTEXT, ctxAttribs, 0)

        val surfAttribs = intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE)
        eglSurface = EGL14.eglCreatePbufferSurface(eglDisplay, chosen, surfAttribs, 0)
        EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)

        val maxArr = IntArray(1)
        GLES30.glGetIntegerv(GLES30.GL_MAX_TEXTURE_SIZE, maxArr, 0)
        if (maxArr[0] > 0) maxTexSize = min(maxArr[0], 4096)

        program = buildProgram(VERTEX_SHADER, FRAGMENT_SHADER)
        initialized = true
    }

    private fun buildProgram(vs: String, fs: String): Int {
        val vShader = compileShader(GLES30.GL_VERTEX_SHADER, vs)
        val fShader = compileShader(GLES30.GL_FRAGMENT_SHADER, fs)
        val prog = GLES30.glCreateProgram()
        GLES30.glAttachShader(prog, vShader)
        GLES30.glAttachShader(prog, fShader)
        GLES30.glLinkProgram(prog)
        GLES30.glDeleteShader(vShader)
        GLES30.glDeleteShader(fShader)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES30.glCreateShader(type)
        GLES30.glShaderSource(shader, src)
        GLES30.glCompileShader(shader)
        return shader
    }

    fun release() {
        glExecutor.execute {
            if (initialized) {
                GLES30.glDeleteProgram(program)
                EGL14.eglMakeCurrent(eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                EGL14.eglDestroySurface(eglDisplay, eglSurface)
                EGL14.eglDestroyContext(eglDisplay, eglContext)
                EGL14.eglTerminate(eglDisplay)
                initialized = false
            }
        }
        glExecutor.shutdown()
    }

    companion object {
        private const val VERTEX_SHADER = """#version 300 es
            layout(location = 0) in vec2 aPos;
            layout(location = 1) in vec2 aUv;
            out vec2 vUv;
            void main() {
                vUv = aUv;
                gl_Position = vec4(aPos, 0.0, 1.0);
            }
        """

        private const val FRAGMENT_SHADER = """#version 300 es
            precision highp float;

            in vec2 vUv;
            out vec4 fragColor;

            uniform sampler2D uImage;
            uniform sampler2D uBgClean;
            uniform sampler2D uDepthMask;

            uniform vec2 uTexelSize;
            uniform vec2 uFocusPos;
            uniform float uAperture;
            uniform float uBlurStrength;
            uniform int uBokehStyle;     // 0=Creamy,1=Swirly,2=Anamorphic,3=Bubble,4=Zoom,5=TiltShift,6=Dreamy
            uniform float uEffectAmount;
            uniform int uBladeMode;      // 0=Circle,1=Hex,2=Oct,3=Heart,4=Star
            uniform float uBloom;
            uniform float uLightThreshold;
            uniform float uCatsEye;
            uniform float uEdgeFeather;
            uniform int uInvertFocus;
            uniform float uSplitPos;

            uniform vec4 uFgGrade;
            uniform vec4 uBgGrade;
            uniform vec4 uFilm;
            uniform int uShowDepth;
            uniform int uShowMaskOverlay;

            vec3 toLinear(vec3 c) { return pow(max(c, vec3(1e-5)), vec3(2.2)); }
            vec3 toSrgb(vec3 c)   { return pow(max(c, vec3(1e-5)), vec3(1.0 / 2.2)); }
            float luma(vec3 c)    { return dot(c, vec3(0.2126, 0.7152, 0.0722)); }

            float bladeWeight(vec2 p) {
                if (uBladeMode == 0) return 1.0;
                if (uBladeMode == 1 || uBladeMode == 2) {
                    float n = (uBladeMode == 1) ? 6.0 : 8.0;
                    float a = atan(p.y, p.x);
                    float r = length(p);
                    float sector = 6.2831853 / n;
                    float polyR = cos(sector * 0.5) / cos(mod(a + sector * 0.5, sector) - sector * 0.5);
                    return smoothstep(polyR * 1.03, polyR * 0.86, r);
                }
                if (uBladeMode == 3) {
                    // Upright Heart bokeh kernel
                    vec2 q = vec2(p.x * 1.25, -p.y * 1.25 + 0.12);
                    float a = dot(q, q) - 0.58;
                    float h = a * a * a - q.x * q.x * q.y * q.y * q.y;
                    return smoothstep(0.06, -0.04, h);
                }
                // Upright 5-Point Star bokeh kernel
                float r = length(p);
                float ang = atan(p.y, p.x);
                float wave = 0.5 + 0.5 * cos(5.0 * (ang + 1.5707963));
                float rMax = 0.42 + 0.58 * pow(max(wave, 1e-4), 1.5);
                return smoothstep(rMax * 1.05, rMax * 0.88, r);
            }

            vec3 applyGrade(vec3 c, vec4 g) {
                c *= exp2(g.x * 1.2);
                c = (c - 0.5) * (1.0 + g.y) + 0.5;
                c.r += g.z * 0.14;
                c.b -= g.z * 0.14;
                float l = luma(c);
                c = mix(vec3(l), c, 1.0 + g.w);
                return clamp(c, 0.0, 1.0);
            }

            float hash12(vec2 p) {
                vec3 p3 = fract(vec3(p.xyx) * 0.1031);
                p3 += dot(p3, p3.yzx + 33.33);
                return fract((p3.x + p3.y) * p3.z);
            }

            vec3 sampleHaloFreeBackground(vec2 uv) {
                float origMask = texture(uDepthMask, uv).b;
                float currMask = texture(uDepthMask, uv).g;
                // If area was originally subject (origMask high), use clean-inpainted BG plate so zero subject bleeds
                // If user brushed Blur onto a non-subject pixel, still use clean BG plate seamlessly
                vec3 clean = texture(uBgClean, uv).rgb;
                vec3 raw = texture(uImage, uv).rgb;
                float useClean = smoothstep(0.10, 0.35, max(origMask, currMask));
                return mix(raw, clean, useClean);
            }

            vec3 renderOpticalBokeh(vec2 uv, float blurRadius, bool sampleCleanBg) {
                vec3 centerRgb = sampleCleanBg ? sampleHaloFreeBackground(uv) : texture(uImage, uv).rgb;
                if (blurRadius < 0.7) return centerRgb;

                vec3 accum = toLinear(centerRgb);
                float totalWeight = 1.0;

                // Style 4: Radial Motion Zoom Blur
                if (uBokehStyle == 4) {
                    vec2 dir = uv - uFocusPos;
                    float dist = length(dir);
                    if (dist < 0.002) return centerRgb;
                    vec2 unitDir = dir / dist;
                    float streak = blurRadius * (0.45 + 1.35 * uEffectAmount) * clamp(dist * 2.0, 0.2, 1.2);
                    const int ZSAMPLES = 36;
                    for (int i = 1; i <= ZSAMPLES; i++) {
                        float t = (float(i) / float(ZSAMPLES) - 0.5) * 2.0;
                        vec2 sUv = clamp(uv + unitDir * t * streak * uTexelSize, 0.001, 0.999);
                        vec3 sLin = toLinear(sampleCleanBg ? sampleHaloFreeBackground(sUv) : texture(uImage, sUv).rgb);
                        float hi = smoothstep(uLightThreshold, 1.0, luma(sLin));
                        float w = (1.0 - abs(t) * 0.45) * (1.0 + hi * uBloom * 3.0);
                        accum += sLin * w;
                        totalWeight += w;
                    }
                    return toSrgb(accum / totalWeight);
                }

                // Optical Golden-Spiral Bokeh (Creamy, Swirly, Anamorphic, Bubble, Tilt-Shift, Dreamy)
                const int SAMPLES = 72;
                const float GOLDEN_ANGLE = 2.39996323;
                vec2 fromCenter = uv - 0.5;
                float edgeDist = length(fromCenter);

                for (int i = 1; i <= SAMPLES; i++) {
                    float fi = float(i);
                    float rNorm = sqrt(fi / float(SAMPLES));
                    float theta = fi * GOLDEN_ANGLE;
                    vec2 unitOffset = vec2(cos(theta), sin(theta)) * rNorm;

                    // Style 1: Swirly Helios Petzval tangential distortion
                    if (uBokehStyle == 1 && edgeDist > 0.04) {
                        vec2 rad = fromCenter / edgeDist;
                        vec2 tang = vec2(-rad.y, rad.x);
                        float swirl = clamp(edgeDist * 1.65, 0.0, 1.0) * (0.35 + 0.95 * uEffectAmount);
                        float tComp = dot(unitOffset, tang);
                        float rComp = dot(unitOffset, rad);
                        unitOffset = tang * (tComp * (1.0 + 0.85 * swirl))
                                   + rad  * (rComp * max(0.18, 1.0 - 0.72 * swirl));
                    }

                    // Style 2: Anamorphic Cinema Vertical Oval Bokeh
                    if (uBokehStyle == 2) {
                        unitOffset.y *= (1.0 + 1.15 * uEffectAmount);
                        unitOffset.x *= (1.0 - 0.38 * uEffectAmount);
                    }

                    // Cat's Eye optical edge vignetting
                    if (uCatsEye > 0.01 && edgeDist > 0.10) {
                        vec2 radDir = fromCenter / edgeDist;
                        float align = dot(unitOffset, radDir);
                        if (abs(align) > (1.0 - uCatsEye * edgeDist * 0.95)) continue;
                    }

                    float bW = bladeWeight(unitOffset);
                    if (bW < 0.04) continue;

                    vec2 sUv = clamp(uv + unitOffset * blurRadius * uTexelSize, 0.001, 0.999);
                    vec3 sLin = toLinear(sampleCleanBg ? sampleHaloFreeBackground(sUv) : texture(uImage, sUv).rgb);

                    // Highlight Bokeh Orbs Boost (Linear-Light Optical Bloom)
                    float lum = luma(sLin);
                    float hi = smoothstep(uLightThreshold, 1.0, lum);
                    float hiBoost = 1.0 + hi * hi * uBloom * 8.5;

                    float radialWeight = 1.0;
                    // Style 3: Trioplan Soap-Bubble bright outer ring
                    if (uBokehStyle == 3) {
                        float ring = smoothstep(0.62, 0.95, rNorm);
                        radialWeight = mix(0.28, 2.8, ring * (0.35 + 0.65 * uEffectAmount));
                        hiBoost *= (1.0 + ring * hi * uEffectAmount * 2.5);
                    }
                    // Style 0: Creamy optical falloff
                    if (uBokehStyle == 0) {
                        radialWeight = mix(1.0, 0.65 + 0.35 * (1.0 - rNorm), uEffectAmount * 0.5);
                    }

                    float w = bW * radialWeight * hiBoost;
                    accum += sLin * w;
                    totalWeight += w;
                }

                vec3 blurred = toSrgb(accum / totalWeight);

                // Style 2: Subtle Horizontal Cinema Anamorphic Flare Streak on bright highlights
                if (uBokehStyle == 2 && uEffectAmount > 0.1) {
                    vec3 streak = vec3(0.0);
                    for (int k = -4; k <= 4; k++) {
                        vec2 fUv = clamp(uv + vec2(float(k) * blurRadius * 0.45 * uTexelSize.x, 0.0), 0.001, 0.999);
                        vec3 fc = sampleCleanBg ? sampleHaloFreeBackground(fUv) : texture(uImage, fUv).rgb;
                        float fh = smoothstep(max(0.75, uLightThreshold + 0.1), 1.0, luma(fc));
                        streak += fc * fh;
                    }
                    blurred = clamp(blurred + streak * vec3(0.55, 0.85, 1.15) * 0.045 * uEffectAmount * uBloom, 0.0, 1.0);
                }

                // Style 6: Dreamy Orton Luminous Glow
                if (uBokehStyle == 6 && uEffectAmount > 0.05) {
                    float glowMask = smoothstep(0.45, 1.0, luma(blurred));
                    blurred = mix(blurred, clamp(blurred * 1.18 + vec3(0.08, 0.06, 0.04), 0.0, 1.0), glowMask * 0.45 * uEffectAmount);
                }

                return blurred;
            }

            void main() {
                vec3 origColor = texture(uImage, vUv).rgb;

                // Live Before/After Split Comparison (left side = Original)
                if (uSplitPos >= 0.0 && vUv.x < uSplitPos) {
                    fragColor = vec4(origColor, 1.0);
                    return;
                }

                vec4 dm = texture(uDepthMask, vUv);
                float depth3D = dm.r;
                float maskG = dm.g;

                if (uShowDepth == 1) {
                    // High-contrast visual cutout & 3D depth inspector
                    vec3 bgDepthCol = vec3(depth3D * 0.85, depth3D * 0.85, depth3D);
                    vec3 subjCol = vec3(0.85, 0.70, 0.24);
                    fragColor = vec4(mix(bgDepthCol, subjCol, maskG), 1.0);
                    return;
                }

                // Aperture strength: f/0.95 -> 1.0, f/16 -> 0.0
                float apNorm = clamp((16.0 - uAperture) / 15.05, 0.0, 1.0);
                float apStrength = (apNorm < 0.005) ? 0.0 : pow(apNorm, 1.18);
                float maxPx = min(1.0 / uTexelSize.x, 1.0 / uTexelSize.y) * 0.054 * uBlurStrength * apStrength;

                vec3 finalColor;
                float bgZoneFactor;

                // Style 5: Tilt-Shift Miniature Mode (linear focal band around uFocusPos.y)
                if (uBokehStyle == 5) {
                    float bandHalf = 0.06 + 0.24 * uEffectAmount;
                    float distBand = max(abs(vUv.y - uFocusPos.y) - bandHalf, 0.0);
                    float coc = clamp(distBand / max(0.08, 0.55 - bandHalf), 0.0, 1.0);
                    finalColor = renderOpticalBokeh(vUv, coc * maxPx, false);
                    bgZoneFactor = coc;
                } else {
                    // Edge feathering on AI alpha mask for natural hair transition
                    float fLo = clamp(0.5 - uEdgeFeather * 0.48, 0.02, 0.48);
                    float fHi = clamp(0.5 + uEdgeFeather * 0.48, 0.52, 0.98);
                    float subjAlpha = smoothstep(fLo, fHi, maskG);

                    if (uInvertFocus == 0) {
                        // NORMAL DSLR MODE: Subject sharp, Background halo-free 3D bokeh!
                        // Near ground (depth3D ~ 0.45) blurs gently; far background (depth3D ~ 0.04) melts creamily!
                        float bgDepthFalloff = clamp(1.0 - depth3D * 0.85, 0.28, 1.0);
                        float bgBlurPx = maxPx * bgDepthFalloff;

                        // Optimization: only run full 72-sample bokeh where background is actually visible
                        vec3 bgBlurred = (subjAlpha > 0.995) ? origColor : renderOpticalBokeh(vUv, bgBlurPx, true);

                        // Subtle subject edge clarity
                        vec3 fgSharp = origColor;
                        if (uFilm.w > 0.01 && subjAlpha > 0.1) {
                            vec3 localAvg = (
                                texture(uImage, vUv + vec2(uTexelSize.x, 0.0)).rgb +
                                texture(uImage, vUv - vec2(uTexelSize.x, 0.0)).rgb +
                                texture(uImage, vUv + vec2(0.0, uTexelSize.y)).rgb +
                                texture(uImage, vUv - vec2(0.0, uTexelSize.y)).rgb
                            ) * 0.25;
                            fgSharp = clamp(fgSharp + (fgSharp - localAvg) * uFilm.w * 0.9, 0.0, 1.0);
                        }

                        // Apply separate FG / BG color grading BEFORE composite for crisp subject pop
                        vec3 fgGraded = applyGrade(fgSharp, uFgGrade);
                        vec3 bgGraded = applyGrade(bgBlurred, uBgGrade);
                        finalColor = mix(bgGraded, fgGraded, subjAlpha);
                        bgZoneFactor = 1.0 - subjAlpha;
                    } else {
                        // INVERT FOCUS MODE: Background sharp, Foreground blurred!
                        vec3 fgBlurred = (subjAlpha < 0.005) ? origColor : renderOpticalBokeh(vUv, maxPx * 0.85, false);
                        vec3 bgGraded = applyGrade(origColor, uBgGrade);
                        vec3 fgGraded = applyGrade(fgBlurred, uFgGrade);
                        finalColor = mix(bgGraded, fgGraded, subjAlpha);
                        bgZoneFactor = 1.0 - subjAlpha;
                    }
                }

                // Tilt-Shift zone grading
                if (uBokehStyle == 5) {
                    vec3 fgG = applyGrade(finalColor, uFgGrade);
                    vec3 bgG = applyGrade(finalColor, uBgGrade);
                    finalColor = mix(fgG, bgG, bgZoneFactor);
                }

                // Soft Warm Halation on bright highlights
                if (uFilm.z > 0.01) {
                    float hMask = smoothstep(0.72, 1.0, luma(finalColor));
                    finalColor += vec3(0.18, 0.07, 0.02) * hMask * uFilm.z;
                }

                // Optical Vignette
                if (uFilm.y > 0.01) {
                    float d = length(vUv - 0.5);
                    float vig = smoothstep(0.88, 0.24, d);
                    finalColor *= mix(1.0, vig, uFilm.y * 0.78);
                }

                // 35mm Organic Film Grain
                if (uFilm.x > 0.01) {
                    float n = (hash12(gl_FragCoord.xy) - 0.5) * uFilm.x * 0.16;
                    finalColor += vec3(n);
                }

                finalColor = clamp(finalColor, 0.0, 1.0);

                // Live Depth Brush Overlay (translucent burgundy over blurred background)
                if (uShowMaskOverlay == 1) {
                    float bgOverlay = (1.0 - maskG) * 0.42;
                    finalColor = mix(finalColor, vec3(0.58, 0.04, 0.16), bgOverlay);
                    // Subtle gold contour along cutout edge
                    float edge = 1.0 - abs(maskG - 0.5) * 2.0;
                    finalColor = mix(finalColor, vec3(0.83, 0.69, 0.22), smoothstep(0.55, 1.0, edge) * 0.45);
                }

                // Crisp gold split-line divider when Split Compare is active
                if (uSplitPos >= 0.0 && abs(vUv.x - uSplitPos) < uTexelSize.x * 2.2) {
                    finalColor = vec3(0.83, 0.69, 0.22);
                }

                fragColor = vec4(finalColor, 1.0);
            }
        """
    }
}
