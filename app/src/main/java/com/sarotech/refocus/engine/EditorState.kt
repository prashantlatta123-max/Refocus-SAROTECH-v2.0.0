package com.sarotech.refocus.engine

enum class EditorTab(val title: String) {
    PRESETS("Presets"),
    APERTURE("Bokeh"),
    EFFECTS("Effects"),
    BRUSH("Brush"),
    ZONE("Zone"),
    FILM("Film"),
    ENHANCE("AI")
}

enum class BokehStyle(val id: Int, val label: String, val subtitle: String, val effectLabel: String) {
    CREAMY(0, "Creamy DSLR", "Full-Frame", "Soft Falloff"),
    SWIRLY(1, "Swirly Helios", "Vintage Petzval", "Swirl Twist"),
    ANAMORPHIC(2, "Anamorphic", "Cinema Oval", "Oval Stretch"),
    BUBBLE(3, "Soap Bubble", "Trioplan Ring", "Bubble Ring"),
    ZOOM(4, "Radial Zoom", "Action Motion", "Zoom Streak"),
    TILT_SHIFT(5, "Tilt-Shift", "Miniature Band", "Focus Band"),
    DREAMY(6, "Dreamy Glow", "Orton Halo", "Dream Glow")
}

enum class BladeShape(val id: Int, val label: String) {
    CIRCLE(0, "Circle"),
    HEX_6(1, "6-Hex"),
    OCT_8(2, "8-Oct"),
    HEART(3, "Heart"),
    STAR(4, "Star")
}

enum class EnhanceMode(val label: String, val desc: String) {
    NATURAL_RESTORE("Natural Restore", "Denoise + Faded Recovery"),
    HD_UPSCALE_2X("HD 2x Upscale", "2x Resolution + Crisp Edges"),
    CLARITY_BOOST("Detail Crisp", "Eyes & Micro-Contrast")
}

data class GradeParams(
    val exposure: Float = 0f,
    val contrast: Float = 0f,
    val warmth: Float = 0f,
    val saturation: Float = 0f
)

data class BokehPreset(
    val id: String,
    val name: String,
    val tag: String,
    val applyTo: (RefocusParams) -> RefocusParams
)

