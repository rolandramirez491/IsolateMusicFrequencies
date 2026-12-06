package com.isolatemusic.frequencies.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.isolatemusic.frequencies.audio.Bandas
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min

/** Deslizador compacto (pista fina + perilla). [centro] dibuja la parte activa desde ese valor. */
@Composable
fun Deslizador(
    valor: Float,
    rango: ClosedFloatingPointRange<Float>,
    color: Color,
    modifier: Modifier = Modifier,
    activo: Boolean = true,
    centro: Float? = null,
    onCambio: (Float) -> Unit,
    onFin: (() -> Unit)? = null,
) {
    val cambio by rememberUpdatedState(onCambio)
    val fin by rememberUpdatedState(onFin)
    fun aValor(x: Float, ancho: Float): Float {
        val r = ((x - 12f) / (ancho - 24f)).coerceIn(0f, 1f)
        return rango.start + r * (rango.endInclusive - rango.start)
    }
    Canvas(
        modifier
            .fillMaxWidth()
            .height(30.dp)
            .pointerInput(rango) {
                detectTapGestures { o -> cambio(aValor(o.x, size.width.toFloat())); fin?.invoke() }
            }
            .pointerInput(rango) {
                detectHorizontalDragGestures(onDragEnd = { fin?.invoke() }, onDragCancel = { fin?.invoke() }) { c, _ ->
                    c.consume()
                    cambio(aValor(c.position.x, size.width.toFloat()))
                }
            }
    ) {
        val x0 = 12f
        val x1 = size.width - 12f
        val y = size.height / 2
        val grosor = 4.dp.toPx()
        fun aX(v: Float) = x0 + (v - rango.start) / (rango.endInclusive - rango.start) * (x1 - x0)
        drawRoundRect(Apagado, Offset(x0, y - grosor / 2), Size(x1 - x0, grosor), CornerRadius(grosor))
        val c = if (activo) color else color.copy(alpha = 0.35f)
        val desde = aX(centro ?: rango.start)
        val hasta = aX(valor.coerceIn(rango.start, rango.endInclusive))
        drawRoundRect(c, Offset(min(desde, hasta), y - grosor / 2), Size(kotlin.math.abs(hasta - desde), grosor), CornerRadius(grosor))
        if (centro != null) drawCircle(TextoSuave, 2.dp.toPx(), Offset(aX(centro), y))
        drawCircle(Color.White, 8.dp.toPx(), Offset(hasta, y))
        drawCircle(c, 5.dp.toPx(), Offset(hasta, y))
    }
}

/** Botón "S" para escuchar solo esa pista o banda. */
@Composable
fun BotonSolo(activo: Boolean, color: Color, onClick: () -> Unit) {
    Box(
        Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(if (activo) color else Color.Transparent)
            .border(1.5.dp, if (activo) color else Apagado, CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text("S", color = if (activo) Color.Black else TextoSuave, fontWeight = FontWeight.Bold, fontSize = 14.sp)
    }
}

/** Barra de nivel de una pista. */
@Composable
fun Medidor(nivel: Float, color: Color, activo: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(4.dp)) {
        drawRoundRect(Apagado.copy(alpha = 0.5f), cornerRadius = CornerRadius(size.height))
        // nivel RMS → escala de -60 dB a 0 dB
        val db = if (nivel <= 1e-6f) -60f else 20f * log10(nivel)
        val r = ((db + 60f) / 60f).coerceIn(0f, 1f)
        drawRoundRect(
            if (activo) color else color.copy(alpha = 0.3f),
            size = Size(size.width * r, size.height), cornerRadius = CornerRadius(size.height),
        )
    }
}

/** Ícono de reproducir / pausar dibujado. */
fun DrawScope.iconoPlay(pausa: Boolean, color: Color) {
    val s = size.minDimension
    val cx = size.width / 2; val cy = size.height / 2
    if (pausa) {
        val w = s * 0.12f; val h = s * 0.42f
        drawRoundRect(color, Offset(cx - w * 1.6f, cy - h / 2), Size(w, h), CornerRadius(w / 3))
        drawRoundRect(color, Offset(cx + w * 0.6f, cy - h / 2), Size(w, h), CornerRadius(w / 3))
    } else {
        val h = s * 0.44f
        val p = Path().apply {
            moveTo(cx - h * 0.36f, cy - h / 2)
            lineTo(cx + h * 0.5f, cy)
            lineTo(cx - h * 0.36f, cy + h / 2)
            close()
        }
        drawPath(p, color)
    }
}

/** Frecuencia (Hz) → posición 0..1 en escala logarítmica de 20 Hz a 20 kHz. */
fun frecAX(f: Double): Float = ((log10(f) - log10(20.0)) / (log10(20000.0) - log10(20.0))).toFloat()

/**
 * Analizador de espectro: barras logarítmicas de 20 Hz a 20 kHz pintadas con el color de su banda;
 * las bandas apagadas se ven oscurecidas.
 */
@Composable
fun Espectro(barras: FloatArray, bandaSuena: (Int) -> Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(150.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
        .background(Color(0xFF0A0B10))) {
        val w = size.width; val h = size.height - 16.dp.toPx()
        // Zonas de las bandas
        val bordes = doubleArrayOf(20.0) + Bandas.CRUCES + doubleArrayOf(20000.0)
        for (b in 0 until Bandas.N) {
            val xa = frecAX(bordes[b]) * w; val xb = frecAX(bordes[b + 1]) * w
            val c = COLORES_BANDAS[b]
            drawRect(c.copy(alpha = if (bandaSuena(b)) 0.08f else 0.0f), Offset(xa, 0f), Size(xb - xa, h))
            if (b > 0) drawLine(Color.White.copy(alpha = 0.10f), Offset(xa, 0f), Offset(xa, h), 1f)
        }
        // Barras
        val n = barras.size
        val ancho = w / n
        for (i in 0 until n) {
            val f = 20.0 * Math.pow(1000.0, (i + 0.5) / n)
            var banda = 0
            while (banda < Bandas.CRUCES.size && f >= Bandas.CRUCES[banda]) banda++
            val suena = bandaSuena(banda)
            val r = ((barras[i] + 90f) / 90f).coerceIn(0f, 1f)
            val alto = r * h
            val c = COLORES_BANDAS[banda]
            drawRect(
                if (suena) c else c.copy(alpha = 0.18f),
                Offset(i * ancho + ancho * 0.12f, h - alto), Size(max(1f, ancho * 0.76f), alto),
            )
        }
        // Marcas de frecuencia
        val marcas = listOf(50.0 to "50", 100.0 to "100", 250.0 to "250", 500.0 to "500", 1000.0 to "1k",
            2000.0 to "2k", 5000.0 to "5k", 10000.0 to "10k")
        for ((f, _) in marcas) {
            val x = frecAX(f) * w
            drawLine(Color.White.copy(alpha = 0.25f), Offset(x, h), Offset(x, h + 4.dp.toPx()), 1f)
        }
    }
}
