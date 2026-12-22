package de.zadur.android.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import de.zadur.android.platform.ThemeMode

object ZadurColors {
    // Warm literary paper & ink matching Zadur's editor.css and Zadur-Icon-Kit
    val PaperLight = Color(0xFFFBFAF7)
    val PaperSurfaceLight = Color(0xFFF4F1EA)
    val CardLight = Color(0xFFFFFFFF)
    val InkLight = Color(0xFF26231F)
    val MutedLight = Color(0xFF7B746A)
    val AccentLight = Color(0xFF9A5B2A)       // Warm cognac (editor.css --zadur-accent)
    val Oxblood = Color(0xFFA70E0E)           // Zadur's signature insertion cursor red
    val BorderLight = Color(0xFFE7E2D8)

    val PaperDark = Color(0xFF1C1B19)
    val PaperSurfaceDark = Color(0xFF252421)
    val CardDark = Color(0xFF2B2A26)
    val InkDark = Color(0xFFE6E1D8)
    val MutedDark = Color(0xFF9C958B)
    val AccentDark = Color(0xFFE0A46D)
    val BorderDark = Color(0xFF3A3834)

    // Scene status dot colors matching Mac/iOS/Windows Zadur
    val StatusDraft = Color(0xFFD98A2B)
    val StatusRevised = Color(0xFF3B82C4)
    val StatusDone = Color(0xFF3A9B5C)

    // Diff highlight colors
    val DiffInsertedBgLight = Color(0xFFD9F2DF)
    val DiffInsertedTextLight = Color(0xFF14532D)
    val DiffRemovedBgLight = Color(0xFFFDE2E1)
    val DiffRemovedTextLight = Color(0xFF8C1D18)
    val DiffInsertedBgDark = Color(0xFF1A3A26)
    val DiffInsertedTextDark = Color(0xFF8CE2A5)
    val DiffRemovedBgDark = Color(0xFF421E1D)
    val DiffRemovedTextDark = Color(0xFFF79C97)

    // Six bookshelf paper tints (identical to Bookshelf.swift, chosen deterministically via FNV-1a)
    val ShelfPapers: List<Pair<Color, Color>> = listOf(
        Color(0xFFFCF2E5) to Color(0xFFF4E1C9), // Zadur parchment
        Color(0xFFEDF1E7) to Color(0xFFD7DFCB), // Sage
        Color(0xFFEAEFF3) to Color(0xFFCFD9E3), // Blue-grey
        Color(0xFFF9EDE9) to Color(0xFFEAD3CB), // Clay
        Color(0xFFEFEDF4) to Color(0xFFDAD6E4), // Lavender
        Color(0xFFFBF2DD) to Color(0xFFEDDBB2)  // Ochre
    )

    fun paperIndexForTitle(title: String): Int {
        var hash: UInt = 2_166_136_261u
        for (b in title.toByteArray(Charsets.UTF_8)) {
            hash = (hash xor b.toUByte().toUInt()) * 16_777_619u
        }
        return (hash % ShelfPapers.size.toUInt()).toInt()
    }
}

private val ZadurLightScheme = lightColorScheme(
    primary = ZadurColors.AccentLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFF5E3D3),
    onPrimaryContainer = Color(0xFF3D1E07),
    secondary = Color(0xFF6B5B4D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEFE7DC),
    onSecondaryContainer = Color(0xFF2A211A),
    tertiary = ZadurColors.Oxblood,
    onTertiary = Color.White,
    background = ZadurColors.PaperLight,
    onBackground = ZadurColors.InkLight,
    surface = ZadurColors.PaperLight,
    onSurface = ZadurColors.InkLight,
    surfaceVariant = ZadurColors.PaperSurfaceLight,
    onSurfaceVariant = ZadurColors.MutedLight,
    surfaceContainerLowest = ZadurColors.CardLight,
    surfaceContainerLow = Color(0xFFF8F5EF),
    surfaceContainer = ZadurColors.PaperSurfaceLight,
    surfaceContainerHigh = Color(0xFFEEE9DF),
    surfaceContainerHighest = Color(0xFFE7E1D6),
    outline = Color(0xFFCBC3B7),
    outlineVariant = ZadurColors.BorderLight
)

private val ZadurDarkScheme = darkColorScheme(
    primary = ZadurColors.AccentDark,
    onPrimary = Color(0xFF381E06),
    primaryContainer = Color(0xFF563315),
    onPrimaryContainer = Color(0xFFFFDFC3),
    secondary = Color(0xFFCBBBA9),
    onSecondary = Color(0xFF33281E),
    secondaryContainer = Color(0xFF38342F),
    onSecondaryContainer = Color(0xFFEBE0D4),
    tertiary = Color(0xFFFF897D),
    onTertiary = Color(0xFF5C0C09),
    background = ZadurColors.PaperDark,
    onBackground = ZadurColors.InkDark,
    surface = ZadurColors.PaperDark,
    onSurface = ZadurColors.InkDark,
    surfaceVariant = ZadurColors.PaperSurfaceDark,
    onSurfaceVariant = ZadurColors.MutedDark,
    surfaceContainerLowest = Color(0xFF161513),
    surfaceContainerLow = Color(0xFF21201D),
    surfaceContainer = ZadurColors.PaperSurfaceDark,
    surfaceContainerHigh = Color(0xFF2F2E2A),
    surfaceContainerHighest = Color(0xFF3A3834),
    outline = Color(0xFF6B655D),
    outlineVariant = ZadurColors.BorderDark
)

@Composable
fun ZadurTheme(
    mode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable (isDark: Boolean) -> Unit
) {
    val isDark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    val scheme = if (isDark) ZadurDarkScheme else ZadurLightScheme
    MaterialTheme(
        colorScheme = scheme,
        typography = Typography(),
        content = { content(isDark) }
    )
}
