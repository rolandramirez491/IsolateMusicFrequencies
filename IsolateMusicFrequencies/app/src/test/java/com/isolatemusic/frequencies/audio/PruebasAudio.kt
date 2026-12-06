package com.isolatemusic.frequencies.audio

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/** Pruebas numéricas que corren en el PC (sin celular), contra referencias de torch/torchaudio. */
class PruebasAudio {

    private fun leer(nombre: String): FloatArray {
        val b = javaClass.classLoader!!.getResourceAsStream(nombre)!!.readBytes()
        val fb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(fb.remaining()).also { fb.get(it) }
    }

    private fun probarFft(n: Int) {
        val r = Random(n)
        val x = FloatArray(n) { r.nextFloat() * 2 - 1 }
        val re = FloatArray(n / 2 + 1); val im = FloatArray(n / 2 + 1)
        val fft = FftReal(n)
        fft.directa(x, 0, re, im)
        var err = 0.0; var ref = 0.0
        for (k in listOf(0, 1, 2, 3, 7, n / 8, n / 4 + 1, n / 2 - 1, n / 2)) {
            var a = 0.0; var b = 0.0
            for (t in 0 until n) { val w = -2 * PI * k * t / n; a += x[t] * cos(w); b += x[t] * sin(w) }
            err = max(err, max(abs(a - re[k]), abs(b - im[k]))); ref = max(ref, max(abs(a), abs(b)))
        }
        val y = FloatArray(n)
        fft.inversa(re, im, y, 0)
        var err2 = 0.0
        for (t in 0 until n) err2 = max(err2, abs((y[t] - x[t]).toDouble()))
        println("FFT $n: error DFT ${err / ref}, ida y vuelta $err2")
        assertTrue("FFT $n directa", err / ref < 1e-4)
        assertTrue("FFT $n inversa", err2 < 1e-4)
    }

    @Test fun fft512() = probarFft(512)
    @Test fun fft4096() = probarFft(4096)
    @Test fun fft5120() = probarFft(5120)

    @Test fun fbankIgualATorchaudio() {
        val x = leer("fbank_x.f32")
        val y = leer("fbank_y.f32")
        val f = Fbank.calcular(x, 0, x.size)
        var err = 0f
        for (c in f.indices) for (b in 0 until 80) err = max(err, abs(f[c][b] - y[c * 80 + b]))
        println("fbank: ${f.size} cuadros, error máx $err")
        assertTrue(f.size * 80 == y.size)
        assertTrue("fbank", err < 0.02f)
    }

    @Test fun stftKaraokeIgualATorch() {
        val x = leer("mdx_x.f32")
        val ref = leer("mdx_spec.f32")
        val ch = Karaoke.CHUNK
        val entrada = FloatArray(4 * Karaoke.DIMF * Karaoke.DIMT)
        for (c in 0 until 2) MdxStft.stft(x.copyOfRange(c * ch, (c + 1) * ch), entrada, c)
        var err = 0f; var pico = 0f
        for (i in ref.indices) { err = max(err, abs(entrada[i] - ref[i])); pico = max(pico, abs(ref[i])) }
        println("STFT karaoke: error relativo ${err / pico}")
        assertTrue("stft", err / pico < 1e-4f)
        // Ida y vuelta: si el modelo devolviera lo mismo, la parte central del trozo queda igual.
        val y = FloatArray(ch + Karaoke.NFFT)
        var err2 = 0f
        for (c in 0 until 2) {
            MdxStft.istft(entrada, c, y)
            for (q in 0 until Karaoke.GEN) {
                val v = y[q + 2 * Karaoke.TRIM] / Karaoke.ENVOLVENTE
                err2 = max(err2, abs(v - x[c * ch + q + Karaoke.TRIM]))
            }
        }
        println("iSTFT karaoke: error de ida y vuelta $err2")
        assertTrue("istft", err2 < 1e-3f)
    }
}
