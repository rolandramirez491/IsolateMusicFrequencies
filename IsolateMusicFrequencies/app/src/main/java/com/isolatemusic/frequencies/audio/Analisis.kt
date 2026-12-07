package com.isolatemusic.frequencies.audio

import com.isolatemusic.frequencies.Cancion
import com.isolatemusic.frequencies.Pistas
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ShortBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Lo que la app sabe de la música, como Moises: tempo (BPM), pulsos, tonalidad y acordes.
 * Todo en cuadros de 44,1 kHz (los de la canción separada).
 */
class Analisis(
    val bpm: Double,
    val pulsos: LongArray,
    /** Índice del primer pulso fuerte (el "1" de cada compás de 4). */
    val primerFuerte: Int,
    val tonica: Int,
    val mayor: Boolean,
    val acordes: List<Acorde>,
    /** Qué tan segura está la IA de la tonalidad (0–1). */
    val confianza: Double = 0.0,
) {
    /** [tipo]: 0 = mayor, 1 = menor, −1 = sin acorde. */
    class Acorde(val inicio: Long, val fin: Long, val raiz: Int, val tipo: Int)

    /** Acorde que suena en el cuadro [f] (búsqueda binaria). */
    fun indiceEn(f: Long): Int {
        var lo = 0; var hi = acordes.size - 1; var r = 0
        while (lo <= hi) { val m = (lo + hi) / 2; if (acordes[m].inicio <= f) { r = m; lo = m + 1 } else hi = m - 1 }
        return r
    }

    fun json(): JSONObject = JSONObject().put("v", 2).put("conf", confianza).put("bpm", bpm).put("fuerte", primerFuerte)
        .put("tonica", tonica).put("mayor", mayor)
        .put("pulsos", JSONArray().also { a -> pulsos.forEach { a.put(it) } })
        .put("acordes", JSONArray().also { a -> acordes.forEach { c -> a.put(JSONArray().put(c.inicio).put(c.fin).put(c.raiz).put(c.tipo)) } })

    companion object {
        fun archivo(carpeta: File) = File(carpeta, "analisis.json")
        fun leer(f: File): Analisis? = try {
            if (!f.exists()) null else {
                val j = JSONObject(f.readText())
                val p = j.getJSONArray("pulsos"); val ac = j.getJSONArray("acordes")
                if (j.optInt("v") < 2) null else Analisis(
                    j.getDouble("bpm"), LongArray(p.length()) { p.getLong(it) }, j.getInt("fuerte"),
                    j.getInt("tonica"), j.getBoolean("mayor"),
                    List(ac.length()) { i -> ac.getJSONArray(i).let { Acorde(it.getLong(0), it.getLong(1), it.getInt(2), it.getInt(3)) } },
                    j.optDouble("conf", 0.0),
                )
            }
        } catch (_: Exception) { null }
    }
}

object Notas {
    val NOMBRES = arrayOf("C", "C#", "D", "Eb", "E", "F", "F#", "G", "Ab", "A", "Bb", "B")
    val SOLFEO = arrayOf("Do", "Do#", "Re", "Mi♭", "Mi", "Fa", "Fa#", "Sol", "La♭", "La", "Si♭", "Si")
    private fun pc(i: Int) = ((i % 12) + 12) % 12
    fun acorde(raiz: Int, tipo: Int, transponer: Int = 0): String =
        if (tipo < 0) "–" else NOMBRES[pc(raiz + transponer)] + if (tipo == 1) "m" else ""
    fun corta(t: Int, mayor: Boolean, transponer: Int = 0) = NOMBRES[pc(t + transponer)] + if (mayor) "" else "m"
    fun tonalidad(t: Int, mayor: Boolean, transponer: Int = 0): String =
        "${SOLFEO[pc(t + transponer)]} ${if (mayor) "mayor" else "menor"} (${corta(t, mayor, transponer)})"
}

/** Detecta tempo, pulsos, tonalidad y acordes con las pistas separadas (batería para el ritmo; el resto para la armonía). */
object Analizador {
    private const val SR = 44100

    fun obtener(c: Cancion, progreso: (Float) -> Unit = {}): Analisis {
        val f = Analisis.archivo(c.carpeta)
        Analisis.leer(f)?.let { return it }
        val a = calcular(c, progreso)
        f.writeText(a.json().toString())
        return a
    }

    private fun abrir(f: File): ShortBuffer? = if (f.exists() && f.length() > 0) mapearPcm(f) else null

