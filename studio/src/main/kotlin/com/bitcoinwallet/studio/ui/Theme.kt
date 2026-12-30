package com.bitcoinwallet.studio.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

// ---------------------------------------------------------------------------
// The four Forest palettes (same family as the wallet). The picker on the
// project list flips the whole app instantly via [StudioThemeStore].
// ---------------------------------------------------------------------------
enum class StudioPalette(
    val id: String,
    val short: String,
    val label: String,
    val blurb: String,
    val swatch: Color,
) {
    MOONLIT(
        "moonlit", "Moonlit", "Moonlit forest",
        "cool night blues, a moonlight accent, warm parchment secondary",
        Color(0xFF7FB0D4),
    ),
    WALNUT(
        "walnut", "Walnut", "Walnut & parchment",
        "wood-brown on parchment \u2014 the forest workshop",
        Color(0xFFC9A576),
    ),
    SPRUCE(
        "spruce", "Spruce", "Spruce teal",
        "muted forest teal with a dried-grass accent",
        Color(0xFF6FB3A4),
    ),
    RIVERSTONE(
        "riverstone", "Riverstone", "Riverstone",
        "quiet grays with a steel-blue accent \u2014 the most neutral",
        Color(0xFF7FA3C4),
    ),
    CLASSIC(
        "classic", "Classic", "Classic bitcoin",
        "the original look \u2014 dark surfaces with a bitcoin-orange accent",
        Color(0xFFF7931A),
    );

    companion object {
        fun fromId(id: String?): StudioPalette = entries.firstOrNull { it.id == id } ?: SPRUCE
    }
}

/** Currently selected palette; MainActivity seeds it from prefs. */
// Persists and applies a palette change from anywhere in the UI.
fun applyStudioPalette(context: android.content.Context, palette: StudioPalette) {
    context.getSharedPreferences("studio_settings", android.content.Context.MODE_PRIVATE)
        .edit().putString("palette", palette.id).apply()
    StudioThemeStore.selected.value = palette
}
object StudioThemeStore {
    val selected = MutableStateFlow(StudioPalette.SPRUCE)
}

// --- Moonlit forest ---
private val MoonlitDark = darkColorScheme(
    primary = Color(0xFF7FB0D4), onPrimary = Color(0xFF0A1B28),
    primaryContainer = Color(0xFF1B3348), onPrimaryContainer = Color(0xFFBDD7EA),
    secondary = Color(0xFFD8C29A), onSecondary = Color(0xFF241B08),
    secondaryContainer = Color(0xFF332E1E), onSecondaryContainer = Color(0xFFEFE0BC),
    tertiary = Color(0xFF93C5FD), onTertiary = Color(0xFF0B2138),
    background = Color(0xFF0D1117), onBackground = Color(0xFFE5EAF0),
    surface = Color(0xFF151A21), onSurface = Color(0xFFE5EAF0),
    surfaceVariant = Color(0xFF1C232C), onSurfaceVariant = Color(0xFF8D99A8),
    outline = Color(0xFF2A323E), outlineVariant = Color(0xFF232C37),
    error = Color(0xFFF87171), onError = Color(0xFF2B0808),
    errorContainer = Color(0xFF3A1414), onErrorContainer = Color(0xFFFCA5A5),
)
private val MoonlitLight = lightColorScheme(
    primary = Color(0xFF2F5A75), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD2E3EE), onPrimaryContainer = Color(0xFF0E2739),
    secondary = Color(0xFF7A5E2E), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEFE7D2), onSecondaryContainer = Color(0xFF3B3113),
    background = Color(0xFFF3F6F9), onBackground = Color(0xFF161B22),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF161B22),
    surfaceVariant = Color(0xFFE9EDF2), onSurfaceVariant = Color(0xFF59636E),
    outline = Color(0xFFC4CCD4), error = Color(0xFFB91C1C),
)

