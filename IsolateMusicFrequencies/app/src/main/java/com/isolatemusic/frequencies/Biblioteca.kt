package com.isolatemusic.frequencies

import android.content.Context
import org.json.JSONObject
import java.io.File

/** Pistas que entrega el modelo, en el orden de salida de HTDemucs 6s. */
object Pistas {
    const val N = 6
    const val BATERIA = 0
    const val BAJO = 1
    const val OTROS = 2
    const val VOZ = 3
    const val GUITARRA = 4
    const val PIANO = 5

    val ARCHIVOS = arrayOf("bateria", "bajo", "otros", "voz", "guitarra", "piano")
    val NOMBRES = arrayOf("Batería", "Bajo", "Otros instrumentos", "Voz", "Guitarra", "Piano / teclados")
    val EMOJI = arrayOf("🥁", "🔊", "🎻", "🎤", "🎸", "🎹")
    val COLORES = longArrayOf(0xFFFF9F1C, 0xFF4D7CFF, 0xFFB07CFF, 0xFFFF4D8D, 0xFFFFD23F, 0xFF2EC4B6)

    /** Orden en pantalla. */
    val ORDEN_UI = intArrayOf(VOZ, BATERIA, BAJO, GUITARRA, PIANO, OTROS)
}

class Cancion(
    val id: String,
    val titulo: String,
    val frames: Long,
    /** Factor con que se guardaron las pistas en 16 bits (≤ 1, para que no recorten). */
    val escala: Float,
    val fecha: Long,
    val carpeta: File,
) {
    val segundos: Double get() = frames / 44100.0
    fun pista(i: Int) = File(carpeta, Pistas.ARCHIVOS[i] + ".pcm")
    val original: File get() = File(carpeta, "original.pcm")
}

object Biblioteca {
    fun raiz(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "canciones").also { it.mkdirs() }

    fun nuevaCarpeta(ctx: Context): File {
        val id = "c" + System.currentTimeMillis()
        return File(raiz(ctx), id).also { it.mkdirs() }
    }

    fun guardarMeta(carpeta: File, titulo: String, frames: Long, escala: Float) {
        val j = JSONObject()
        j.put("titulo", titulo)
        j.put("frames", frames)
        j.put("escala", escala.toDouble())
        j.put("fecha", System.currentTimeMillis())
        j.put("modelo", "htdemucs_6s")
        File(carpeta, "meta.json").writeText(j.toString())
    }

    private fun leer(carpeta: File): Cancion? {
        val f = File(carpeta, "meta.json")
        if (!f.exists()) return null
        return try {
            val j = JSONObject(f.readText())
            Cancion(
                carpeta.name, j.getString("titulo"), j.getLong("frames"),
                j.getDouble("escala").toFloat(), j.getLong("fecha"), carpeta,
            )
        } catch (_: Exception) {
            null
        }
    }

    fun listar(ctx: Context): List<Cancion> =
        raiz(ctx).listFiles()?.filter { it.isDirectory }?.mapNotNull { leer(it) }
            ?.sortedByDescending { it.fecha } ?: emptyList()

    fun buscar(ctx: Context, id: String): Cancion? = leer(File(raiz(ctx), id))

    fun borrar(c: Cancion) { c.carpeta.deleteRecursively() }

    /** Borra separaciones que quedaron a medias (sin meta.json). */
    fun limpiarIncompletas(ctx: Context, excepto: File?) {
        raiz(ctx).listFiles()?.forEach { d ->
            if (d.isDirectory && d != excepto && !File(d, "meta.json").exists()) d.deleteRecursively()
        }
    }
}
