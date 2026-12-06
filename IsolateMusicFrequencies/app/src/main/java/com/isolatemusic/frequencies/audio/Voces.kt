package com.isolatemusic.frequencies.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Fbank de 80 bandas igual a torchaudio.compliance.kaldi.fbank (16 kHz, 25 ms / 10 ms, Hamming, sin dither). */
object Fbank {
    const val N = 400
    const val SALTO = 160
    const val NFFT = 512
    const val BANDAS = 80
    private val ventana = FloatArray(N) { (0.54 - 0.46 * cos(2.0 * PI * it / (N - 1))).toFloat() }
    private fun mel(f: Double) = 1127.0 * ln(1.0 + f / 700.0)

    /** bancos[b][k] para k en 0..256 (el bin de Nyquist queda en 0, como torchaudio). */
    val bancos: Array<FloatArray> = run {
        val ancho = 16000.0 / NFFT
        val bajo = mel(20.0); val alto = mel(8000.0)
        val delta = (alto - bajo) / (BANDAS + 1)
        Array(BANDAS) { b ->
            val izq = bajo + b * delta; val cen = bajo + (b + 1) * delta; val der = bajo + (b + 2) * delta
            FloatArray(NFFT / 2 + 1) { k ->
                if (k >= NFFT / 2) 0f else {
                    val m = mel(ancho * k)
                    max(0.0, min((m - izq) / (cen - izq), (der - m) / (der - cen))).toFloat()
                }
            }
        }
    }

    /** Devuelve [cuadros][80] con la media por banda restada (CMN). */
    fun calcular(x: FloatArray, ini: Int, largo: Int): Array<FloatArray> {
        val cuadros = 1 + (largo - N) / SALTO
        val fft = FftReal(NFFT)
        val marco = FloatArray(NFFT)
        val re = FloatArray(NFFT / 2 + 1); val im = FloatArray(NFFT / 2 + 1)
        val pot = FloatArray(NFFT / 2 + 1)
        val salida = Array(cuadros) { FloatArray(BANDAS) }
        for (c in 0 until cuadros) {
            val o = ini + c * SALTO
            var media = 0.0
            for (i in 0 until N) { marco[i] = x[o + i] * 32768f; media += marco[i] }
            val mf = (media / N).toFloat()
            for (i in 0 until N) marco[i] -= mf
            for (i in N - 1 downTo 1) marco[i] -= 0.97f * marco[i - 1]
            marco[0] -= 0.97f * marco[0]
            for (i in 0 until N) marco[i] *= ventana[i]
            for (i in N until NFFT) marco[i] = 0f
            fft.directa(marco, 0, re, im)
            for (k in 0..NFFT / 2) pot[k] = re[k] * re[k] + im[k] * im[k]
            for (b in 0 until BANDAS) {
                val w = bancos[b]
                var s = 0.0
                for (k in 0 until NFFT / 2) if (w[k] != 0f) s += w[k] * pot[k]
                salida[c][b] = ln(max(s, 1.1920928955078125e-7)).toFloat()
            }
        }
        for (b in 0 until BANDAS) {
            var m = 0.0
            for (c in 0 until cuadros) m += salida[c][b]
            val mm = (m / cuadros).toFloat()
            for (c in 0 until cuadros) salida[c][b] -= mm
        }
        return salida
    }
}

/** RMS en ventanas de 100 ms centradas, una cada 10 ms (160 muestras a 16 kHz). */
fun rms10ms(x: FloatArray): FloatArray {
    val n = x.size / 160
    val pref = DoubleArray(x.size + 1)
    for (i in x.indices) pref[i + 1] = pref[i] + x[i].toDouble() * x[i]
    return FloatArray(n) { k ->
        val c = k * 160 + 80
        val a = (c - 800).coerceAtLeast(0); val b = (c + 800).coerceAtMost(x.size)
        sqrt((pref[b] - pref[a]) / max(1, b - a)).toFloat()
    }
}

/** Mono de un archivo float32 estéreo intercalado (opcionalmente menos otro archivo). */
fun monoF32(f: File, frames: Long, restar: File? = null): (Long) -> Float {
    fun mapear(a: File) = RandomAccessFile(a, "r").use {
        it.channel.map(FileChannel.MapMode.READ_ONLY, 0, frames * 8).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
    }
    val fb = mapear(f)
    val fr = restar?.let { mapear(it) }
    return { k ->
        val i = (2 * k).toInt()
        var v = 0.5f * (fb.get(i) + fb.get(i + 1))
        if (fr != null) v -= 0.5f * (fr.get(i) + fr.get(i + 1))
        v
    }
}

/** Mono de un .pcm int16 estéreo guardado con [escala]. */
fun monoPcm(f: File, escala: Float): (Long) -> Float {
    val sb = mapearPcm(f)
    val k = 0.5f / (escala * 32768f)
    return { i -> (sb.get((2 * i).toInt()) + sb.get((2 * i + 1).toInt())) * k }
}

