package com.isolatemusic.frequencies.audio

import android.content.Context
import android.net.Uri
import java.io.File

/**
 * "Volver canción a tipo MQA": le da a cualquier FLAC el sabor del MQA. La pasa por el renderizador MQA real
 * (×2 y ×4 con el filtro 4, el de casi todos los MQA del usuario), igual que un reproductor MQA, y la guarda en
 * FLAC 24 bits a 8× (352,8 kHz desde 44,1; 384 kHz desde 48). No agrega información del máster.
 */
object SaborMqa {
    const val FILTRO = 4

    /** Convierte [uri] y escribe el resultado en [salida]; devuelve la frecuencia de salida. */
    fun convertir(ctx: Context, uri: Uri, salida: File, progreso: (Float) -> Unit): Int {
        val ins = Origenes.abrir(ctx, uri)
        var r2 = 0L; var r4 = 0L
        try {
            val lector = try { LectorFlac(ins.buffered(1 shl 20)) } catch (_: Exception) { error("Por ahora solo acepta canciones FLAC") }
            val sr = lector.info.sr
            require(sr == 44100 || sr == 48000) { "Solo FLAC de 44,1 o 48 kHz (esta es de ${Origen.khz(sr)} kHz)" }
            val ch = lector.info.canales
            require(ch == 1 || ch == 2) { "Solo canciones mono o estéreo" }
            val sube = 24 - lector.info.bits
            val total = lector.info.totalMuestras.coerceAtLeast(1)
            val srSal = sr * 8
            r2 = MqaNativo.renderCrear(2, FILTRO); r4 = MqaNativo.renderCrear(4, FILTRO)
            require(r2 != 0L && r4 != 0L) { "No se pudo abrir el renderizador MQA" }
            val esc = EscritorFlac(salida, srSal, 2, 24, lector.info.bloques)
            var b24 = IntArray(0); var b2 = IntArray(0); var b8 = IntArray(0)
            val canales = arrayOf(IntArray(0), IntArray(0))
            var leidos = 0L
            while (true) {
                val n = lector.siguiente()
                if (n == 0) break
                if (b24.size < n * 2) {
                    b24 = IntArray(n * 2); b2 = IntArray(n * 4); b8 = IntArray(n * 16)
                    canales[0] = IntArray(n * 8); canales[1] = IntArray(n * 8)
                }
                val l = lector.muestras[0]; val r = if (ch == 2) lector.muestras[1] else l
                for (i in 0 until n) { b24[2 * i] = l[i] shl sube; b24[2 * i + 1] = r[i] shl sube }
                val m2 = MqaNativo.renderCorrer(r2, b24, n, b2)
                val m8 = MqaNativo.renderCorrer(r4, b2, m2, b8)
                for (i in 0 until m8) {
                    canales[0][i] = b8[2 * i].coerceIn(-8388608, 8388607); canales[1][i] = b8[2 * i + 1].coerceIn(-8388608, 8388607)
                }
                esc.escribir(canales, m8)
                leidos += n
                progreso(leidos.toFloat() / total)
            }
            esc.close()
            return srSal
        } finally {
            if (r2 != 0L) MqaNativo.renderLiberar(r2)
            if (r4 != 0L) MqaNativo.renderLiberar(r4)
            ins.close()
        }
    }
}
