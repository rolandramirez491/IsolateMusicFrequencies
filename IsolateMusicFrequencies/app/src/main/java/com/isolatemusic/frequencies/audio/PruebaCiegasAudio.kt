package com.isolatemusic.frequencies.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Process
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Prueba a ciegas (ABX) con motor propio: el reproductor de Android no abre FLAC de 352,8/384 kHz.
 * Se lee el mismo trozo de las dos canciones con el lector FLAC exacto, se llevan a una frecuencia común
 * (88,2 kHz para la familia de 44,1; 96 kHz para la de 48), se alinean, se igualan en volumen (RMS) y se
 * reproducen con AudioTrack; al cambiar A/B/X se sigue en el mismo punto, con un fundido de 10 ms.
 */
class TrozoAbx(val a: FloatArray, val b: FloatArray, val sr: Int, val frames: Int, val inicioSeg: Double, val desfase: Int) {
    /** Solo lo que cambia (B − A), subido de volumen para oírlo; [subidaDb] dice cuánto. */
    val subidaDb: Float
    val dif: FloatArray
    init {
        val d = FloatArray(a.size) { b[it] - a[it] }
        var sa = 0.0; var sd = 0.0; for (i in a.indices) { sa += a[i] * a[i]; sd += d[i] * d[i] }
        // que la diferencia suene unos 10 dB por debajo de la música, subiéndola como mucho 40 dB
        val g = (sqrt(sa / (sd + 1e-20)) * 0.316).coerceIn(1.0, 100.0).toFloat()
        var pico = 0f; for (i in d.indices) { d[i] *= g; pico = max(pico, abs(d[i])) }
        if (pico > 0.98f) { val k = 0.98f / pico; for (i in d.indices) d[i] *= k }
        dif = d
        subidaDb = (20 * kotlin.math.log10(g.toDouble() * (if (pico > 0.98f) 0.98 / pico else 1.0))).toFloat()
    }
}

object PreparadorAbx {
    /** Lee [segundos] desde [inicioSeg] de un FLAC, a su frecuencia propia (estéreo intercalado). */
    private fun leerTrozo(abrir: () -> java.io.InputStream, inicioSeg: Double, segundos: Double): Pair<FloatArray, Int> {
        abrir().use { ins ->
            val l = LectorFlac(ins.buffered(1 shl 20))
            val sr = l.info.sr
            val esc = 1f / (1 shl (l.info.bits - 1))
            val desde = (inicioSeg * sr).toLong()
            val n = (segundos * sr).toInt()
            val out = FloatArray(n * 2)
            var pos = 0L; var o = 0
            while (o < n) {
                val k = l.siguiente()
                if (k == 0) break
                val ml = l.muestras[0]; val mr = if (l.muestras.size > 1) l.muestras[1] else ml
                for (i in 0 until k) {
                    val p = pos + i
                    if (p >= desde && o < n) { out[2 * o] = ml[i] * esc; out[2 * o + 1] = mr[i] * esc; o++ }
                }
                pos += k
            }
            return Pair(if (o == n) out else out.copyOf(o * 2), sr)
        }
    }

    /** Baja la frecuencia por un factor entero (filtro sinc con ventana de Kaiser, ~90 dB). */
    private fun diezmar(x: FloatArray, factor: Int): FloatArray {
        if (factor == 1) return x
        val porLado = 24 * factor
        val corte = 0.92 / factor            // 2·fc en ciclos por muestra de entrada
        fun i0(v: Double): Double { var s = 1.0; var t = 1.0; var k = 1; while (k < 60) { val q = v / (2.0 * k); t *= q * q; s += t; if (t < 1e-14 * s) break; k++ }; return s }
        val beta = 9.0; val i0b = i0(beta)
        val h = FloatArray(2 * porLado + 1) { j ->
            val t = (j - porLado).toDouble()
            val s = if (t == 0.0) 1.0 else sin(PI * corte * t) / (PI * corte * t)
            val r = t / porLado
            (corte * s * i0(beta * sqrt(max(0.0, 1 - r * r))) / i0b).toFloat()
        }
        val suma = h.sum(); for (j in h.indices) h[j] /= suma
        val nIn = x.size / 2; val nOut = nIn / factor
        val y = FloatArray(nOut * 2)
        for (o in 0 until nOut) {
            val c = o * factor
            var l = 0f; var r = 0f
            for (j in h.indices) {
                val i = c + j - porLado
                if (i < 0 || i >= nIn) continue
                l += h[j] * x[2 * i]; r += h[j] * x[2 * i + 1]
            }
            y[2 * o] = l; y[2 * o + 1] = r
        }
        return y
    }

