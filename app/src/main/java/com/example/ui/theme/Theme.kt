package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val BeamDropDarkColorScheme = darkColorScheme(
    primary = ElectricCyan,
    onPrimary = OnElectricCyan,
    primaryContainer = DeepCyanContainer,
    onPrimaryContainer = ElectricCyan,
    secondary = CobaltBlue,
    onSecondary = OnCobalt,
    secondaryContainer = DeepCobaltContainer,
    onSecondaryContainer = CobaltBlue,
    tertiary = EmeraldAccent,
    onTertiary = OnElectricCyan,
    background = ObsidianBg,
    onBackground = MistText,
    surface = MidnightSurface,
    onSurface = MistText,
    surfaceVariant = SlateCard,
    onSurfaceVariant = SlateMutedText,
    surfaceContainerHigh = SlateElevated,
    outline = SlateBorder,
    outlineVariant = SlateCard,
    error = CoralError,
    onError = ObsidianBg
)

private val BeamDropLightColorScheme = lightColorScheme(
    primary = DeepTeal,
    onPrimary = OnTealLight,
    primaryContainer = TealContainerLight,
    onPrimaryContainer = DeepTeal,
    secondary = RoyalBlue,
    onSecondary = PureSurface,
    secondaryContainer = BlueContainerLight,
    onSecondaryContainer = RoyalBlue,
    tertiary = EmeraldAccent,
    onTertiary = PureSurface,
    background = CeramicBg,
    onBackground = InkText,
    surface = PureSurface,
    onSurface = InkText,
    surfaceVariant = SoftTintCard,
    onSurfaceVariant = InkSecondary,
    surfaceContainerHigh = SoftTintCard,
    outline = LightBorder,
    outlineVariant = SoftTintCard,
    error = CoralError,
    onError = PureSurface
)

val BeamDropShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun BeamDropTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) BeamDropDarkColorScheme else BeamDropLightColorScheme

    MaterialTheme(
        colorScheme = colorScheme,
        typography = BeamDropTypography,
        shapes = BeamDropShapes,
        content = content
    )
}

@Composable
fun MyApplicationTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    @Suppress("UNUSED_PARAMETER") dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    BeamDropTheme(darkTheme = darkTheme, content = content)
}
