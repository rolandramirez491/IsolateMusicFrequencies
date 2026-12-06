package com.isolatemusic.frequencies.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.Future
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Decodifica cualquier audio que entienda Android (mp3, flac, m4a, ogg, wav, opus…)
 * a un archivo crudo float32 estéreo intercalado a 44 100 Hz.
 */
object Decodificador {
    const val SR = 44100

    class Resultado(val frames: Long, val pico: Float)
    private class Crudo(val frames: Long, val pico: Float, val sr: Int)

    class Cancelado : Exception("cancelado")

    fun decodificar(
        ctx: Context, uri: Uri, destino: File, temporal: File,
        progreso: (Float) -> Unit, cancelado: () -> Boolean,
    ): Resultado {
        val ex = MediaExtractor()
        try {
            if (uri.scheme == "file") ex.setDataSource(uri.path!!) else ex.setDataSource(ctx, uri, null)
            var pista = -1
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) { pista = i; break }
            }
            require(pista >= 0) { "El archivo no tiene audio" }
            ex.selectTrack(pista)
            val fmt = ex.getTrackFormat(pista)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val d = decodificarPista(ex, pista, mime, temporal, durUs, progreso, cancelado)
            // La frecuencia real es la que entrega el decodificador (AAC-HE puede duplicarla).
            if (d.sr == SR) {
                destino.delete()
                require(temporal.renameTo(destino)) { "No se pudo guardar el audio" }
                return Resultado(d.frames, d.pico)
            }
            progreso(0f)
            val res = remuestrear(temporal, d.frames, d.sr, destino, progreso, cancelado)
            temporal.delete()
            return res
        } finally {
            ex.release()
        }
    }

    /** Resultado de decodificar sin remuestrear: float32 estéreo a la frecuencia original. */
    class Nativo(val frames: Long, val sr: Int)

    /** Decodifica a float32 estéreo intercalado SIN cambiar la frecuencia (para guardar en el formato original). */
    fun decodificarNativo(
        ctx: Context, uri: Uri, destino: File, progreso: (Float) -> Unit, cancelado: () -> Boolean,
    ): Nativo {
        val ex = MediaExtractor()
        try {
            if (uri.scheme == "file") ex.setDataSource(uri.path!!) else ex.setDataSource(ctx, uri, null)
            var pista = -1
            for (i in 0 until ex.trackCount) {
                val mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("audio/")) { pista = i; break }
            }
            require(pista >= 0) { "El archivo no tiene audio" }
            ex.selectTrack(pista)
            val fmt = ex.getTrackFormat(pista)
            val durUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
            val d = decodificarPista(ex, pista, fmt.getString(MediaFormat.KEY_MIME)!!, destino, durUs, progreso, cancelado)
            return Nativo(d.frames, d.sr)
        } finally {
            ex.release()
        }
    }

    private fun crearCodec(ex: MediaExtractor, pista: Int, mime: String, flotante: Boolean): MediaCodec {
        val codec = MediaCodec.createDecoderByType(mime)
        val f = ex.getTrackFormat(pista)
        if (flotante) f.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_FLOAT)
        try {
            codec.configure(f, null, null, 0)
        } catch (e: Exception) {
            codec.release(); throw e
        }
        return codec
    }

    private fun decodificarPista(
        ex: MediaExtractor, pista: Int, mime: String, salida: File, durUs: Long,
        progreso: (Float) -> Unit, cancelado: () -> Boolean,
    ): Crudo {
        // Sin pedir float: algunos decodificadores (OPPO) dicen entregar float y mandan 16 bits.
        val codec = crearCodec(ex, pista, mime, false)
        val raf = RandomAccessFile(salida, "rw")
        raf.setLength(0)
        val canal = raf.channel
        val escritura = ByteBuffer.allocateDirect(1 shl 20).order(ByteOrder.LITTLE_ENDIAN)
        var frames = 0L
        var pico = 0f
        var srFinal = SR
        var codFinal = 0
        var canFinal = 0
        var estereo = FloatArray(0)
        var cortos = ShortArray(0)
        try {
            codec.start()
            val info = MediaCodec.BufferInfo()
            var finEntrada = false
            var finSalida = false
            var canales = 2
            var sr = SR
            var codificacion = AudioFormat.ENCODING_PCM_16BIT
            var formatoLeido = false
            var ultimoAviso = 0L
            while (!finSalida) {
                if (cancelado()) throw Cancelado()
                if (!finEntrada) {
                    val idx = codec.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        val buf = codec.getInputBuffer(idx)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) {
                            codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            finEntrada = true
                        } else {
                            codec.queueInputBuffer(idx, 0, n, ex.sampleTime, 0)
                            ex.advance()
                        }
                    }
                }
                val o = codec.dequeueOutputBuffer(info, 10_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = codec.outputFormat
                    canales = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    codificacion = if (of.containsKey(MediaFormat.KEY_PCM_ENCODING))
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                    formatoLeido = true
                } else if (o >= 0) {
                    if (!formatoLeido) {
                        val of = codec.getOutputFormat(o)
                        canales = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        sr = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        codificacion = if (of.containsKey(MediaFormat.KEY_PCM_ENCODING))
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                        formatoLeido = true
                    }
                    val ob = codec.getOutputBuffer(o)!!
                    ob.position(info.offset); ob.limit(info.offset + info.size)
                    val datos = ob.slice().order(ByteOrder.LITTLE_ENDIAN)
                    val bytesMuestra = when (codificacion) {
                        AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
                        AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
                        AudioFormat.ENCODING_PCM_8BIT -> 1
                        else -> 2
                    }
                    val nFrames = info.size / (bytesMuestra * canales)
                    if (estereo.size < nFrames * 2) estereo = FloatArray(nFrames * 2)
                    if (codificacion == AudioFormat.ENCODING_PCM_16BIT || bytesMuestra == 2) {
                        // Camino rápido (el más común): lectura en bloque.
                        val n = nFrames * canales
                        if (cortos.size < n) cortos = ShortArray(n)
                        datos.asShortBuffer().get(cortos, 0, n)
                        for (f in 0 until nFrames) {
                            val l = cortos[f * canales] / 32768f
                            estereo[2 * f] = l
                            estereo[2 * f + 1] = if (canales > 1) cortos[f * canales + 1] / 32768f else l
                        }
                    } else {
                        for (f in 0 until nFrames) {
                            val base = f * canales * bytesMuestra
                            var l = leerMuestra(datos, base, codificacion)
                            var r = if (canales > 1) leerMuestra(datos, base + bytesMuestra, codificacion) else l
                            if (!l.isFinite()) l = 0f
                            if (!r.isFinite()) r = 0f
                            estereo[2 * f] = l; estereo[2 * f + 1] = r
                        }
                    }
                    for (i in 0 until nFrames * 2) {
                        val a = abs(estereo[i])
                        if (a > pico) pico = a
                    }
                    var hecho = 0
                    while (hecho < nFrames * 2) {
                        if (escritura.remaining() < 8) {
                            escritura.flip(); while (escritura.hasRemaining()) canal.write(escritura); escritura.clear()
                        }
                        val cabe = minOf(escritura.remaining() / 4, nFrames * 2 - hecho)
                        escritura.asFloatBuffer().put(estereo, hecho, cabe)
                        escritura.position(escritura.position() + cabe * 4)
                        hecho += cabe
                    }
                    frames += nFrames
                    codec.releaseOutputBuffer(o, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) finSalida = true
                    val ahora = System.currentTimeMillis()
                    if (durUs > 0 && ahora - ultimoAviso > 200) {
                        ultimoAviso = ahora
                        progreso((info.presentationTimeUs.toFloat() / durUs).coerceIn(0f, 1f))
                    }
                }
            }
            escritura.flip(); while (escritura.hasRemaining()) canal.write(escritura)
            srFinal = sr
            codFinal = codificacion
            canFinal = canales
        } finally {
            try { codec.stop() } catch (_: Exception) {}
            codec.release()
            canal.close(); raf.close()
        }
        require(frames > 0) { "No se pudo decodificar el audio" }
        if (durUs > 0) {
            val esperado = durUs / 1e6 * srFinal
            val razon = frames / esperado
            android.util.Log.i("Decodificador", "cuadros=$frames esperados=${esperado.toLong()} sr=$srFinal " +
                    "codificacion=$codFinal canales=$canFinal")
            require(razon in 0.9..1.1) { "El decodificador entregó un formato inesperado (${"%.2f".format(razon)}x)" }
        }
        return Crudo(frames, pico, srFinal)
    }

    private fun leerMuestra(b: ByteBuffer, pos: Int, cod: Int): Float = when (cod) {
        AudioFormat.ENCODING_PCM_FLOAT -> b.getFloat(pos)
        AudioFormat.ENCODING_PCM_32BIT -> b.getInt(pos) / 2147483648f
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
            val v = (b.get(pos).toInt() and 0xff) or ((b.get(pos + 1).toInt() and 0xff) shl 8) or
                (b.get(pos + 2).toInt() shl 16)
            v / 8388608f
        }
        AudioFormat.ENCODING_PCM_8BIT -> ((b.get(pos).toInt() and 0xff) - 128) / 128f
        else -> b.getShort(pos) / 32768f
    }

    // ------------------------------------------------------------------
    // Remuestreo con sinc enventanado (Kaiser), calidad alta.
    // ------------------------------------------------------------------
    private fun besselI0(x: Double): Double {
        var suma = 1.0; var termino = 1.0; var k = 1
        while (k < 60) {
            val t = x / (2.0 * k)
            termino *= t * t
            suma += termino
            if (termino < 1e-12 * suma) break
            k++
        }
        return suma
    }

    fun remuestrear(
        entrada: File, framesEntrada: Long, srEntrada: Int, salida: File,
        progreso: (Float) -> Unit, cancelado: () -> Boolean, srSalida: Int = SR,
    ): Resultado {
        val razon = srSalida.toDouble() / srEntrada
        val framesSalida = floor(framesEntrada * razon).toLong()
        val corte = min(1.0, razon) * 0.96
        val ceros = 24.0
        val medio = ceil(ceros / corte).toInt()
        val fases = 512
        val beta = 8.6
        val i0b = besselI0(beta)
        val tabla = FloatArray(medio * fases + 2)
        for (i in tabla.indices) {
            val u = i.toDouble() / fases
            if (u >= medio) { tabla[i] = 0f; continue }
            val x = corte * u
            val sinc = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
            val r = u / medio
            val w = besselI0(beta * sqrt(1 - r * r)) / i0b
            tabla[i] = (corte * sinc * w).toFloat()
        }

        val rafIn = RandomAccessFile(entrada, "r")
        val fb = rafIn.channel.map(FileChannel.MapMode.READ_ONLY, 0, rafIn.length())
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val rafOut = RandomAccessFile(salida, "rw")
        rafOut.setLength(framesSalida * 8)
        val canalOut = rafOut.channel

        val hilos = Runtime.getRuntime().availableProcessors().coerceIn(1, 8)
        val bloque = 1 shl 16
        val nBloques = ((framesSalida + bloque - 1) / bloque).toInt()
        val hechos = java.util.concurrent.atomic.AtomicInteger(0)
        val picoGlobal = FloatArray(nBloques)
        val pool = Executors.newFixedThreadPool(hilos)
        try {
            val tareas = ArrayList<Future<*>>()
            for (b in 0 until nBloques) {
                tareas += pool.submit {
                    if (cancelado()) return@submit
                    val ini = b.toLong() * bloque
                    val fin = min(framesSalida, ini + bloque)
                    val n = (fin - ini).toInt()
                    val buf = ByteBuffer.allocate(n * 8).order(ByteOrder.LITTLE_ENDIAN)
                    var pico = 0f
                    for (j in 0 until n) {
                        val t = (ini + j) / razon
                        val i0 = floor(t).toLong()
                        var sl = 0.0; var sr = 0.0
                        var k = i0 - medio + 1
                        val kFin = i0 + medio
                        while (k <= kFin) {
                            if (k in 0 until framesEntrada) {
                                val u = abs(t - k) * fases
                                val iu = u.toInt()
                                if (iu < tabla.size - 1) {
                                    val fr = (u - iu).toFloat()
                                    val w = tabla[iu] + (tabla[iu + 1] - tabla[iu]) * fr
                                    val p = (k * 2).toInt()
                                    sl += fb.get(p) * w
                                    sr += fb.get(p + 1) * w
                                }
                            }
                            k++
                        }
                        val l = sl.toFloat(); val r = sr.toFloat()
                        buf.putFloat(l); buf.putFloat(r)
                        if (abs(l) > pico) pico = abs(l)
                        if (abs(r) > pico) pico = abs(r)
                    }
                    picoGlobal[b] = pico
                    buf.flip()
                    var pos = ini * 8
                    while (buf.hasRemaining()) pos += canalOut.write(buf, pos)
                    progreso(hechos.incrementAndGet().toFloat() / nBloques)
                }
            }
            for (t in tareas) t.get()
        } finally {
            pool.shutdown()
            canalOut.close(); rafOut.close(); rafIn.close()
        }
        if (cancelado()) throw Cancelado()
        return Resultado(framesSalida, picoGlobal.maxOrNull() ?: 0f)
    }
}
