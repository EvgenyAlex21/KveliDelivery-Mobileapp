package com.kvelidelivery.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val PrimaryBlue = Color(0xFF4F63F6)
val PrimaryDark = Color(0xFF3549D8)
val AccentGreen = Color(0xFF17A985)
val AccentOrange = Color(0xFFFFB45C)
val AccentRed = Color(0xFFE45D69)
val SurfaceLight = Color(0xFFF4F6FB)
val SurfaceDark = Color(0xFF0B1020)
val CardLight = Color(0xFFFFFFFF)
val CardDark = Color(0xFF171F32)

private val LightColorScheme = lightColorScheme(
    primary = PrimaryBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8ECFF),
    onPrimaryContainer = Color(0xFF24368D),
    secondary = AccentGreen,
    onSecondary = Color.White,
    tertiary = AccentOrange,
    background = SurfaceLight,
    onBackground = Color(0xFF141B2D),
    surface = CardLight,
    onSurface = Color(0xFF141B2D),
    surfaceVariant = Color(0xFFE9EDF5),
    onSurfaceVariant = Color(0xFF69748A),
    error = AccentRed,
    outline = Color(0xFFD8DEEA)
)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFF91A0FF),
    onPrimary = Color(0xFF101A54),
    primaryContainer = Color(0xFF26346E),
    onPrimaryContainer = Color(0xFFE6EAFF),
    secondary = Color(0xFF65D9B9),
    onSecondary = Color(0xFF073B2E),
    tertiary = Color(0xFFFFC078),
    background = SurfaceDark,
    onBackground = Color(0xFFF0F3FC),
    surface = CardDark,
    onSurface = Color(0xFFF0F3FC),
    surfaceVariant = Color(0xFF222C43),
    onSurfaceVariant = Color(0xFFA8B2C7),
    error = Color(0xFFFF8790),
    outline = Color(0xFF35415B)
)

@Composable
fun KveliDeliveryTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = if (darkTheme) DarkColorScheme else LightColorScheme,
        content = content
    )
}
