package com.isolatemusic.frequencies.audio

import android.content.res.AssetManager
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** Puente con whisper.cpp (libwhisper_jni.so). */
object Whisper {
    /** Rápido (~2 min por canción en un celular de gama alta), tiempos por palabra con DTW. */
    const val RAPIDO = "ggml-small-q8_0.bin"
    /** Preciso (large-v3-turbo, ~12 min), casi sin errores en la letra. */
    const val PRECISO = "ggml-large-v3-turbo-q5_0.bin"
    init {
        try { System.loadLibrary(if (com.isolatemusic.frequencies.Equipo.armv82) "whisper_jni" else "whisper_jni_v8") }
        catch (_: UnsatisfiedLinkError) { System.loadLibrary("whisper_jni_v8") }
    }
    external fun cargar(assets: AssetManager, ruta: String, dtw: Boolean): Long
    external fun liberar(ctx: Long)
    external fun progreso(): Int
    external fun cancelar(v: Boolean)
    external fun transcribir(ctx: Long, audio: FloatArray, hilos: Int, idioma: String): ByteArray
}

class Palabra(val t0: Double, val t1: Double, val texto: String)
class Linea(val t0: Double, val t1: Double, val palabras: List<Palabra>) {
    val texto: String get() = palabras.joinToString(" ") { it.texto }
}
class Letra(val idioma: String, val lineas: List<Linea>, val precisa: Boolean = false) {
    /** Índice de la línea que suena en [s] segundos (o la última que ya empezó). */
    fun lineaEn(s: Double): Int {
        var r = -1
        for ((i, l) in lineas.withIndex()) { if (l.t0 <= s + 0.15) r = i else break }
        return r
    }
}

object Letras {
    private const val TAG = "Letras"
    private val BASURA = Regex(
        "(?i)(subt[ií]tul|amara\\.org|gracias por ver|suscr[ií]b|thanks for watching|transcri|♪|\\[m[uú]sica\\]|\\(m[uú]sica\\))"
    )

    fun archivo(carpeta: File) = File(carpeta, "letra.json")

    fun leer(carpeta: File): Letra? = try {
        val j = JSONObject(archivo(carpeta).readText())
        val ls = j.getJSONArray("lineas")
        Letra(j.optString("idioma"), precisa = j.optBoolean("precisa"), lineas = List(ls.length()) { i ->
            val l = ls.getJSONObject(i)
            val ps = l.getJSONArray("p")
            Linea(l.getDouble("t0"), l.getDouble("t1"), List(ps.length()) { k ->
                val p = ps.getJSONArray(k)
                Palabra(p.getDouble(0), p.getDouble(1), p.getString(2))
            })
        })
    } catch (_: Exception) { null }

    fun guardar(carpeta: File, letra: Letra) {
        val ls = JSONArray()
        for (l in letra.lineas) {
            val ps = JSONArray()
            for (p in l.palabras) ps.put(JSONArray().put(p.t0).put(p.t1).put(p.texto))
            ls.put(JSONObject().put("t0", l.t0).put("t1", l.t1).put("p", ps))
        }
        archivo(carpeta).writeText(
            JSONObject().put("idioma", letra.idioma).put("precisa", letra.precisa).put("lineas", ls).toString()
        )
    }

    /** Tramos con voz (en muestras de 16 kHz): se unen huecos cortos y se parten los de más de 28 s. */
    fun tramos(voz16: FloatArray): List<IntRange> {
        val r = rms10ms(voz16)
        val ord = r.copyOf().also { it.sort() }
        val p95 = ord[(ord.size * 0.95).toInt().coerceIn(0, ord.size - 1)]
        val u = max(0.003f, p95 * 0.04f)   // -28 dB bajo el p95
        val crudos = ArrayList<IntArray>()
        var ini = -1
        for (k in r.indices) {
            if (r[k] > u) { if (ini < 0) ini = k } else if (ini >= 0) { crudos += intArrayOf(ini, k); ini = -1 }
        }
        if (ini >= 0) crudos += intArrayOf(ini, r.size)
        // unir huecos < 1,2 s
        val unidos = ArrayList<IntArray>()
        for (c in crudos) {
            val u2 = unidos.lastOrNull()
            if (u2 != null && c[0] - u2[1] < 120) u2[1] = c[1] else unidos += c.copyOf()
        }
        val res = ArrayList<IntRange>()
        for (c in unidos) {
            var a = max(0, c[0] - 25); val b = min(r.size, c[1] + 25)
            if (b - a < 60) continue
            while (b - a > 2800) {
                // cortar en el punto más bajo entre 15 y 28 s
                var corte = a + 2800; var minimo = Float.MAX_VALUE
                for (k in a + 1500 until a + 2800) if (r[k] < minimo) { minimo = r[k]; corte = k }
                res += (a * 160) until (corte * 160)
                a = corte
            }
            res += (a * 160) until min(voz16.size, b * 160)
        }
        return res
    }