/** Pasa audio mono de 44,1 kHz a 16 kHz (sinc enventanado). */
fun aMono16k(mono: (Long) -> Float, frames: Long): FloatArray {
    val razon = 16000.0 / 44100.0
    val n = floor(frames * razon).toInt()
    val corte = razon * 0.95
    val medio = ceil(16 / corte).toInt()
    val fases = 256
    val tabla = FloatArray(medio * fases + 2) { i ->
        val u = i.toDouble() / fases
        if (u >= medio) 0f else {
            val x = corte * u
            val s = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
            val w = 0.5 + 0.5 * cos(PI * u / medio)
            (corte * s * w).toFloat()
        }
    }
    val out = FloatArray(n)
    for (j in 0 until n) {
        val t = j / razon
        val i0 = floor(t).toLong()
        var s = 0.0
        var k = i0 - medio + 1
        while (k <= i0 + medio) {
            if (k in 0 until frames) {
                val u = abs(t - k) * fases
                val iu = u.toInt()
                if (iu < tabla.size - 1) {
                    val w = tabla[iu] + (tabla[iu + 1] - tabla[iu]) * (u - iu).toFloat()
                    s += mono(k) * w
                }
            }
            k++
        }
        out[j] = s.toFloat()
    }
    return out
}

/**
 * Máscaras de "quién canta" cada 10 ms: 1 = cantante 1, 0 = cantante 2.
 * [principal] para la voz principal y [fondo] para la segunda voz / coros.
 */
class MascarasVoces(val principal: FloatArray, val fondo: FloatArray) {
    companion object {
        const val POR_SEGUNDO = 100

        fun leer(f: File): MascarasVoces? = try {
            DataInputStream(f.inputStream().buffered()).use { d ->
                val n = d.readInt()
                val p = FloatArray(n) { d.readFloat() }
                val q = FloatArray(n) { d.readFloat() }
                MascarasVoces(p, q)
            }
        } catch (_: Exception) { null }
    }

    fun guardar(f: File) {
        DataOutputStream(f.outputStream().buffered()).use { d ->
            d.writeInt(principal.size)
            principal.forEach { d.writeFloat(it) }
            fondo.forEach { d.writeFloat(it) }
        }
    }

    /** Valor interpolado en el cuadro de audio [frame] (44,1 kHz). */
    fun en(m: FloatArray, frame: Long): Float {
        val x = frame * POR_SEGUNDO / 44100.0
        val i = floor(x).toInt()
        if (i < 0) return m.firstOrNull() ?: 1f
        if (i >= m.size - 1) return m.lastOrNull() ?: 1f
        val f = (x - i).toFloat()
        return m[i] + (m[i + 1] - m[i]) * f
    }
}

/** Huella de voz (WeSpeaker ResNet34) por tramos y agrupación en 2 cantantes. */
class Voces(private val ctx: Context) : AutoCloseable {
    companion object {
        const val VENT = 24000      // 1,5 s a 16 kHz
        const val SALTO = 12000     // 0,75 s
    }

    private val env = OrtEnvironment.getEnvironment()
    private var sesion: OrtSession? = null
    private var mapeado: ByteBuffer? = null

