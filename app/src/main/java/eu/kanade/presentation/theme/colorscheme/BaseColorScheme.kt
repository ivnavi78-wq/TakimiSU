package eu.kanade.presentation.theme.colorscheme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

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

        val surfaces = if (overrideDarkSurfaceContainers) {
            amoledScheme.copy(
                surfaceVariant = amoledContainer(0xFF202020), // Navigation bar background (ThemePrefWidget)
                surfaceContainerLow = amoledContainer(0xFF101010),
                surfaceContainer = amoledContainer(0xFF191919), // Navigation bar background
                surfaceContainerHigh = amoledContainer(0xFF242424),
                surfaceContainerHighest = amoledContainer(0xFF303030),
            )
        } else {
            amoledScheme
        }

        // Use the brightest normal OLED container as the conservative text background.
        // Preserve palette hues when contrast already meets the text target.
        val textBackground = listOf(
            surfaces.surface,
            surfaces.surfaceVariant,
            surfaces.surfaceContainerLow,
            surfaces.surfaceContainer,
            surfaces.surfaceContainerHigh,
            surfaces.surfaceContainerHighest,
        ).maxBy { it.luminance() }
        val primary = readableColor(surfaces.primary, textBackground)
        val secondary = readableColor(surfaces.secondary, textBackground)
        val error = readableColor(surfaces.error, textBackground)
        return surfaces.copy(
            primary = primary,
            onPrimary = readableColor(surfaces.onPrimary, primary),
            onPrimaryContainer = readableColor(surfaces.onPrimaryContainer, surfaces.primaryContainer),
            secondary = secondary,
            onSecondary = readableColor(surfaces.onSecondary, secondary),
            onSecondaryContainer = readableColor(surfaces.onSecondaryContainer, surfaces.secondaryContainer),
            onTertiary = readableColor(surfaces.onTertiary, surfaces.tertiary),
            onTertiaryContainer = readableColor(surfaces.onTertiaryContainer, surfaces.tertiaryContainer),
            error = error,
            onError = readableColor(surfaces.onError, error),
            onErrorContainer = readableColor(surfaces.onErrorContainer, surfaces.errorContainer),
            onSurfaceVariant = readableColor(surfaces.onSurfaceVariant, textBackground),
        )
    }
}

internal fun contrastRatio(foreground: Color, background: Color): Float {
    val first = foreground.compositeOver(background).luminance()
    val second = background.luminance()
    return (maxOf(first, second) + 0.05f) / (minOf(first, second) + 0.05f)
}

/** Adjust only insufficiently readable foregrounds; keep the original hue where possible. */
private fun readableColor(foreground: Color, background: Color): Color {
    val minimum = 4.5f
    if (contrastRatio(foreground, background) >= minimum) return foreground
    val target = if (contrastRatio(Color.White, background) >= contrastRatio(Color.Black, background)) {
        Color.White
    } else {
        Color.Black
    }
    val opaque = foreground.compositeOver(background)
    var low = 0f
    var high = 1f
    repeat(12) {
        val middle = (low + high) / 2f
        if (contrastRatio(lerp(opaque, target, middle), background) >= minimum) {
            high = middle
        } else {
            low = middle
        }
    }
    return lerp(opaque, target, high)
}
