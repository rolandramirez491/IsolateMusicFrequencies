package com.isolatemusic.frequencies

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * Pistas: 0..5 en el orden de salida de HTDemucs 6s; 6 y 7 son las dos voces separadas
 * (Voz A / Voz B: cantante 1 y 2, o voz principal y coros según el modo).
 */
object Pistas {
    const val N = 8
    const val BATERIA = 0
    const val BAJO = 1
    const val OTROS = 2
    const val VOZ = 3
    const val GUITARRA = 4
    const val PIANO = 5
    const val VOZ_A = 6
    const val VOZ_B = 7

    /** Archivos: para 6 y 7 se guardan la voz principal y los coros; A/B se arman al mezclar. */
    val ARCHIVOS = arrayOf("bateria", "bajo", "otros", "voz", "guitarra", "piano", "principal", "coros")
    val NOMBRES = arrayOf("Batería", "Bajo", "Otros instrumentos", "Voz", "Guitarra", "Piano / teclados", "Voz A", "Voz B")
    val EMOJI = arrayOf("🥁", "🔊", "🎻", "🎤", "🎸", "🎹", "🎤", "🎙️")
    val COLORES = longArrayOf(0xFFFF9F1C, 0xFF4D7CFF, 0xFFB07CFF, 0xFFFF4D8D, 0xFFFFD23F, 0xFF2EC4B6, 0xFFFF4D8D, 0xFFE879F9)

    fun nombre(i: Int, cantantes: Boolean): String = when (i) {
        VOZ_A -> if (cantantes) "Cantante 1" else "Voz principal"
        VOZ_B -> if (cantantes) "Cantante 2" else "Segunda voz / coros"
        else -> NOMBRES[i]
    }

    /** Orden en pantalla. */
    fun ordenUi(c: Cancion): IntArray =
        if (c.vocesSeparadas) intArrayOf(VOZ_A, VOZ_B, BATERIA, BAJO, GUITARRA, PIANO, OTROS)
        else intArrayOf(VOZ, BATERIA, BAJO, GUITARRA, PIANO, OTROS)

    fun voces(c: Cancion): IntArray = if (c.vocesSeparadas) intArrayOf(VOZ_A, VOZ_B) else intArrayOf(VOZ)
}

class Cancion(
    val id: String,
    val titulo: String,
    val frames: Long,
    /** Factor con que se guardaron las pistas en 16 bits (≤ 1, para que no recorten). */
    val escala: Float,
    val fecha: Long,
    val carpeta: File,
    /** Archivo original y su formato (para "Guardar canción con MSEB"); null en canciones viejas. */
    val origen: com.isolatemusic.frequencies.audio.Origen? = null,
) {
    val segundos: Double get() = frames / 44100.0
    fun pista(i: Int) = File(carpeta, Pistas.ARCHIVOS[i] + ".pcm")
    val original: File get() = File(carpeta, "original.pcm")
    val mascaras: File get() = File(carpeta, "mascaras.bin")
    /** Ya se sabe quién canta cada parte (Cantante 1 / 2). */
    val vocesSeparadas: Boolean get() = mascaras.exists()
    /** Además está separada la voz principal de los coros (modelo karaoke). */
    val tieneCoros: Boolean get() = pista(Pistas.VOZ_A).exists() && pista(Pistas.VOZ_B).exists()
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

    /** Guarda en meta.json de dónde salió la canción. */
    fun guardarOrigen(carpeta: File, o: com.isolatemusic.frequencies.audio.Origen) {
        val f = File(carpeta, "meta.json")
        val j = JSONObject(f.readText())
        j.put("origen", o.json())
        f.writeText(j.toString())
    }

    private fun leer(carpeta: File): Cancion? {
        val f = File(carpeta, "meta.json")
        if (!f.exists()) return null
        return try {
            val j = JSONObject(f.readText())
            Cancion(
                carpeta.name, j.getString("titulo"), j.getLong("frames"),
                j.getDouble("escala").toFloat(), j.getLong("fecha"), carpeta,
                com.isolatemusic.frequencies.audio.Origen.de(j.optJSONObject("origen")),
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