    fun abrir(hilos: Int) {
        if (sesion != null) return
        val opts = OrtSession.SessionOptions()
        opts.setIntraOpNumThreads(hilos)
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        val fd = ctx.assets.openFd("wespeaker_resnet34.onnx")
        val m = fd.createInputStream().channel.use { it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        fd.close()
        mapeado = m
        sesion = env.createSession(m, opts)
    }

    private fun umbral(rms: FloatArray): Float {
        val ord = rms.copyOf().also { it.sort() }
        val p95 = ord[(ord.size * 0.95).toInt().coerceIn(0, ord.size - 1)]
        return max(10f.pow(-50f / 20f), p95 * 10f.pow(-30f / 20f))
    }

    private fun Float.pow(e: Float) = Math.pow(this.toDouble(), e.toDouble()).toFloat()

    /** Huellas normalizadas de las ventanas activas: (inicio en muestras, huella). */
    private fun huellas(x: FloatArray, progreso: (Float) -> Unit): List<Pair<Int, FloatArray>> {
        val ses = sesion ?: error("modelo de voz no cargado")
        val r = rms10ms(x)
        val u = umbral(r)
        val inicios = ArrayList<Int>()
        var i = 0
        while (i + VENT <= x.size) {
            val a = i / 160; val b = min(r.size, (i + VENT) / 160)
            var act = 0
            for (k in a until b) if (r[k] > u) act++
            if (b > a && act * 2 >= b - a) inicios += i
            i += SALTO
        }
        val res = ArrayList<Pair<Int, FloatArray>>()
        val lote = 8
        var k = 0
        while (k < inicios.size) {
            val grupo = inicios.subList(k, min(inicios.size, k + lote))
            val feats = grupo.map { Fbank.calcular(x, it, VENT) }
            val t = feats[0].size
            val buf = ByteBuffer.allocateDirect(grupo.size * t * Fbank.BANDAS * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
            for (f in feats) for (fila in f) buf.put(fila)
            buf.rewind()
            OnnxTensor.createTensor(env, buf, longArrayOf(grupo.size.toLong(), t.toLong(), Fbank.BANDAS.toLong())).use { tin ->
                ses.run(mapOf("feats" to tin)).use { out ->
                    @Suppress("UNCHECKED_CAST")
                    val e = out[0].value as Array<FloatArray>
                    for ((j, ini) in grupo.withIndex()) {
                        var nn = 0.0
                        for (v in e[j]) nn += v * v
                        val inv = (1 / sqrt(nn + 1e-12)).toFloat()
                        res += ini to FloatArray(e[j].size) { e[j][it] * inv }
                    }
                }
            }
            k += lote
            progreso(k.toFloat() / inicios.size)
        }
        return res
    }

    private fun punto(a: FloatArray, b: FloatArray): Float { var s = 0f; for (i in a.indices) s += a[i] * b[i]; return s }

    /** k-means esférico con k=2 arrancando por el par más distinto. */
    private fun dosGrupos(E: List<FloatArray>): Pair<IntArray, Array<FloatArray>> {
        var ma = 0; var mb = 1; var peor = Float.MAX_VALUE
        // Par más distinto (muestreo si hay muchas ventanas)
        val paso = max(1, E.size / 150)
        for (a in E.indices step paso) for (b in a + 1 until E.size step paso) {
            val s = punto(E[a], E[b]); if (s < peor) { peor = s; ma = a; mb = b }
        }
        val C = arrayOf(E[ma].copyOf(), E[mb].copyOf())
        val lab = IntArray(E.size)
        repeat(30) {
            for (i in E.indices) lab[i] = if (punto(E[i], C[0]) >= punto(E[i], C[1])) 0 else 1
            for (g in 0..1) {
                val c = FloatArray(E[0].size); var n = 0
                for (i in E.indices) if (lab[i] == g) { n++; for (d in c.indices) c[d] += E[i][d] }
                if (n > 0) {
                    var nn = 0f; for (v in c) nn += v * v
                    val inv = 1 / sqrt(nn + 1e-12f)
                    for (d in c.indices) c[d] *= inv
                    C[g] = c
                }
            }
        }
        return lab to C
    }

    /** Pasa etiquetas por ventana a una máscara cada 10 ms (1 = grupo [uno]). */
    private fun mascara(n10: Int, inicios: IntArray, lab: IntArray, uno: Int, base: FloatArray?): FloatArray {
        val m = FloatArray(n10) { Float.NaN }
        // Suavizado: mediana de 5 ventanas
        val sv = IntArray(lab.size) { i ->
            var c = 0; var t = 0
            for (j in max(0, i - 2)..min(lab.size - 1, i + 2)) { t++; if (lab[j] == uno) c++ }
            if (c * 2 > t) 1 else 0
        }
        for ((i, ini) in inicios.withIndex()) {
            val c = (ini + VENT / 2) / 160
            for (k in max(0, c - 38) until min(n10, c + 38)) m[k] = sv[i].toFloat()
        }
        // Huecos: lo que diga la otra máscara o el vecino más cercano
        var ultimo = Float.NaN
        for (k in 0 until n10) {
            if (m[k].isNaN()) m[k] = base?.get(k) ?: ultimo else ultimo = m[k]
        }
        var sig = Float.NaN
        for (k in n10 - 1 downTo 0) {
            if (m[k].isNaN()) m[k] = sig else sig = m[k]
        }
        for (k in 0 until n10) if (m[k].isNaN()) m[k] = 1f
        // Fundido de 100 ms
        val s = FloatArray(n10)
        for (k in 0 until n10) {
            var a = 0f; var t = 0
            for (j in max(0, k - 5)..min(n10 - 1, k + 5)) { a += m[j]; t++ }
            s[k] = a / t
        }
        return s
    }

    /**
     * @param principal16 voz principal mono 16 kHz
     * @param fondo16 segunda voz / coros mono 16 kHz
     */
    fun analizar(principal16: FloatArray, fondo16: FloatArray?, progreso: (Float) -> Unit): MascarasVoces {
        val n10 = principal16.size / 160 + 1
        val hp = huellas(principal16) { progreso((if (fondo16 == null) 1f else 0.8f) * it) }
        if (hp.size < 4) return MascarasVoces(FloatArray(n10) { 1f }, FloatArray(n10) { 0f })
        val (lab, C) = dosGrupos(hp.map { it.second })
        // Cantante 1 = el que más canta adelante
        val uno = if (lab.count { it == 0 } >= lab.count { it == 1 }) 0 else 1
        val mp = mascara(n10, IntArray(hp.size) { hp[it].first }, lab, uno, null)
        if (fondo16 == null) return MascarasVoces(mp, mp)
        val hf = huellas(fondo16) { progreso(0.8f + 0.2f * it) }
        val labF = IntArray(hf.size) { if (punto(hf[it].second, C[0]) >= punto(hf[it].second, C[1])) 0 else 1 }
        val mf = mascara(n10, IntArray(hf.size) { hf[it].first }, labF, uno, mp)
        return MascarasVoces(mp, mf)
    }

    override fun close() { sesion?.close(); sesion = null }
}
