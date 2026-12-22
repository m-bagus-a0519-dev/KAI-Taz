package com.kaitaz.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Warn = Color(0xFFB4530A)
val WarnBg = Color(0xFFFDF3E7)
val Danger = Color(0xFFB42318)
val DangerBg = Color(0xFFFDECEA)
val CodeBg = Color(0xFF1A1B1E)
val CodeHeader = Color(0xFF25262B)
val CodeText = Color(0xFFEDEAE4)

data class ThemePaletteOption(
    val id: String,
    val label: String,
    val subtitle: String,
    val previewPrimary: Color,
    val previewBg: Color,
    val previewSurface: Color
)

object KaiTazPalettes {
    val all: List<ThemePaletteOption> = listOf(
        ThemePaletteOption("terracotta", "Terakota Hangat", "Gaya Claude krem hangat", Color(0xFFD97757), Color(0xFFFAF9F5), Color(0xFFF0EEE6)),
        ThemePaletteOption("sky_blue", "Biru Muda", "Segar biru langit lembut", Color(0xFF0284C7), Color(0xFFF4F9FD), Color(0xFFE3F2FD)),
        ThemePaletteOption("slate_gray", "Abu-abu", "Minimalis netral bersih", Color(0xFF525B66), Color(0xFFF6F7F8), Color(0xFFE9ECEF)),
        ThemePaletteOption("obsidian", "Hitam Pekat", "AMOLED & monokrom tajam", Color(0xFF18181B), Color(0xFF000000), Color(0xFF141416)),
        ThemePaletteOption("sage_green", "Hijau Sage", "Tenang alami nyaman baca", Color(0xFF4D7C5F), Color(0xFFF5F8F5), Color(0xFFE6EFE8)),
        ThemePaletteOption("lavender", "Ungu Lembut", "Modern pastel lavender", Color(0xFF7C65C8), Color(0xFFF8F6FC), Color(0xFFECE7FA))
    )

    fun scheme(palette: String, dark: Boolean): ColorScheme = when (palette) {
        "sky_blue" -> if (dark) SkyDark else SkyLight
        "slate_gray" -> if (dark) SlateDark else SlateLight
        "obsidian" -> if (dark) ObsidianDark else ObsidianLight
        "sage_green" -> if (dark) SageDark else SageLight
        "lavender" -> if (dark) LavenderDark else LavenderLight
        else -> if (dark) TerracottaDark else TerracottaLight
    }

