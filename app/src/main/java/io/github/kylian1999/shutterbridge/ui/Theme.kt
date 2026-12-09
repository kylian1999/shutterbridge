package io.github.kylian1999.shutterbridge.ui

import io.github.kylian1999.shutterbridge.R
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight

/** The looks the app comes in. The original one has a choice of accent colors. */
enum class ThemeId(val key: String, val dark: Boolean, val title: Int, val sub: Int, val preview: Int) {
    ORIGINAL("original", true, R.string.theme_original, R.string.theme_original_sub, R.drawable.theme_original),
    VIEWFINDER("viewfinder", true, R.string.theme_viewfinder, R.string.theme_viewfinder_sub, R.drawable.theme_viewfinder),
    CONTACT("contact", false, R.string.theme_contact, R.string.theme_contact_sub, R.drawable.theme_contact),
    FIELDMAP("fieldmap", false, R.string.theme_fieldmap, R.string.theme_fieldmap_sub, R.drawable.theme_fieldmap),
    METER("meter", false, R.string.theme_meter, R.string.theme_meter_sub, R.drawable.theme_meter),
    VLOG("vlog", false, R.string.theme_vlog, R.string.theme_vlog_sub, R.drawable.theme_vlog),
    NIGHT("night", true, R.string.theme_night, R.string.theme_night_sub, R.drawable.theme_night);

    companion object {
        fun of(key: String) = entries.firstOrNull { it.key == key } ?: ORIGINAL
    }
}

/** Accent colors to pick from in the original theme. */
val OriginalAccents = listOf(
    Color(0xFFFF7A1A), Color(0xFF4C8DFF), Color(0xFF3DD68C), Color(0xFFA78BFA),
    Color(0xFFFF5FA2), Color(0xFFFF5A4D), Color(0xFF2EC4B6), Color(0xFFFFC53D),
)

class SbColors(
    val background: Color,
    val container: Color,
    val containerHigh: Color,
    val containerHighest: Color,
    val text: Color,
    val muted: Color,
    /** Highlights, icons and small marks. */
    val accent: Color,
    /** Filled buttons and switches. */
    val primary: Color,
    val onPrimary: Color,
    val ok: Color,
    val bad: Color,
    val outline: Color,
    /** A second color some themes use (film edge, sunflower yellow, water blue). */
    val extra: Color,
)

class SbTheme(val id: ThemeId, val c: SbColors, val font: FontFamily, val display: FontFamily)

private fun original(accent: Color) = SbColors(
    background = Color(0xFF0E0F11), container = Color(0xFF17191C), containerHigh = Color(0xFF1F2125),
    containerHighest = Color(0xFF272A2F), text = Color(0xFFECEDEF), muted = Color(0xFF8C9099),
    accent = accent, primary = accent, onPrimary = Color(0xFF1A0E05), ok = Color(0xFF4CD08A),
    bad = Color(0xFFFF453A), outline = Color(0xFF3A3D43), extra = lerp(Color(0xFF0E0F11), accent, 0.22f),
)

private val palettes = mapOf(
    ThemeId.VIEWFINDER to SbColors(
        Color(0xFF1E2226), Color(0xFF23282C), Color(0xFF2A2F34), Color(0xFF343A40), Color(0xFFF2F4F5),
        Color(0xFFA9B1B7), Color(0xFFF2F4F5), Color(0xFFF2F4F5), Color(0xFF1E2226), Color(0xFF7FD18B),
        Color(0xFFFF6B5E), Color(0xFF343A40), Color(0xFF7FD18B)),
    ThemeId.CONTACT to SbColors(
        Color(0xFFEEF1F2), Color(0xFFF6F8F9), Color(0xFFFFFFFF), Color(0xFFE3E8EB), Color(0xFF1F2328),
        Color(0xFF5B636B), Color(0xFFC8262C), Color(0xFF1F2328), Color(0xFFFFFFFF), Color(0xFF1E7F4F),
        Color(0xFFC8262C), Color(0xFFC5CCD1), Color(0xFFE0A040)),
    ThemeId.FIELDMAP to SbColors(
        Color(0xFFE6EBE1), Color(0xFFEDF1E8), Color(0xFFF1F4EC), Color(0xFFDCE3D5), Color(0xFF1F2D27),
        Color(0xFF56645C), Color(0xFFB8480F), Color(0xFF1F2D27), Color(0xFFF1F4EC), Color(0xFF2F7A4A),
        Color(0xFFB3261E), Color(0xFFC7D1BE), Color(0xFF2F6E9E)),
    ThemeId.METER to SbColors(
        Color(0xFFDADDE0), Color(0xFFEBEDEF), Color(0xFFF4F5F6), Color(0xFFE2E5E8), Color(0xFF23262A),
        Color(0xFF555B63), Color(0xFFC4342A), Color(0xFF23262A), Color(0xFFF4F5F6), Color(0xFF2E7D4F),
        Color(0xFFC4342A), Color(0xFFC3C8CD), Color(0xFFD23B2F)),
    ThemeId.VLOG to SbColors(
        Color(0xFFFFFFFF), Color(0xFFF5F6FA), Color(0xFFF0F1F7), Color(0xFFE6E8F2), Color(0xFF1A1C3A),
        Color(0xFF4A4E70), Color(0xFF2B3FE0), Color(0xFF2B3FE0), Color(0xFFFFFFFF), Color(0xFF1E8A55),
        Color(0xFFE5483B), Color(0xFFD5D8E6), Color(0xFFFFC93C)),
    // Red only, also for "connected": white or green light would spoil eyes used to the dark.
    ThemeId.NIGHT to SbColors(
        Color(0xFF160606), Color(0xFF1F0907), Color(0xFF2A0D0B), Color(0xFF3A0E0B), Color(0xFFFF7466),
        Color(0xFFE35A4E), Color(0xFFFF7466), Color(0xFFFF7466), Color(0xFF160606), Color(0xFFFF9A8C),
        Color(0xFFFF7466), Color(0xFF4A1512), Color(0xFF3A0E0B)),
)

