package com.example.vault

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

data class Pal(
    val dark: Boolean,
    val bg: Color,
    val text: Color,
    val sub: Color,
    val chip: Color,
    val chipSel: Color,
    val chipSelText: Color,
    val divider: Color,
    val surface: Color,
    val thumb: Color,
    val blue: Color
)

val DarkPal = Pal(
    true, Color(0xFF0F0F0F), Color.White, Color(0xFFAAAAAA), Color(0xFF272727),
    Color.White, Color(0xFF0F0F0F), Color(0xFF303030), Color(0xFF212121),
    Color(0xFF272727), Color(0xFF3EA6FF)
)
val LightPal = Pal(
    false, Color.White, Color(0xFF0F0F0F), Color(0xFF606060), Color(0xFFF2F2F2),
    Color(0xFF0F0F0F), Color.White, Color(0xFFE5E5E5), Color.White,
    Color(0xFFE5E5E5), Color(0xFF065FD4)
)

val LocalPal = staticCompositionLocalOf { DarkPal }

/** Shortcut to the current palette: YT.bg, YT.text, ... */
val YT: Pal
    @androidx.compose.runtime.Composable
    get() = LocalPal.current

val YtRed = Color(0xFFFF0000)

@Composable
fun VaultTheme(dark: Boolean, content: @Composable () -> Unit) {
    val pal = if (dark) DarkPal else LightPal
    val scheme = if (dark) {
        darkColorScheme(
            primary = pal.blue, onPrimary = Color.Black,
            background = pal.bg, onBackground = pal.text,
            surface = pal.surface, onSurface = pal.text,
            surfaceContainerHigh = pal.surface,
            surfaceVariant = pal.chip, onSurfaceVariant = pal.sub, outline = pal.divider
        )
    } else {
        lightColorScheme(
            primary = pal.blue, onPrimary = Color.White,
            background = pal.bg, onBackground = pal.text,
            surface = pal.surface, onSurface = pal.text,
            surfaceContainerHigh = pal.surface,
            surfaceVariant = pal.chip, onSurfaceVariant = pal.sub, outline = pal.divider
        )
    }
    CompositionLocalProvider(LocalPal provides pal) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
