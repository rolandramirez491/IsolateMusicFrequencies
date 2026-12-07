package com.isolatemusic.frequencies.audio

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.isolatemusic.frequencies.Cancion
import com.isolatemusic.frequencies.Pistas
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToInt

/** Ajustes del MSEB que no son controles: Bajo MAX, limpieza de graves y volumen general. */
data class ExtraMseb(val bajoMaxDb: Float = 0f, val limpiar: Boolean = false, val masterDb: Float = 0f)

/** Guarda la mezcla actual o las pistas separadas como WAV en Música/IsolateMusicFrequencies. */
object Exportador {
    private const val CARPETA = "IsolateMusicFrequencies"

    private fun limpiarNombre(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)

    /** Abre un archivo de salida en Música y devuelve (stream, ruta visible, al terminar). */
    /** Copia un archivo ya hecho a Música/IsolateMusicFrequencies y devuelve la ruta visible. */
    fun publicar(ctx: Context, nombre: String, ext: String, mime: String, origen: File): String {
        val (os, ruta, cerrar) = abrir(ctx, nombre, ext, mime)
        os.use { o -> origen.inputStream().use { it.copyTo(o, 1 shl 20) } }
        cerrar()
        return ruta
    }

    private fun abrir(ctx: Context, nombre: String, ext: String = "wav", mime: String = "audio/wav"): Triple<OutputStream, String, () -> Unit> {
        val archivo = limpiarNombre(nombre) + "." + ext
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = ctx.contentResolver
            // Si ya existe uno con el mismo nombre (guardado antes por la app), se reemplaza en vez de crear "(1)"
            try {
                cr.delete(
                    MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
                    "${MediaStore.Audio.Media.DISPLAY_NAME} = ? AND ${MediaStore.Audio.Media.RELATIVE_PATH} = ?",
                    arrayOf(archivo, Environment.DIRECTORY_MUSIC + "/" + CARPETA + "/"),
                )
            } catch (_: Exception) {}
            val v = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, archivo)
                put(MediaStore.Audio.Media.MIME_TYPE, mime)
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/" + CARPETA)
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val uri = cr.insert(MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), v)
                ?: error("No se pudo crear el archivo")
            val os = cr.openOutputStream(uri) ?: error("No se pudo escribir el archivo")
            return Triple(BufferedOutputStream(os, 1 shl 20), "Música/$CARPETA/$archivo") {
                val fin = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                cr.update(uri, fin, null, null)
            }
        } else {
            val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MUSIC), CARPETA).also { it.mkdirs() }
            val f = File(dir, archivo)
            return Triple(BufferedOutputStream(FileOutputStream(f), 1 shl 20), f.absolutePath) {}
        }
    }

    private fun cabeceraWav(frames: Long): ByteArray {
        val datos = frames * 4
        val b = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt((36 + datos).toInt())
        b.put("WAVE".toByteArray()); b.put("fmt ".toByteArray())
        b.putInt(16); b.putShort(1); b.putShort(2)
        b.putInt(44100); b.putInt(44100 * 4); b.putShort(4); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(datos.toInt())
        return b.array()
    }

    /** Escribe en [o] la mezcla de [c] con esas ganancias (y bandas si se dan), en 16 bits. */
    private fun render(
        o: OutputStream?, c: Cancion, gPistas: FloatArray, gBandas: FloatArray?, original: Boolean,
        cantantes: Boolean, limitarSalida: Boolean, progreso: (Float) -> Unit, mseb: FloatArray? = null,
        extra: ExtraMseb = ExtraMseb(),
        /** Si se da, recibe cada bloque ya limitado (float estéreo) en vez de escribir un WAV en [o]. */
        alBloque: ((FloatArray, Int) -> Unit)? = null,
    ) {
        val master = if (mseb != null) Math.pow(10.0, extra.masterDb / 20.0).toFloat() else 1f
        val g = gPistas.copyOf()
        if (mseb != null) aplicarVozMseb(g, mseb[MsebInfo.VOZ])
        val procMseb = mseb?.let { Mseb() }
        val B = 8192
        val buf = FloatArray(B * 2)
        val tmp = ShortArray(B * 2)
        val salida = ByteBuffer.allocate(B * 4).order(ByteOrder.LITTLE_ENDIAN)
        val motor = MotorMezcla(c)
        motor.fijar(g, cantantes)
        if (mseb != null) { motor.bajoMaxDb = extra.bajoMaxDb; motor.limpiarGraves = extra.limpiar }
        val lectorOriginal = mapearPcm(c.original)
        val filtro = gBandas?.let { FiltroBandas().also { f -> f.fijar(it) } }
        if (alBloque == null) o!!.write(cabeceraWav(c.frames))
        var pos = 0L
        while (pos < c.frames) {
            val n = min(B.toLong(), c.frames - pos).toInt()
            if (original) {
                lectorOriginal.position((pos * 2).toInt()); lectorOriginal.get(tmp, 0, n * 2)
                for (i in 0 until n * 2) buf[i] = tmp[i] * motor.k
            } else {
                motor.mezclar(pos, n, buf, g, cantantes)
                filtro?.procesar(buf, n, gBandas)
                if (procMseb != null) procMseb.procesar(buf, n, mseb)
                if (master != 1f) for (i in 0 until n * 2) buf[i] *= master
            }
            if (alBloque != null) {
                if (limitarSalida) for (i in 0 until n * 2) buf[i] = limitar(buf[i])
                alBloque(buf, n)
            } else {
                salida.clear()
                for (i in 0 until n * 2) {
                    val v = if (limitarSalida) limitar(buf[i]) else buf[i]
                    salida.putShort((v * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
                }
                o!!.write(salida.array(), 0, n * 4)
            }
            pos += n
            progreso(pos.toFloat() / c.frames)
        }
    }

    /** Mezcla actual (ganancias de pistas y bandas) → un WAV. */
    fun exportarMezcla(
        ctx: Context, c: Cancion, gPistas: FloatArray, gBandas: FloatArray, original: Boolean,
        cantantes: Boolean, descripcion: String, mseb: FloatArray?, extra: ExtraMseb, progreso: (Float) -> Unit,
    ): String {
        val (os, ruta, cerrar) = abrir(ctx, "${c.titulo} - $descripcion")
        os.use { render(it, c, gPistas, gBandas, original, cantantes, true, progreso, mseb, extra) }
        cerrar()
        return ruta
    }

    /**
     * Lo que se está escuchando, en el lugar que eligió el usuario ([destino], de CreateDocument):
     * "wav" = WAV 16 bits / 44,1 kHz; "flac" = FLAC 24 bits / 44,1 kHz (sin pérdida, ~la mitad de tamaño).
     */
    fun exportarMezclaA(
        ctx: Context, destino: android.net.Uri, formato: String, c: Cancion, gPistas: FloatArray, gBandas: FloatArray,
        original: Boolean, cantantes: Boolean, mseb: FloatArray?, extra: ExtraMseb, progreso: (Float) -> Unit,
    ) {
        val cr = ctx.contentResolver
        if (formato == "flac") {
            val tmp = File(ctx.cacheDir, "mezcla_export.flac")
            try {
                val esc = EscritorFlac(tmp, 44100, 2, 24)
                val m = Array(2) { IntArray(8192) }
                render(null, c, gPistas, gBandas, original, cantantes, true, { progreso(0.95f * it) }, mseb, extra) { b, n ->
                    for (i in 0 until n) {
                        m[0][i] = (b[2 * i] * 8388607f).roundToInt().coerceIn(-8388608, 8388607)
                        m[1][i] = (b[2 * i + 1] * 8388607f).roundToInt().coerceIn(-8388608, 8388607)
                    }
                    esc.escribir(m, n)
                }
                esc.close()
                cr.openOutputStream(destino, "w")!!.use { o -> tmp.inputStream().use { it.copyTo(o, 1 shl 20) } }
                progreso(1f)
            } finally { tmp.delete() }
        } else {
            cr.openOutputStream(destino, "w")!!.use { os ->
                BufferedOutputStream(os, 1 shl 20).use { render(it, c, gPistas, gBandas, original, cantantes, true, progreso, mseb, extra) }
            }
        }
    }

    /** Cada pista separada en su propio WAV (con el volumen original de la canción). */
    fun exportarPistas(ctx: Context, c: Cancion, cantantes: Boolean, progreso: (Float) -> Unit): List<String> {
        val rutas = ArrayList<String>()
        val lista = Pistas.ordenUi(c)
        for ((idx, s) in lista.withIndex()) {
            val g = FloatArray(Pistas.N).also { it[s] = 1f }
            val (os, ruta, cerrar) = abrir(ctx, "${c.titulo} - ${Pistas.nombre(s, cantantes).substringBefore(" /")}")
            os.use { render(it, c, g, null, false, cantantes, false, progreso = { p -> progreso((idx + p) / lista.size) }) }
            cerrar()
            rutas += ruta
        }
        return rutas
    }
}
