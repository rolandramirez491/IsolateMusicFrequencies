package com.isolatemusic.frequencies.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * FFT real de tamaño [n] hecha con una FFT compleja de n/2.
 * n/2 debe ser potencia de 2 o 5 × potencia de 2 (para el modelo karaoke, n = 5120).
 * No es segura entre hilos: usar una instancia por hilo.
 */
class FftReal(val n: Int) {
    private val m = n / 2
    private val cinco = m % 5 == 0
    private val p = if (cinco) m / 5 else m          // tamaño de las FFT radix-2
    private val cosT = FloatArray(max(1, p / 2))
    private val sinT = FloatArray(max(1, p / 2))
    private val rev = IntArray(p)
    private val cosM = if (cinco) FloatArray(m) else FloatArray(0)
    private val sinM = if (cinco) FloatArray(m) else FloatArray(0)
    private val wCos = FloatArray(m + 1)
    private val wSin = FloatArray(m + 1)
    private val zr = FloatArray(m)
    private val zi = FloatArray(m)
    private val sr = if (cinco) Array(5) { FloatArray(p) } else emptyArray()
    private val si = if (cinco) Array(5) { FloatArray(p) } else emptyArray()

    init {
        require(n >= 4 && p >= 2 && (p and (p - 1)) == 0) { "tamaño de FFT no soportado: $n" }
        for (k in 0 until p / 2) {
            val a = 2.0 * PI * k / p
            cosT[k] = cos(a).toFloat(); sinT[k] = sin(a).toFloat()
        }
        val bits = Integer.numberOfTrailingZeros(p)
        for (i in 0 until p) rev[i] = Integer.reverse(i) ushr (32 - bits)
        if (cinco) for (k in 0 until m) {
            val a = 2.0 * PI * k / m
            cosM[k] = cos(a).toFloat(); sinM[k] = sin(a).toFloat()
        }
        for (k in 0..m) {
            val a = 2.0 * PI * k / n
            wCos[k] = cos(a).toFloat(); wSin[k] = sin(a).toFloat()
        }
    }

    /** FFT compleja radix-2 de tamaño p, en el lugar. */
    private fun fft2(re: FloatArray, im: FloatArray, inversa: Boolean) {
        for (i in 0 until p) {
            val j = rev[i]
            if (j > i) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        val signo = if (inversa) 1f else -1f
        var len = 2
        while (len <= p) {
            val half = len shr 1
            val step = p / len
            var i = 0
            while (i < p) {
                var k = 0
                var a = i
                val fin = i + half
                while (a < fin) {
                    val wr = cosT[k]
                    val wi = signo * sinT[k]
                    val b = a + half
                    val rb = re[b]; val ib = im[b]
                    val tr = rb * wr - ib * wi
                    val ti = rb * wi + ib * wr
                    val ra = re[a]; val ia = im[a]
                    re[b] = ra - tr; im[b] = ia - ti
                    re[a] = ra + tr; im[a] = ia + ti
                    k += step
                    a++
                }
                i += len
            }
            len = len shl 1
        }
    }

    /** FFT compleja de tamaño m (radix-2, o un paso radix-5 + radix-2). */
    private fun fftCompleja(re: FloatArray, im: FloatArray, inversa: Boolean) {
        if (!cinco) { fft2(re, im, inversa); return }
        for (r in 0 until 5) {
            val a = sr[r]; val b = si[r]
            for (j in 0 until p) { a[j] = re[5 * j + r]; b[j] = im[5 * j + r] }
            fft2(a, b, inversa)
        }
        val signo = if (inversa) 1f else -1f
        for (k in 0 until m) {
            val kk = k % p
            var accR = sr[0][kk]; var accI = si[0][kk]
            for (r in 1 until 5) {
                val idx = ((r.toLong() * k) % m).toInt()
                val c = cosM[idx]; val s = signo * sinM[idx]
                val a = sr[r][kk]; val b = si[r][kk]
                accR += a * c - b * s
                accI += a * s + b * c
            }
            re[k] = accR; im[k] = accI
        }
    }

    /** DFT directa (sin escala) de n muestras reales: bins 0..n/2 en [outRe]/[outIm]. */
    fun directa(x: FloatArray, xOff: Int, outRe: FloatArray, outIm: FloatArray) {
        for (j in 0 until m) {
            zr[j] = x[xOff + 2 * j]; zi[j] = x[xOff + 2 * j + 1]
        }
        fftCompleja(zr, zi, false)
        for (k in 0..m) {
            val k1 = if (k == m) 0 else k
            val k2 = if (k == 0) 0 else m - k
            val ar = zr[k1]; val ai = zi[k1]
            val br = zr[k2]; val bi = -zi[k2]
            val feR = 0.5f * (ar + br); val feI = 0.5f * (ai + bi)
            val foR = 0.5f * (ai - bi); val foI = -0.5f * (ar - br)
            val c = wCos[k]; val s = wSin[k]
            outRe[k] = feR + (foR * c + foI * s)
            outIm[k] = feI + (foI * c - foR * s)
        }
    }

    /** Inversa (escala 1/n, igual que irfft): bins 0..n/2 → n muestras reales en [out]. */
    fun inversa(inRe: FloatArray, inIm: FloatArray, out: FloatArray, outOff: Int) {
        for (k in 0 until m) {
            val ar = inRe[k]; val ai = inIm[k]
            val br = inRe[m - k]; val bi = -inIm[m - k]
            val feR = 0.5f * (ar + br); val feI = 0.5f * (ai + bi)
            val dr = 0.5f * (ar - br); val di = 0.5f * (ai - bi)
            val c = wCos[k]; val s = wSin[k]
            val foR = dr * c - di * s
            val foI = dr * s + di * c
            zr[k] = feR - foI
            zi[k] = feI + foR
        }
        fftCompleja(zr, zi, true)
        val esc = 1f / m
        for (j in 0 until m) {
            out[outOff + 2 * j] = zr[j] * esc
            out[outOff + 2 * j + 1] = zi[j] * esc
        }
    }
}
