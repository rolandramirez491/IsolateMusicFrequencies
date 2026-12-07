package com.isolatemusic.frequencies.audio

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Espectro promedio (densidad de potencia, dB/Hz) de una señal larga, por sextos de octava desde 20 Hz
 * hasta la mitad de su frecuencia de muestreo. Dos espectros de frecuencias distintas se pueden comparar
 * directamente porque están normalizados por Hz.
 */
class Espectro(val sr: Int, private val n: Int = 8192, framesTotales: Long) {
    private val fft = FftReal(n)
    private val ventana = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
    private val sumaV2 = ventana.sumOf { (it * it).toDouble() }
    private val pot = DoubleArray(n / 2 + 1)
    private val re = FloatArray(n / 2 + 1); private val im = FloatArray(n / 2 + 1)
    private val x = FloatArray(n)
    private var llenos = 0
    private var ventanas = 0
    /** Cada cuántos cuadros empieza una ventana (como mucho ~400 ventanas por canción). */
    private val salto = max(n.toLong(), framesTotales / 400)
    private var pos = 0L
    private var prox = 0L

    /** Agrega [frames] cuadros estéreo intercalados. */
    fun agregar(buf: FloatArray, frames: Int) {
        var i = 0
        while (i < frames) {
            if (llenos == 0) {
                val abs = pos + i
                if (abs < prox) { i += min(prox - abs, (frames - i).toLong()).toInt(); continue }
            }
            val cabe = min(n - llenos, frames - i)
            for (j in 0 until cabe) x[llenos + j] = 0.5f * (buf[2 * (i + j)] + buf[2 * (i + j) + 1])
            llenos += cabe; i += cabe
            if (llenos == n) {
                for (j in 0 until n) x[j] *= ventana[j]
                fft.directa(x, 0, re, im)
                for (k in 0..n / 2) pot[k] += (re[k] * re[k] + im[k] * im[k]).toDouble()
                ventanas++
                llenos = 0
                prox += salto
            }
        }
        pos += frames
    }

    /** Frecuencias (Hz) y nivel (dB/Hz) por sextos de octava. */
    fun resultado(): Pair<DoubleArray, DoubleArray> {
        val fs = ArrayList<Double>(); val db = ArrayList<Double>()
        val nyq = sr / 2.0
        var f = 20.0
        while (f * 2.0.pow(1 / 12.0) < nyq) {
            val a = f / 2.0.pow(1 / 12.0); val z = min(nyq, f * 2.0.pow(1 / 12.0))
            var s = 0.0; var c = 0
            val k0 = (a * n / sr).toInt().coerceAtLeast(1); val k1 = (z * n / sr).toInt().coerceAtMost(n / 2)
            for (k in k0..k1) { s += pot[k]; c++ }
            if (c > 0 && ventanas > 0) {
                val psd = 2 * s / c / ventanas / (sr * sumaV2)
                fs += f; db += 10 * log10(psd + 1e-30)
            }
            f *= 2.0.pow(1 / 6.0)
        }
        return Pair(fs.toDoubleArray(), db.toDoubleArray())
    }

    fun json(nombre: String): JSONObject {
        val (f, d) = resultado()
        return JSONObject().put("nombre", nombre).put("sr", sr)
            .put("f", JSONArray(f.map { Math.round(it * 10) / 10.0 }))
            .put("db", JSONArray(d.map { Math.round(it * 10) / 10.0 }))
    }

    companion object {
        fun archivo(carpeta: File) = File(carpeta, "espectros.json")
    }
}

/**
 * Sobremuestreo por un factor entero (polifase, sinc con ventana Kaiser, ~100 dB de rechazo), por bloques,
 * con el retardo ya compensado: lo que sale está alineado con lo que entra. Es lo que hace un DAC/renderer
 * al pasar a 352,8 o 384 kHz: interpola, no agrega información nueva.
 */
class Sobremuestreo(val factor: Int, private val porFase: Int = 64) {
    private val h: Array<FloatArray>   // h[fase][k]
    private val histL = FloatArray(porFase); private val histR = FloatArray(porFase)
    private var pos = 0
    private val retardo = factor * porFase / 2   // en cuadros de salida
    private var porSaltar = retardo

    init {
        val largo = factor * porFase + 1
        val medio = (largo - 1) / 2.0
        val corte = 0.95 / factor   // 2·fc en ciclos por muestra de salida (fc = 0,95 del Nyquist de entrada)
        val beta = 10.0
        fun i0(x: Double): Double { var s = 1.0; var t = 1.0; var k = 1; while (k < 60) { val q = x / (2.0 * k); t *= q * q; s += t; if (t < 1e-14 * s) break; k++ }; return s }
        val i0b = i0(beta)
        val p = DoubleArray(largo) { i ->
            val t = i - medio
            val sinc = if (t == 0.0) 1.0 else sin(PI * corte * t) / (PI * corte * t)
            val r = t / medio
            corte * sinc * i0(beta * sqrt(max(0.0, 1 - r * r))) / i0b
        }
        val suma = p.sum()
        h = Array(factor) { fase -> FloatArray(porFase) { k -> val i = fase + k * factor; if (i < largo) (p[i] / suma * factor).toFloat() else 0f } }
    }