// --- Walnut & parchment ---
private val WalnutDark = darkColorScheme(
    primary = Color(0xFFC9A576), onPrimary = Color(0xFF241804),
    primaryContainer = Color(0xFF3A2C17), onPrimaryContainer = Color(0xFFEBD3AC),
    secondary = Color(0xFF93A5B8), onSecondary = Color(0xFF101822),
    secondaryContainer = Color(0xFF22303F), onSecondaryContainer = Color(0xFFC8D6E4),
    tertiary = Color(0xFF93C5FD), onTertiary = Color(0xFF0B2138),
    background = Color(0xFF131009), onBackground = Color(0xFFEDE6D9),
    surface = Color(0xFF1B1712), onSurface = Color(0xFFEDE6D9),
    surfaceVariant = Color(0xFF241E15), onSurfaceVariant = Color(0xFFA79D8A),
    outline = Color(0xFF383122), outlineVariant = Color(0xFF2C251A),
    error = Color(0xFFF87171), onError = Color(0xFF2B0808),
    errorContainer = Color(0xFF3A1414), onErrorContainer = Color(0xFFFCA5A5),
)
private val WalnutLight = lightColorScheme(
    primary = Color(0xFF6B4A2B), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEBDCC7), onPrimaryContainer = Color(0xFF2E1F0F),
    secondary = Color(0xFF4E5E6E), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDCE4EC), onSecondaryContainer = Color(0xFF1F2A34),
    background = Color(0xFFF8F4EC), onBackground = Color(0xFF1E1A12),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF1E1A12),
    surfaceVariant = Color(0xFFEFEAE0), onSurfaceVariant = Color(0xFF6B6252),
    outline = Color(0xFFCFC5B2), error = Color(0xFFB91C1C),
)

// --- Spruce teal (the default) ---
private val SpruceDark = darkColorScheme(
    primary = Color(0xFF6FB3A4), onPrimary = Color(0xFF05201B),
    primaryContainer = Color(0xFF173B34), onPrimaryContainer = Color(0xFFB5E0D5),
    secondary = Color(0xFFD3C08F), onSecondary = Color(0xFF231B06),
    secondaryContainer = Color(0xFF332C18), onSecondaryContainer = Color(0xFFEBDDB4),
    tertiary = Color(0xFF93C5FD), onTertiary = Color(0xFF0B2138),
    background = Color(0xFF0B1110), onBackground = Color(0xFFE2E9E7),
    surface = Color(0xFF121918), onSurface = Color(0xFFE2E9E7),
    surfaceVariant = Color(0xFF1A2321), onSurfaceVariant = Color(0xFF8B9A96),
    outline = Color(0xFF293533), outlineVariant = Color(0xFF212B28),
    error = Color(0xFFF87171), onError = Color(0xFF2B0808),
    errorContainer = Color(0xFF3A1414), onErrorContainer = Color(0xFFFCA5A5),
)
private val SpruceLight = lightColorScheme(
    primary = Color(0xFF2E6459), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCFE7E0), onPrimaryContainer = Color(0xFF0B2B25),
    secondary = Color(0xFF756432), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEEE6CE), onSecondaryContainer = Color(0xFF3A3010),
    background = Color(0xFFF4F7F6), onBackground = Color(0xFF141A18),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF141A18),
    surfaceVariant = Color(0xFFE8EEEC), onSurfaceVariant = Color(0xFF55625E),
    outline = Color(0xFFC2CDC9), error = Color(0xFFB91C1C),
)

