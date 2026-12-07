package com.isolatemusic.frequencies.audio

import com.isolatemusic.frequencies.Cancion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin

/** Canción sintética a 120 BPM con C – G – Am – F (un acorde por compás): el análisis debe encontrarlos. */
class PruebasAnalisis {
    private val sr = 44100

    private fun escribir(f: File, x: FloatArray) {
        val b = ByteBuffer.allocate(x.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in x) { val s = (v * 32767).toInt().coerceIn(-32768, 32767).toShort(); b.putShort(s); b.putShort(s) }
        f.writeBytes(b.array())
    }

    private fun hz(midi: Int) = 440.0 * 2.0.pow((midi - 69) / 12.0)

    @Test
    fun detectaTempoYAcordes() {
        val seg = 32
        val n = sr * seg
        val pulso = sr / 2                       // 120 BPM
        val bateria = FloatArray(n); val bajo = FloatArray(n); val armonia = FloatArray(n)
        for (p in 0 until n / pulso) {
            val ini = p * pulso
            val fuerte = p % 4 == 0
            for (i in 0 until sr / 8) {
                val t = i.toDouble() / sr
                bateria[ini + i] += ((if (fuerte) 0.6 else 0.35) * sin(2 * PI * 60 * t) * exp(-t * 30)).toFloat()
                if (!fuerte) bateria[ini + i] += (0.15 * sin(2 * PI * 3000 * t + i % 7) * exp(-t * 60)).toFloat()
            }
        }
        // C, G, Am, F: (raíz midi, tercera)
        val acordes = listOf(48 to 4, 43 to 4, 45 to 3, 41 to 4)
        val compas = pulso * 4
        for (c in 0 until n / compas) {
            val (raiz, ter) = acordes[c % 4]
            val notas = listOf(raiz + 12, raiz + 12 + ter, raiz + 19)
            for (i in 0 until compas) {
                val t = i.toDouble() / sr
                var v = 0.0
                for (m in notas) for (arm in 1..3) v += 0.08 / arm * sin(2 * PI * hz(m) * arm * t)
                armonia[c * compas + i] = (v * (0.6 + 0.4 * exp(-t * 2))).toFloat()
                bajo[c * compas + i] = (0.25 * sin(2 * PI * hz(raiz - 12) * t)).toFloat()
            }
        }
        val dir = File(System.getProperty("java.io.tmpdir"), "prueba_analisis").also { it.deleteRecursively(); it.mkdirs() }
        val original = FloatArray(n) { bateria[it] + bajo[it] + armonia[it] }
        escribir(File(dir, "original.pcm"), original)
        escribir(File(dir, "bateria.pcm"), bateria)
        escribir(File(dir, "bajo.pcm"), bajo)
        val c = Cancion("x", "prueba", n.toLong(), 1f, 0L, dir)
        val a = Analizador.calcular(c) {}
        println("BPM %.2f, tonalidad %s, %d pulsos, fuerte %d".format(a.bpm, Notas.tonalidad(a.tonica, a.mayor), a.pulsos.size, a.primerFuerte))
        println(a.acordes.joinToString(" ") { "%s@%.1f".format(Notas.acorde(it.raiz, it.tipo), it.inicio / 44100.0) })
        assertEquals(120.0, a.bpm, 2.0)
        val esperados = listOf("C", "G", "Am", "F")
        var bien = 0; var total = 0
        for (k in 1 until n / compas - 1) {
            val mitad = k * compas + compas / 2L
            val ac = a.acordes[a.indiceEn(mitad)]
            total++; if (Notas.acorde(ac.raiz, ac.tipo) == esperados[k % 4]) bien++
        }
        println("acordes bien: $bien de $total")
        assertTrue("acordes bien $bien de $total", bien >= total * 0.85)
        assertTrue("tonalidad", (a.tonica == 0 && a.mayor) || (a.tonica == 9 && !a.mayor))
    }
}
