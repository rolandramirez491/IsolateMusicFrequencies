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

/** Control "Voz" del MSEB: sube o baja las pistas de voz separadas. */
fun aplicarVozMseb(g: FloatArray, valor: Float) {
    if (valor == 0f) return
    val f = Math.pow(10.0, (MsebInfo.VOZ_DB * valor / 100f) / 20.0).toFloat()
    for (i in intArrayOf(Pistas.VOZ, Pistas.VOZ_A, Pistas.VOZ_B)) g[i] *= f
}

/** Limitador suave: deja pasar todo bajo 0,9 y redondea lo que se pasaría de 1. */
fun limitar(x: Float): Float {
    val a = abs(x)
    if (a <= 0.9f) return x
    val y = 0.9f + 0.1f * tanh((a - 0.9f) / 0.1f)
    return if (x < 0) -y else y
}

/**
 * Suma las pistas de una canción con su ganancia (con rampa entre bloques).
 * Si la voz está separada, las pistas 6/7 (Voz A / Voz B) se arman con la voz principal y los coros:
 * - modo cantantes: A = principal·mP + coros·mF, B = principal·(1−mP) + coros·(1−mF) (máscaras de quién canta)
 * - modo coros: A = principal, B = coros
 * Una instancia por hilo (tiene lectores y búferes propios).
 */
class MotorMezcla(val cancion: Cancion) {
    val frames = cancion.frames
    val k = 1f / (cancion.escala * 32768f)
    private val separadas = cancion.vocesSeparadas
    private val coros = cancion.tieneCoros
    private val lectores: Array<ShortBuffer?> = Array(Pistas.N) { i ->
        val usar = when {
            i == Pistas.VOZ -> !coros
            i >= Pistas.VOZ_A -> coros
            else -> true
        }
        if (usar) mapearPcm(cancion.pista(i)) else null
    }
    private val mascaras: MascarasVoces? = if (separadas) MascarasVoces.leer(cancion.mascaras) else null
    private val tmp = ShortArray(8192 * 2)
    private val ftmp = FloatArray(8192 * 2)
    val gAct = FloatArray(Pistas.N) { 1f }
    var cantantesAct = true

    // Bajo MAX: el bajo y el golpe grave de la batería suben por separado y al resto se le limpian los graves
    private val filtrosPista = Array(Pistas.N) { Biquad2() }
    private var bajoMaxAct = Float.NaN
    private var limpiarAct: Boolean? = null

    private fun configurarBajoMax(db: Float, limpiar: Boolean) {
        if (db == bajoMaxAct && limpiar == limpiarAct) return
        for (s in 0 until Pistas.N) {
            val c = when {
                s == Pistas.BAJO -> Biquad2.coef(1, 120.0, 0.707, db.toDouble(), 44100.0)
                s == Pistas.BATERIA -> Biquad2.coef(1, 70.0, 0.707, 0.6 * db, 44100.0)
                limpiar -> Biquad2.coef(4, 80.0, 0.707, 0.0, 44100.0)
                else -> null
            }
            if (c != null) filtrosPista[s].fijar(c)
            if (bajoMaxAct.isNaN() || (limpiarAct != limpiar)) filtrosPista[s].reiniciar()
        }
        bajoMaxAct = db; limpiarAct = limpiar
    }

    /** Bajo MAX en dB (0 = apagado) y si se limpian los graves de voces e instrumentos. Llamar antes de [mezclar]. */
    var bajoMaxDb = 0f
    var limpiarGraves = false

    /** Nivel RMS de cada pista en el último bloque (antes de su volumen). */
    val nivel = FloatArray(Pistas.N)

    fun fijar(g: FloatArray, cantantes: Boolean) { g.copyInto(gAct); cantantesAct = cantantes }