    private fun aComun(x: FloatArray, sr: Int, comun: Int): FloatArray = when {
        sr == comun -> x
        sr > comun && sr % comun == 0 -> diezmar(x, sr / comun)
        comun > sr && comun % sr == 0 -> {
            val f = comun / sr
            val up = Sobremuestreo(f)
            val y = FloatArray(x.size * f + 256 * f)
            var n = up.procesar(x, x.size / 2, y)
            val cola = FloatArray(128 * f)
            val m = up.vaciar(cola)
            System.arraycopy(cola, 0, y, 2 * n, m * 2); n += m
            y.copyOf(n * 2)
        }
        else -> error("Frecuencias que no encajan: $sr Hz y $comun Hz")
    }

    fun preparar(ctx: Context, a: Uri, b: Uri, inicioSeg: Double, segundos: Double = 40.0): TrozoAbx =
        preparar({ Origenes.abrir(ctx, a) }, { Origenes.abrir(ctx, b) }, inicioSeg, segundos)

    fun preparar(abrirA: () -> java.io.InputStream, abrirB: () -> java.io.InputStream, inicioSeg: Double, segundos: Double = 40.0): TrozoAbx {
        val margen = 0.2
        val (ra, sa) = leerTrozo(abrirA, inicioSeg, segundos + margen)
        val (rb, sb) = leerTrozo(abrirB, inicioSeg, segundos + margen)
        val comun = if (sa % 44100 == 0 || sb % 44100 == 0) 88200 else 96000
        return emparejar(aComun(ra, sa, comun), aComun(rb, sb, comun), comun, segundos, inicioSeg)
    }

    /**
     * Prueba por instrumento: la pista separada [pista] de la canción [c] (44,1 kHz), en sus dos versiones a 88,2 kHz:
     * A = sin MQA (sobremuestreo limpio) y B = con el renderizador MQA real, con el filtro que eligió el estudio
     * (el que trae el MQA original [uriOriginal]). El renderizador es lineal: a cada instrumento le hace exactamente
     * lo mismo que a la canción entera. No se vuelve a separar la desdoblada (la IA metería diferencias propias).
     */
    fun prepararPista(
        ctx: Context, c: com.isolatemusic.frequencies.Cancion, pista: Int, uriOriginal: Uri, inicioSeg: Double, segundos: Double,
    ): TrozoAbx {
        val filtro = (try { Mqa.detectar(Origenes.abrir(ctx, uriOriginal))?.filtroRender } catch (_: Exception) { null } ?: 4) and 15
        val sb = mapearPcm(c.pista(pista)); val k = 1f / (c.escala * 32768f)
        val desde = (inicioSeg * 44100).toLong().coerceIn(0, c.frames - 1)
        val n = min(((segundos + 0.2) * 44100).toLong(), c.frames - desde).toInt()
        val tmp = ShortArray(n * 2); sb.position((desde * 2).toInt()); sb.get(tmp, 0, n * 2)
        val x = FloatArray(n * 2) { tmp[it] * k }
        val ent = IntArray(n * 2) { (x[it] * 8388607f).toInt().coerceIn(-8388608, 8388607) }
        val sal = IntArray(n * 4)
        val h = MqaNativo.renderCrear(2, filtro)
        val m = try { MqaNativo.renderCorrer(h, ent, n, sal) } finally { MqaNativo.renderLiberar(h) }
        val xb = FloatArray(m * 2) { sal[it] / 8388608f }
        return emparejar(aComun(x, 44100, 88200), xb, 88200, segundos, inicioSeg)
    }

