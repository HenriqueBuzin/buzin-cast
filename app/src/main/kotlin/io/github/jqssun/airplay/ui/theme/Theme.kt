package io.github.jqssun.airplay.ui.theme

import android.content.Context
import android.content.res.Configuration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import io.github.jqssun.airplay.Prefs
import io.github.jqssun.airplay.get
import io.github.jqssun.airplay.observe

/** Corporate palette: the product mark uses the exact official orange and graphite. */
internal val BuzinOrange = Color(0xFFFC4914)
internal val BuzinGraphite = Color(0xFF1A1A1A)
internal val LocalBuzinDark = staticCompositionLocalOf { true }

internal val BuzinDarkScheme = darkColorScheme(
    primary = Color(0xFFFF906D), onPrimary = Color(0xFF1A1A1A),
    primaryContainer = Color(0xFF3B211B), onPrimaryContainer = Color(0xFFFFB59D),
    secondary = Color(0xFFC4C4C6), onSecondary = Color(0xFF1A1A1A),
    secondaryContainer = Color(0xFF50281E), onSecondaryContainer = Color(0xFFFFB59D),
    tertiary = Color(0xFFFFB59D), onTertiary = Color(0xFF1A1A1A),
    tertiaryContainer = Color(0xFF3B211B), onTertiaryContainer = Color(0xFFFFB59D),
    background = Color(0xFF1A1A1A), onBackground = Color(0xFFF2F2F2),
    surface = Color(0xFF252525), onSurface = Color(0xFFF2F2F2),
    surfaceVariant = Color(0xFF2A2A2A), onSurfaceVariant = Color(0xFFC4C4C6),
    surfaceContainerLowest = Color(0xFF151515), surfaceContainerLow = Color(0xFF202020),
    surfaceContainer = Color(0xFF252525), surfaceContainerHigh = Color(0xFF2A2A2A),
    surfaceContainerHighest = Color(0xFF373737),
    surfaceDim = Color(0xFF1A1A1A), surfaceBright = Color(0xFF373737),
    surfaceTint = Color(0xFFFF906D),
    inverseSurface = Color(0xFFF2F2F2), inverseOnSurface = Color(0xFF1A1A1A), inversePrimary = Color(0xFFB52E06),
    outline = Color(0xFF858585), outlineVariant = Color(0xFF4D4D4D),
    error = Color(0xFFFFB4AB), onError = Color(0xFF5C1818),
    errorContainer = Color(0xFF3E2226), onErrorContainer = Color(0xFFFFDAD6)
)

internal val BuzinLightScheme = lightColorScheme(
    primary = Color(0xFFB52E06), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE5DC), onPrimaryContainer = Color(0xFF6D220F),
    secondary = Color(0xFF535459), onSecondary = Color.White,
    secondaryContainer = Color(0xFFFAD8CB), onSecondaryContainer = Color(0xFF6D220F),
    tertiary = Color(0xFF85412B), onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFE5DC), onTertiaryContainer = Color(0xFF6D220F),
    background = Color(0xFFF2F2F2), onBackground = Color(0xFF1A1A1A),
    surface = Color.White, onSurface = Color(0xFF1A1A1A),
    surfaceVariant = Color(0xFFE7E7E7), onSurfaceVariant = Color(0xFF525252),
    surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF5F5F5),
    surfaceContainer = Color(0xFFF2F2F2), surfaceContainerHigh = Color(0xFFE9E9E9),
    surfaceContainerHighest = Color(0xFFE1E1E1),
    surfaceDim = Color(0xFFE1E1E1), surfaceBright = Color.White,
    surfaceTint = Color(0xFFB52E06),
    inverseSurface = Color(0xFF252525), inverseOnSurface = Color(0xFFF2F2F2), inversePrimary = Color(0xFFFF906D),
    outline = Color(0xFF858585), outlineVariant = Color(0xFFCBCBCB),
    error = Color(0xFFB3261E), onError = Color.White,
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002)
)

internal fun usesDarkAppearance(selection: String, uiMode: Int): Boolean = when (selection) {
    Prefs.THEME_LIGHT -> false
    Prefs.THEME_SYSTEM -> (uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_NO
    else -> true
}

@Composable
fun AirPlayTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE) }
    val selection by remember(prefs) { prefs.observe { this[Prefs.APPEARANCE_THEME] } }
        .collectAsState(initial = prefs[Prefs.APPEARANCE_THEME])
    val dark = usesDarkAppearance(selection, LocalConfiguration.current.uiMode)
    CompositionLocalProvider(LocalBuzinDark provides dark) {
        MaterialTheme(colorScheme = if (dark) BuzinDarkScheme else BuzinLightScheme, content = content)
    }
}