@OptIn(ExperimentalTextApi::class)
private fun variable(res: Int, vararg extra: FontVariation.Setting) = FontFamily(
    listOf(400, 500, 600, 700, 800).map { w ->
        Font(res, FontWeight(w), variationSettings = FontVariation.Settings(FontVariation.weight(w), *extra))
    },
)

private val barlow by lazy {
    FontFamily(
        Font(R.font.barlow_semi_condensed_regular, FontWeight.Normal),
        Font(R.font.barlow_semi_condensed_medium, FontWeight.Medium),
        Font(R.font.barlow_semi_condensed_semibold, FontWeight.SemiBold),
        Font(R.font.barlow_semi_condensed_bold, FontWeight.Bold),
    )
}
private val archivo by lazy { variable(R.font.archivo) }
@OptIn(ExperimentalTextApi::class)
private val archivoNarrow by lazy { variable(R.font.archivo, FontVariation.width(70f)) }
private val familjen by lazy { variable(R.font.familjen_grotesk) }
private val chivo by lazy { variable(R.font.chivo) }
private val bricolage by lazy { variable(R.font.bricolage_grotesque) }
private val redHat by lazy { variable(R.font.red_hat_display) }

fun sbTheme(id: ThemeId, accent: Int = 0): SbTheme {
    val c = if (id == ThemeId.ORIGINAL) original(OriginalAccents[accent.coerceIn(OriginalAccents.indices)]) else palettes.getValue(id)
    return when (id) {
        ThemeId.ORIGINAL -> SbTheme(id, c, FontFamily.Default, FontFamily.Default)
        ThemeId.VIEWFINDER -> SbTheme(id, c, barlow, barlow)
        ThemeId.CONTACT -> SbTheme(id, c, archivo, archivoNarrow)
        ThemeId.FIELDMAP -> SbTheme(id, c, familjen, familjen)
        ThemeId.METER -> SbTheme(id, c, chivo, chivo)
        ThemeId.VLOG -> SbTheme(id, c, bricolage, bricolage)
        ThemeId.NIGHT -> SbTheme(id, c, redHat, redHat)
    }
}

val LocalSb = staticCompositionLocalOf { sbTheme(ThemeId.ORIGINAL) }

val Accent: Color @Composable @ReadOnlyComposable get() = LocalSb.current.c.accent
val Ok: Color @Composable @ReadOnlyComposable get() = LocalSb.current.c.ok
val Muted: Color @Composable @ReadOnlyComposable get() = LocalSb.current.c.muted

private fun scheme(t: SbTheme): ColorScheme {
    val c = t.c
    val container = lerp(c.background, c.primary, if (t.id.dark) 0.22f else 0.12f)
    val base = if (t.id.dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c.primary, onPrimary = c.onPrimary,
        primaryContainer = container, onPrimaryContainer = c.text,
        secondary = c.muted, onSecondary = c.background,
        secondaryContainer = c.containerHighest, onSecondaryContainer = c.text,
        tertiary = c.accent,
        background = c.background, onBackground = c.text,
        surface = c.background, onSurface = c.text,
        surfaceVariant = c.containerHigh, onSurfaceVariant = c.muted,
        surfaceContainerLowest = c.background, surfaceContainerLow = c.container,
        surfaceContainer = c.container, surfaceContainerHigh = c.containerHigh,
        surfaceContainerHighest = c.containerHighest,
        surfaceBright = c.containerHighest, surfaceDim = c.background,
        inverseSurface = c.text, inverseOnSurface = c.background,
        // Borders and switch thumbs need to stand out; dividers stay quiet.
        outline = lerp(c.muted, c.background, 0.3f), outlineVariant = c.outline,
        error = c.bad,
    )
}

private fun Typography.withFont(f: FontFamily, d: FontFamily) = Typography(
    displayLarge = displayLarge.copy(fontFamily = d), displayMedium = displayMedium.copy(fontFamily = d),
    displaySmall = displaySmall.copy(fontFamily = d), headlineLarge = headlineLarge.copy(fontFamily = d),
    headlineMedium = headlineMedium.copy(fontFamily = d), headlineSmall = headlineSmall.copy(fontFamily = d),
    titleLarge = titleLarge.copy(fontFamily = f), titleMedium = titleMedium.copy(fontFamily = f),
    titleSmall = titleSmall.copy(fontFamily = f), bodyLarge = bodyLarge.copy(fontFamily = f),
    bodyMedium = bodyMedium.copy(fontFamily = f), bodySmall = bodySmall.copy(fontFamily = f),
    labelLarge = labelLarge.copy(fontFamily = f), labelMedium = labelMedium.copy(fontFamily = f),
    labelSmall = labelSmall.copy(fontFamily = f),
)

@Composable
fun AppTheme(theme: SbTheme = sbTheme(ThemeId.ORIGINAL), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalSb provides theme) {
        MaterialTheme(colorScheme = scheme(theme), typography = Typography().withFont(theme.font, theme.display), content = content)
    }
}