    /** Mezcla [n] cuadros desde [pos] en [buf] (estéreo intercalado), rampa de gAct a [gObj]. */
    fun mezclar(pos: Long, n: Int, buf: FloatArray, gObj: FloatArray, cantantes: Boolean) {
        buf.fill(0f, 0, n * 2)
        val inicio = (pos * 2).toInt()
        val m = mascaras
        val usarMasc = m != null && cantantes
        val cambioModo = cantantes != cantantesAct
        var rmsP = 0f; var rmsC = 0f; var rmsV = 0f
        for (s in 0 until Pistas.N) {
            val lec = lectores[s] ?: continue
            lec.position(inicio)
            lec.get(tmp, 0, n * 2)
            var suma = 0.0
            for (i in 0 until n * 2) { val v = tmp[i] * k; suma += v * v }
            val rms = sqrt(suma / (n * 2)).toFloat()

            val g0: Float; val g1: Float
            val esVoz = s >= Pistas.VOZ_A || (s == Pistas.VOZ && separadas)
            if (esVoz) {
                // Voz A / Voz B salen de la voz principal (6) y los coros (7), o de la voz completa (3)
                val a0 = gAct[Pistas.VOZ_A]; val b0 = gAct[Pistas.VOZ_B]
                val a1 = gObj[Pistas.VOZ_A]; val b1 = gObj[Pistas.VOZ_B]
                when (s) { Pistas.VOZ_A -> rmsP = rms; Pistas.VOZ_B -> rmsC = rms; else -> rmsV = rms }
                val base = if (s == Pistas.VOZ_B) 0f else 1f
                val arr = when { m == null -> null; s == Pistas.VOZ_B -> m.fondo; else -> m.principal }
                val mod0 = if (cambioModo) cantantesAct else cantantes
                // sin coros separados, "principal y coros" deja toda la voz en A
                val w0 = if (arr != null && (mod0 || !coros)) m!!.en(arr, pos) else base
                val w1 = if (arr != null && (cantantes || !coros)) m!!.en(arr, pos + n) else base
                g0 = a0 * w0 + b0 * (1 - w0)
                g1 = a1 * w1 + b1 * (1 - w1)
            } else {
                nivel[s] = max(rms, nivel[s] * 0.85f)
                g0 = gAct[s]; g1 = gObj[s]
            }
            if (g0 == 0f && g1 == 0f) continue
            val filtrar = when {
                s == Pistas.BAJO || s == Pistas.BATERIA -> bajoMaxDb != 0f
                else -> limpiarGraves
            }
            if (filtrar) {
                configurarBajoMax(bajoMaxDb, limpiarGraves)
                val f = filtrosPista[s]
                for (i in 0 until n) {
                    ftmp[2 * i] = f.proceso(tmp[2 * i].toDouble(), 0).toFloat()
                    ftmp[2 * i + 1] = f.proceso(tmp[2 * i + 1].toDouble(), 1).toFloat()
                }
                for (i in 0 until n) {
                    val g = (g0 + (g1 - g0) * (i + 1) / n) * k
                    buf[2 * i] += ftmp[2 * i] * g
                    buf[2 * i + 1] += ftmp[2 * i + 1] * g
                }
            } else {
                for (i in 0 until n) {
                    val g = (g0 + (g1 - g0) * (i + 1) / n) * k
                    buf[2 * i] += tmp[2 * i] * g
                    buf[2 * i + 1] += tmp[2 * i + 1] * g
                }
            }
        }
        if (separadas) {
            // Nivel de Voz A / Voz B
            val wp = if (m != null && (usarMasc || !coros)) m.en(m.principal, pos) else 1f
            val wf = if (usarMasc) m!!.en(m.fondo, pos) else 0f
            val p2 = rmsP * rmsP + rmsV * rmsV
            val la = sqrt(wp * wp * p2 + wf * wf * rmsC * rmsC)
            val lb = sqrt((1 - wp) * (1 - wp) * p2 + (1 - wf) * (1 - wf) * rmsC * rmsC)
            nivel[Pistas.VOZ_A] = max(la, nivel[Pistas.VOZ_A] * 0.85f)
            nivel[Pistas.VOZ_B] = max(lb, nivel[Pistas.VOZ_B] * 0.85f)
        }
        gObj.copyInto(gAct)
        cantantesAct = cantantes
    }
}

/**
 * Motor de reproducción: mezcla las pistas en tiempo real, pasa la mezcla por el filtro de bandas
 * y la manda a un AudioTrack. Todo cambio se aplica con rampa (sin clics).
 */
class Reproductor(val cancion: Cancion) {
    companion object {
        const val SR = 44100
        const val BLOQUE = 1024
        const val ANALISIS = 4096
    }

    private val motor = MotorMezcla(cancion)
    private val bufOriginal: ShortBuffer = mapearPcm(cancion.original)
    val frames: Long = cancion.frames
    private val k = motor.k