    /** Agrega [n] cuadros estéreo de [x]; escribe en [y] (tamaño ≥ n·factor·2) y devuelve cuántos cuadros salieron. */
    fun procesar(x: FloatArray, n: Int, y: FloatArray): Int {
        var o = 0
        for (i in 0 until n) {
            pos = (pos + porFase - 1) % porFase
            histL[pos] = x[2 * i]; histR[pos] = x[2 * i + 1]
            for (fase in 0 until factor) {
                val c = h[fase]
                var l = 0f; var r = 0f
                var idx = pos
                for (k in 0 until porFase) {
                    l += c[k] * histL[idx]; r += c[k] * histR[idx]
                    idx++; if (idx == porFase) idx = 0
                }
                if (porSaltar > 0) { porSaltar--; continue }
                y[2 * o] = l; y[2 * o + 1] = r; o++
            }
        }
        return o
    }

    /** Ceros al final para sacar lo que queda dentro del filtro. */
    fun vaciar(y: FloatArray): Int = procesar(FloatArray(porFase), porFase / 2, y)
}

/** Lo que dice el MQA de sí mismo (paquete de sincronía del canal de control, ver herramientas/detectar_mqa.py). */
/** [plegado]: el flujo trae los parámetros del contenido plegado (ítem 1 o 2): el primer desdoble reconstruye algo. */
class InfoMqa(val frecuenciaOriginal: Int, val portadora: Int, val nivelAutenticacion: Int, val filtroRender: Int = 0, val plegado: Boolean = false) {
    /** El máster tiene más kHz que el archivo: el MQA esconde calidad (solo esas vale la pena desdoblar). */
    fun escondeCalidad(srArchivo: Int) = frecuenciaOriginal > srArchivo

    /** Por qué no vale la pena desdoblarlo. */
    fun textoSinCalidad(srArchivo: Int): String =
        if (frecuenciaOriginal <= 0) "No dice de cuántos kHz es su máster: no se sabe si esconde algo."
        else "No esconde calidad: su máster es de ${Origen.khz(frecuenciaOriginal)} kHz y el archivo ya es de ${Origen.khz(srArchivo)} kHz."
}

object Mqa {
    private const val MAGIA = 0x11319207d5L          // tipo 5 + palabra mágica de 36 bits, leída bit 0 primero
    private val BASE = intArrayOf(44100, 48000, 64000, 0)
    fun tasa(c: Int) = if (c == 31) 0 else BASE[c shr 3] shl (c and 7)

    /**
     * Busca la sincronía MQA en los primeros [segundos] de un FLAC (leído exacto): bit k (8..15 de la muestra
     * llevada a 24 bits) de L xor R, un bit por cuadro. Devuelve null si no es MQA.
     */
    fun detectar(ins: InputStream, segundos: Int = 8): InfoMqa? {
        ins.use {
            val l = LectorFlac(it.buffered(1 shl 16))
            if (l.info.canales != 2) return null
            val sube = 24 - l.info.bits
            val limite = l.info.sr.toLong() * segundos
            val regs = LongArray(8)
            val historia = Array(8) { BooleanArray(200_000) }   // bits ya vistos (para leer los campos)
            var cuadro = 0L
            val mascara = (1L shl 40) - 1
            while (cuadro < limite) {
                val n = l.siguiente()
                if (n == 0) break
                val a = l.muestras[0]; val b = l.muestras[1]
                for (i in 0 until n) {
                    val x = (a[i] xor b[i]) shl sube
                    for (k in 0 until 8) {
                        val bit = (x shr (8 + k)) and 1
                        if (cuadro < historia[k].size) historia[k][cuadro.toInt()] = bit == 1
                        regs[k] = ((regs[k] ushr 1) or (bit.toLong() shl 39)) and mascara
                        if (regs[k] == MAGIA) {
                            val ini = (cuadro - 39).toInt()
                            // los campos siguen después; se leen de los próximos cuadros
                            return leerCampos(l, historia[k], ini, cuadro, k, sube, a, b, i, n)
                        }
                    }
                    cuadro++
                }
            }
            return null
        }
    }

    private fun leerCampos(
        l: LectorFlac, hist: BooleanArray, ini: Int, cuadroActual: Long, k: Int, sube: Int,
        a0: IntArray, b0: IntArray, i0: Int, n0: Int,
    ): InfoMqa {
        // Completar 80 bits después del inicio del paquete
        var c = cuadroActual
        var a = a0; var b = b0; var i = i0 + 1; var n = n0
        while (c - ini < 400) {
            if (i >= n) { n = l.siguiente(); if (n == 0) break; a = l.muestras[0]; b = l.muestras[1]; i = 0 }
            c++
            val bit = (((a[i] xor b[i]) shl sube) shr (8 + k)) and 1
            if (c < hist.size) hist[c.toInt()] = bit == 1
            i++
        }
        fun campo(off: Int, bits: Int): Int { var v = 0; for (j in 0 until bits) if (hist.getOrElse(ini + off + j) { false }) v = v or (1 shl j); return v }
        val items = campo(73, 7)
        val tipos = (0 until minOf(items, 12)).map { campo(80 + 8 * items + 8 * it, 8) }
        return InfoMqa(tasa(campo(42, 5)), tasa(campo(47, 5)), campo(69, 4), campo(52, 5), tipos.any { it == 1 || it == 2 })
    }
}