data class RefocusParams(
    val focusX: Float = 0.5f,
    val focusY: Float = 0.45f,
    val fStopIndex: Int = 1, // Default f/1.4
    val blurStrength: Float = 1.0f,       // 0.0 .. 1.8
    val bokehStyle: BokehStyle = BokehStyle.CREAMY,
    val effectAmount: Float = 0.65f,      // 0.0 .. 1.0
    val bladeShape: BladeShape = BladeShape.CIRCLE,
    val highlightBloom: Float = 0.55f,    // 0.0 .. 1.0
    val lightThreshold: Float = 0.60f,    // 0.25 .. 0.92
    val catsEye: Float = 0.25f,           // 0.0 .. 1.0
    val edgeFeather: Float = 0.28f,       // 0.05 .. 0.90
    val invertFocus: Boolean = false,
    val fgGrade: GradeParams = GradeParams(),
    val bgGrade: GradeParams = GradeParams(),
    val filmGrain: Float = 0.08f,
    val vignette: Float = 0.18f,
    val halation: Float = 0.08f,
    val clarity: Float = 0.18f,
    val showDepthMap: Boolean = false,
    val showMaskOverlay: Boolean = false
) {
    companion object {
        val F_STOPS = listOf(0.95f, 1.4f, 1.8f, 2.0f, 2.8f, 4.0f, 5.6f, 8.0f, 11f, 16f)

        val PRO_PRESETS = listOf(
            BokehPreset("natural_50", "50mm Natural", "f/1.4 Classic") { p ->
                p.copy(
                    fStopIndex = 1, blurStrength = 0.95f, bokehStyle = BokehStyle.CREAMY,
                    effectAmount = 0.45f, bladeShape = BladeShape.CIRCLE, highlightBloom = 0.45f,
                    lightThreshold = 0.64f, catsEye = 0.20f, edgeFeather = 0.26f, invertFocus = false,
                    fgGrade = GradeParams(exposure = 0.04f, contrast = 0.05f),
                    bgGrade = GradeParams(exposure = -0.04f),
                    filmGrain = 0.08f, vignette = 0.16f, halation = 0.06f, clarity = 0.16f
                )
            },
            BokehPreset("portrait_85", "85mm Portrait", "f/0.95 Creamy") { p ->
                p.copy(
                    fStopIndex = 0, blurStrength = 1.35f, bokehStyle = BokehStyle.CREAMY,
                    effectAmount = 0.70f, bladeShape = BladeShape.CIRCLE, highlightBloom = 0.65f,
                    lightThreshold = 0.56f, catsEye = 0.30f, edgeFeather = 0.32f, invertFocus = false,
                    fgGrade = GradeParams(exposure = 0.09f, contrast = 0.06f, warmth = 0.05f),
                    bgGrade = GradeParams(exposure = -0.14f, warmth = -0.07f, saturation = -0.06f),
                    filmGrain = 0.06f, vignette = 0.24f, halation = 0.10f, clarity = 0.22f
                )
            },
            BokehPreset("cinema_oval", "Cinema Oval", "Anamorphic") { p ->
                p.copy(
                    fStopIndex = 1, blurStrength = 1.25f, bokehStyle = BokehStyle.ANAMORPHIC,
                    effectAmount = 0.85f, bladeShape = BladeShape.CIRCLE, highlightBloom = 0.78f,
                    lightThreshold = 0.52f, catsEye = 0.35f, edgeFeather = 0.26f, invertFocus = false,
                    fgGrade = GradeParams(exposure = 0.06f, contrast = 0.12f, warmth = 0.08f),
                    bgGrade = GradeParams(exposure = -0.18f, warmth = -0.16f, saturation = 0.05f),
                    filmGrain = 0.16f, vignette = 0.32f, halation = 0.22f, clarity = 0.20f
                )
            },
            BokehPreset("helios_swirl", "Helios Swirl", "Vintage 44-2") { p ->
                p.copy(
                    fStopIndex = 1, blurStrength = 1.20f, bokehStyle = BokehStyle.SWIRLY,
                    effectAmount = 0.88f, bladeShape = BladeShape.OCT_8, highlightBloom = 0.68f,
                    lightThreshold = 0.55f, catsEye = 0.55f, edgeFeather = 0.28f, invertFocus = false,
                    fgGrade = GradeParams(contrast = 0.08f, warmth = 0.10f),
                    bgGrade = GradeParams(exposure = -0.10f, warmth = 0.06f, saturation = -0.08f),
                    filmGrain = 0.22f, vignette = 0.34f, halation = 0.16f, clarity = 0.14f
                )
            },
            BokehPreset("night_orbs", "Night Lights", "Star / Hex Orbs") { p ->
                p.copy(
                    fStopIndex = 0, blurStrength = 1.45f, bokehStyle = BokehStyle.CREAMY,
                    effectAmount = 0.65f, bladeShape = BladeShape.HEX_6, highlightBloom = 0.98f,
                    lightThreshold = 0.42f, catsEye = 0.22f, edgeFeather = 0.25f, invertFocus = false,
                    fgGrade = GradeParams(exposure = 0.10f, contrast = 0.10f),
                    bgGrade = GradeParams(exposure = -0.20f, contrast = 0.14f, saturation = 0.14f),
                    filmGrain = 0.10f, vignette = 0.26f, halation = 0.24f, clarity = 0.20f
                )
            },
            BokehPreset("bubble_ring", "Soap Bubble", "Trioplan 100") { p ->
                p.copy(
                    fStopIndex = 1, blurStrength = 1.25f, bokehStyle = BokehStyle.BUBBLE,
                    effectAmount = 0.90f, bladeShape = BladeShape.CIRCLE, highlightBloom = 0.88f,
                    lightThreshold = 0.48f, catsEye = 0.18f, edgeFeather = 0.24f, invertFocus = false,
                    fgGrade = GradeParams(exposure = 0.05f, contrast = 0.06f),
                    bgGrade = GradeParams(exposure = -0.08f, saturation = 0.08f),
                    filmGrain = 0.10f, vignette = 0.20f, halation = 0.14f, clarity = 0.18f
                )
            },
            BokehPreset("dreamy_gold", "Golden Dream", "Orton Glow") { p ->
                p.copy(
                    fStopIndex = 1, blurStrength = 1.20f, bokehStyle = BokehStyle.DREAMY,
                    effectAmount = 0.82f, bladeShape = BladeShape.HEART, highlightBloom = 0.82f,
                    lightThreshold = 0.50f, catsEye = 0.15f, edgeFeather = 0.36f, invertFocus = false,
                    fgGrade = GradeParams(exposure = 0.08f, warmth = 0.14f, saturation = 0.06f),
                    bgGrade = GradeParams(warmth = 0.12f, contrast = -0.04f),
                    filmGrain = 0.08f, vignette = 0.22f, halation = 0.32f, clarity = 0.10f
                )
            },
            BokehPreset("action_zoom", "Action Zoom", "Radial Blur") { p ->
                p.copy(
                    fStopIndex = 1, blurStrength = 1.30f, bokehStyle = BokehStyle.ZOOM,
                    effectAmount = 0.78f, bladeShape = BladeShape.CIRCLE, highlightBloom = 0.40f,
                    lightThreshold = 0.65f, catsEye = 0f, edgeFeather = 0.24f, invertFocus = false,
                    fgGrade = GradeParams(exposure = 0.06f, contrast = 0.14f, saturation = 0.08f),
                    bgGrade = GradeParams(exposure = -0.10f),
                    filmGrain = 0.06f, vignette = 0.30f, halation = 0.05f, clarity = 0.30f
                )
            },
            BokehPreset("tilt_mini", "Miniature", "Tilt-Shift") { p ->
                p.copy(
                    fStopIndex = 1, blurStrength = 1.30f, bokehStyle = BokehStyle.TILT_SHIFT,
                    effectAmount = 0.45f, bladeShape = BladeShape.CIRCLE, highlightBloom = 0.45f,
                    lightThreshold = 0.62f, catsEye = 0f, edgeFeather = 0.30f, invertFocus = false,
                    fgGrade = GradeParams(contrast = 0.12f, saturation = 0.18f),
                    bgGrade = GradeParams(contrast = 0.10f, saturation = 0.16f),
                    filmGrain = 0.04f, vignette = 0.18f, halation = 0.04f, clarity = 0.24f
                )
            }
        )
    }

    val currentFStop: Float get() = F_STOPS[fStopIndex.coerceIn(0, F_STOPS.lastIndex)]
}
