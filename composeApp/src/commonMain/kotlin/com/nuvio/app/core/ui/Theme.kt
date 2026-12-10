package com.nuvio.app.core.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Typography
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import com.nuvio.app.isDesktop
import kotlin.math.roundToInt
import nuvio.composeapp.generated.resources.Res
import nuvio.composeapp.generated.resources.jetbrains_sans_bold
import nuvio.composeapp.generated.resources.jetbrains_sans_regular
import nuvio.composeapp.generated.resources.jetbrains_sans_semibold
import org.jetbrains.compose.resources.Font

val LocalAppTheme = staticCompositionLocalOf { AppTheme.WHITE }
val LocalThemePalette = staticCompositionLocalOf { ThemeColors.White }

val MaterialTheme.themePalette: ThemeColorPalette
    @Composable
    @ReadOnlyComposable
    get() = LocalThemePalette.current

internal val LocalNuvioPlatformDensity = staticCompositionLocalOf<Density> {
    error("Platform density is unavailable outside NuvioTheme")
}

val MaterialTheme.appTheme: AppTheme
    @Composable
    @ReadOnlyComposable
    get() = LocalAppTheme.current

private fun contentColorFor(background: Color): Color =
    if (background.luminance() > 0.5f) Color(0xFF111111) else Color(0xFFF5F7F8)

private fun buildColorScheme(palette: ThemeColorPalette, amoled: Boolean = false): ColorScheme {
    val background = if (amoled) Color.Black else palette.background
    val border = Color(0xFF252A2A)
    // Every role is set so no screen falls back to Material's purple-grey baseline palette.
    return darkColorScheme(
        primary = palette.secondary,
        onPrimary = palette.onSecondary,
        primaryContainer = palette.focusBackground,
        onPrimaryContainer = contentColorFor(palette.focusBackground),
        secondary = palette.secondaryVariant,
        onSecondary = palette.onSecondaryVariant,
        secondaryContainer = palette.focusBackground,
        onSecondaryContainer = contentColorFor(palette.focusBackground),
        tertiary = palette.secondaryVariant,
        onTertiary = palette.onSecondaryVariant,
        tertiaryContainer = palette.focusBackground,
        onTertiaryContainer = contentColorFor(palette.focusBackground),
        background = background,
        onBackground = Color(0xFFF5F7F8),
        surface = palette.backgroundElevated,
        onSurface = Color(0xFFF5F7F8),
        surfaceVariant = palette.backgroundCard,
        onSurfaceVariant = Color(0xFF969CA3),
        surfaceDim = background,
        surfaceBright = palette.backgroundCard,
        surfaceContainerLowest = background,
        surfaceContainerLow = palette.backgroundElevated,
        surfaceContainer = palette.backgroundElevated,
        surfaceContainerHigh = palette.backgroundCard,
        surfaceContainerHighest = palette.backgroundCard,
        // Themed surfaces already separate by colour; Material's tonal tint would shift them.
        surfaceTint = Color.Transparent,
        outline = border,
        outlineVariant = border.copy(alpha = 0.55f),
        inverseSurface = Color(0xFFF5F7F8),
        inverseOnSurface = Color(0xFF111111),
        inversePrimary = palette.secondaryVariant,
        error = Color(0xFFE36A8A),
        onError = Color(0xFFFCE5EC),
        errorContainer = Color(0xFFE36A8A).copy(alpha = 0.16f).compositeOver(palette.backgroundElevated),
        onErrorContainer = Color(0xFFFCE5EC),
        scrim = Color.Black,
    )
}

@Composable
private fun rememberJetBrainsSans(): FontFamily {
    val bold = Font(Res.font.jetbrains_sans_bold, FontWeight.Bold, FontStyle.Normal)
    val semiBold = Font(Res.font.jetbrains_sans_semibold, FontWeight.SemiBold, FontStyle.Normal)
    val regular = Font(Res.font.jetbrains_sans_regular, FontWeight.Normal, FontStyle.Normal)
    return remember(bold, semiBold, regular) {
        FontFamily(bold, semiBold, regular)
    }
}

private fun buildNuvioTypography(fontFamily: FontFamily): Typography =
    Typography(
        displayLarge = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.pageDisplay,
            lineHeight = NuvioTokens.LineHeight.pageDisplay,
            fontWeight = FontWeight.Bold,
            letterSpacing = NuvioTokens.LetterSpacing.pageDisplay,
        ),
        headlineLarge = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.headline,
            lineHeight = NuvioTokens.LineHeight.headline,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = NuvioTokens.LetterSpacing.headline,
        ),
        titleLarge = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.titleSm,
            lineHeight = NuvioTokens.LineHeight.materialTitleLarge,
            fontWeight = FontWeight.SemiBold,
        ),
        titleMedium = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.bodyLg,
            lineHeight = NuvioTokens.LineHeight.bodyMd,
            fontWeight = FontWeight.SemiBold,
        ),
        bodyLarge = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.bodyApp,
            lineHeight = NuvioTokens.LineHeight.bodyApp,
            fontWeight = FontWeight.Normal,
        ),
        bodyMedium = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.bodyMd,
            lineHeight = NuvioTokens.LineHeight.bodyMd,
            fontWeight = FontWeight.Normal,
        ),
        labelLarge = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.bodyMd,
            lineHeight = NuvioTokens.LineHeight.bodySm,
            fontWeight = FontWeight.SemiBold,
        ),
        labelMedium = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.labelSm,
            lineHeight = NuvioTokens.LineHeight.labelXs,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = NuvioTokens.LetterSpacing.label,
        ),
        // The roles below used to fall back to the platform font with Material's tracking.
        // They keep Material's sizes so existing layouts do not shift.
        displayMedium = TextStyle(fontFamily = fontFamily, fontSize = 45.sp, lineHeight = 52.sp, fontWeight = FontWeight.Normal),
        displaySmall = TextStyle(fontFamily = fontFamily, fontSize = 36.sp, lineHeight = 44.sp, fontWeight = FontWeight.Normal),
        headlineMedium = TextStyle(fontFamily = fontFamily, fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Normal),
        headlineSmall = TextStyle(fontFamily = fontFamily, fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.Normal),
        titleSmall = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.bodyMd,
            lineHeight = NuvioTokens.LineHeight.bodyMd,
            fontWeight = FontWeight.Medium,
        ),
        bodySmall = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.labelSm,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Normal,
            letterSpacing = 0.1.sp,
        ),
        labelSmall = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.labelXs,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            letterSpacing = 0.3.sp,
        ),
    )

