package com.isolatemusic.frequencies.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process
import com.isolatemusic.frequencies.Cancion
import com.isolatemusic.frequencies.Pistas
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt
import kotlin.math.tanh

/** Abre un .pcm (int16 estéreo intercalado) mapeado en memoria. */
fun mapearPcm(f: File): ShortBuffer {
    RandomAccessFile(f, "r").use { raf ->
        return raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, raf.length())
            .order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    }
}

/** Limitador suave: deja pasar todo bajo 0,9 y redondea lo que se pasaría de 1. */
fun limitar(x: Float): Float {
    val a = abs(x)
    if (a <= 0.9f) return x
    val y = 0.9f + 0.1f * tanh((a - 0.9f) / 0.1f)
    return if (x < 0) -y else y
}

/**
 * Motor de reproducción: mezcla las 6 pistas en tiempo real con su ganancia, pasa la mezcla
 * por el filtro de bandas y la manda a un AudioTrack. Todo cambio se aplica con rampa (sin clics).
 */
class Reproductor(val cancion: Cancion) {
    companion object {
        const val SR = 44100
        const val BLOQUE = 1024
        const val ANALISIS = 4096
    }

    private val pistas: Array<ShortBuffer> = Array(Pistas.N) { mapearPcm(cancion.pista(it)) }
    private val bufOriginal: ShortBuffer = mapearPcm(cancion.original)
    val frames: Long = cancion.frames
    private val k = 1f / (cancion.escala * 32768f)

    /** Ganancia lineal de cada pista (0 = apagada). La escribe la UI. */
    val gananciaPista = FloatArray(Pistas.N) { 1f }
    /** Ganancia lineal de cada banda (0 = apagada). */
    val gananciaBanda = FloatArray(Bandas.N) { 1f }
    /** true = se escucha la canción original sin tocar (comparar A/B). */
    @Volatile var original = false

    /** Nivel (RMS) de cada pista, para los medidores. */
    val nivel = FloatArray(Pistas.N)
    /** Últimas muestras de salida (mono) para el analizador de espectro. */
    val anillo = FloatArray(ANALISIS)
    @Volatile var anilloPos = 0

    @Volatile var reproduciendo = false
        private set
    @Volatile var alTerminar: (() -> Unit)? = null

    private val lock = Object()
    @Volatile private var vivo = true
    @Volatile private var pedidoSalto = -1L
    @Volatile private var posLectura = 0L
    @Volatile private var baseSalto = 0L
    @Volatile private var baseCabeza = 0L

    private val track: AudioTrack
    private val hilo: Thread

