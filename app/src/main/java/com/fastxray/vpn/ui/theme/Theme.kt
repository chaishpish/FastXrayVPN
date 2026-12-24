package com.fastxray.vpn.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val BrandBlue = Color(0xFF1D4ED8)
val BrandBlueLight = Color(0xFFEFF6FF)
val ConnectedEmerald = Color(0xFF059669)
val ConnectedEmeraldLight = Color(0xFFECFDF5)
val ConnectingAmber = Color(0xFFD97706)
val ErrorCrimson = Color(0xFFDC2626)
val SurfaceCanvas = Color(0xFFF5F7FA)
val SurfaceCard = Color(0xFFFFFFFF)
val InkPrimary = Color(0xFF0F172A)
val InkSecondary = Color(0xFF64748B)
val HairlineBorder = Color(0xFFE2E8F0)

private val FastXrayLightColors = lightColorScheme(
    primary = BrandBlue,
    onPrimary = Color.White,
    primaryContainer = BrandBlueLight,
    onPrimaryContainer = BrandBlue,
    secondary = ConnectedEmerald,
    onSecondary = Color.White,
    background = SurfaceCanvas,
    onBackground = InkPrimary,
    surface = SurfaceCard,
    onSurface = InkPrimary,
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = InkSecondary,
    outline = HairlineBorder,
    error = ErrorCrimson,
    onError = Color.White
)

@Composable
fun FastXrayTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = FastXrayLightColors,
        content = content
    )
}
