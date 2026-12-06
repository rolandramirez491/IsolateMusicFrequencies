package com.isolatemusic.frequencies.audio

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.max
import kotlin.random.Random

class PruebasMseb {
    private fun ruido(n: Int) = Random(3).let { r -> FloatArray(n * 2) { (r.nextFloat() * 2 - 1) * 0.3f } }

    @Test fun enCeroNoCambiaNada() {
        val x = ruido(44100)
        val y = x.copyOf()
        Mseb().procesar(y, 44100, FloatArray(MsebInfo.N))
        var err = 0f
        for (i in x.indices) err = max(err, abs(x[i] - y[i]))
        println("MSEB en 0: diferencia máx $err")
        assertTrue(err < 1e-6f)
    }

    @Test fun cadaControlMueveSuZona() {
        fun db(ctrl: Int, f: Double): Double {
            var t = 0.0
            for (e in Biquad2.ETAPAS) if (e[0].toInt() == ctrl)
                t += Biquad2.respuestaDb(Biquad2.coef(e[1].toInt(), e[2], e[3], e[4], 44100.0), f, 44100.0)
            return t
        }
        println("Temperatura +100: 50 Hz ${"%.1f".format(db(0, 50.0))} dB, 10 kHz ${"%.1f".format(db(0, 10000.0))} dB")
        println("Ext. bajos +100: 30 Hz ${"%.1f".format(db(1, 30.0))} dB, 1 kHz ${"%.1f".format(db(1, 1000.0))} dB")
        println("Aire +100: 16 kHz ${"%.1f".format(db(9, 16000.0))} dB, 1 kHz ${"%.1f".format(db(9, 1000.0))} dB")
        assertTrue(db(0, 50.0) > 2.5 && db(0, 10000.0) < -2.5)
        assertTrue(db(1, 30.0) > 4 && abs(db(1, 1000.0)) < 0.3)
        assertTrue(db(2, 110.0) > 3.5 && db(3, 350.0) > 3.5 && db(5, 3600.0) > 3.5)
        assertTrue(db(9, 16000.0) > 4.5 && abs(db(9, 1000.0)) < 0.3)
    }

    @Test fun todoAlMaximoEsEstable() {
        for (signo in listOf(1f, -1f)) {
            val y = ruido(44100 * 3)
            val v = FloatArray(MsebInfo.N) { 100f * signo }
            Mseb().procesar(y, 44100 * 3, v)
            var pico = 0f
            for (s in y) { assertTrue(s.isFinite()); pico = max(pico, abs(s)) }
            println("MSEB todo en ${100 * signo}: pico $pico")
            assertTrue(pico < 5f)
        }
    }

    private fun mono(f: File): Pair<(Long) -> Float, Long> {
        val raf = RandomAccessFile(f, "r")
        val fb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length()).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return Pair({ i: Long -> fb.get(i.toInt()) }, raf.length() / 4)
    }

    @Test fun iaConCancionesReales() {
        val d = File("C:/Users/rolan/AppData/Local/Temp/claude/s/626402192849/scratchpad/prueba")
        for (n in listOf("vuelve", "clocks")) {
            val archivos = listOf("mezcla", "voz", "bateria", "bajo").map { File(d, "${n}_$it.f32") }
            if (archivos.any { !it.exists() }) continue
            val (m, frames) = mono(archivos[0]); val (v, _) = mono(archivos[1])
            val (t, _) = mono(archivos[2]); val (b, _) = mono(archivos[3])
            for (modo in ModoIa.values()) {
                val t0 = System.currentTimeMillis()
                val r = IaMseb.analizarModo(modo, m, v, { i -> m(i) - v(i) }, t, b, frames)
                println("IA $n ${modo.nombre} (${System.currentTimeMillis() - t0} ms): " +
                    (0 until MsebInfo.N).joinToString { "${MsebInfo.TITULOS[it].take(12)} ${r.valores[it].toInt()}" } + " | ${r.extra}")
                for (x in r.valores) assertTrue(x in -100f..100f)
                assertTrue(r.extra.masterDb >= -6.01f || modo != ModoIa.BAJO_MAX)
                if (modo == ModoIa.BAJO_MAX) assertTrue(r.extra.limpiar)
            }
        }
    }
}