    fun calcular(c: Cancion, progreso: (Float) -> Unit): Analisis {
        val frames = c.frames
        val orig = abrir(c.original) ?: error("No está la canción original")
        val bat = abrir(c.pista(Pistas.BATERIA))
        val bajo = abrir(c.pista(Pistas.BAJO))
        val voz = abrir(c.pista(Pistas.VOZ))
        fun mono(b: ShortBuffer, f: Long): Float { val p = (f * 2).toInt(); return (b.get(p) + b.get(p + 1)) / 65536f }

        // ---------- 1) Ataques (flujo espectral) de la batería, o de la canción si no hay batería ----------
        val ritmo = bat ?: orig
        val n = 1024; val h = 512
        val fft = FftReal(n)
        val ven = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
        val x = FloatArray(n); val re = FloatArray(n / 2 + 1); val im = FloatArray(n / 2 + 1)
        val nT = max(1, ((frames - n) / h).toInt())
        val onset = FloatArray(nT); val graves = FloatArray(nT)
        var prev = FloatArray(n / 2 + 1); var act = FloatArray(n / 2 + 1)
        for (t in 0 until nT) {
            val ini = t.toLong() * h
            for (i in 0 until n) x[i] = mono(ritmo, ini + i) * ven[i]
            fft.directa(x, 0, re, im)
            var s = 0f; var g = 0f
            for (k in 1..n / 2) {
                val m = ln(1f + 1000f * sqrt(re[k] * re[k] + im[k] * im[k]))
                val d = m - prev[k]
                if (d > 0) { s += d; if (k <= 4) g += d }
                act[k] = m
            }
            onset[t] = s; graves[t] = g
            val tmp = prev; prev = act; act = tmp
            if (t % 4000 == 0) progreso(0.35f * t / nT)
        }
        // quitar la media local (0,5 s) y normalizar
        val ventanaMedia = 43
        val o = FloatArray(nT)
        run {
            var suma = 0.0
            for (t in 0 until nT) {
                suma += onset[t]; if (t >= ventanaMedia) suma -= onset[t - ventanaMedia]
                o[t] = max(0f, onset[t] - (suma / min(t + 1, ventanaMedia)).toFloat())
            }
            val m = o.average(); var v = 0.0; for (q in o) v += (q - m) * (q - m)
            val sd = sqrt(v / nT).toFloat().coerceAtLeast(1e-6f)
            for (t in 0 until nT) o[t] /= sd
        }
        val fps = SR.toDouble() / h

        // ---------- 2) Tempo: autocorrelación con preferencia suave por ~120 BPM ----------
        val lMin = (60 * fps / 200).toInt(); val lMax = (60 * fps / 55).toInt() + 1
        val ac = DoubleArray(lMax + 2)
        for (l in lMin - 1..lMax + 1) { var s = 0.0; for (t in 0 until nT - l) s += o[t] * o[t + l]; ac[l] = s / (nT - l) }
        var mejor = lMin; var mejorV = -1e9
        for (l in lMin..lMax) {
            val bpm = 60 * fps / l
            val w = exp(-0.5 * (log2(bpm / 120.0) / 1.0).let { it * it })
            val v = ac[l] * w
            if (v > mejorV) { mejorV = v; mejor = l }
        }
        val a0 = ac[mejor - 1]; val a1 = ac[mejor]; val a2 = ac[mejor + 1]
        val den = a0 - 2 * a1 + a2
        val periodo = mejor + if (abs(den) > 1e-12) (0.5 * (a0 - a2) / den).coerceIn(-0.5, 0.5) else 0.0
        val bpm = 60 * fps / periodo
        progreso(0.4f)

        // ---------- 3) Pulsos: programación dinámica (Ellis 2007) ----------
        val alfa = 400.0
        val score = DoubleArray(nT); val atras = IntArray(nT) { -1 }
        val tMin = max(1, (periodo / 2).roundToInt()); val tMax = (periodo * 2).roundToInt()
        for (t in 0 until nT) {
            var mv = 0.0; var mi = -1
            for (tau in tMin..tMax) {
                val p = t - tau; if (p < 0) break
                val d = ln(tau / periodo)
                val v = score[p] - alfa * d * d
                if (mi < 0 || v > mv) { mv = v; mi = p }
            }
            score[t] = o[t] + if (mi >= 0) max(0.0, mv) else 0.0
            atras[t] = if (mi >= 0 && mv > 0) mi else -1
        }
        var fin = nT - 1
        for (t in max(0, nT - tMax) until nT) if (score[t] > score[fin]) fin = t
        val lista = ArrayList<Int>()
        var t = fin
        while (t >= 0) { lista += t; t = atras[t] }
        lista.reverse()
        val pulsos = LongArray(lista.size) { lista[it].toLong() * h + n / 2 }
        // primer pulso fuerte: el desfase (0..3) con más golpe grave (bombo)
        var fuerte = 0; var fuerteV = -1.0
        for (k in 0 until 4) {
            var s = 0.0; var i = k
            while (i < lista.size) { s += graves[lista[i]] + 0.3 * o[lista[i]]; i += 4 }
            if (s > fuerteV) { fuerteV = s; fuerte = k }
        }
        progreso(0.45f)

        // ---------- 4) Croma (12 notas) de la armonía: original − batería; y del bajo ----------
        val nc = 8192; val hc = 4096
        val fftC = FftReal(nc)
        val venC = FloatArray(nc) { (0.5 - 0.5 * cos(2 * PI * it / nc)).toFloat() }
        val xc = FloatArray(nc); val rc = FloatArray(nc / 2 + 1); val ic = FloatArray(nc / 2 + 1)
        val pcBin = IntArray(nc / 2 + 1) { -1 }; val pesoBin = FloatArray(nc / 2 + 1)
        val pcBajo = IntArray(nc / 2 + 1) { -1 }
        for (k in 1..nc / 2) {
            val f = k.toDouble() * SR / nc
            if (f < 55 || f > 2100) continue
            val midi = 69 + 12 * log2(f / 440.0)
            val r = midi.roundToInt()
            pcBin[k] = ((r % 12) + 12) % 12
            pesoBin[k] = cos(PI * (midi - r)).let { (it * it).toFloat() }
            if (f in 40.0..260.0) pcBajo[k] = pcBin[k]
        }
        val nF = max(1, ((frames - nc) / hc).toInt())
        val croma = Array(nF) { FloatArray(12) }
        val cromaB = Array(nF) { FloatArray(12) }
        val cromaV = Array(nF) { FloatArray(12) }
        val energia = FloatArray(nF)
        for (q in 0 until nF) {
            val ini = q.toLong() * hc
            for (i in 0 until nc) {
                var v = mono(orig, ini + i); if (bat != null) v -= mono(bat, ini + i)
                xc[i] = v * venC[i]
            }
            fftC.directa(xc, 0, rc, ic)
            var e = 0f
            for (k in 1..nc / 2) {
                val pc = pcBin[k]; if (pc < 0) continue
                val p = rc[k] * rc[k] + ic[k] * ic[k]
                croma[q][pc] += sqrt(p) * pesoBin[k]; e += p
            }
            energia[q] = e
            if (bajo != null) {
                for (i in 0 until nc) xc[i] = mono(bajo, ini + i) * venC[i]
                fftC.directa(xc, 0, rc, ic)
                for (k in 1..nc / 2) { val pc = pcBajo[k]; if (pc >= 0) cromaB[q][pc] += sqrt(rc[k] * rc[k] + ic[k] * ic[k]) * pesoBin[k] }
            }
            if (voz != null) {
                for (i in 0 until nc) xc[i] = mono(voz, ini + i) * venC[i]
                fftC.directa(xc, 0, rc, ic)
                for (k in 1..nc / 2) { val pc = pcBin[k]; if (pc >= 0) cromaV[q][pc] += sqrt(rc[k] * rc[k] + ic[k] * ic[k]) * pesoBin[k] }
            }
            if (q % 200 == 0) progreso(0.45f + 0.45f * q / nF)
        }

        // ---------- 6) Acordes por pulso (24 tríadas) con Viterbi ----------
        val limites = ArrayList<Long>()
        limites += 0L; for (p in pulsos) if (p > limites.last() + SR / 10) limites += p; limites += frames
        val nS = limites.size - 1
        val emis = Array(nS) { DoubleArray(25) }
        val energias = DoubleArray(nS)
        for (s in 0 until nS) {
            val q0 = (limites[s] / hc).toInt().coerceIn(0, nF - 1); val q1 = ((limites[s + 1] / hc).toInt()).coerceIn(q0 + 1, nF)
            val cr = DoubleArray(12); val cb = DoubleArray(12); var e = 0.0
            for (q in q0 until q1) { for (p in 0 until 12) { cr[p] += croma[q][p]; cb[p] += cromaB[q][p] }; e += energia[q] }
            energias[s] = e / (q1 - q0)
            val nr = sqrt(cr.sumOf { it * it }).coerceAtLeast(1e-9); val nb = sqrt(cb.sumOf { it * it }).coerceAtLeast(1e-9)
            for (raiz in 0 until 12) for (tipo in 0..1) {
                val tercera = if (tipo == 0) 4 else 3
                val v = (cr[raiz] + cr[(raiz + tercera) % 12] + cr[(raiz + 7) % 12]) / nr / sqrt(3.0)
                emis[s][raiz * 2 + tipo] = v + 0.25 * cb[raiz] / nb
            }
        }
        val mediana = energias.sorted().let { if (it.isEmpty()) 0.0 else it[it.size / 2] }
        for (s in 0 until nS) emis[s][24] = if (energias[s] < mediana * 0.01) 2.0 else 0.0
        val cambio = 0.18
        val v = Array(nS) { DoubleArray(25) }; val bp = Array(nS) { IntArray(25) }
        for (j in 0 until 25) v[0][j] = emis[0][j]
        for (s in 1 until nS) {
            var mj = 0; for (j in 1 until 25) if (v[s - 1][j] > v[s - 1][mj]) mj = j
            for (j in 0 until 25) {
                val quedarse = v[s - 1][j]; val cambiar = v[s - 1][mj] - cambio
                if (quedarse >= cambiar) { v[s][j] = quedarse + emis[s][j]; bp[s][j] = j } else { v[s][j] = cambiar + emis[s][j]; bp[s][j] = mj }
            }
        }
        val estados = IntArray(nS)
        if (nS > 0) {
            var j = 0; for (k in 1 until 25) if (v[nS - 1][k] > v[nS - 1][j]) j = k
            for (s in nS - 1 downTo 0) { estados[s] = j; j = bp[s][j] }
        }
        val acordes = ArrayList<Analisis.Acorde>()
        var s0 = 0
        for (s in 1..nS) {
            if (s == nS || estados[s] != estados[s0]) {
                val e = estados[s0]
                acordes += Analisis.Acorde(limites[s0], limites[s], if (e == 24) 0 else e / 2, if (e == 24) -1 else e % 2)
                s0 = s
            }
        }
        // ---------- 7) Tonalidad por IA: armonía, voz y bajo de las pistas que separó la IA + qué tan diatónicos son los acordes ----------
        val total = DoubleArray(12); val totalV = DoubleArray(12); val totalB = DoubleArray(12)
        for (q in 0 until nF) {
            val w = sqrt(energia[q].toDouble())
            val s = croma[q].sum().coerceAtLeast(1e-9f); for (p in 0 until 12) total[p] += croma[q][p] / s * w
            val sv = cromaV[q].sum(); if (sv > 0) for (p in 0 until 12) totalV[p] += cromaV[q][p] / sv * w
            val sb = cromaB[q].sum(); if (sb > 0) for (p in 0 until 12) totalB[p] += cromaB[q][p] / sb * w
        }
        val perfMay = doubleArrayOf(6.35, 2.23, 3.48, 2.33, 4.38, 4.09, 2.52, 5.19, 2.39, 3.66, 2.29, 2.88)
        val perfMen = doubleArrayOf(6.33, 2.68, 3.52, 5.38, 2.60, 3.53, 2.54, 4.75, 3.98, 2.69, 3.34, 3.17)
        fun corr(a: DoubleArray, b: DoubleArray, rot: Int): Double {
            val ma = a.average(); val mb = b.average(); var s = 0.0; var sa = 0.0; var sb = 0.0
            for (i in 0 until 12) { val da = a[(i + rot) % 12] - ma; val db = b[i] - mb; s += da * db; sa += da * da; sb += db * db }
            return s / sqrt(sa * sb + 1e-12)
        }
        val conAcorde = acordes.filter { it.tipo >= 0 }
        val durTotal = conAcorde.sumOf { it.fin - it.inicio }.coerceAtLeast(1L).toDouble()
        val ultimo = conAcorde.lastOrNull()
        fun diatonico(r: Int, may: Boolean): Double {
            val grados = if (may) listOf(0 to 0, 2 to 1, 4 to 1, 5 to 0, 7 to 0, 9 to 1)
                else listOf(0 to 1, 3 to 0, 5 to 1, 7 to 1, 7 to 0, 8 to 0, 10 to 0)
            return conAcorde.filter { a -> grados.any { (g, tp) -> (r + g) % 12 == a.raiz && tp == a.tipo } }.sumOf { it.fin - it.inicio } / durTotal
        }
        fun tonicaDura(r: Int, may: Boolean) = conAcorde.filter { it.raiz == r && it.tipo == (if (may) 0 else 1) }.sumOf { it.fin - it.inicio } / durTotal
        val hayV = totalV.sum() > 0; val hayB = totalB.sum() > 0
        val puntos = ArrayList<Triple<Int, Boolean, Double>>()
        for (r in 0 until 12) for (may in listOf(true, false)) {
            val perf = if (may) perfMay else perfMen
            var s = corr(total, perf, r) + 1.2 * diatonico(r, may) + 0.8 * tonicaDura(r, may)
            if (hayV) s += 0.5 * corr(totalV, perf, r)
            if (hayB) s += 0.3 * corr(totalB, perf, r)
            if (ultimo != null && ultimo.raiz == r && ultimo.tipo == (if (may) 0 else 1)) s += 0.15
            puntos += Triple(r, may, s)
        }
        puntos.sortByDescending { it.third }
        val tonica = puntos[0].first; val mayor = puntos[0].second
        val confianza = 1.0 / puntos.sumOf { exp((it.third - puntos[0].third) / 0.08) }
        progreso(1f)
        return Analisis(bpm, pulsos, fuerte, tonica, mayor, acordes, confianza)
    }
}