private fun buildNuvioTypeTokens(fontFamily: FontFamily): NuvioTypeScale =
    NuvioTypeScale(
        labelXs = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.labelXs,
            lineHeight = NuvioTokens.LineHeight.labelXs,
            fontWeight = FontWeight.SemiBold,
        ),
        labelSm = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.labelSm,
            lineHeight = NuvioTokens.LineHeight.labelSm,
            fontWeight = FontWeight.SemiBold,
        ),
        bodySm = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.bodySm,
            lineHeight = NuvioTokens.LineHeight.bodySm,
            fontWeight = FontWeight.Normal,
        ),
        bodyMd = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.bodyMd,
            lineHeight = NuvioTokens.LineHeight.bodyMd,
            fontWeight = FontWeight.Normal,
        ),
        bodyLg = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.bodyLg,
            lineHeight = NuvioTokens.LineHeight.bodyLg,
            fontWeight = FontWeight.Normal,
        ),
        titleSm = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.titleSm,
            lineHeight = NuvioTokens.LineHeight.titleSm,
            fontWeight = FontWeight.SemiBold,
        ),
        titleMd = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.titleMd,
            lineHeight = NuvioTokens.LineHeight.titleMd,
            fontWeight = FontWeight.SemiBold,
        ),
        titleLg = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.titleLg,
            lineHeight = NuvioTokens.LineHeight.titleLg,
            fontWeight = FontWeight.SemiBold,
        ),
        displaySm = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.displaySm,
            lineHeight = NuvioTokens.LineHeight.displaySm,
            fontWeight = FontWeight.Bold,
        ),
        displayMd = TextStyle(
            fontFamily = fontFamily,
            fontSize = NuvioTokens.Type.displayMd,
            lineHeight = NuvioTokens.LineHeight.displayMd,
            fontWeight = FontWeight.Bold,
        ),
    )

private val NuvioRippleConfiguration = RippleConfiguration(
    color = Color.Black,
)

private const val NuvioDesktopFontScale = 1.08f
private const val NuvioDesktopBaseWidthDp = 1280f
private const val NuvioDesktopBaseHeightDp = 820f
private const val NuvioDesktopMinUiScale = 1f
private const val NuvioDesktopMaxUiScale = 1.18f

internal fun desktopUiScaleForWindow(widthDp: Float, heightDp: Float): Float {
    if (!isDesktop || widthDp <= 0f || heightDp <= 0f) return NuvioDesktopMinUiScale

    val rawScale = minOf(
        widthDp / NuvioDesktopBaseWidthDp,
        heightDp / NuvioDesktopBaseHeightDp,
    ).coerceIn(NuvioDesktopMinUiScale, NuvioDesktopMaxUiScale)
    return (rawScale * 100f).roundToInt() / 100f
}

@Composable
fun NuvioTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    appTheme: AppTheme = AppTheme.WHITE,
    amoled: Boolean = false,
    desktopUiScale: Float = NuvioDesktopMinUiScale,
    customThemeColors: CustomThemeColors = CustomThemeColors.Default,
    content: @Composable () -> Unit,
) {
    val palette = remember(appTheme, customThemeColors) {
        ThemeColors.getColorPalette(appTheme, customThemeColors)
    }
    val colorScheme = remember(palette, amoled) {
        buildColorScheme(palette, amoled = amoled)
    }
    val tokens = remember(palette, amoled, colorScheme) {
        defaultNuvioThemeTokens(palette, amoled = amoled, colorScheme = colorScheme)
    }
    val fontFamily = rememberJetBrainsSans()
    val typography = remember(fontFamily) { buildNuvioTypography(fontFamily) }
    val typeTokens = remember(fontFamily) { buildNuvioTypeTokens(fontFamily) }

    val density = LocalDensity.current
    val effectiveDesktopUiScale = if (isDesktop) {
        desktopUiScale.coerceIn(NuvioDesktopMinUiScale, NuvioDesktopMaxUiScale)
    } else {
        NuvioDesktopMinUiScale
    }
    val scaledDensity = remember(density.density, effectiveDesktopUiScale) {
        Density(
            density = density.density * effectiveDesktopUiScale,
            fontScale = if (isDesktop) NuvioDesktopFontScale else 1f,
        )
    }
    CompositionLocalProvider(
        LocalNuvioPlatformDensity provides density,
        LocalDensity provides scaledDensity,
        LocalNuvioThemeTokens provides tokens,
        LocalNuvioTypeScale provides typeTokens,
        LocalRippleConfiguration provides NuvioRippleConfiguration,
        LocalAppTheme provides appTheme,
        LocalThemePalette provides palette,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = typography,
        ) {
            SkeletonAnimationProvider(content = content)
        }
    }
}
