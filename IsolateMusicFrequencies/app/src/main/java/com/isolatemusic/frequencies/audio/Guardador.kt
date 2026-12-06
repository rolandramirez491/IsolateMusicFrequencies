package com.isolatemusic.frequencies.audio

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.provider.MediaStore
import android.util.Log
import com.isolatemusic.frequencies.Cancion
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import kotlin.math.min
import kotlin.math.roundToLong

/** De dónde salió la canción y en qué formato estaba (para guardar el resultado igual). */
data class Origen(
    val uri: String, val formato: String, val mime: String, val sr: Int, val bits: Int, val canales: Int, val kbps: Int,
    /** Frecuencia original que declara el MQA (0 = no es MQA). */
    val mqaOriginal: Int = 0,
) {
    val esMqa: Boolean get() = mqaOriginal > 0
    /** MQA: se guarda como lo entrega un DAC MQA, 24 bits a 8× (352,8 kHz desde 44,1; 384 kHz desde 48). */
    val srGuardado: Int get() = if (esMqa && sr <= 48000) sr * 8 else sr

    fun json(): JSONObject = JSONObject().put("uri", uri).put("formato", formato).put("mime", mime)
        .put("sr", sr).put("bits", bits).put("canales", canales).put("kbps", kbps).put("mqa", mqaOriginal)

    val texto: String get() = when {
        esMqa -> "MQA $bits bits / ${khz(sr)} kHz (máster de ${khz(mqaOriginal)} kHz) → FLAC 24 bits / ${khz(srGuardado)} kHz"
        else -> textoNormal
    }

    private val textoNormal: String get() = when (formato) {
        "flac" -> "FLAC $bits bits / ${khz(sr)} kHz"
        "wav" -> "WAV $bits bits / ${khz(sr)} kHz"
        "m4a" -> "M4A (AAC ${if (kbps > 0) "$kbps kbps" else ""}) / ${khz(sr)} kHz"
        "mp3" -> "MP3 → FLAC 16 bits / ${khz(sr)} kHz"
        else -> "FLAC 16 bits / ${khz(sr)} kHz"
    }

    companion object {
        fun khz(sr: Int) = if (sr % 1000 == 0) "${sr / 1000}" else "%.1f".format(sr / 1000.0)
        fun de(j: JSONObject?): Origen? = j?.let {
            try {
                Origen(it.getString("uri"), it.getString("formato"), it.optString("mime"), it.getInt("sr"),
                    it.getInt("bits"), it.getInt("canales"), it.optInt("kbps"), it.optInt("mqa"))
            } catch (_: Exception) { null }
        }
    }
}

object Origenes {
    private const val TAG = "Origenes"

    fun abrir(ctx: Context, uri: Uri): InputStream =
        if (uri.scheme == "file") File(uri.path!!).inputStream() else ctx.contentResolver.openInputStream(uri)!!

    fun legible(ctx: Context, uri: Uri): Boolean = try { abrir(ctx, uri).use { it.read() >= 0 } } catch (_: Exception) { false }

