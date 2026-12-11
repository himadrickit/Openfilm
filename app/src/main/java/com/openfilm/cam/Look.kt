package com.openfilm.cam

import org.json.JSONObject

/**
 * A look pack: which stages run, in what order, and the numbers to feed them.
 * OpenFilm's own schema (see looks/looks/<id>.json), not the original app's.
 */
class Look(
    val id: String,
    val name: String,
    val about: String?,
    val cover: String?,
    val lutPath: String?,
    val chain: List<String>,
    val exposure: Float,
    val contrast: Float,
    val saturation: Float,
    val warmth: Float,
    val fade: Float,
    val lutIntensity: Float,
    val softness: Float,
    val grainAmount: Float,
    val grainSize: Float,
    val halationAmount: Float,
    val halationThreshold: Float,
    val halationTint: FloatArray,
    val vigAmount: Float,
    val vigInner: Float,
    val vigOuter: Float,
    val dispersion: Float
) {
    val usesLut: Boolean get() = lutPath != null

    /**
     * Scale every "amount" knob by one master control.
     * 0 = neutral, 1 = as designed, 2 = doubled.
     */
    fun scaled(master: Float): Look {
        if (master == 1f) return this
        fun s(v: Float) = v * master
        return Look(
            id, name, about, cover, lutPath, chain,
            exposure = exposure * master,
            contrast = 1f + (contrast - 1f) * master,
            saturation = 1f + (saturation - 1f) * master,
            warmth = s(warmth),
            fade = s(fade).coerceIn(0f, 1f),
            lutIntensity = s(lutIntensity).coerceIn(0f, 1f),
            softness = s(softness).coerceIn(0f, 1f),
            grainAmount = s(grainAmount).coerceIn(0f, 1f),
            grainSize = grainSize,
            halationAmount = s(halationAmount).coerceIn(0f, 1f),
            halationThreshold = halationThreshold,
            halationTint = halationTint,
            vigAmount = s(vigAmount).coerceIn(0f, 1f),
            vigInner = vigInner,
            vigOuter = vigOuter,
            dispersion = s(dispersion).coerceIn(0f, 1f)
        )
    }

    /** Apply the selected camera-specific filter after the base camera look. */
    fun withFilter(filter: CameraFilter, strength: Float): Look {
        val amount = strength.coerceIn(0f, 1f)
        if (amount <= 0f || filter.id == "original") return this
        return Look(
            id, name, about, cover, lutPath, chain,
            exposure = exposure + filter.exposure * amount,
            contrast = contrast * (1f + (filter.contrast - 1f) * amount),
            saturation = saturation * (1f + (filter.saturation - 1f) * amount),
            warmth = warmth + filter.warmth * amount,
            fade = (fade + filter.fade * amount).coerceIn(0f, 1f),
            lutIntensity = lutIntensity,
            softness = (softness + filter.softness * amount).coerceIn(0f, 1f),
            grainAmount = (grainAmount + filter.grainAmount * amount).coerceIn(0f, 1f),
            grainSize = grainSize,
            halationAmount = (halationAmount + filter.halationAmount * amount).coerceIn(0f, 1f),
            halationThreshold = halationThreshold,
            halationTint = halationTint,
            vigAmount = (vigAmount + filter.vignetteAmount * amount).coerceIn(0f, 1f),
            vigInner = vigInner,
            vigOuter = vigOuter,
            dispersion = (dispersion + filter.dispersion * amount).coerceIn(0f, 1f)
        )
    }

    companion object {
        /** Pass-through, used before a pack is selected or if none could be loaded. */
        val NEUTRAL = Look(
            id = "neutral", name = "Neutral", about = null, cover = null, lutPath = null,
            chain = emptyList(),
            exposure = 0f, contrast = 1f, saturation = 1f, warmth = 0f, fade = 0f,
            lutIntensity = 0f, softness = 0f, grainAmount = 0f, grainSize = 0.16f,
            halationAmount = 0f, halationThreshold = 0.9f,
            halationTint = floatArrayOf(1f, 0.6f, 0.45f),
            vigAmount = 0f, vigInner = 0.3f, vigOuter = 0.8f, dispersion = 0f
        )

        fun fromJson(o: JSONObject): Look {
            val p = o.optJSONObject("params") ?: JSONObject()
            val grain = p.optJSONObject("grain") ?: JSONObject()
            val hal = p.optJSONObject("halation") ?: JSONObject()
            val vig = p.optJSONObject("vignette") ?: JSONObject()
            val tintArr = hal.optJSONArray("tint")
            val tint = floatArrayOf(
                tintArr?.optDouble(0, 1.0)?.toFloat() ?: 1f,
                tintArr?.optDouble(1, 0.6)?.toFloat() ?: 0.6f,
                tintArr?.optDouble(2, 0.45)?.toFloat() ?: 0.45f
            )
            val chainArr = o.optJSONArray("chain")
            val chain = ArrayList<String>()
            if (chainArr != null) for (i in 0 until chainArr.length()) chain.add(chainArr.optString(i))

            return Look(
                id = o.optString("id", "?"),
                name = o.optString("name", o.optString("id", "?")),
                about = o.optString("about", "").ifEmpty { null },
                cover = o.optString("cover", "").ifEmpty { null },
                lutPath = p.optString("lut", "").ifEmpty { null },
                chain = chain,
                exposure = p.optDouble("exposure", 0.0).toFloat(),
                contrast = p.optDouble("contrast", 1.0).toFloat(),
                saturation = p.optDouble("saturation", 1.0).toFloat(),
                warmth = p.optDouble("warmth", 0.0).toFloat(),
                fade = p.optDouble("fade", 0.0).toFloat(),
                lutIntensity = p.optDouble("lutIntensity", 1.0).toFloat(),
                softness = p.optDouble("softness", 0.0).toFloat().coerceIn(0f, 1f),
                grainAmount = grain.optDouble("amount", 0.0).toFloat(),
                grainSize = grain.optDouble("size", 0.16).toFloat(),
                halationAmount = hal.optDouble("amount", 0.0).toFloat(),
                halationThreshold = hal.optDouble("threshold", 0.78).toFloat(),
                halationTint = tint,
                vigAmount = vig.optDouble("amount", 0.0).toFloat(),
                vigInner = vig.optDouble("inner", 0.28).toFloat(),
                vigOuter = vig.optDouble("outer", 0.78).toFloat(),
                dispersion = p.optDouble("dispersion", 0.0).toFloat()
            )
        }
    }
}
