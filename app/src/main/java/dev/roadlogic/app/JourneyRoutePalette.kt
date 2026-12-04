package dev.roadlogic.app

import android.graphics.Color

/** Shared leg colours keep map lines and the stop list in sync. */
internal object JourneyRoutePalette {
    private val colors = intArrayOf(
        Color.rgb(25, 195, 186), Color.rgb(255, 164, 64), Color.rgb(159, 126, 255),
        Color.rgb(255, 213, 79), Color.rgb(255, 106, 165), Color.rgb(121, 205, 119),
        Color.rgb(86, 174, 255), Color.rgb(255, 116, 94), Color.rgb(72, 216, 210),
        Color.rgb(210, 160, 255),
    )

    fun colorAt(index: Int): Int = colors[index.mod(colors.size)]
}