    // 1. Terakota Hangat (Claude)
    private val TerracottaLight = lightColorScheme(
        primary = Color(0xFFD97757), onPrimary = Color.White,
        primaryContainer = Color(0xFFFBECE6), onPrimaryContainer = Color(0xFF5C2312),
        secondary = Color(0xFF6E6A63), secondaryContainer = Color(0xFFF0EEE6), onSecondaryContainer = Color(0xFF1D1C1A),
        tertiary = Color(0xFF8C5E3C), tertiaryContainer = Color(0xFFF3E8DE),
        background = Color(0xFFFAF9F5), onBackground = Color(0xFF1D1C1A),
        surface = Color(0xFFFAF9F5), onSurface = Color(0xFF1D1C1A),
        surfaceVariant = Color(0xFFF0EEE6), onSurfaceVariant = Color(0xFF6B665F),
        surfaceContainer = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF6F4EE), surfaceContainerHigh = Color(0xFFECE9DF),
        outline = Color(0xFFDCD8CE), outlineVariant = Color(0xFFE8E4DB), error = Danger, errorContainer = DangerBg
    )
    private val TerracottaDark = darkColorScheme(
        primary = Color(0xFFE89B7B), onPrimary = Color(0xFF2B140C),
        primaryContainer = Color(0xFF472A1E), onPrimaryContainer = Color(0xFFFCE4DA),
        secondary = Color(0xFFA6A199), secondaryContainer = Color(0xFF2B2A27), onSecondaryContainer = Color(0xFFECE9E2),
        tertiary = Color(0xFFD4A882), tertiaryContainer = Color(0xFF3A2D22),
        background = Color(0xFF1E1E1D), onBackground = Color(0xFFECE9E2),
        surface = Color(0xFF1E1E1D), onSurface = Color(0xFFECE9E2),
        surfaceVariant = Color(0xFF2A2927), onSurfaceVariant = Color(0xFFA6A199),
        surfaceContainer = Color(0xFF252523), surfaceContainerLow = Color(0xFF21211F), surfaceContainerHigh = Color(0xFF2F2E2B),
        outline = Color(0xFF44423E), outlineVariant = Color(0xFF343330), error = Color(0xFFFFB4AB), errorContainer = Color(0xFF5C1A14)
    )

    // 2. Biru Muda (Langit)
    private val SkyLight = lightColorScheme(
        primary = Color(0xFF0284C7), onPrimary = Color.White,
        primaryContainer = Color(0xFFE0F2FE), onPrimaryContainer = Color(0xFF075985),
        secondary = Color(0xFF0EA5E9), secondaryContainer = Color(0xFFE8F4FC), onSecondaryContainer = Color(0xFF0F2537),
        tertiary = Color(0xFF38BDF8), tertiaryContainer = Color(0xFFDFF4FF),
        background = Color(0xFFF4F9FD), onBackground = Color(0xFF10202E),
        surface = Color(0xFFF4F9FD), onSurface = Color(0xFF10202E),
        surfaceVariant = Color(0xFFE6F1F9), onSurfaceVariant = Color(0xFF50687C),
        surfaceContainer = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFEDF5FB), surfaceContainerHigh = Color(0xFFDFEDF7),
        outline = Color(0xFFC5DCEB), outlineVariant = Color(0xFFD8E8F4), error = Danger, errorContainer = DangerBg
    )
    private val SkyDark = darkColorScheme(
        primary = Color(0xFF38BDF8), onPrimary = Color(0xFF052436),
        primaryContainer = Color(0xFF0E3954), onPrimaryContainer = Color(0xFFD6F0FF),
        secondary = Color(0xFF7DD3FC), secondaryContainer = Color(0xFF1B2B3A), onSecondaryContainer = Color(0xFFE3EFF8),
        tertiary = Color(0xFF60A5FA), tertiaryContainer = Color(0xFF1A314A),
        background = Color(0xFF0F1720), onBackground = Color(0xFFE5EFF8),
        surface = Color(0xFF0F1720), onSurface = Color(0xFFE5EFF8),
        surfaceVariant = Color(0xFF1A2634), onSurfaceVariant = Color(0xFF96AFC4),
        surfaceContainer = Color(0xFF15202B), surfaceContainerLow = Color(0xFF121C26), surfaceContainerHigh = Color(0xFF1E2D3C),
        outline = Color(0xFF32465A), outlineVariant = Color(0xFF243444), error = Color(0xFFFFB4AB), errorContainer = Color(0xFF5C1A14)
    )

    // 3. Abu-abu (Minimalis Slate)
    private val SlateLight = lightColorScheme(
        primary = Color(0xFF4B5563), onPrimary = Color.White,
        primaryContainer = Color(0xFFE5E7EB), onPrimaryContainer = Color(0xFF1F2937),
        secondary = Color(0xFF6B7280), secondaryContainer = Color(0xFFECEEF1), onSecondaryContainer = Color(0xFF1E2226),
        tertiary = Color(0xFF64748B), tertiaryContainer = Color(0xFFE2E8F0),
        background = Color(0xFFF6F7F8), onBackground = Color(0xFF1C2024),
        surface = Color(0xFFF6F7F8), onSurface = Color(0xFF1C2024),
        surfaceVariant = Color(0xFFEBEEF0), onSurfaceVariant = Color(0xFF606870),
        surfaceContainer = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF0F2F4), surfaceContainerHigh = Color(0xFFE4E7EB),
        outline = Color(0xFFCFD4DA), outlineVariant = Color(0xFFE0E3E7), error = Danger, errorContainer = DangerBg
    )
    private val SlateDark = darkColorScheme(
        primary = Color(0xFFCBD5E1), onPrimary = Color(0xFF1A1E24),
        primaryContainer = Color(0xFF333942), onPrimaryContainer = Color(0xFFF1F5F9),
        secondary = Color(0xFF94A3B8), secondaryContainer = Color(0xFF25292E), onSecondaryContainer = Color(0xFFE5E7EB),
        tertiary = Color(0xFFA1A1AA), tertiaryContainer = Color(0xFF2D3138),
        background = Color(0xFF181A1C), onBackground = Color(0xFFE6E8EA),
        surface = Color(0xFF181A1C), onSurface = Color(0xFFE6E8EA),
        surfaceVariant = Color(0xFF24272B), onSurfaceVariant = Color(0xFF9CA3AF),
        surfaceContainer = Color(0xFF1F2226), surfaceContainerLow = Color(0xFF1B1D20), surfaceContainerHigh = Color(0xFF292D32),
        outline = Color(0xFF3E444C), outlineVariant = Color(0xFF2E3339), error = Color(0xFFFFB4AB), errorContainer = Color(0xFF5C1A14)
    )

    // 4. Hitam Pekat (AMOLED / Monokrom)
    private val ObsidianLight = lightColorScheme(
        primary = Color(0xFF18181B), onPrimary = Color.White,
        primaryContainer = Color(0xFFE4E4E7), onPrimaryContainer = Color(0xFF09090B),
        secondary = Color(0xFF3F3F46), secondaryContainer = Color(0xFFF1F1F3), onSecondaryContainer = Color(0xFF18181B),
        tertiary = Color(0xFF52525B), tertiaryContainer = Color(0xFFE4E4E7),
        background = Color(0xFFFAFAFA), onBackground = Color(0xFF09090B),
        surface = Color(0xFFFAFAFA), onSurface = Color(0xFF09090B),
        surfaceVariant = Color(0xFFEDEDEF), onSurfaceVariant = Color(0xFF52525B),
        surfaceContainer = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF4F4F5), surfaceContainerHigh = Color(0xFFE4E4E7),
        outline = Color(0xFFD4D4D8), outlineVariant = Color(0xFFE4E4E7), error = Danger, errorContainer = DangerBg
    )
    private val ObsidianDark = darkColorScheme(
        primary = Color(0xFFF4F4F5), onPrimary = Color(0xFF000000),
        primaryContainer = Color(0xFF27272A), onPrimaryContainer = Color(0xFFFAFAFA),
        secondary = Color(0xFFA1A1AA), secondaryContainer = Color(0xFF141416), onSecondaryContainer = Color(0xFFF4F4F5),
        tertiary = Color(0xFFD4D4D8), tertiaryContainer = Color(0xFF1F1F22),
        background = Color(0xFF000000), onBackground = Color(0xFFF4F4F5),
        surface = Color(0xFF000000), onSurface = Color(0xFFF4F4F5),
        surfaceVariant = Color(0xFF141416), onSurfaceVariant = Color(0xFFA1A1AA),
        surfaceContainer = Color(0xFF0E0E10), surfaceContainerLow = Color(0xFF09090B), surfaceContainerHigh = Color(0xFF1C1C1F),
        outline = Color(0xFF303036), outlineVariant = Color(0xFF202024), error = Color(0xFFFFB4AB), errorContainer = Color(0xFF5C1A14)
    )

    // 5. Hijau Sage
    private val SageLight = lightColorScheme(
        primary = Color(0xFF4D7C5F), onPrimary = Color.White,
        primaryContainer = Color(0xFFE2EFE7), onPrimaryContainer = Color(0xFF193C27),
        secondary = Color(0xFF5E7867), secondaryContainer = Color(0xFFE9F0EA), onSecondaryContainer = Color(0xFF18241C),
        tertiary = Color(0xFF6D8B74), tertiaryContainer = Color(0xFFE3ECE5),
        background = Color(0xFFF5F8F5), onBackground = Color(0xFF1A241E),
        surface = Color(0xFFF5F8F5), onSurface = Color(0xFF1A241E),
        surfaceVariant = Color(0xFFE8EFE9), onSurfaceVariant = Color(0xFF586B5E),
        surfaceContainer = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFEEF3EE), surfaceContainerHigh = Color(0xFFE1EAE2),
        outline = Color(0xFFC8D8CC), outlineVariant = Color(0xFFD9E5DC), error = Danger, errorContainer = DangerBg
    )
    private val SageDark = darkColorScheme(
        primary = Color(0xFF8CC4A0), onPrimary = Color(0xFF0D2617),
        primaryContainer = Color(0xFF223C2C), onPrimaryContainer = Color(0xFFD8F3E1),
        secondary = Color(0xFF9AB8A4), secondaryContainer = Color(0xFF1D2821), onSecondaryContainer = Color(0xFFE4EFE7),
        tertiary = Color(0xFFA3C9B0), tertiaryContainer = Color(0xFF23352A),
        background = Color(0xFF131A16), onBackground = Color(0xFFE6EFE9),
        surface = Color(0xFF131A16), onSurface = Color(0xFFE6EFE9),
        surfaceVariant = Color(0xFF1E2922), onSurfaceVariant = Color(0xFF99AFA0),
        surfaceContainer = Color(0xFF19221D), surfaceContainerLow = Color(0xFF151D19), surfaceContainerHigh = Color(0xFF233028),
        outline = Color(0xFF34473B), outlineVariant = Color(0xFF26352C), error = Color(0xFFFFB4AB), errorContainer = Color(0xFF5C1A14)
    )

    // 6. Ungu Lembut (Lavender)
    private val LavenderLight = lightColorScheme(
        primary = Color(0xFF7C65C8), onPrimary = Color.White,
        primaryContainer = Color(0xFFEDE8FA), onPrimaryContainer = Color(0xFF332169),
        secondary = Color(0xFF766B92), secondaryContainer = Color(0xFFF0ECF9), onSecondaryContainer = Color(0xFF1F1B29),
        tertiary = Color(0xFF947BD3), tertiaryContainer = Color(0xFFEFEAFB),
        background = Color(0xFFF8F6FC), onBackground = Color(0xFF1F1B29),
        surface = Color(0xFFF8F6FC), onSurface = Color(0xFF1F1B29),
        surfaceVariant = Color(0xFFEEEAF7), onSurfaceVariant = Color(0xFF645D77),
        surfaceContainer = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF3F0FA), surfaceContainerHigh = Color(0xFFE8E3F4),
        outline = Color(0xFFD5CDE8), outlineVariant = Color(0xFFE3DDF0), error = Danger, errorContainer = DangerBg
    )
    private val LavenderDark = darkColorScheme(
        primary = Color(0xFFB9A7F5), onPrimary = Color(0xFF24164D),
        primaryContainer = Color(0xFF372B60), onPrimaryContainer = Color(0xFFEAE3FF),
        secondary = Color(0xFFB4AACB), secondaryContainer = Color(0xFF252230), onSecondaryContainer = Color(0xFFECE9F5),
        tertiary = Color(0xFFCBB9FA), tertiaryContainer = Color(0xFF32294D),
        background = Color(0xFF181620), onBackground = Color(0xFFEDEAF6),
        surface = Color(0xFF181620), onSurface = Color(0xFFEDEAF6),
        surfaceVariant = Color(0xFF242130), onSurfaceVariant = Color(0xFFA79FBC),
        surfaceContainer = Color(0xFF1E1B28), surfaceContainerLow = Color(0xFF1B1824), surfaceContainerHigh = Color(0xFF2A2638),
        outline = Color(0xFF413B54), outlineVariant = Color(0xFF302B40), error = Color(0xFFFFB4AB), errorContainer = Color(0xFF5C1A14)
    )
}

@Composable
fun KaiTazTheme(
    mode: String = "system",
    palette: String = "terracotta",
    content: @Composable () -> Unit
) {
    // Jika palet adalah "obsidian" dan mode "system", tetap hormati sistem; pengguna juga bisa kunci mode Gelap untuk AMOLED penuh.
    val dark = when (mode) {
        "light" -> false
        "dark" -> true
        else -> isSystemInDarkTheme()
    }
    MaterialTheme(
        colorScheme = KaiTazPalettes.scheme(palette, dark),
        content = content
    )
}
