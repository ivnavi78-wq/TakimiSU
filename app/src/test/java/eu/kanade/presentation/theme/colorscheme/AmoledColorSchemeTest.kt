package eu.kanade.presentation.theme.colorscheme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AmoledColorSchemeTest {
    private val fixedPalettes = listOf(
        TachiyomiColorScheme,
        CatppuccinColorScheme,
        GreenAppleColorScheme,
        LavenderColorScheme,
        MidnightDuskColorScheme,
        MonochromeColorScheme,
        NordColorScheme,
        StrawberryColorScheme,
        TakoColorScheme,
        TealTurqoiseColorScheme,
        TidalWaveColorScheme,
        YinYangColorScheme,
        YotsubaColorScheme,
        CloudflareColorScheme,
        CottoncandyColorScheme,
        DoomColorScheme,
        MatrixColorScheme,
        MochaColorScheme,
        SapphireColorScheme,
    )

    @Test
    fun `fixed OLED palettes retain black and differentiated containers with readable labels`() {
        fixedPalettes.forEach { palette ->
            val scheme = palette.getColorScheme(true, true, true)
            assertEquals(Color.Black, scheme.background)
            assertEquals(Color.Black, scheme.surface)
            assertEquals(Color.Black, scheme.surfaceContainerLowest)
            val surfaces = listOf(
                scheme.surfaceContainerLowest,
                scheme.surfaceContainerLow,
                scheme.surfaceContainer,
                scheme.surfaceContainerHigh,
                scheme.surfaceContainerHighest,
            )
            assertTrue(surfaces.zipWithNext().all { (first, second) -> first.luminance() < second.luminance() })
            val highest = scheme.surfaceContainerHighest
            listOf(scheme.onSurfaceVariant, scheme.primary, scheme.secondary, scheme.error).forEach { color ->
                assertTrue(contrastRatio(color, highest) >= 4.49f, palette.javaClass.simpleName)
            }
            listOf(
                scheme.onPrimary to scheme.primary,
                scheme.onPrimaryContainer to scheme.primaryContainer,
                scheme.onSecondary to scheme.secondary,
                scheme.onSecondaryContainer to scheme.secondaryContainer,
                scheme.onTertiary to scheme.tertiary,
                scheme.onTertiaryContainer to scheme.tertiaryContainer,
                scheme.onError to scheme.error,
                scheme.onErrorContainer to scheme.errorContainer,
            ).forEach { (text, background) ->
                assertTrue(contrastRatio(text, background) >= 4.49f, palette.javaClass.simpleName)
            }
        }
    }

    @Test
    fun `normal themes and dynamic elevated roles remain intact`() {
        val palette = TachiyomiColorScheme
        assertEquals(palette.lightScheme, palette.getColorScheme(false, true, true))
        assertEquals(palette.darkScheme, palette.getColorScheme(true, false, true))
        val dynamicRoles = palette.getColorScheme(true, true, false)
        assertEquals(palette.darkScheme.surfaceContainerHigh, dynamicRoles.surfaceContainerHigh)
        assertEquals(Color.Black, dynamicRoles.background)
    }
}
