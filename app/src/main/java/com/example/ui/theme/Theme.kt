package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.example.core.config.ThemeMode

@Immutable
data class SemanticColors(
    val online: Color,
    val connecting: Color,
    val offline: Color,
    val verifiedCyan: Color
)

val LocalSemanticColors = staticCompositionLocalOf {
    SemanticColors(
        online = StatusOnline,
        connecting = StatusConnecting,
        offline = StatusOffline,
        verifiedCyan = CyanPrimaryDark
    )
}

private val CipherDarkColorScheme = darkColorScheme(
    primary = CyanPrimaryDark,
    onPrimary = OnCyanDark,
    primaryContainer = CyanContainerDark,
    onPrimaryContainer = OnCyanContainerDark,
    secondary = CobaltSecondaryDark,
    onSecondary = ObsidianBackground,
    secondaryContainer = CobaltContainerDark,
    onSecondaryContainer = InkPrimaryDark,
    tertiary = AmberTertiaryDark,
    background = ObsidianBackground,
    onBackground = InkPrimaryDark,
    surface = SlateSurface,
    onSurface = InkPrimaryDark,
    surfaceVariant = SlateSurfaceElevated,
    onSurfaceVariant = InkSecondaryDark,
    surfaceContainerLow = SlateSurface,
    surfaceContainer = SlateSurfaceElevated,
    surfaceContainerHigh = SlateSurfaceHighest,
    outline = OutlineDark,
    error = StatusDanger,
    onError = OnStatusDanger,
    errorContainer = DangerContainerDark,
    onErrorContainer = InkPrimaryDark
)

private val CipherLightColorScheme = lightColorScheme(
    primary = TealPrimaryLight,
    onPrimary = OnTealLight,
    primaryContainer = TealContainerLight,
    onPrimaryContainer = OnTealContainerLight,
    secondary = CobaltSecondaryLight,
    onSecondary = CrispSurface,
    secondaryContainer = CobaltContainerLight,
    onSecondaryContainer = InkPrimaryLight,
    tertiary = AmberTertiaryLight,
    background = MistBackground,
    onBackground = InkPrimaryLight,
    surface = CrispSurface,
    onSurface = InkPrimaryLight,
    surfaceVariant = SoftSlateSurface,
    onSurfaceVariant = InkSecondaryLight,
    surfaceContainerLow = CrispSurface,
    surfaceContainer = MistBackground,
    surfaceContainerHigh = SoftSlateSurface,
    outline = OutlineLight,
    error = StatusDanger,
    onError = OnStatusDanger,
    errorContainer = DangerContainerLight,
    onErrorContainer = InkPrimaryLight
)

val CipherLinkShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun CipherLinkTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val useDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val colorScheme = if (useDark) CipherDarkColorScheme else CipherLightColorScheme
    val semantics = SemanticColors(
        online = StatusOnline,
        connecting = StatusConnecting,
        offline = StatusOffline,
        verifiedCyan = if (useDark) CyanPrimaryDark else TealPrimaryLight
    )

    CompositionLocalProvider(LocalSemanticColors provides semantics) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = CipherLinkTypography,
            shapes = CipherLinkShapes,
            content = content
        )
    }
}
