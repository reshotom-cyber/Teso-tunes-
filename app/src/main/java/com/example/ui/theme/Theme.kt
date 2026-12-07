package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val StudioDarkColorScheme = darkColorScheme(
    primary = AmberGold,
    onPrimary = Color(0xFF1A1100),
    primaryContainer = AmberContainer,
    onPrimaryContainer = AmberOnContainer,
    secondary = CoralPulse,
    onSecondary = Color(0xFF260600),
    secondaryContainer = CoralContainer,
    onSecondaryContainer = CoralOnContainer,
    tertiary = SkyWave,
    onTertiary = Color(0xFF001F2E),
    tertiaryContainer = SkyContainer,
    onTertiaryContainer = SkyOnContainer,
    background = ObsidianVoid,
    onBackground = StudioTextPrimary,
    surface = ObsidianSurface,
    onSurface = StudioTextPrimary,
    surfaceVariant = ObsidianSurfaceHigh,
    onSurfaceVariant = StudioTextSecondary,
    surfaceContainerLowest = ObsidianVoid,
    surfaceContainerLow = ObsidianSurface,
    surfaceContainer = ObsidianSurfaceHigh,
    surfaceContainerHigh = ObsidianSurfaceElevated,
    outline = ObsidianOutline,
    outlineVariant = ObsidianOutlineSubtle,
    error = RoseError,
    onError = Color(0xFF330010),
    errorContainer = RoseErrorContainer,
    onErrorContainer = Color(0xFFFFD9E0),
)

private val StudioLightColorScheme = lightColorScheme(
    primary = AmberDeep,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFFEF3C7),
    onPrimaryContainer = Color(0xFF451A03),
    secondary = CoralDeep,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFFFE4DE),
    onSecondaryContainer = Color(0xFF541103),
    tertiary = SkyWave,
    onTertiary = Color.White,
    background = IvoryStudio,
    onBackground = InkPrimary,
    surface = IvorySurface,
    onSurface = InkPrimary,
    surfaceVariant = IvorySurfaceHigh,
    onSurfaceVariant = InkSecondary,
    outline = Color(0xFFD6D3CD),
)

val SoundDropShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

@Composable
fun SoundDropTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (darkTheme) StudioDarkColorScheme else StudioLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = SoundDropTypography,
        shapes = SoundDropShapes,
        content = content,
    )
}
