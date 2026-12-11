package io.github.mockturtlesoup.rewereader.ui

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import io.github.mockturtlesoup.rewereader.data.Lighting

val Navy = Color(0xFF1E2A44)
val Mustard = Color(0xFFF6C343)

/** Colours of the reading page. */
data class PageColors(val background: Color, val text: Color, val faint: Color)

fun pageColors(lighting: Lighting, eink: Boolean): PageColors = when (lighting) {
    Lighting.BRIGHT -> PageColors(Color.White, Color.Black, if (eink) Color.Black else Color(0xFF666666))
    Lighting.SEPIA -> PageColors(Color(0xFFF4ECD8), Color(0xFF3B2F25), Color(0xFF7A6A58))
    Lighting.DARK -> if (eink) PageColors(Color.Black, Color.White, Color.White) else PageColors(Color(0xFF121212), Color(0xFFE2E2E2), Color(0xFF9A9A9A))
}

val LocalEink = staticCompositionLocalOf { false }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderTheme(eink: Boolean, dark: Boolean = false, content: @Composable () -> Unit) {
    val scheme = when {
        dark -> darkColorScheme(primary = Mustard, onPrimary = Navy, secondary = Mustard)
        eink -> lightColorScheme(
            primary = Color.Black, onPrimary = Color.White, secondary = Color.Black, onSecondary = Color.White,
            primaryContainer = Color.White, onPrimaryContainer = Color.Black, secondaryContainer = Color.White,
            onSecondaryContainer = Color.Black, surface = Color.White, onSurface = Color.Black, background = Color.White,
            onBackground = Color.Black, surfaceVariant = Color.White, onSurfaceVariant = Color.Black, outline = Color.Black,
            surfaceContainer = Color.White, surfaceContainerHigh = Color.White, surfaceContainerHighest = Color.White,
            surfaceContainerLow = Color.White, surfaceContainerLowest = Color.White, inverseSurface = Color.Black,
            inverseOnSurface = Color.White, outlineVariant = Color.Black, tertiary = Color.Black,
        )
        else -> lightColorScheme(
            primary = Navy, onPrimary = Color.White, secondary = Navy, secondaryContainer = Mustard,
            onSecondaryContainer = Navy, primaryContainer = Mustard, onPrimaryContainer = Navy,
            surface = Color.White, background = Color.White,
        )
    }
    MaterialTheme(colorScheme = scheme) {
        if (eink) {
            CompositionLocalProvider(LocalRippleConfiguration provides null, LocalEink provides true) { content() }
        } else {
            CompositionLocalProvider(LocalEink provides false) { content() }
        }
    }
}
