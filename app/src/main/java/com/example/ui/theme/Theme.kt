package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val CompressXColorScheme = darkColorScheme(
    primary = CxTeal,
    onPrimary = CxOnTeal,
    primaryContainer = CxTealContainer,
    onPrimaryContainer = CxOnTealContainer,
    secondary = CxTextSecondary,
    onSecondary = CxBackground,
    secondaryContainer = CxSurfaceHigh,
    onSecondaryContainer = CxTextPrimary,
    background = CxBackground,
    onBackground = CxTextPrimary,
    surface = CxSurface,
    onSurface = CxTextPrimary,
    surfaceVariant = CxSurfaceHigh,
    onSurfaceVariant = CxTextSecondary,
    surfaceContainerLowest = CxBackground,
    surfaceContainerLow = CxSurface,
    surfaceContainer = CxSurface,
    surfaceContainerHigh = CxSurfaceHigh,
    surfaceContainerHighest = CxSurfaceHighest,
    outline = CxHairline,
    outlineVariant = CxHairline,
    error = CxError,
    onError = CxBackground,
    errorContainer = CxErrorContainer,
    onErrorContainer = CxError
)

private val CompressXShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp),
    extraLarge = RoundedCornerShape(16.dp)
)

@Composable
fun CompressXTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CompressXColorScheme,
        typography = CompressXTypography,
        shapes = CompressXShapes,
        content = content
    )
}
