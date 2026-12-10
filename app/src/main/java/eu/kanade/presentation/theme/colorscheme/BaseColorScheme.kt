package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

internal abstract class BaseColorScheme {

    abstract val darkScheme: ColorScheme
    abstract val lightScheme: ColorScheme

    // Cannot be pure black as there's content scrolling behind it
    // https://m3.material.io/components/navigation-bar/guidelines#90615a71-607e-485e-9e09-778bfc080563
    private fun amoledContainer(base: Long): Color =
        lerp(Color(base), darkScheme.surfaceTint, 0.06f)

    fun getColorScheme(
        isDark: Boolean,
        isAmoled: Boolean,
        overrideDarkSurfaceContainers: Boolean,
    ): ColorScheme {
        if (!isDark) return lightScheme

        if (!isAmoled) return darkScheme

        val amoledScheme = darkScheme.copy(
            background = Color.Black,
            onBackground = Color.White,
            surface = Color.Black,
            onSurface = Color.White,
            surfaceDim = Color.Black,
            surfaceContainerLowest = Color.Black,
        )

        if (!overrideDarkSurfaceContainers) return amoledScheme

        return amoledScheme.copy(
            surfaceVariant = amoledContainer(0xFF202020), // Navigation bar background (ThemePrefWidget)
            surfaceContainerLow = amoledContainer(0xFF101010),
            surfaceContainer = amoledContainer(0xFF191919), // Navigation bar background
            surfaceContainerHigh = amoledContainer(0xFF242424),
            surfaceContainerHighest = amoledContainer(0xFF303030),
        )
    }
}
