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

/** Guarda la mezcla actual o las pistas separadas como WAV en Música/IsolateMusicFrequencies. */
object Exportador {
    private const val CARPETA = "IsolateMusicFrequencies"

    private fun limpiarNombre(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(120)

    /** Abre un archivo de salida en Música y devuelve (stream, ruta visible, al terminar). */
    private fun abrir(ctx: Context, nombre: String): Triple<OutputStream, String, () -> Unit> {
        val archivo = limpiarNombre(nombre) + ".wav"
        if (Build.VERSION.SDK_INT >= 29) {
            val cr = ctx.contentResolver
            val v = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, archivo)
                put(MediaStore.Audio.Media.MIME_TYPE, "audio/wav")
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

    /** Mezcla actual (ganancias de pistas y bandas) → un WAV. */
    fun exportarMezcla(
        ctx: Context, c: Cancion, gPistas: FloatArray, gBandas: FloatArray, original: Boolean,
        descripcion: String, progreso: (Float) -> Unit,
    ): String {
        val (os, ruta, cerrar) = abrir(ctx, "${c.titulo} - $descripcion")
        val k = 1f / (c.escala * 32768f)
        val lectores = Array(Pistas.N) { mapearPcm(c.pista(it)) }
        val lectorOriginal = mapearPcm(c.original)
        val filtro = FiltroBandas()
        filtro.fijar(gBandas)
        val B = 8192
        val buf = FloatArray(B * 2)
        val tmp = ShortArray(B * 2)
        val salida = ByteBuffer.allocate(B * 4).order(ByteOrder.LITTLE_ENDIAN)
        os.use { o ->
            o.write(cabeceraWav(c.frames))
            var pos = 0L
            while (pos < c.frames) {
                val n = min(B.toLong(), c.frames - pos).toInt()
                val ini = (pos * 2).toInt()
                if (original) {
                    lectorOriginal.position(ini); lectorOriginal.get(tmp, 0, n * 2)
                    for (i in 0 until n * 2) buf[i] = tmp[i] * k
                } else {
                    buf.fill(0f, 0, n * 2)
                    for (s in 0 until Pistas.N) {
                        val g = gPistas[s] * k
                        if (g == 0f) continue
                        lectores[s].position(ini); lectores[s].get(tmp, 0, n * 2)
                        for (i in 0 until n * 2) buf[i] += tmp[i] * g
                    }
                    filtro.procesar(buf, n, gBandas)
                }
                salida.clear()
                for (i in 0 until n * 2) {
                    salida.putShort((limitar(buf[i]) * 32767f).roundToInt().coerceIn(-32768, 32767).toShort())
                }
                o.write(salida.array(), 0, n * 4)
                pos += n
                progreso(pos.toFloat() / c.frames)
            }
        }
        cerrar()
        return ruta
    }

    /** Cada pista separada en su propio WAV (al mismo nivel relativo, sin recortes). */
    fun exportarPistas(ctx: Context, c: Cancion, progreso: (Float) -> Unit): List<String> {
        val rutas = ArrayList<String>()
        val B = 1 shl 16
        val tmp = ShortArray(B * 2)
        val salida = ByteBuffer.allocate(B * 4).order(ByteOrder.LITTLE_ENDIAN)
        for ((idx, s) in Pistas.ORDEN_UI.withIndex()) {
            val (os, ruta, cerrar) = abrir(ctx, "${c.titulo} - ${Pistas.NOMBRES[s].substringBefore(" /")}")
            val lec = mapearPcm(c.pista(s))
            os.use { o ->
                o.write(cabeceraWav(c.frames))
                var pos = 0L
                while (pos < c.frames) {
                    val n = min(B.toLong(), c.frames - pos).toInt()
                    lec.position((pos * 2).toInt()); lec.get(tmp, 0, n * 2)
                    salida.clear()
                    salida.asShortBuffer().put(tmp, 0, n * 2)
                    o.write(salida.array(), 0, n * 4)
                    pos += n
                    progreso((idx + pos.toFloat() / c.frames) / Pistas.N)
                }
            }
            cerrar()
            rutas += ruta
        }
        return rutas
    }
}
