package com.openfilm.cam

/**
 * OpenFilm-authored sub-filter layer that sits on top of a camera's base look.
 */
data class CameraFilter(
    val id: String,
    val name: String,
    val shaderMode: Int,
    val exposure: Float = 0f,
    val contrast: Float = 1f,
    val saturation: Float = 1f,
    val warmth: Float = 0f,
    val fade: Float = 0f,
    val softness: Float = 0f,
    val grainAmount: Float = 0f,
    val halationAmount: Float = 0f,
    val dispersion: Float = 0f,
    val vignetteAmount: Float = 0f
)

object CameraFilters {
    /** Shared authored styles; each camera receives a tailored subset via [forCamera]. */
    val all: List<CameraFilter> = listOf(
        CameraFilter("original", "Original", 0),
        CameraFilter("warm", "Warm", 1, warmth = 0.16f, saturation = 1.08f),
        CameraFilter("cool", "Cool", 2, warmth = -0.16f, saturation = 0.96f),
        CameraFilter("mono", "Mono", 3, saturation = 0f),
        CameraFilter("fade", "Fade", 4, contrast = 0.88f, fade = 0.24f),
        CameraFilter("chrome", "Chrome", 5, contrast = 1.12f, saturation = 1.22f),
        CameraFilter("sepia", "Sepia", 6, saturation = 0.62f, warmth = 0.18f),
        CameraFilter("dream", "Dream", 7, softness = 0.28f, halationAmount = 0.22f),
        CameraFilter("vhs", "VHS", 8, grainAmount = 0.24f, dispersion = 0.18f),
        CameraFilter("bleach", "Bleach", 9, contrast = 1.18f, saturation = 0.56f, exposure = 0.04f)
    )

    /**
     * Each selected camera gets its own sub-filter menu. Families share a
     * coherent set of choices, while the active selection is persisted per camera.
     */
    fun forCamera(cameraId: String): List<CameraFilter> {
        val id = cameraId.uppercase()
        val ids = when {
            id.contains("BOOTH") -> listOf("original", "warm", "sepia", "fade", "mono")
            id.startsWith("INST") || id == "BIG_SHOT" ->
                listOf("original", "warm", "sepia", "dream", "fade")
            id == "DCR" || id == "MG330" || id == "HDC" ->
                listOf("original", "vhs", "cool", "mono", "dream")
            id.startsWith("DISPO") || id == "ZR1500" || id == "ACTION" ->
                listOf("original", "warm", "fade", "chrome", "bleach", "mono")
            id == "2000S" || id == "Y2K" || id == "V2014" || id == "SIPIC" ->
                listOf("original", "chrome", "cool", "vhs", "sepia")
            id == "BLUE" || id == "RFC" || id == "GR" || id == "GRF" ->
                listOf("original", "cool", "chrome", "mono", "fade")
            else -> listOf("original", "warm", "cool", "mono", "chrome", "fade")
        }
        return ids.mapNotNull { wanted -> all.firstOrNull { it.id == wanted } }
    }

    fun byId(id: String?): CameraFilter = all.firstOrNull { it.id == id } ?: all.first()
}