    /** Ganancia lineal de cada pista (0 = apagada). La escribe la UI. */
    val gananciaPista = FloatArray(Pistas.N) { 1f }
    /** Ganancia lineal de cada banda (0 = apagada). */
    val gananciaBanda = FloatArray(Bandas.N) { 1f }
    /** true = se escucha la canción original sin tocar (comparar A/B). */
    @Volatile var original = false
    /** true = Voz A/B por cantante; false = voz principal / coros. */
    @Volatile var cantantes = true
    /** MSEB encendido y sus 10 controles (−100..100). */
    @Volatile var msebOn = true
    val msebValores = FloatArray(MsebInfo.N)
    /** Bajo MAX (dB), limpieza de graves y volumen general (dB) que calcula la IA. */
    @Volatile var bajoMaxDb = 0f
    @Volatile var limpiarGraves = false
    @Volatile var masterDb = 0f

    /** Bucle A-B en cuadros (−1 = sin bucle). */
    @Volatile var bucleA = -1L
    @Volatile var bucleB = -1L
    /** Metrónomo sobre los pulsos detectados (primer pulso fuerte = el "1" del compás). */
    @Volatile var pulsos: LongArray? = null
    @Volatile var primerFuerte = 0
    @Volatile var metronomo = false

    /** Velocidad (0,5–1,5) y tono en semitonos, independientes: el estirador de tiempo de Android (como Moises). */
    fun fijarVelocidadTono(velocidad: Float, semitonos: Int) {
        try {
            track.playbackParams = android.media.PlaybackParams()
                .setSpeed(velocidad).setPitch(Math.pow(2.0, semitonos / 12.0).toFloat())
        } catch (e: Exception) { android.util.Log.w("Reproductor", "velocidad/tono: ${e.message}") }
    }

    private fun clics(buf: FloatArray, n: Int, desde: Long, ps: LongArray) {
        val largo = SR / 20
        var i = java.util.Arrays.binarySearch(ps, desde - largo).let { if (it < 0) -it - 1 else it }
        while (i < ps.size && ps[i] < desde + n) {
            val fuerte = ((i - primerFuerte) % 4 + 4) % 4 == 0
            val f = if (fuerte) 1760.0 else 1320.0
            val amp = if (fuerte) 0.45 else 0.3
            for (j in 0 until n) {
                val t = desde + j - ps[i]
                if (t < 0 || t >= largo) continue
                val v = (amp * Math.sin(2 * Math.PI * f * t / SR) * Math.exp(-t / (SR * 0.012))).toFloat()
                buf[2 * j] += v; buf[2 * j + 1] += v
            }
            i++
        }
    }

    /** Nivel (RMS) de cada pista, para los medidores. */
    val nivel: FloatArray get() = motor.nivel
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
        val gObj = FloatArray(Pistas.N)
        val bObj = FloatArray(Bandas.N)
        var oAct = if (original) 1f else 0f
        motor.fijar(gananciaPista, cantantes)
        val filtro = FiltroBandas(SR.toDouble())
        filtro.fijar(gananciaBanda)
        val mseb = Mseb(SR.toDouble())
        val vMseb = FloatArray(MsebInfo.N)
        var mAct = 1f
        val lectorOriginal = bufOriginal.duplicate()
        var pendiente = 0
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
                mseb.reiniciar()
                pedidoSalto = -1
                if (sonaba) track.play()
                continue
            }

            if (pendiente == 0) {
                val bA = bucleA; val bB = bucleB
                if (bA >= 0 && bB > bA && posLectura >= bB) { pedidoSalto = bA; continue }
                val n = min(BLOQUE.toLong(), frames - posLectura).toInt()
                if (n <= 0) {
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
                gananciaPista.copyInto(gObj)
                val on = msebOn
                if (on) aplicarVozMseb(gObj, msebValores[MsebInfo.VOZ])
                motor.bajoMaxDb = if (on) bajoMaxDb else 0f
                motor.limpiarGraves = on && limpiarGraves
                motor.mezclar(posLectura, n, buf, gObj, cantantes)
                for (b in 0 until Bandas.N) bObj[b] = gananciaBanda[b]
                filtro.procesar(buf, n, bObj)
                if (on) { msebValores.copyInto(vMseb); mseb.procesar(buf, n, vMseb) }
                val mObj = if (on) Math.pow(10.0, masterDb / 20.0).toFloat() else 1f
                if (mObj != 1f || mAct != 1f) {
                    for (i in 0 until n) {
                        val g = mAct + (mObj - mAct) * (i + 1) / n
                        buf[2 * i] *= g; buf[2 * i + 1] *= g
                    }
                }
                mAct = mObj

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
                val ps = pulsos
                if (metronomo && ps != null) clics(buf, n, posLectura, ps)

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
}
