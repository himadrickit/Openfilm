package com.openfilm.cam

import android.graphics.Color

/** OpenFilm-authored border styles applied after capture. */
data class PhotoFrame(
    val id: String,
    val name: String,
    val description: String,
    val kind: Kind,
    val backgroundColor: Int,
    val sideInset: Float,
    val topInset: Float,
    val extraBottomInset: Float
) {
    enum class Kind { NONE, INSTANT, FILM, CREAM, NOIR, DATE }
}

object PhotoFrames {
    val all = listOf(
        PhotoFrame("none", "No frame", "Keep the selected crop", PhotoFrame.Kind.NONE,
            Color.TRANSPARENT, 0f, 0f, 0f),
        PhotoFrame("instant", "Instant print", "White paper with a caption edge", PhotoFrame.Kind.INSTANT,
            0xFFF7F2E8.toInt(), 0.045f, 0.045f, 0.105f),
        PhotoFrame("film", "35mm film", "Dark edge with sprocket marks", PhotoFrame.Kind.FILM,
            0xFF171512.toInt(), 0.135f, 0.085f, 0f),
        PhotoFrame("cream", "Cream matte", "Warm paper and a fine inset line", PhotoFrame.Kind.CREAM,
            0xFFEDE2CF.toInt(), 0.065f, 0.065f, 0f),
        PhotoFrame("noir", "Noir matte", "Black border with a subtle rule", PhotoFrame.Kind.NOIR,
            0xFF171717.toInt(), 0.06f, 0.06f, 0f),
        PhotoFrame("date", "Date card", "Soft amber edge with a date footer", PhotoFrame.Kind.DATE,
            0xFFF1DFC0.toInt(), 0.055f, 0.055f, 0.075f)
    )
}
