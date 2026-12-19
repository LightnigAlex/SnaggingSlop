package com.snaggingslop.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.snaggingslop.app.data.Priority
import com.snaggingslop.app.data.Status

private val Brand = Color(0xFF1D4ED8)

private val LightColors = lightColorScheme(
    primary = Brand,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDCE4FF),
    onPrimaryContainer = Color(0xFF0A1F66),
    secondary = Color(0xFF545F7A),
    tertiary = Color(0xFFB45309),
    background = Color(0xFFF7F8FA),
    surface = Color(0xFFF7F8FA),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFFB4C5FF),
    onPrimary = Color(0xFF0A1F66),
    primaryContainer = Color(0xFF1E3A8A),
    onPrimaryContainer = Color(0xFFDCE4FF),
    background = Color(0xFF0C111D),
    surface = Color(0xFF0C111D),
)

/** Status colours stay fixed (they carry meaning) regardless of Material You. */
fun Status.color(): Color = when (this) {
    Status.OPEN -> Color(0xFFD92D20)
    Status.REPORTED -> Color(0xFFDC6803)
    Status.FIXED -> Color(0xFF1570EF)
    Status.CLOSED -> Color(0xFF079455)
}

fun Priority.color(): Color = when (this) {
    Priority.HIGH -> Color(0xFFD92D20)
    Priority.MEDIUM -> Color(0xFFF79009)
    Priority.LOW -> Color(0xFF98A2B3)
}

@Composable
fun SnagsTheme(dynamicColor: Boolean = true, content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    val colors = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (dark) dynamicDarkColorScheme(LocalContext.current) else dynamicLightColorScheme(LocalContext.current)
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, content = content)
}