    /** Mira el archivo original: formato, frecuencia, bits y canales. */
    fun sondear(ctx: Context, uri: Uri): Origen? {
        // FLAC por su firma (algunos teléfonos, como el OPPO, dicen "audio/raw" para un FLAC)
        try {
            val inf = LectorFlac.leerInfo(abrir(ctx, uri))
            val mqa = try { Mqa.detectar(abrir(ctx, uri)) } catch (e: Exception) { Log.w(TAG, "MQA", e); null }
            if (mqa != null) Log.i(TAG, "MQA: original ${mqa.frecuenciaOriginal} Hz, portadora ${mqa.portadora} Hz")
            return Origen(uri.toString(), "flac", MediaFormat.MIMETYPE_AUDIO_FLAC, inf.sr, inf.bits, inf.canales.coerceIn(1, 2), 0,
                mqa?.let { if (it.frecuenciaOriginal > 0) it.frecuenciaOriginal else inf.sr } ?: 0)
        } catch (_: Exception) {}
        val ex = MediaExtractor()
        try {
            if (uri.scheme == "file") ex.setDataSource(uri.path!!) else ex.setDataSource(ctx, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME) ?: continue
                if (!mime.startsWith("audio/")) continue
                var sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                var canales = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                val kbps = if (f.containsKey(MediaFormat.KEY_BIT_RATE)) f.getInteger(MediaFormat.KEY_BIT_RATE) / 1000 else 0
                var bits = 16
                val formato = when (mime) {
                    MediaFormat.MIMETYPE_AUDIO_FLAC -> "flac"
                    MediaFormat.MIMETYPE_AUDIO_AAC -> "m4a"
                    MediaFormat.MIMETYPE_AUDIO_MPEG -> "mp3"
                    MediaFormat.MIMETYPE_AUDIO_RAW -> "wav"
                    else -> "otro"
                }
                if (formato == "flac") try {
                    val inf = LectorFlac.leerInfo(abrir(ctx, uri))
                    bits = inf.bits; sr = inf.sr; canales = inf.canales
                } catch (e: Exception) { Log.w(TAG, "STREAMINFO", e) }
                if (formato == "wav") bits = bitsWav(ctx, uri) ?: 16
                return Origen(uri.toString(), formato, mime, sr, bits, canales.coerceIn(1, 2), kbps)
            }
        } catch (e: Exception) {
            Log.w(TAG, "sondear $uri", e)
        } finally {
            ex.release()
        }
        return null
    }

    private fun bitsWav(ctx: Context, uri: Uri): Int? = try {
        abrir(ctx, uri).use { ins ->
            val h = ByteArray(4096); val n = ins.read(h)
            val b = ByteBuffer.wrap(h, 0, n).order(ByteOrder.LITTLE_ENDIAN)
            var p = 12; var r: Int? = null
            while (p + 8 <= n) {
                val id = String(h, p, 4, Charsets.ISO_8859_1); val largo = b.getInt(p + 4)
                if (id == "fmt ") { r = b.getShort(p + 8 + 14).toInt(); break }
                p += 8 + largo + (largo and 1)
            }
            r
        }
    } catch (_: Exception) { null }

    /** Para canciones separadas antes de guardar el origen: busca el archivo por su nombre en la música del teléfono. */
    fun buscarPorNombre(ctx: Context, titulo: String): Uri? = try {
        // El título de la app puede ser el nombre del archivo, el título de la etiqueta o "artista - título"
        val col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val t = titulo.trim().lowercase()
        var porArchivo: Uri? = null; var porEtiqueta: Uri? = null
        ctx.contentResolver.query(col, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.TITLE, MediaStore.Audio.Media.ARTIST), null, null, null)?.use { c ->
            while (c.moveToNext() && porArchivo == null) {
                val u = android.content.ContentUris.withAppendedId(col, c.getLong(0))
                val archivo = (c.getString(1) ?: "").substringBeforeLast('.').trim().lowercase()
                val tit = (c.getString(2) ?: "").trim().lowercase()
                val art = (c.getString(3) ?: "").trim().lowercase()
                if (archivo == t) porArchivo = u
                else if (porEtiqueta == null && (tit == t || "$art - $tit" == t)) porEtiqueta = u
            }
        }
        porArchivo ?: porEtiqueta
    } catch (e: Exception) { Log.w(TAG, "buscar $titulo", e); null }
}

/**
 * "Guardar canción con MSEB": la canción entera con lo que se está escuchando (pistas, bandas, MSEB, Bajo MAX y
 * volumen general) en el MISMO formato que el original:
 * - FLAC → FLAC con los mismos bits y frecuencia, etiquetas y carátula copiadas;
 * - WAV → WAV igual; M4A → M4A (AAC); MP3 y otros → FLAC 16 bits (Android no codifica MP3), con etiquetas y carátula.
 * Para no perder resolución se parte del ARCHIVO ORIGINAL (decodificado exacto) y solo se le suma la diferencia que
 * hacen las pistas (calculada a 44,1 kHz y llevada a la frecuencia original). Si las pistas están intactas, la
 * diferencia es cero y la canción conserva toda su resolución.
 */
object Guardador {
    private const val TAG = "Guardador"

    class Ajustes(
        val gPistas: FloatArray, val gBandas: FloatArray, val cantantes: Boolean,
        val mseb: FloatArray?, val extra: ExtraMseb,
    )