    init {
        val minBuf = AudioTrack.getMinBufferSize(SR, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(SR)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf, 4096 * 8))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        hilo = Thread({ bucle() }, "audio-mezcla").also { it.start() }
    }

    private fun cabeza(): Long = track.playbackHeadPosition.toLong() and 0xffffffffL

    /** Cuadro que se está escuchando ahora. */
    fun posicion(): Long {
        val p = pedidoSalto
        if (p >= 0) return p
        return min(frames, baseSalto + (cabeza() - baseCabeza)).coerceAtLeast(0)
    }

    fun reproducir() {
        synchronized(lock) {
            if (posicion() >= frames - 1) pedidoSalto = 0
            reproduciendo = true
            track.play()
            lock.notifyAll()
        }
    }

    fun pausar() {
        synchronized(lock) {
            reproduciendo = false
            track.pause()
        }
    }

    fun saltar(frame: Long) {
        synchronized(lock) {
            pedidoSalto = frame.coerceIn(0, frames - 1)
            lock.notifyAll()
        }
    }

    fun liberar() {
        vivo = false
        synchronized(lock) { lock.notifyAll() }
        hilo.join(500)
        try { track.pause(); track.flush() } catch (_: Exception) {}
        track.release()
    }

    private fun bucle() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val buf = FloatArray(BLOQUE * 2)
        val tmp = ShortArray(BLOQUE * 2)
        val gAct = FloatArray(Pistas.N) { gananciaPista[it] }
        val gObj = FloatArray(Pistas.N)
        val bObj = FloatArray(Bandas.N)
        var oAct = if (original) 1f else 0f
        val filtro = FiltroBandas(SR.toDouble())
        filtro.fijar(gananciaBanda)
        val lectores = Array(Pistas.N) { pistas[it].duplicate() }
        val lectorOriginal = bufOriginal.duplicate()
        var pendiente = 0      // muestras de buf aún sin escribir
        var escritas = 0
        var esperaFin = 0

        while (vivo) {
            synchronized(lock) {
                while (vivo && !reproduciendo && pedidoSalto < 0) lock.wait()
            }
            if (!vivo) break

            val salto = pedidoSalto
            if (salto >= 0) {
                val sonaba = reproduciendo
                track.pause(); track.flush()
                posLectura = salto
                baseSalto = salto
                baseCabeza = cabeza()
                pendiente = 0; escritas = 0
                filtro.reiniciar()
                pedidoSalto = -1
                if (sonaba) track.play()
                continue
            }

            if (pendiente == 0) {
                val n = min(BLOQUE.toLong(), frames - posLectura).toInt()
                if (n <= 0) {
                    // Fin de la canción: esperar a que suene lo que queda en el búfer (máx. 1 s).
                    esperaFin++
                    if (posicion() >= frames - 1 || esperaFin > 100 ||
                        track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        synchronized(lock) { reproduciendo = false; track.pause() }
                        esperaFin = 0
                        alTerminar?.invoke()
                    } else {
                        Thread.sleep(10)
                    }
                    continue
                }
                esperaFin = 0
                mezclar(n, buf, tmp, gAct, gObj, lectores)
                for (b in 0 until Bandas.N) bObj[b] = gananciaBanda[b]
                filtro.procesar(buf, n, bObj)

                // Original (A/B) con fundido
                val oObj = if (original) 1f else 0f
                if (oAct > 0f || oObj > 0f) {
                    lectorOriginal.position((posLectura * 2).toInt())
                    lectorOriginal.get(tmp, 0, n * 2)
                    for (i in 0 until n) {
                        val a = oAct + (oObj - oAct) * (i + 1) / n
                        buf[2 * i] = buf[2 * i] * (1 - a) + tmp[2 * i] * k * a
                        buf[2 * i + 1] = buf[2 * i + 1] * (1 - a) + tmp[2 * i + 1] * k * a
                    }
                }
                oAct = oObj

                var p = anilloPos
                for (i in 0 until n) {
                    val l = limitar(buf[2 * i]); val r = limitar(buf[2 * i + 1])
                    buf[2 * i] = l; buf[2 * i + 1] = r
                    anillo[p] = 0.5f * (l + r)
                    p = (p + 1) and (ANALISIS - 1)
                }
                anilloPos = p
                posLectura += n
                pendiente = n * 2
                escritas = 0
            }

            if (!reproduciendo) continue
            val w = track.write(buf, escritas, pendiente, AudioTrack.WRITE_NON_BLOCKING)
            if (w < 0) { Thread.sleep(10); continue }
            escritas += w; pendiente -= w
            if (pendiente > 0) Thread.sleep(5)
        }
    }

    private fun mezclar(
        n: Int, buf: FloatArray, tmp: ShortArray, gAct: FloatArray, gObj: FloatArray,
        lectores: Array<ShortBuffer>,
    ) {
        buf.fill(0f, 0, n * 2)
        val inicio = (posLectura * 2).toInt()
        for (s in 0 until Pistas.N) {
            val lec = lectores[s]
            lec.position(inicio)
            lec.get(tmp, 0, n * 2)
            var suma = 0.0
            for (i in 0 until n * 2) { val v = tmp[i] * k; suma += v * v }
            val rms = sqrt(suma / (n * 2)).toFloat()
            nivel[s] = max(rms, nivel[s] * 0.85f)

            gObj[s] = gananciaPista[s]
            val g0 = gAct[s]; val g1 = gObj[s]
            if (g0 == 0f && g1 == 0f) continue
            for (i in 0 until n) {
                val g = (g0 + (g1 - g0) * (i + 1) / n) * k
                buf[2 * i] += tmp[2 * i] * g
                buf[2 * i + 1] += tmp[2 * i + 1] * g
            }
            gAct[s] = g1
        }
    }
}
