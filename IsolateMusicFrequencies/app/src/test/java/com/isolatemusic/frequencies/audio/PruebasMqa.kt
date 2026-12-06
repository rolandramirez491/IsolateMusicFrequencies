package com.isolatemusic.frequencies.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin

class PruebasMqa {
    private val mqa = File("C:/Users/rolan/AppData/Local/Temp/claude/s/158066666066/scratchpad/mqa/camino.flac")
    private val normal = File("C:/Users/rolan/AppData/Local/Temp/claude/s/626402192849/scratchpad/prueba/vuelve.flac")

    @Test fun detectaMqa() {
        if (mqa.exists()) {
            val i = Mqa.detectar(mqa.inputStream())
            assertNotNull(i)
            println("MQA camino: original ${i!!.frecuenciaOriginal} portadora ${i.portadora} nivel ${i.nivelAutenticacion} filtro ${i.filtroRender} plegado ${i.plegado}")
            assertEquals(4, i.filtroRender); assertEquals(false, i.plegado)
            assertEquals(44100, i.frecuenciaOriginal); assertEquals(44100, i.portadora)
        }
        if (normal.exists()) assertNull(Mqa.detectar(normal.inputStream()))
    }

    @Test fun sobremuestreoAlineadoYLimpio() {
        val fs = 44100; val L = 8; val n = fs * 2
        val f0 = 1000.0
        val x = FloatArray(n * 2) { val t = (it / 2) / fs.toDouble(); (0.5 * sin(2 * PI * f0 * t)).toFloat() }
        val up = Sobremuestreo(L)
        val y = FloatArray(n * 2 * L + 4096)
        var o = 0
        val bloque = 1000
        var i = 0
        val tmp = FloatArray(bloque * 2 * L)
        while (i < n) {
            val k = minOf(bloque, n - i)
            val m = up.procesar(x.copyOfRange(2 * i, 2 * (i + k)), k, tmp)
            System.arraycopy(tmp, 0, y, 2 * o, m * 2); o += m; i += k
        }
        val m = up.vaciar(tmp); System.arraycopy(tmp, 0, y, 2 * o, m * 2); o += m
        assertEquals(n * L, o)
        // En el medio (lejos de los bordes) debe ser el mismo seno, alineado, a 352,8 kHz
        var err = 0.0
        for (j in L * 2000 until L * (n - 2000)) {
            val t = j / (fs * L).toDouble()
            err = max(err, abs(y[2 * j] - 0.5 * sin(2 * PI * f0 * t)))
        }
        println("Sobremuestreo 8×: error máximo ${"%.2e".format(err)} (${"%.1f".format(20 * kotlin.math.log10(err / 0.5))} dB)")
        assertTrue(err < 0.5e-3)
        // Espectro: casi nada por encima de 22 kHz
        val e = Espectro(fs * L, 65536, o.toLong())
        e.agregar(y, o)
        val (f, d) = e.resultado()
        val pico = d.max()
        val arriba = f.indices.filter { f[it] > 30000 }.maxOf { d[it] }
        println("Espectro: pico ${"%.1f".format(pico)} dB/Hz, máximo por encima de 30 kHz ${"%.1f".format(arriba)} dB/Hz")
        assertTrue(pico - arriba > 90)
    }
}
