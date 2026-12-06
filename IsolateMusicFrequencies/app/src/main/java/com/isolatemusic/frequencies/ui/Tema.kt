package com.isolatemusic.frequencies.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val Fondo = Color(0xFF0E0F14)
val Superficie = Color(0xFF171923)
val Superficie2 = Color(0xFF20232F)
val Violeta = Color(0xFF7C5CFF)
val Turquesa = Color(0xFF00D1B2)
val TextoSuave = Color(0xFF9AA0B4)
val Apagado = Color(0xFF3A3E4C)

/** Colores de las 7 bandas, de los graves (rojo) a los agudos (violeta). */
val COLORES_BANDAS = listOf(
    Color(0xFFE63946), Color(0xFFF77F00), Color(0xFFFCBF49), Color(0xFF90BE6D),
    Color(0xFF43AA8B), Color(0xFF4D9DE0), Color(0xFF9B5DE5),
)

private val esquema = darkColorScheme(
    primary = Violeta,
    onPrimary = Color.White,
    secondary = Turquesa,
    onSecondary = Color.Black,
    background = Fondo,
    onBackground = Color(0xFFECEEF5),
    surface = Superficie,
    onSurface = Color(0xFFECEEF5),
    surfaceVariant = Superficie2,
    onSurfaceVariant = TextoSuave,
    outline = Apagado,
)

@Composable
fun Tema(contenido: @Composable () -> Unit) {
    MaterialTheme(colorScheme = esquema, typography = Typography(), content = contenido)
}
