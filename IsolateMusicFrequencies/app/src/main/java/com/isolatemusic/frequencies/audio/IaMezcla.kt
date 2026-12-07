package com.isolatemusic.frequencies.audio

import com.isolatemusic.frequencies.Cancion
import com.isolatemusic.frequencies.Pistas
import java.io.File
import java.nio.ShortBuffer
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * IA de mezcla: con las pistas que separó la IA, mide qué tan fuerte queda la voz frente al resto (sonoridad tipo
 * LUFS: pasa altos + realce de agudos) y qué instrumentos le tapan la presencia (1–4 kHz) mientras se canta.
 * Propone el balance con que la voz suena clara y bien puesta, como en una mezcla profesional (voz ~1,5 dB arriba).
 */
object IaMezcla {
    class Ajuste(val pista: Int, val db: Float)
    class Resultado(val vozFrenteResto: Float, val ajustes: List<Ajuste>, val texto: String)

    private const val OBJETIVO = 1.5f
    private val NOMBRES = mapOf(Pistas.BATERIA to "batería", Pistas.BAJO to "bajo", Pistas.OTROS to "otros",
        Pistas.GUITARRA to "guitarra", Pistas.PIANO to "piano")

    private fun abrir(f: File): ShortBuffer? = if (f.exists() && f.length() > 0) mapearPcm(f) else null

    /** Factor lineal para la pista [i] (la voz incluye Cantante 1/2 y principal/coros). */
    fun factor(r: Resultado, i: Int): Float {
        val p = if (i == Pistas.VOZ_A || i == Pistas.VOZ_B) Pistas.VOZ else i
        val db = r.ajustes.filter { it.pista == p }.sumOf { it.db.toDouble() }
        return 10.0.pow(db / 20).toFloat()
    }

    fun calcular(c: Cancion): Resultado {
        val voz = abrir(c.pista(Pistas.VOZ)) ?: error("Esta canción no tiene la pista de voz")
        val otras = NOMBRES.keys.mapNotNull { p -> abrir(c.pista(p))?.let { p to it } }
        require(otras.isNotEmpty()) { "Faltan las pistas de los instrumentos" }
        val fs = 44100.0
        fun filtros(): Pair<Biquad2, Biquad2> = Biquad2().also { it.fijar(Biquad2.coef(4, 60.0, 0.707, 0.0, fs)) } to
            Biquad2().also { it.fijar(Biquad2.coef(2, 1500.0, 0.707, 4.0, fs)) }
        val (kv1, kv2) = filtros(); val (ka1, ka2) = filtros()
        val presV = Biquad2().also { it.fijar(Biquad2.coef(3, 2500.0, 0.6, 0.0, fs)) }
        val pres = otras.map { Biquad2().also { b -> b.fijar(Biquad2.coef(3, 2500.0, 0.6, 0.0, fs)) } }
        val bloque = 4410
        val nB = (c.frames / bloque).toInt()
        val lv = DoubleArray(nB); val la = DoubleArray(nB); val pv = DoubleArray(nB)
        val po = Array(otras.size) { DoubleArray(nB) }
        val x = FloatArray(otras.size)
        for (b in 0 until nB) {
            var sv = 0.0; var sa = 0.0; var spv = 0.0
            for (i in 0 until bloque) {
                val p = ((b.toLong() * bloque + i) * 2).toInt()
                val v = (voz.get(p) + voz.get(p + 1)) / 65536.0
                var a = 0.0
                for ((k, o) in otras.withIndex()) { val s = (o.second.get(p) + o.second.get(p + 1)) / 65536.0; x[k] = s.toFloat(); a += s }
                val fv = kv2.proceso(kv1.proceso(v, 0), 0); sv += fv * fv
                val fa = ka2.proceso(ka1.proceso(a, 0), 0); sa += fa * fa
                val q = presV.proceso(v, 0); spv += q * q
                for (k in otras.indices) { val y = pres[k].proceso(x[k].toDouble(), 0); po[k][b] += y * y }
            }
            lv[b] = 10 * log10(sv / bloque + 1e-20); la[b] = 10 * log10(sa / bloque + 1e-20); pv[b] = 10 * log10(spv / bloque + 1e-20)
            for (k in otras.indices) po[k][b] = 10 * log10(po[k][b] / bloque + 1e-20)
        }
        // bloques donde se canta: voz a menos de 25 dB de su máximo (percentil 95)
        val orden = lv.sorted(); val alto = orden[(orden.size * 0.95).toInt().coerceIn(0, orden.size - 1)]
        val canta = (0 until nB).filter { lv[it] > alto - 25 && lv[it] > -70 }
        require(canta.size > 20) { "Casi no hay voz en esta canción" }
        fun mediana(v: List<Double>) = v.sorted()[v.size / 2]
        val rel = mediana(canta.map { lv[it] - la[it] }).toFloat()
        val ajustes = ArrayList<Ajuste>()
        val g = (OBJETIVO - rel).coerceIn(-9f, 9f)
        val gr = (g * 2).roundToInt() / 2f
        if (gr >= 0.5f) for ((p, _) in otras) ajustes += Ajuste(p, -gr)        // subir la voz = bajar el resto (sin saturar)
        else if (gr <= -0.5f) ajustes += Ajuste(Pistas.VOZ, gr)
        // quién le tapa la presencia a la voz (1–4 kHz) mientras canta
        val tapan = ArrayList<String>()
        for ((k, o) in otras.withIndex()) {
            if (o.first == Pistas.BATERIA || o.first == Pistas.BAJO) continue
            val d = mediana(canta.map { po[k][it] - pv[it] })
            if (d > -3) {
                val corte = (min(4.0, (d + 3) * 0.5) * 2).roundToInt() / 2f
                if (corte >= 0.5f) { ajustes += Ajuste(o.first, -corte); tapan += "${NOMBRES[o.first]} −${fmt(corte)} dB" }
            }
        }
        val texto = buildString {
            append("La voz queda ${fmt(kotlin.math.abs(rel))} dB ${if (rel >= 0) "por encima" else "por debajo"} del resto de instrumentos. ")
            when {
                gr >= 0.5f -> append("Para que suene clara y bien puesta conviene subirla ${fmt(gr)} dB (se bajan los instrumentos para no saturar). ")
                gr <= -0.5f -> append("Está muy adelante: conviene bajarla ${fmt(-gr)} dB para que se integre con la banda. ")
                else -> append("Está bien balanceada. ")
            }
            if (tapan.isNotEmpty()) append("Le tapan la presencia: ${tapan.joinToString(", ")}.") else append("Ningún instrumento le tapa la presencia.")
        }
        return Resultado(rel, ajustes, texto)
    }

    private fun fmt(x: Float) = if (x == x.roundToInt().toFloat()) "${x.roundToInt()}" else "%.1f".format(x)
}
