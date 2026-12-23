package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val InkTraceColorScheme = darkColorScheme(
    primary = StencilViolet,
    onPrimary = StudioBlack,
    primaryContainer = StencilVioletDim,
    onPrimaryContainer = StencilVioletBright,
    secondary = SurgicalCyan,
    onSecondary = StudioBlack,
    secondaryContainer = SurgicalCyanDim,
    onSecondaryContainer = SurgicalCyan,
    tertiary = AmberGold,
    onTertiary = StudioBlack,
    tertiaryContainer = AmberGoldDim,
    onTertiaryContainer = AmberGold,
    background = ObsidianBg,
    onBackground = IvoryInk,
    surface = GraphiteSurface,
    onSurface = IvoryInk,
    surfaceVariant = GraphiteElevated,
    onSurfaceVariant = SlateMuted,
    surfaceContainerLowest = StudioBlack,
    surfaceContainerLow = ObsidianBg,
    surfaceContainer = GraphiteSurface,
    surfaceContainerHigh = GraphiteElevated,
    surfaceContainerHighest = GraphiteHigh,
    outline = HairlineBorder,
    outlineVariant = GraphiteHigh,
    error = CrimsonAlert,
    onError = StudioBlack,
    errorContainer = CrimsonDim,
    onErrorContainer = CrimsonAlert
)

val InkTraceShapes = Shapes(
    small = RoundedCornerShape(10.dp),
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
)

@Composable
fun InkTraceTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = InkTraceColorScheme,
        typography = InkTraceTypography,
        shapes = InkTraceShapes,
        content = content
    )
}
