package com.isolatemusic.frequencies.audio

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

class PruebasAbx {
    private val d = File("C:/Users/rolan/AppData/Local/Temp/claude/s/158066666066/scratchpad/mqa")

    @Test fun trozoAlineadoIgualVolumen() {
        val a = File(d, "camino.flac"); val b = File(d, "camino_mqa352.flac")
        if (!a.exists() || !b.exists()) return
        val t0 = System.currentTimeMillis()
        val t = PreparadorAbx.preparar({ a.inputStream() }, { b.inputStream() }, 60.0, 40.0)
        val ms = System.currentTimeMillis() - t0
        fun rms(v: FloatArray) = sqrt(v.sumOf { (it * it).toDouble() } / v.size)
        var dif = 0.0; var s = 0.0
        for (i in t.a.indices) { val e = (t.a[i] - t.b[i]).toDouble(); dif += e * e; s += t.a[i].toDouble() * t.a[i] }
        val corr = run {
            var ab = 0.0; var aa = 0.0; var bb = 0.0
            for (i in t.a.indices) { ab += t.a[i] * t.b[i]; aa += t.a[i] * t.a[i]; bb += t.b[i] * t.b[i] }
            ab / sqrt(aa * bb)
        }
        println("ABX: ${t.frames} cuadros a ${t.sr} Hz en $ms ms, desfase ${t.desfase}, RMS A ${"%.4f".format(rms(t.a))} B ${"%.4f".format(rms(t.b))}, " +
            "correlación ${"%.5f".format(corr)}, diferencia ${"%.1f".format(10 * log10(dif / s))} dB")
        assertTrue(t.sr == 88200 && t.frames >= 88200 * 39)
        assertTrue(abs(rms(t.a) - rms(t.b)) < 1e-3)
        assertTrue(corr > 0.99)
    }
}
