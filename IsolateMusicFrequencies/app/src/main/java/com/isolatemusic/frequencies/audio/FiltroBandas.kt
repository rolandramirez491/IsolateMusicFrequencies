package com.isolatemusic.frequencies.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Bandas de frecuencia que se pueden apagar o aislar. */
object Bandas {
    /** Frecuencias de cruce (Hz) entre bandas consecutivas. */
    val CRUCES = doubleArrayOf(60.0, 250.0, 500.0, 2000.0, 4000.0, 6000.0)
    val NOMBRES = arrayOf("Sub-graves", "Graves", "Medios-graves", "Medios", "Medios-agudos", "Presencia", "Brillo")
    val RANGOS = arrayOf("20–60 Hz", "60–250 Hz", "250–500 Hz", "500 Hz–2 kHz", "2–4 kHz", "4–6 kHz", "6–20 kHz")
    const val N = 7
}

/**
 * Separa el audio en 7 bandas con cruces Linkwitz-Riley de 4.º orden en árbol, con
 * compensación de fase (pasatodos) para que, con todas las bandas encendidas, la suma
 * tenga respuesta plana. Cada banda tiene su ganancia (0 = apagada).
 */
class FiltroBandas(private val fs: Double = 44100.0) {

    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        val z1 = DoubleArray(2)
        val z2 = DoubleArray(2)
        fun proceso(x: Double, c: Int): Double {
            val y = b0 * x + z1[c]
            z1[c] = b1 * x - a1 * y + z2[c]
            z2[c] = b2 * x - a2 * y
            return y
        }
        fun reiniciar() { z1.fill(0.0); z2.fill(0.0) }
    }

    private enum class Tipo { PB, PA, PT }

    private fun biquad(tipo: Tipo, fc: Double): Biquad {
        val w0 = 2 * PI * fc / fs
        val cw = cos(w0)
        val alfa = sin(w0) / (2 * 0.7071067811865476)
        val a0 = 1 + alfa
        return when (tipo) {
            Tipo.PB -> Biquad((1 - cw) / 2 / a0, (1 - cw) / a0, (1 - cw) / 2 / a0, -2 * cw / a0, (1 - alfa) / a0)
            Tipo.PA -> Biquad((1 + cw) / 2 / a0, -(1 + cw) / a0, (1 + cw) / 2 / a0, -2 * cw / a0, (1 - alfa) / a0)
            Tipo.PT -> Biquad((1 - alfa) / a0, -2 * cw / a0, (1 + alfa) / a0, -2 * cw / a0, (1 - alfa) / a0)
        }
    }

    private val nCruces = Bandas.CRUCES.size
    private val pb = Array(nCruces) { arrayOf(biquad(Tipo.PB, Bandas.CRUCES[it]), biquad(Tipo.PB, Bandas.CRUCES[it])) }
    private val pa = Array(nCruces) { arrayOf(biquad(Tipo.PA, Bandas.CRUCES[it]), biquad(Tipo.PA, Bandas.CRUCES[it])) }
    /** Pasatodos de compensación: la banda b pasa por los cruces b+1 … último. */
    private val pt = Array(Bandas.N) { b ->
        if (b >= nCruces - 1) emptyArray<Biquad>() else Array(nCruces - 1 - b) { biquad(Tipo.PT, Bandas.CRUCES[b + 1 + it]) }
    }

    private val actual = FloatArray(Bandas.N) { 1f }
    private val banda = DoubleArray(Bandas.N)

    fun reiniciar() {
        pb.forEach { a -> a.forEach { it.reiniciar() } }
        pa.forEach { a -> a.forEach { it.reiniciar() } }
        pt.forEach { a -> a.forEach { it.reiniciar() } }
    }

    /** Fija las ganancias sin rampa (para exportar). */
    fun fijar(ganancias: FloatArray) { ganancias.copyInto(actual) }

    /**
     * Procesa [n] cuadros estéreo intercalados en [buf] (en el lugar).
     * Las ganancias pasan en rampa de las anteriores a [objetivo] durante el bloque.
     */
    fun procesar(buf: FloatArray, n: Int, objetivo: FloatArray) {
        var iguales = true
        for (b in 0 until Bandas.N) if (actual[b] != objetivo[b]) { iguales = false; break }
        val inv = 1.0 / n
        for (i in 0 until n) {
            val f = if (iguales) 1.0 else (i + 1) * inv
            for (c in 0 until 2) {
                var x = buf[2 * i + c].toDouble()
                // Árbol de cruces
                for (k in 0 until nCruces) {
                    val bajo = pb[k][1].proceso(pb[k][0].proceso(x, c), c)
                    val alto = pa[k][1].proceso(pa[k][0].proceso(x, c), c)
                    banda[k] = bajo
                    x = alto
                }
                banda[nCruces] = x
                var y = 0.0
                for (b in 0 until Bandas.N) {
                    var v = banda[b]
                    val compensa = pt[b]
                    for (a in compensa) v = a.proceso(v, c)
                    val g = actual[b] + (objetivo[b] - actual[b]) * f
                    y += v * g
                }
                buf[2 * i + c] = y.toFloat()
            }
        }
        objetivo.copyInto(actual)
    }
}