    /**
     * Transcribe la letra a partir de la voz (mono 16 kHz). Tiempos en segundos de la canción.
     */
    fun generar(
        assets: AssetManager, voz16: FloatArray, hilos: Int, precisa: Boolean,
        progreso: (Float) -> Unit, cancelado: () -> Boolean,
    ): Letra {
        val ctx = Whisper.cargar(assets, if (precisa) Whisper.PRECISO else Whisper.RAPIDO, !precisa)
        require(ctx != 0L) { "No se pudo cargar el modelo de letras" }
        Whisper.cancelar(false)
        try {
            val ts = tramos(voz16)
            val total = ts.sumOf { it.last - it.first + 1 }.coerceAtLeast(1)
            var hecho = 0
            var idioma = "auto"
            val lineas = ArrayList<Linea>()
            for (t in ts) {
                if (cancelado()) { Whisper.cancelar(true); throw Decodificador.Cancelado() }
                val audio = voz16.copyOfRange(t.first, t.last + 1)
                // normalizar el nivel del tramo
                var pico = 0f
                for (v in audio) pico = max(pico, kotlin.math.abs(v))
                if (pico > 1e-4f) { val g = 0.9f / pico; for (i in audio.indices) audio[i] *= g }
                val t0 = t.first / 16000.0
                val largo = audio.size
                val vigilante = Thread {
                    try {
                        while (true) {
                            Thread.sleep(500)
                            if (cancelado()) Whisper.cancelar(true)
                            progreso((hecho + largo * Whisper.progreso() / 100f) / total)
                        }
                    } catch (_: InterruptedException) {}
                }.also { it.start() }
                val json = try {
                    JSONObject(String(Whisper.transcribir(ctx, audio, hilos, idioma), Charsets.UTF_8))
                } finally { vigilante.interrupt() }
                hecho += largo
                progreso(hecho.toFloat() / total)
                if (!json.optBoolean("ok")) continue
                val segs = json.getJSONArray("seg")
                var palabrasTramo = 0
                for (i in 0 until segs.length()) {
                    val s = segs.getJSONObject(i)
                    val ps = s.getJSONArray("p")
                    val pals = ArrayList<Palabra>()
                    var prob = 0.0
                    for (k in 0 until ps.length()) {
                        val p = ps.getJSONObject(k)
                        val x = p.getString("x").trim()
                        if (x.isEmpty()) continue
                        prob += p.getDouble("pr")
                        pals += Palabra(t0 + p.getLong("t0") / 100.0, t0 + p.getLong("t1") / 100.0, x)
                    }
                    if (pals.isEmpty()) continue
                    // Whisper da bien el FINAL de la primera palabra de cada frase, pero como inicio pone el final
                    // de la frase anterior: se corrige con una duración normal de palabra.
                    val p0 = pals[0]
                    if (p0.t1 - p0.t0 > 0.6) pals[0] = Palabra(p0.t1 - 0.35, p0.t1, p0.texto)
                    val texto = pals.joinToString(" ") { it.texto }
                    if (BASURA.containsMatchIn(texto) || prob / pals.size < 0.2) continue
                    palabrasTramo += pals.size
                    // tiempos crecientes y dentro del tramo
                    var ult = t0
                    val ok = pals.map { p ->
                        val a = max(ult, min(p.t0, t0 + largo / 16000.0))
                        val b = max(a + 0.05, p.t1)
                        ult = a
                        Palabra(a, b, p.texto)
                    }
                    // líneas de máximo ~8 palabras
                    var i0 = 0
                    while (i0 < ok.size) {
                        val n = if (ok.size - i0 > 10) 8 else ok.size - i0
                        val parte = ok.subList(i0, i0 + n)
                        lineas += Linea(parte.first().t0, parte.last().t1, parte.toList())
                        i0 += n
                    }
                }
                if (idioma == "auto" && palabrasTramo >= 3) idioma = json.optString("idioma", "auto").ifBlank { "auto" }
                Log.i(TAG, "tramo ${"%.1f".format(t0)} s: $palabrasTramo palabras (idioma $idioma)")
            }
            lineas.sortBy { it.t0 }
            return Letra(if (idioma == "auto") "" else idioma, ajustarInicios(lineas, voz16), precisa)
        } finally {
            Whisper.liberar(ctx)
        }
    }

    /**
     * Afina el inicio de cada línea: busca el bajón de energía de la voz (respiración entre frases) cerca
     * del tiempo de Whisper y pone la línea donde la voz vuelve a subir. Medido con "Vuelve": la mediana del
     * error baja de 0,78 s a 0,36 s.
     */
    private fun ajustarInicios(lineas: List<Linea>, voz16: FloatArray): List<Linea> {
        val r = rms10ms(voz16)
        if (r.isEmpty()) return lineas
        val e = FloatArray(r.size) { (20 * kotlin.math.log10(r[it] + 1e-9f)) }
        val res = ArrayList<Linea>()
        var minimo = 0.0
        for (l in lineas) {
            val c = (l.t0 * 100).toInt()
            val a = max(0, c - 30); val b = min(e.size - 1, c + 80)
            var d = 0.0
            if (b > a) {
                val ventana = e.copyOfRange(max(0, c - 100), min(e.size, c + 200)).also { it.sort() }
                val ref = ventana[ventana.size / 2]
                var k = a
                for (j in a until b) if (e[j] < e[k]) k = j
                if (e[k] <= ref - 8) {
                    var j = k
                    while (j < b && e[j] < ref - 4) j++
                    d = j / 100.0 - l.t0
                }
            }
            if (l.t0 + d < minimo) d = minimo - l.t0
            res += Linea(l.t0 + d, l.t1 + d, l.palabras.map { Palabra(it.t0 + d, it.t1 + d, it.texto) })
            minimo = l.t0 + d + 0.05
        }
        return res
    }
}