    private fun emparejar(xa: FloatArray, xb: FloatArray, comun: Int, segundos: Double, inicioSeg: Double): TrozoAbx {
        // Alinear: el mejor desfase (±40 ms) por correlación sobre 1 s
        val ventana = min(comun, min(xa.size, xb.size) / 2 - 8000).coerceAtLeast(1000)
        var mejor = 0; var mejorC = Double.NEGATIVE_INFINITY
        val maxLag = comun / 25
        for (lag in -maxLag..maxLag step 1) {
            var c = 0.0
            var i = 4000
            while (i < 4000 + ventana) {
                val j = i + lag
                if (j in 0 until xb.size / 2) c += (xa[2 * i] + xa[2 * i + 1]).toDouble() * (xb[2 * j] + xb[2 * j + 1])
                i += 4
            }
            if (c > mejorC) { mejorC = c; mejor = lag }
        }
        // b[j] va con a[i] cuando j = i + desfase
        val ia = max(0, -mejor); val jb = ia + mejor
        val n = min(min(xa.size / 2 - ia, xb.size / 2 - jb), (segundos * comun).toInt())
        val oa = FloatArray(n * 2); val ob = FloatArray(n * 2)
        System.arraycopy(xa, 2 * ia, oa, 0, n * 2)
        System.arraycopy(xb, 2 * jb, ob, 0, n * 2)
        // Mismo volumen (RMS)
        fun rms(v: FloatArray): Double { var s = 0.0; for (q in v) s += q * q; return sqrt(s / v.size) + 1e-12 }
        val g = (rms(oa) / rms(ob)).toFloat()
        for (i in ob.indices) ob[i] *= g
        // sin recortes: misma ganancia a las dos si alguna se pasa de 0,98
        var pico = 0f; for (q in oa) pico = max(pico, abs(q)); for (q in ob) pico = max(pico, abs(q))
        if (pico > 0.98f) { val k = 0.98f / pico; for (i in oa.indices) { oa[i] *= k; ob[i] *= k } }
        return TrozoAbx(oa, ob, comun, n, inicioSeg, mejor)
    }

    /** Duración en segundos de un FLAC (para elegir el trozo). */
    fun duracion(ctx: Context, u: Uri): Double = try {
        val i = LectorFlac.leerInfo(Origenes.abrir(ctx, u)); i.totalMuestras.toDouble() / i.sr
    } catch (_: Exception) { 0.0 }
}

/** Reproduce un [TrozoAbx]: 0 = A, 1 = B, 2 = solo la diferencia; cambia sin perder la posición; al llegar al final se detiene y vuelve al inicio. */
class ReproductorAbx(private val t: TrozoAbx) {
    @Volatile var fuente = -1      // -1 = en pausa
    /** Realce de la diferencia: B se toca como A + realce·(B − A). 1 = la versión de verdad. */
    @Volatile var realce = 1f
    @Volatile private var vivo = true
    @Volatile var posicion = 0
        private set
    private val track: AudioTrack = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(t.sr)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
        .setBufferSizeInBytes(max(AudioTrack.getMinBufferSize(t.sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT), t.sr / 10 * 8))
        .setTransferMode(AudioTrack.MODE_STREAM).build()
    private val hilo = Thread({ bucle() }, "abx").also { it.start() }

    private fun bucle() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
        val bloque = 1024
        val buf = FloatArray(bloque * 2)
        var actual = -1
        val fundido = t.sr / 100
        var resto = 0   // muestras de fundido pendientes
        var previa = -1
        while (vivo) {
            val f = fuente
            if (f < 0) {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) { track.pause(); track.flush() }
                actual = -1
                Thread.sleep(15); continue
            }
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) track.play()
            if (f != actual) { previa = actual; actual = f; resto = if (previa >= 0) fundido else 0 }
            val src = when (actual) { 0 -> t.a; 1 -> t.b; else -> t.dif }
            val ant = when (previa) { 0 -> t.a; 1 -> t.b; else -> t.dif }
            for (i in 0 until bloque) {
                val p = posicion
                var l = src[2 * p]; var r = src[2 * p + 1]
                val k = realce
                if (actual == 1 && k != 1f) {
                    l = (t.a[2 * p] + k * (l - t.a[2 * p])).coerceIn(-1f, 1f)
                    r = (t.a[2 * p + 1] + k * (r - t.a[2 * p + 1])).coerceIn(-1f, 1f)
                }
                if (resto > 0 && previa >= 0) {
                    val w = resto.toFloat() / fundido
                    l = l * (1 - w) + ant[2 * p] * w; r = r * (1 - w) + ant[2 * p + 1] * w
                    resto--
                }
                buf[2 * i] = l; buf[2 * i + 1] = r
                if (p + 1 >= t.frames) { posicion = 0; fuente = -1; for (j in i + 1 until bloque) { buf[2 * j] = 0f; buf[2 * j + 1] = 0f }; break }
                posicion = p + 1
            }
            track.write(buf, 0, buf.size, AudioTrack.WRITE_BLOCKING)
        }
        try { track.pause(); track.flush() } catch (_: Exception) {}
        track.release()
    }

    fun liberar() { vivo = false; fuente = -1; hilo.join(500) }

    /** Vuelve al inicio del trozo (en pausa). */
    fun reiniciar() { fuente = -1; Thread.sleep(30); posicion = 0 }
}