    fun guardar(ctx: Context, c: Cancion, uri: Uri?, origen: Origen?, a: Ajustes, progreso: (Float) -> Unit): String {
        val tmp = File(ctx.cacheDir, "guardar").also { it.deleteRecursively(); it.mkdirs() }
        try {
            return guardarEn(ctx, tmp, c, uri, origen, a, progreso)
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun guardarEn(ctx: Context, tmp: File, c: Cancion, uri: Uri?, origen: Origen?, a: Ajustes, progreso: (Float) -> Unit): String {
        val conMseb = a.mseb != null
        val g = a.gPistas.copyOf()
        if (conMseb) aplicarVozMseb(g, a.mseb!![MsebInfo.VOZ])
        val bajoMax = if (conMseb) a.extra.bajoMaxDb else 0f
        val limpiar = conMseb && a.extra.limpiar
        val intactas = g.all { it == 1f } && bajoMax == 0f && !limpiar

        // 1) Fuente a la frecuencia original
        val fuente: Fuente = when {
            uri == null || origen == null -> FuentePcm(c)
            origen.formato == "flac" -> try { FuenteFlac(Origenes.abrir(ctx, uri)) } catch (e: Exception) {
                Log.w(TAG, "FLAC propio no pudo, uso el de Android", e)
                FuenteF32.decodificar(ctx, uri, tmp) { progreso(0.25f * it) }
            }
            else -> FuenteF32.decodificar(ctx, uri, tmp) { progreso(0.25f * it) }
        }
        val sr = fuente.sr
        // MQA: 24 bits a 8× la frecuencia, como lo entrega un DAC/renderer MQA
        val srSalida = if (origen?.esMqa == true && origen.formato == "flac" && sr <= 48000) sr * 8 else sr
        Log.i(TAG, "fuente ${fuente.javaClass.simpleName} $sr Hz ${fuente.bits} bits, intactas=$intactas")

        // 2) Diferencia que hacen las pistas (a 44,1 kHz → frecuencia original)
        var delta: FloatBuffer? = null
        var deltaFrames = 0L
        var rafDelta: RandomAccessFile? = null
        if (!intactas) {
            val d44 = File(tmp, "d44.f32")
            diferencia(c, g, a.cantantes, bajoMax, limpiar, d44) { progreso(0.25f + 0.1f * it) }
            val dNat = if (sr == 44100) d44 else File(tmp, "dnat.f32").also { out ->
                Decodificador.remuestrear(d44, c.frames, 44100, out, { progreso(0.35f + 0.15f * it) }, { false }, sr)
                d44.delete()
            }
            rafDelta = RandomAccessFile(dNat, "r")
            deltaFrames = rafDelta.length() / 8
            delta = rafDelta.channel.map(FileChannel.MapMode.READ_ONLY, 0, rafDelta.length())
                .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        }

        // 3) Salida en el mismo formato
        val formato = origen?.formato ?: "flac"
        val canalesSalida = (origen?.canales ?: 2).coerceIn(1, 2)
        val archivo: File
        var salida: Salida
        val ext: String; val mimeSalida: String
        when (formato) {
            "m4a" -> {
                archivo = File(tmp, "salida.m4a")
                val s: Salida? = try { SalidaAac(archivo, sr, canalesSalida, (origen?.kbps ?: 0).let { if (it in 96..512) it else 256 }) }
                catch (e: Exception) { Log.w(TAG, "AAC a $sr Hz no se pudo", e); null }
                if (s != null) { salida = s; ext = "m4a"; mimeSalida = "audio/mp4" }
                else { salida = SalidaFlac(File(tmp, "salida.flac"), sr, canalesSalida, 16, emptyList()); ext = "flac"; mimeSalida = "audio/flac" }
            }
            "wav" -> {
                archivo = File(tmp, "salida.wav")
                salida = SalidaWav(archivo, sr, canalesSalida, if ((origen?.bits ?: 16) >= 24) 24 else 16)
                ext = "wav"; mimeSalida = "audio/wav"
            }
            else -> {
                archivo = File(tmp, "salida.flac")
                val bits = if (origen?.esMqa == true) 24 else if (formato == "flac") (origen?.bits ?: fuente.bits).coerceIn(8, 24) else 16
                val metas = when {
                    fuente is FuenteFlac -> fuente.lector.info.bloques
                    uri != null -> metadatosDe(ctx, uri)
                    else -> emptyList()
                }
                salida = SalidaFlac(archivo, srSalida, canalesSalida, bits, metas)
                ext = "flac"; mimeSalida = "audio/flac"
            }
        }
        val archivoFinal = if (salida is SalidaFlac) salida.archivo else archivo

        // 4) Procesar: original + diferencia → bandas → MSEB → volumen general → limitador → (8× si es MQA) → salida
        val up = if (srSalida != sr) Sobremuestreo(srSalida / sr) else null
        var bufUp = FloatArray(0)
        val espOrig = Espectro(sr, 8192, fuente.framesAprox)
        val espSal = Espectro(srSalida, 8192 * (srSalida / sr), fuente.framesAprox * (srSalida / sr))
        val filtro = if (a.gBandas.all { it == 1f }) null else FiltroBandas(sr.toDouble()).also { it.fijar(a.gBandas) }
        val mseb = if (conMseb) Mseb(sr.toDouble()) else null
        val master = if (conMseb) Math.pow(10.0, a.extra.masterDb / 20.0).toFloat() else 1f
        val base = if (intactas) 0.25f else 0.5f
        try {
            var pos = 0L
            val total = fuente.framesAprox.coerceAtLeast(1)
            while (true) {
                val n = fuente.leer()
                if (n <= 0) break
                val x = fuente.buf
                espOrig.agregar(x, n)
                if (delta != null) {
                    val hasta = min(n.toLong(), deltaFrames - pos).toInt()
                    if (hasta > 0) {
                        delta.position((pos * 2).toInt())
                        for (i in 0 until hasta * 2) x[i] += delta.get()
                    }
                }
                filtro?.procesar(x, n, a.gBandas)
                mseb?.procesar(x, n, a.mseb!!)
                for (i in 0 until n * 2) x[i] = limitar(x[i] * master)
                if (up != null) {
                    if (bufUp.size < n * 2 * up.factor) bufUp = FloatArray(n * 2 * up.factor)
                    val m = up.procesar(x, n, bufUp)
                    for (i in 0 until m * 2) bufUp[i] = limitar(bufUp[i])
                    espSal.agregar(bufUp, m); salida.escribir(bufUp, m)
                } else { espSal.agregar(x, n); salida.escribir(x, n) }
                pos += n
                progreso(base + (1 - base) * 0.97f * min(1f, pos.toFloat() / total))
            }
            if (up != null) {
                val m = up.vaciar(bufUp)
                for (i in 0 until m * 2) bufUp[i] = limitar(bufUp[i])
                salida.escribir(bufUp, m)
            }
            salida.cerrar()
            // Espectros para comparar (pantalla "Espectro MQA vs sin MQA")
            try {
                val nomOrig = if (origen?.esMqa == true) "MQA original (${Origen.khz(sr)} kHz)" else "Original (${Origen.khz(sr)} kHz)"
                val nomSal = "Guardada ${if (origen?.esMqa == true) "sin MQA " else ""}(${Origen.khz(srSalida)} kHz / ${if (salida is SalidaFlac && origen?.esMqa == true) 24 else origen?.bits ?: 16} bits)"
                Espectro.archivo(c.carpeta).writeText(org.json.JSONObject()
                    .put("original", espOrig.json(nomOrig)).put("guardada", espSal.json(nomSal))
                    .put("mqa", origen?.mqaOriginal ?: 0).put("fecha", System.currentTimeMillis()).toString())
            } catch (e: Exception) { Log.w(TAG, "espectros", e) }
        } finally {
            fuente.cerrar()
            rafDelta?.close()
        }
        val nombre = "${c.titulo} (MSEB)"
        val ruta = Exportador.publicar(ctx, nombre, ext, mimeSalida, archivoFinal)
        progreso(1f)
        return ruta
    }

    /** (mezcla de las pistas − original) a 44,1 kHz, float32 estéreo. */
    private fun diferencia(
        c: Cancion, g: FloatArray, cantantes: Boolean, bajoMax: Float, limpiar: Boolean, salida: File, progreso: (Float) -> Unit,
    ) {
        val motor = MotorMezcla(c)
        motor.fijar(g, cantantes)
        motor.bajoMaxDb = bajoMax; motor.limpiarGraves = limpiar
        val orig = mapearPcm(c.original)
        val B = 8192
        val buf = FloatArray(B * 2); val tmp = ShortArray(B * 2)
        val esc = ByteBuffer.allocateDirect(B * 8).order(ByteOrder.LITTLE_ENDIAN)
        RandomAccessFile(salida, "rw").use { raf ->
            raf.setLength(0)
            var pos = 0L
            while (pos < c.frames) {
                val n = min(B.toLong(), c.frames - pos).toInt()
                motor.mezclar(pos, n, buf, g, cantantes)
                orig.position((pos * 2).toInt()); orig.get(tmp, 0, n * 2)
                esc.clear()
                for (i in 0 until n * 2) esc.putFloat(buf[i] - tmp[i] * motor.k)
                esc.flip(); while (esc.hasRemaining()) raf.channel.write(esc)
                pos += n
                progreso(pos.toFloat() / c.frames)
            }
        }
    }

    /** Etiquetas y carátula de un archivo que no es FLAC (MP3, M4A…) como bloques FLAC. */
    fun metadatosDe(ctx: Context, uri: Uri): List<BloqueMeta> {
        val r = MediaMetadataRetriever()
        try {
            if (uri.scheme == "file") r.setDataSource(uri.path) else r.setDataSource(ctx, uri)
            val campos = listOf(
                "TITLE" to MediaMetadataRetriever.METADATA_KEY_TITLE, "ARTIST" to MediaMetadataRetriever.METADATA_KEY_ARTIST,
                "ALBUM" to MediaMetadataRetriever.METADATA_KEY_ALBUM, "ALBUMARTIST" to MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
                "DATE" to MediaMetadataRetriever.METADATA_KEY_YEAR, "GENRE" to MediaMetadataRetriever.METADATA_KEY_GENRE,
                "TRACKNUMBER" to MediaMetadataRetriever.METADATA_KEY_CD_TRACK_NUMBER,
                "COMPOSER" to MediaMetadataRetriever.METADATA_KEY_COMPOSER,
            )
            val comentarios = campos.mapNotNull { (k, id) -> r.extractMetadata(id)?.takeIf { it.isNotBlank() }?.let { "$k=$it" } }
            val res = ArrayList<BloqueMeta>()
            if (comentarios.isNotEmpty()) {
                val vendor = "Isolate Music Frequencies".toByteArray()
                val partes = comentarios.map { it.toByteArray(Charsets.UTF_8) }
                val b = ByteBuffer.allocate(8 + vendor.size + partes.sumOf { 4 + it.size }).order(ByteOrder.LITTLE_ENDIAN)
                b.putInt(vendor.size); b.put(vendor); b.putInt(partes.size)
                for (p in partes) { b.putInt(p.size); b.put(p) }
                res += BloqueMeta(InfoFlac.VORBIS_COMMENT, b.array())
            }
            r.embeddedPicture?.let { img ->
                val mime = (if (img.size > 3 && img[0] == 0x89.toByte() && img[1] == 'P'.code.toByte()) "image/png" else "image/jpeg").toByteArray()
                val b = ByteBuffer.allocate(32 + mime.size + img.size).order(ByteOrder.BIG_ENDIAN)
                b.putInt(3); b.putInt(mime.size); b.put(mime); b.putInt(0)
                b.putInt(0); b.putInt(0); b.putInt(0); b.putInt(0)
                b.putInt(img.size); b.put(img)
                if (img.size < (1 shl 24) - 64) res += BloqueMeta(InfoFlac.PICTURE, b.array())
            }
            return res
        } catch (e: Exception) {
            Log.w(TAG, "metadatos", e); return emptyList()
        } finally {
            r.release()
        }
    }

    // ------------------------------------------------------------------
    // Fuentes: entregan float estéreo intercalado a la frecuencia original
    // ------------------------------------------------------------------

    private abstract class Fuente {
        abstract val sr: Int
        abstract val bits: Int
        abstract val framesAprox: Long
        var buf = FloatArray(8192 * 2)
        /** Llena [buf] y devuelve cuántos cuadros (0 = fin). */
        abstract fun leer(): Int
        open fun cerrar() {}
    }

    /** FLAC leído exacto con el lector propio (conserva los 24 bits). */
    private class FuenteFlac(val ins: InputStream) : Fuente() {
        val lector = LectorFlac(ins.buffered(1 shl 20))
        override val sr = lector.info.sr
        override val bits = lector.info.bits
        override val framesAprox = lector.info.totalMuestras
        private val esc = 1f / (1 shl (bits - 1))
        override fun leer(): Int {
            val n = lector.siguiente()
            if (n == 0) return 0
            if (buf.size < n * 2) buf = FloatArray(n * 2)
            val m = lector.muestras
            val l = m[0]; val r = if (m.size > 1) m[1] else m[0]
            for (i in 0 until n) { buf[2 * i] = l[i] * esc; buf[2 * i + 1] = r[i] * esc }
            return n
        }
        override fun cerrar() { ins.close() }
    }

    /** Decodificado por Android a un float32 temporal (MP3, M4A, WAV, OGG…). */
    private class FuenteF32(val raf: RandomAccessFile, override val framesAprox: Long, override val sr: Int) : Fuente() {
        override val bits = 16
        private val fb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, framesAprox * 8).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        private var pos = 0L
        override fun leer(): Int {
            val n = min(8192L, framesAprox - pos).toInt()
            if (n <= 0) return 0
            fb.position((pos * 2).toInt()); fb.get(buf, 0, n * 2)
            pos += n
            return n
        }
        override fun cerrar() { raf.close() }

        companion object {
            fun decodificar(ctx: Context, uri: Uri, tmp: File, progreso: (Float) -> Unit): FuenteF32 {
                val f = File(tmp, "nativo.f32")
                val d = Decodificador.decodificarNativo(ctx, uri, f, progreso) { false }
                return FuenteF32(RandomAccessFile(f, "r"), d.frames, d.sr)
            }
        }
    }

    /** Sin el archivo original: se parte de la copia de 44,1 kHz / 16 bits que guardó la app. */
    private class FuentePcm(c: Cancion) : Fuente() {
        override val sr = 44100
        override val bits = 16
        override val framesAprox = c.frames
        private val sb = mapearPcm(c.original)
        private val k = 1f / (c.escala * 32768f)
        private val tmp = ShortArray(8192 * 2)
        private var pos = 0L
        override fun leer(): Int {
            val n = min(8192L, framesAprox - pos).toInt()
            if (n <= 0) return 0
            sb.position((pos * 2).toInt()); sb.get(tmp, 0, n * 2)
            for (i in 0 until n * 2) buf[i] = tmp[i] * k
            pos += n
            return n
        }
    }

    // ------------------------------------------------------------------
    // Salidas
    // ------------------------------------------------------------------

    private abstract class Salida {
        abstract fun escribir(x: FloatArray, n: Int)
        abstract fun cerrar()
    }

    /** Dither TPDF de ±1 LSB (xorshift, rápido). */
    private class Dither {
        private var s = 0x2545F4914F6CDD1DL
        private fun u(): Float { s = s xor (s shl 13); s = s xor (s ushr 7); s = s xor (s shl 17); return ((s ushr 40).toInt() and 0xffffff) / 16777216f }
        fun tpdf(): Float = u() - u()
    }

    private fun cuantizar(v: Float, escala: Float, d: Dither): Int {
        val max = escala.toLong() - 1
        return (v * escala + d.tpdf()).roundToLong().coerceIn(-max - 1, max).toInt()
    }

    private class SalidaFlac(val archivo: File, sr: Int, val canales: Int, bits: Int, metas: List<BloqueMeta>) : Salida() {
        private val w = EscritorFlac(archivo, sr, canales, bits, metas)
        private val escala = (1L shl (bits - 1)).toFloat()
        private val d = Dither()
        private var m = Array(canales) { IntArray(8192) }
        override fun escribir(x: FloatArray, n: Int) {
            if (m[0].size < n) m = Array(canales) { IntArray(n) }
            if (canales == 2) for (i in 0 until n) {
                m[0][i] = cuantizar(x[2 * i], escala, d); m[1][i] = cuantizar(x[2 * i + 1], escala, d)
            } else for (i in 0 until n) m[0][i] = cuantizar(0.5f * (x[2 * i] + x[2 * i + 1]), escala, d)
            w.escribir(m, n)
        }
        override fun cerrar() = w.close()
    }

    private class SalidaWav(val archivo: File, val sr: Int, val canales: Int, val bits: Int) : Salida() {
        private val raf = RandomAccessFile(archivo, "rw").also { it.setLength(0); it.write(ByteArray(44)) }
        private val os = BufferedOutputStream(FileOutputStream(raf.fd), 1 shl 20)
        private val escala = (1L shl (bits - 1)).toFloat()
        private val d = Dither()
        private var datos = 0L
        private val bm = bits / 8
        private var b = ByteArray(8192 * 2 * bm)
        override fun escribir(x: FloatArray, n: Int) {
            if (b.size < n * canales * bm) b = ByteArray(n * canales * bm)
            var k = 0
            for (i in 0 until n) for (c in 0 until canales) {
                val v = if (canales == 2) x[2 * i + c] else 0.5f * (x[2 * i] + x[2 * i + 1])
                var q = cuantizar(v, escala, d)
                for (j in 0 until bm) { b[k++] = q.toByte(); q = q shr 8 }
            }
            os.write(b, 0, k); datos += k
        }
        override fun cerrar() {
            os.flush()
            val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            h.put("RIFF".toByteArray()); h.putInt((36 + datos).toInt()); h.put("WAVE".toByteArray()); h.put("fmt ".toByteArray())
            h.putInt(16); h.putShort(1); h.putShort(canales.toShort()); h.putInt(sr); h.putInt(sr * canales * bm)
            h.putShort((canales * bm).toShort()); h.putShort(bits.toShort()); h.put("data".toByteArray()); h.putInt(datos.toInt())
            raf.seek(0); raf.write(h.array()); raf.close()
        }
    }

    /** AAC-LC en MP4 (.m4a) con el codificador de Android. */
    private class SalidaAac(archivo: File, val sr: Int, val canales: Int, kbps: Int) : Salida() {
        private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        private val muxer: MediaMuxer
        private var pista = -1
        private var enviadas = 0L
        private val info = MediaCodec.BufferInfo()
        private val d = Dither()
        private var pcm = ByteArray(8192 * 2 * 2)

        init {
            val f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, sr, canales)
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            f.setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000)
            f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 16)
            try {
                codec.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
            } catch (e: Exception) { codec.release(); throw e }
            muxer = MediaMuxer(archivo.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        private fun drenar(fin: Boolean) {
            while (true) {
                val o = codec.dequeueOutputBuffer(info, if (fin) 10_000 else 0)
                when {
                    o == MediaCodec.INFO_TRY_AGAIN_LATER -> if (!fin) return
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { pista = muxer.addTrack(codec.outputFormat); muxer.start() }
                    o >= 0 -> {
                        val b = codec.getOutputBuffer(o)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && pista >= 0) {
                            b.position(info.offset); b.limit(info.offset + info.size)
                            muxer.writeSampleData(pista, b, info)
                        }
                        codec.releaseOutputBuffer(o, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                    }
                }
            }
        }

        override fun escribir(x: FloatArray, n: Int) {
            val bytes = n * canales * 2
            if (pcm.size < bytes) pcm = ByteArray(bytes)
            var k = 0
            for (i in 0 until n) for (c in 0 until canales) {
                val v = if (canales == 2) x[2 * i + c] else 0.5f * (x[2 * i] + x[2 * i + 1])
                val q = cuantizar(v, 32768f, d)
                pcm[k++] = q.toByte(); pcm[k++] = (q shr 8).toByte()
            }
            var hecho = 0
            while (hecho < bytes) {
                val idx = codec.dequeueInputBuffer(10_000)
                if (idx < 0) { drenar(false); continue }
                val ib = codec.getInputBuffer(idx)!!
                ib.clear()
                val cuanto = min(ib.remaining(), bytes - hecho) / (canales * 2) * (canales * 2)
                ib.put(pcm, hecho, cuanto)
                codec.queueInputBuffer(idx, 0, cuanto, enviadas * 1_000_000L / sr, 0)
                enviadas += cuanto / (canales * 2)
                hecho += cuanto
                drenar(false)
            }
        }

        override fun cerrar() {
            try {
                var idx = -1
                while (idx < 0) { idx = codec.dequeueInputBuffer(10_000); if (idx < 0) drenar(false) }
                codec.queueInputBuffer(idx, 0, 0, enviadas * 1_000_000L / sr, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drenar(true)
                muxer.stop()
            } finally {
                muxer.release(); codec.stop(); codec.release()
            }
        }
    }

}