// --- Riverstone ---
private val RiverstoneDark = darkColorScheme(
    primary = Color(0xFF7FA3C4), onPrimary = Color(0xFF0A1826),
    primaryContainer = Color(0xFF1B2F42), onPrimaryContainer = Color(0xFFBAD3E8),
    secondary = Color(0xFFC9B48C), onSecondary = Color(0xFF221A08),
    secondaryContainer = Color(0xFF332D1E), onSecondaryContainer = Color(0xFFE7DCC0),
    tertiary = Color(0xFF93C5FD), onTertiary = Color(0xFF0B2138),
    background = Color(0xFF0D1114), onBackground = Color(0xFFE4E8EB),
    surface = Color(0xFF151A1E), onSurface = Color(0xFFE4E8EB),
    surfaceVariant = Color(0xFF1B2227), onSurfaceVariant = Color(0xFF8C97A0),
    outline = Color(0xFF2B343B), outlineVariant = Color(0xFF232B31),
    error = Color(0xFFF87171), onError = Color(0xFF2B0808),
    errorContainer = Color(0xFF3A1414), onErrorContainer = Color(0xFFFCA5A5),
)
private val RiverstoneLight = lightColorScheme(
    primary = Color(0xFF3A5A75), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD4E2ED), onPrimaryContainer = Color(0xFF122838),
    secondary = Color(0xFF77613A), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFEDE6D6), onSecondaryContainer = Color(0xFF3A3216),
    background = Color(0xFFF4F6F7), onBackground = Color(0xFF171B1E),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF171B1E),
    surfaceVariant = Color(0xFFEAEDEF), onSurfaceVariant = Color(0xFF596266),
    outline = Color(0xFFC7CDD0), error = Color(0xFFB91C1C),
)

// --- Classic (the original black & orange) ---
private val ClassicDark = darkColorScheme(
    primary = Color(0xFFF7931A), onPrimary = Color(0xFF1A1205),
    primaryContainer = Color(0xFF33230A), onPrimaryContainer = Color(0xFFFFC98A),
    secondary = Color(0xFF34D399), onSecondary = Color(0xFF04281A),
    secondaryContainer = Color(0xFF0E3327), onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = Color(0xFF93C5FD), onTertiary = Color(0xFF0B2138),
    background = Color(0xFF0B0E13), onBackground = Color(0xFFE6EAF2),
    surface = Color(0xFF12161F), onSurface = Color(0xFFE6EAF2),
    surfaceVariant = Color(0xFF1A2029), onSurfaceVariant = Color(0xFF8B94A7),
    outline = Color(0xFF2A3140), outlineVariant = Color(0xFF222834),
    error = Color(0xFFF87171), onError = Color(0xFF2B0808),
    errorContainer = Color(0xFF3A1414), onErrorContainer = Color(0xFFFCA5A5),
)
private val ClassicLight = lightColorScheme(
    primary = Color(0xFFB26A10), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFE3C2), onPrimaryContainer = Color(0xFF3A2405),
    secondary = Color(0xFF047857), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFD2E9DD), onSecondaryContainer = Color(0xFF08301F),
    background = Color(0xFFF7F8FA), onBackground = Color(0xFF171B22),
    surface = Color(0xFFFFFFFF), onSurface = Color(0xFF171B22),
    surfaceVariant = Color(0xFFEDEFF3), onSurfaceVariant = Color(0xFF5B6472),
    outline = Color(0xFFC6CBD6), error = Color(0xFFB91C1C),
)

fun paletteScheme(palette: StudioPalette, darkTheme: Boolean): ColorScheme = when (palette) {
    StudioPalette.MOONLIT -> if (darkTheme) MoonlitDark else MoonlitLight
    StudioPalette.WALNUT -> if (darkTheme) WalnutDark else WalnutLight
    StudioPalette.SPRUCE -> if (darkTheme) SpruceDark else SpruceLight
    StudioPalette.RIVERSTONE -> if (darkTheme) RiverstoneDark else RiverstoneLight
    StudioPalette.CLASSIC -> if (darkTheme) ClassicDark else ClassicLight
}

@Composable
fun StudioTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    palette: StudioPalette = StudioThemeStore.selected.collectAsState().value,
    content: @Composable () -> Unit,
) {
    val scheme = paletteScheme(palette, darkTheme)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            (view.context as? Activity)?.window?.let { w ->
                val bg = scheme.background.toArgb()
                w.statusBarColor = bg
                w.navigationBarColor = bg
                WindowCompat.getInsetsController(w, view).isAppearanceLightStatusBars = !darkTheme
            }
        }
    }
    MaterialTheme(
        colorScheme = scheme,
        content = content,
    )
}
