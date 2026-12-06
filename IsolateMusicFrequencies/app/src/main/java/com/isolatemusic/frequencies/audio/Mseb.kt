package com.isolatemusic.frequencies.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * MSEB (inspirado en el "MSEB" de HiBy): 10 controles perceptuales de −100 a +100.
 * HiBy no publica sus curvas; aquí cada control es un filtro paramétrico (o dinámico) sobre la zona
 * del espectro que describe su nombre.
 */
object MsebInfo {
    const val N = 10
    const val TEMPERATURA = 0
    const val EXT_BAJOS = 1
    const val TEXTURA_BAJOS = 2
    const val GROSOR = 3
    const val VOZ = 4
    const val SOBRETONOS = 5
    const val SIB_LF = 6
    const val SIB_HF = 7
    const val IMPULSO = 8
    const val AIRE = 9

    val TITULOS = arrayOf(
        "Temperatura general", "Extensión de bajos", "Textura de bajos", "Grosor de nota", "Voz",
        "Sobretonos femeninos", "Sibilancia LF", "Sibilancia HF", "Respuesta de impulso", "Aire",
    )
    val IZQUIERDA = arrayOf(
        "Frío / Brillante", "Claro", "Rápido", "Marcado", "Hueca / Atrás",
        "Limpiado", "Suave", "Suave", "Lento / Musical", "Suave",
    )
    val DERECHA = arrayOf(
        "Cálido / Oscuro", "Profundo", "Ruidoso", "Grueso", "Adelante",
        "Intoxicante", "Marcado", "Marcado", "Rápido / Duro", "Marcado",
    )
    /** Cuántos dB sube/baja la voz separada con el control "Voz" en ±100. */
    const val VOZ_DB = 4f
}

/** Biquad RBJ en doble precisión (estéreo). */
class Biquad2 {
    var b0 = 1.0; var b1 = 0.0; var b2 = 0.0; var a1 = 0.0; var a2 = 0.0
    private val z1 = DoubleArray(2); private val z2 = DoubleArray(2)
    fun reiniciar() { z1.fill(0.0); z2.fill(0.0) }
    fun proceso(x: Double, c: Int): Double {
        val y = b0 * x + z1[c]
        z1[c] = b1 * x - a1 * y + z2[c]
        z2[c] = b2 * x - a2 * y
        return y
    }

    fun fijar(c: DoubleArray) { b0 = c[0]; b1 = c[1]; b2 = c[2]; a1 = c[3]; a2 = c[4] }

    companion object {
        /** tipo: 0 = campana, 1 = repisa grave, 2 = repisa aguda, 3 = pasa banda (0 dB en el pico), 4 = pasa altos. */
        fun coef(tipo: Int, f0: Double, q: Double, db: Double, fs: Double): DoubleArray {
            val a = 10.0.pow(db / 40)
            val w0 = 2 * PI * f0 / fs
            val cw = cos(w0); val sw = sin(w0)
            val al = sw / (2 * q)
            val sa = 2 * sqrt(a) * al
            val r = when (tipo) {
                0 -> doubleArrayOf(1 + al * a, -2 * cw, 1 - al * a, 1 + al / a, -2 * cw, 1 - al / a)
                1 -> doubleArrayOf(
                    a * ((a + 1) - (a - 1) * cw + sa), 2 * a * ((a - 1) - (a + 1) * cw), a * ((a + 1) - (a - 1) * cw - sa),
                    (a + 1) + (a - 1) * cw + sa, -2 * ((a - 1) + (a + 1) * cw), (a + 1) + (a - 1) * cw - sa,
                )
                2 -> doubleArrayOf(
                    a * ((a + 1) + (a - 1) * cw + sa), -2 * a * ((a - 1) + (a + 1) * cw), a * ((a + 1) + (a - 1) * cw - sa),
                    (a + 1) - (a - 1) * cw + sa, 2 * ((a - 1) - (a + 1) * cw), (a + 1) - (a - 1) * cw - sa,
                )
                3 -> doubleArrayOf(al, 0.0, -al, 1 + al, -2 * cw, 1 - al)
                else -> doubleArrayOf((1 + cw) / 2, -(1 + cw), (1 + cw) / 2, 1 + al, -2 * cw, 1 - al)
            }
            return doubleArrayOf(r[0] / r[3], r[1] / r[3], r[2] / r[3], r[4] / r[3], r[5] / r[3])
        }

        /** Respuesta en dB de unos coeficientes a la frecuencia f. */
        fun respuestaDb(c: DoubleArray, f: Double, fs: Double): Double {
            val w = 2 * PI * f / fs
            val c1 = cos(w); val s1 = sin(w); val c2 = cos(2 * w); val s2 = sin(2 * w)
            val nr = c[0] + c[1] * c1 + c[2] * c2; val ni = -(c[1] * s1 + c[2] * s2)
            val dr = 1 + c[3] * c1 + c[4] * c2; val di = -(c[3] * s1 + c[4] * s2)
            return 10 * log10((nr * nr + ni * ni) / (dr * dr + di * di) + 1e-30)
        }

        /** Etapas fijas de cada control en +100: (control, tipo, f0, Q, dB). */
        val ETAPAS = arrayOf(
            doubleArrayOf(0.0, 1.0, 250.0, 0.707, 3.0),
            doubleArrayOf(0.0, 2.0, 2500.0, 0.707, -3.0),
            doubleArrayOf(1.0, 1.0, 55.0, 0.707, 6.0),
            doubleArrayOf(2.0, 0.0, 110.0, 1.1, 4.0),
            doubleArrayOf(3.0, 0.0, 350.0, 0.9, 4.0),
            doubleArrayOf(4.0, 0.0, 2000.0, 1.0, 2.0),
            doubleArrayOf(5.0, 0.0, 3600.0, 1.4, 4.0),
            doubleArrayOf(6.0, 0.0, 6000.0, 2.0, 4.0),   // solo hacia +
            doubleArrayOf(7.0, 0.0, 9000.0, 2.0, 4.0),   // solo hacia +
            doubleArrayOf(9.0, 2.0, 12000.0, 0.707, 6.0),
        )
    }
}

/**
 * Procesador MSEB. Una instancia por hilo. [procesar] trabaja en el lugar sobre audio estéreo intercalado.
 */
class Mseb(private val fs: Double = 44100.0) {
    private val etapas = Array(Biquad2.ETAPAS.size) { Biquad2() }
    private val actuales = FloatArray(MsebInfo.N) { Float.NaN }

    // De-esser (sibilancia hacia −): pasa banda + envolventes
    private val bandaLf = Biquad2().also { it.fijar(Biquad2.coef(3, 6200.0, 1.3, 0.0, fs)) }
    private val bandaHf = Biquad2().also { it.fijar(Biquad2.coef(3, 9500.0, 1.3, 0.0, fs)) }
    private var envLf = 0.0; private var envHf = 0.0; private var envAncho = 0.0
    private var gLf = 1.0; private var gHf = 1.0

    // Transientes (respuesta de impulso)
    private var envRapida = 0.0; private var envLenta = 0.0; private var gT = 1.0

    private fun coefTiempo(ms: Double) = exp(-1.0 / (fs * ms / 1000.0))
    private val atq1 = coefTiempo(1.0); private val rel60 = coefTiempo(60.0)
    private val atq5 = coefTiempo(5.0); private val rel200 = coefTiempo(200.0)
    private val atq25 = coefTiempo(25.0); private val rel40 = coefTiempo(40.0)
    private val suav = coefTiempo(3.0)

    fun reiniciar() {
        etapas.forEach { it.reiniciar() }; bandaLf.reiniciar(); bandaHf.reiniciar()
        envLf = 0.0; envHf = 0.0; envAncho = 0.0; envRapida = 0.0; envLenta = 0.0
        gLf = 1.0; gHf = 1.0; gT = 1.0
    }

    private fun actualizar(v: FloatArray) {
        var cambio = false
        for (i in 0 until MsebInfo.N) if (v[i] != actuales[i]) { cambio = true; break }
        if (!cambio) return
        for ((k, e) in Biquad2.ETAPAS.withIndex()) {
            val ctrl = e[0].toInt()
            var t = v[ctrl] / 100.0
            if ((ctrl == MsebInfo.SIB_LF || ctrl == MsebInfo.SIB_HF) && t < 0) t = 0.0
            etapas[k].fijar(Biquad2.coef(e[1].toInt(), e[2], e[3], e[4] * t, fs))
        }
        v.copyInto(actuales)
    }

    fun procesar(buf: FloatArray, n: Int, v: FloatArray) {
        actualizar(v)
        val deLf = (-v[MsebInfo.SIB_LF] / 100.0).coerceAtLeast(0.0)
        val deHf = (-v[MsebInfo.SIB_HF] / 100.0).coerceAtLeast(0.0)
        val imp = v[MsebInfo.IMPULSO] / 100.0
        val activas = BooleanArray(etapas.size) { k ->
            val e = Biquad2.ETAPAS[k]; v[e[0].toInt()] != 0f
        }
        for (i in 0 until n) {
            var l = buf[2 * i].toDouble(); var r = buf[2 * i + 1].toDouble()
            for (k in etapas.indices) if (activas[k]) {
                l = etapas[k].proceso(l, 0); r = etapas[k].proceso(r, 1)
            }
            // De-esser dinámico: baja la banda solo cuando la "s" sobresale del resto
            if (deLf > 0 || deHf > 0) {
                val ancho = max(abs(l), abs(r))
                envAncho = if (ancho > envAncho) atq5 * envAncho + (1 - atq5) * ancho else rel200 * envAncho + (1 - rel200) * ancho
                if (deLf > 0) {
                    val bl = bandaLf.proceso(l, 0); val br = bandaLf.proceso(r, 1)
                    val e = max(abs(bl), abs(br))
                    envLf = if (e > envLf) atq1 * envLf + (1 - atq1) * e else rel60 * envLf + (1 - rel60) * e
                    val exceso = 20 * log10((envLf + 1e-9) / (0.3 * envAncho + 1e-9))
                    val obj = 10.0.pow(-deLf * exceso.coerceIn(0.0, 12.0) * 0.75 / 20)
                    gLf = suav * gLf + (1 - suav) * obj
                    l += (gLf - 1) * bl; r += (gLf - 1) * br
                }
                if (deHf > 0) {
                    val bl = bandaHf.proceso(l, 0); val br = bandaHf.proceso(r, 1)
                    val e = max(abs(bl), abs(br))
                    envHf = if (e > envHf) atq1 * envHf + (1 - atq1) * e else rel60 * envHf + (1 - rel60) * e
                    val exceso = 20 * log10((envHf + 1e-9) / (0.2 * envAncho + 1e-9))
                    val obj = 10.0.pow(-deHf * exceso.coerceIn(0.0, 12.0) * 0.75 / 20)
                    gHf = suav * gHf + (1 - suav) * obj
                    l += (gHf - 1) * bl; r += (gHf - 1) * br
                }
            }
            // Respuesta de impulso: realza (+) o suaviza (−) el ataque de los golpes
            if (imp != 0.0) {
                val x = max(abs(l), abs(r))
                envRapida = if (x > envRapida) atq1 * envRapida + (1 - atq1) * x else rel40 * envRapida + (1 - rel40) * x
                envLenta = if (x > envLenta) atq25 * envLenta + (1 - atq25) * x else rel40 * envLenta + (1 - rel40) * x
                val ataque = 20 * log10((envRapida + 1e-9) / (envLenta + 1e-9))
                val obj = 10.0.pow((imp * ataque).coerceIn(-4.0, 4.0) / 20)
                gT = suav * gT + (1 - suav) * obj
                l *= gT; r *= gT
            }
            buf[2 * i] = l.toFloat(); buf[2 * i + 1] = r.toFloat()
        }
    }
}

/**
 * "IA" local del MSEB: analiza la canción y propone los 10 controles.
 * - Espectro promedio (tercios de octava) comparado con el promedio de 127 canciones bien masterizadas;
 *   un optimizador (mínimos cuadrados con regularización) elige temperatura, bajos, grosor, sobretonos y aire.
 * - Con las pistas separadas: nivel de la voz frente al acompañamiento (Voz), "s" fuertes en la voz
 *   (Sibilancia LF/HF) y golpe de la batería (Respuesta de impulso).
 */
/** Los modos de la IA del MSEB. */
enum class ModoIa(val nombre: String) {
    EQUILIBRADA("equilibrada"), BAJOS("bajos"), NATURAL("natural"), BAJO_MAX("Bajo MAX")
}

/** Resultado de la IA: los 10 controles y los ajustes extra (Bajo MAX). */
class ResultadoIa(val modo: ModoIa, val valores: FloatArray, val extra: ExtraMseb)

object IaMseb {
    val CENTROS = DoubleArray(31) { 20.0 * 2.0.pow(it / 3.0) }
    /** Promedio y desviación de 127 canciones (herramientas/objetivo_mseb.py). */
    val OBJETIVO = floatArrayOf(-17.2f, -16.2f, -6.0f, 3.8f, 8.8f, 9.0f, 7.6f, 6.3f, 5.2f, 4.1f, 3.3f, 1.9f, 1.5f, 1.3f, 1.2f, 0.9f, 1.0f, 0.6f, -0.2f, -0.7f, -1.8f, -2.4f, -3.1f, -3.4f, -4.0f, -3.6f, -3.6f, -4.5f, -7.0f, -11.7f, -20.3f)
    val DESVIACION = floatArrayOf(7.0f, 7.0f, 6.3f, 5.5f, 4.0f, 3.4f, 3.1f, 2.8f, 3.0f, 3.0f, 2.6f, 2.3f, 2.6f, 2.5f, 2.3f, 2.0f, 2.0f, 2.0f, 1.9f, 1.7f, 1.8f, 2.1f, 1.9f, 2.1f, 2.2f, 2.3f, 2.6f, 2.6f, 3.0f, 4.2f, 10.1f)

    /** Espectro promedio en tercios de octava (dB, normalizado a la media de 200 Hz–5 kHz). */
    fun ltas(mono: (Long) -> Float, frames: Long): FloatArray {
        val n = 4096
        val fft = FftReal(n)
        val v = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
        val x = FloatArray(n); val re = FloatArray(n / 2 + 1); val im = FloatArray(n / 2 + 1)
        val p = DoubleArray(n / 2 + 1)
        val marcos = (frames / n).toInt()
        val paso = max(1, marcos / 1500)   // como mucho ~1500 cuadros
        var usados = 0
        var m = 0
        while (m < marcos) {
            var e = 0.0
            for (i in 0 until n) { val s = mono(m.toLong() * n + i); x[i] = s * v[i]; e += s * s }
            if (sqrt(e / n) >= 1e-3) {
                fft.directa(x, 0, re, im)
                for (k in 0..n / 2) p[k] += (re[k] * re[k] + im[k] * im[k]).toDouble()
                usados++
            }
            m += paso
        }
        val res = FloatArray(31)
        for ((b, c) in CENTROS.withIndex()) {
            val a = c / 2.0.pow(1 / 6.0); val z = c * 2.0.pow(1 / 6.0)
            var s = 0.0; var cnt = 0
            for (k in 0..n / 2) { val f = k * 44100.0 / n; if (f >= a && f < z) { s += p[k]; cnt++ } }
            if (cnt == 0) { val k = (c * n / 44100.0).toInt().coerceIn(0, n / 2); s = p[k]; cnt = 1 }
            res[b] = (10 * log10(s / cnt / max(1, usados) * (z - a) + 1e-20)).toFloat()
        }
        var ref = 0.0; var nr = 0
        for (b in 0 until 31) if (CENTROS[b] in 200.0..5000.0) { ref += res[b]; nr++ }
        for (b in 0 until 31) res[b] -= (ref / nr).toFloat()
        return res
    }

    private fun resolver(a: Array<DoubleArray>, y: DoubleArray): DoubleArray {
        val n = y.size
        val m = Array(n) { i -> DoubleArray(n + 1) { j -> if (j < n) a[i][j] else y[i] } }
        for (c in 0 until n) {
            var piv = c
            for (r in c + 1 until n) if (abs(m[r][c]) > abs(m[piv][c])) piv = r
            val t = m[c]; m[c] = m[piv]; m[piv] = t
            if (abs(m[c][c]) < 1e-12) continue
            for (r in 0 until n) if (r != c) {
                val f = m[r][c] / m[c][c]
                for (j in c..n) m[r][j] -= f * m[c][j]
            }
        }
        return DoubleArray(n) { if (abs(m[it][it]) < 1e-12) 0.0 else m[it][n] / m[it][it] }
    }

    private fun redondo(x: Double) = ((x / 5).let { kotlin.math.round(it) } * 5).toFloat().coerceIn(-100f, 100f)

    /**
     * @param mezcla mono de la canción completa
     * @param voz mono de la voz separada; [acomp] mono de todo lo demás; [bateria] mono de la batería
     */
    fun analizar(
        mezcla: (Long) -> Float, voz: ((Long) -> Float)?, acomp: ((Long) -> Float)?, bateria: ((Long) -> Float)?,
        frames: Long,
    ): FloatArray = analizarModo(ModoIa.EQUILIBRADA, mezcla, voz, acomp, bateria, null, frames).valores

    /**
     * @param bajo mono de la pista de bajo (para el modo Bajo MAX)
     */
    fun analizarModo(
        modo: ModoIa,
        mezcla: (Long) -> Float, voz: ((Long) -> Float)?, acomp: ((Long) -> Float)?, bateria: ((Long) -> Float)?,
        bajo: ((Long) -> Float)?, frames: Long,
    ): ResultadoIa {
        val res = FloatArray(MsebInfo.N)
        // Objetivo según el modo: "bajos" y "Bajo MAX" piden más sub-graves y graves, y menos barro (160–400 Hz)
        val obj = OBJETIVO.copyOf()
        if (modo == ModoIa.BAJOS || modo == ModoIa.BAJO_MAX) {
            for (b in 1..5) obj[b] += 3f
            for (b in 6..8) obj[b] += 2f
            for (b in 9..13) obj[b] -= 1.5f
        }
        val cuanto = if (modo == ModoIa.NATURAL) 0.4 else 0.6
        // 1) Espectro → controles de ecualización
        val l = ltas(mezcla, frames)
        val vars = intArrayOf(MsebInfo.TEMPERATURA, MsebInfo.EXT_BAJOS, MsebInfo.TEXTURA_BAJOS, MsebInfo.GROSOR,
            MsebInfo.SOBRETONOS, MsebInfo.AIRE)
        val R = Array(31) { DoubleArray(vars.size) }
        for ((j, ctrl) in vars.withIndex()) for (e in Biquad2.ETAPAS) if (e[0].toInt() == ctrl) {
            val c = Biquad2.coef(e[1].toInt(), e[2], e[3], e[4], 44100.0)
            for (b in 0 until 31) R[b][j] += Biquad2.respuestaDb(c, CENTROS[b], 44100.0)
        }
        val A = Array(vars.size) { DoubleArray(vars.size) }
        val y = DoubleArray(vars.size)
        for (b in 2..29) {
            val w = 1.0 / (DESVIACION[b] * DESVIACION[b])
            val d = (l[b] - obj[b]).toDouble().coerceIn(-15.0, 15.0)
            for (i in vars.indices) {
                y[i] -= w * R[b][i] * d
                for (j in vars.indices) A[i][j] += w * R[b][i] * R[b][j]
            }
        }
        var traza = 0.0; for (i in vars.indices) traza += A[i][i]
        for (i in vars.indices) A[i][i] += 0.6 * traza / vars.size    // regularización: corregir con moderación
        val s = resolver(A, y)
        for ((j, ctrl) in vars.withIndex()) res[ctrl] = redondo((s[j] * 100 * cuanto).coerceIn(-60.0, 60.0))

        // 2) Voz frente al acompañamiento (solo donde hay voz)
        if (voz != null && acomp != null) {
            val bloque = 4410
            val nb = (frames / bloque).toInt()
            var sv = 0.0; var sa = 0.0; var activos = 0
            val ev = DoubleArray(nb)
            for (k in 0 until nb) { var e = 0.0; var i = 0; while (i < bloque) { val q = voz(k.toLong() * bloque + i); e += q * q; i += 4 }; ev[k] = e }
            val umbral = (ev.sorted().getOrElse((nb * 0.9).toInt()) { 0.0 }) * 0.05
            for (k in 0 until nb) if (ev[k] > umbral && ev[k] > 1e-9) {
                var e = 0.0; var i = 0
                while (i < bloque) { val q = acomp(k.toLong() * bloque + i); e += q * q; i += 4 }
                sv += ev[k]; sa += e; activos++
            }
            if (activos > 10 && sa > 0) {
                val ratioDb = 10 * log10(sv / sa)          // voz − acompañamiento
                val objetivo = -2.0                        // la voz un poco por debajo del resto, como en la mayoría de mezclas
                res[MsebInfo.VOZ] = redondo(((objetivo - ratioDb) / MsebInfo.VOZ_DB * 100 * 0.5).coerceIn(-40.0, 40.0))
            }
            // 3) Sibilancia en la voz aislada (picos de "s" frente al cuerpo de la voz)
            val n = 1024
            val fft = FftReal(n)
            val x = FloatArray(n); val re = FloatArray(n / 2 + 1); val im = FloatArray(n / 2 + 1)
            val ratiosLf = ArrayList<Double>(); val ratiosHf = ArrayList<Double>()
            val paso = max(n.toLong(), frames / 3000)
            var p = 0L
            while (p + n < frames) {
                var e = 0.0
                for (i in 0 until n) { val q = voz(p + i); x[i] = q; e += q * q }
                if (e / n > 1e-6) {
                    fft.directa(x, 0, re, im)
                    fun banda(a: Double, b: Double): Double {
                        var s2 = 0.0
                        for (k in (a * n / 44100).toInt()..(b * n / 44100).toInt()) s2 += re[k] * re[k] + im[k] * im[k]
                        return s2
                    }
                    val cuerpo = banda(300.0, 3500.0) + 1e-12
                    ratiosLf += 10 * log10(banda(5000.0, 7500.0) / cuerpo + 1e-12)
                    ratiosHf += 10 * log10(banda(7500.0, 11500.0) / cuerpo + 1e-12)
                }
                p += paso
            }
            fun p97(l2: ArrayList<Double>) = l2.sorted().getOrElse((l2.size * 0.97).toInt()) { -30.0 }
            if (ratiosLf.size > 30) {
                // Las "s" normales quedan entre +0 y +8 dB sobre el cuerpo de la voz (medido en voces reales).
                // Más que eso → negativo (de-esser); voz apagada → un poco positivo.
                res[MsebInfo.SIB_LF] = redondo(((6.0 - p97(ratiosLf)) / 6 * 100 * 0.5).coerceIn(-50.0, 15.0))
                res[MsebInfo.SIB_HF] = redondo(((4.0 - p97(ratiosHf)) / 6 * 100 * 0.5).coerceIn(-50.0, 15.0))
            }
        }

        // 4) Golpe de la batería: factor de cresta (pico frente a RMS en ventanas de 50 ms)
        if (bateria != null) {
            val w = 2205
            val crestas = ArrayList<Double>()
            var k = 0L
            val paso = max(w.toLong(), frames / 2000)
            while (k + w < frames) {
                var pk = 0.0; var e = 0.0
                for (i in 0 until w) { val q = abs(bateria(k + i).toDouble()); if (q > pk) pk = q; e += q * q }
                val rms = sqrt(e / w)
                if (rms > 1e-3) crestas += 20 * log10(pk / rms)
                k += paso
            }
            if (crestas.size > 30) {
                val mediana = crestas.sorted()[crestas.size / 2]
                // muy comprimida (poca cresta) → más ataque; demasiado picuda → algo más musical
                res[MsebInfo.IMPULSO] = redondo(((9.0 - mediana) / 4 * 100 * 0.6).coerceIn(-30.0, 40.0))
            }
        }

        // 5) Retoques de cada modo
        fun ajustar(i: Int, f: (Float) -> Float) { res[i] = redondo(f(res[i]).toDouble()) }
        when (modo) {
            ModoIa.EQUILIBRADA -> {}
            ModoIa.BAJOS, ModoIa.BAJO_MAX -> {
                // graves definidos: más extensión, bajo "rápido" (sin retumbe), menos barro y más ataque
                ajustar(MsebInfo.EXT_BAJOS) { max(it, 30f) }
                ajustar(MsebInfo.TEXTURA_BAJOS) { (it - 20f).coerceIn(-40f, 20f) }
                ajustar(MsebInfo.GROSOR) { min(it, -10f) }
                ajustar(MsebInfo.IMPULSO) { max(it, 20f) }
                ajustar(MsebInfo.TEMPERATURA) { min(it, 10f) }
                if (modo == ModoIa.BAJO_MAX) ajustar(MsebInfo.EXT_BAJOS) { min(it, 40f) }
            }
            ModoIa.NATURAL -> {
                // poco ecualizador y más detalle: sin barro, un poco de aire y presencia, ataques limpios
                for (i in intArrayOf(MsebInfo.TEMPERATURA, MsebInfo.EXT_BAJOS, MsebInfo.TEXTURA_BAJOS, MsebInfo.VOZ)) ajustar(i) { it / 2 }
                ajustar(MsebInfo.GROSOR) { (min(it, 0f) - 10f).coerceAtLeast(-40f) }
                ajustar(MsebInfo.AIRE) { max(it, 10f) }
                ajustar(MsebInfo.SOBRETONOS) { max(it, 5f) }
                ajustar(MsebInfo.IMPULSO) { it.coerceIn(0f, 25f) }
                ajustar(MsebInfo.SIB_LF) { min(it, 0f) }
                ajustar(MsebInfo.SIB_HF) { min(it, 0f) }
            }
        }
        // 6) Sin saturar: volumen general justo; si hace falta bajar más de 6 dB, se suavizan los realces
        val sim = Simulador(mezcla, bajo, bateria, frames)
        var extra = ExtraMseb()
        for (intento in 0 until 4) {
            val m0 = sim.master(res, 0.0, false)
            if (m0 >= -6.0 || intento == 3) { extra = ExtraMseb(0f, false, medio(m0)); break }
            for (i in res.indices) if (res[i] > 0) res[i] = redondo(res[i] * 0.75)
        }
        if (modo == ModoIa.BAJO_MAX && bajo != null && bateria != null) extra = bajoMaximo(res, l, sim)
        return ResultadoIa(modo, res, extra)
    }

    private fun medio(db: Double) = (kotlin.math.floor(db * 2) / 2).toFloat()

    /** Simula la mezcla final (en mono) para saber cuánto bajar el volumen general y no saturar. */
    private class Simulador(
        val mezcla: (Long) -> Float, val bajo: ((Long) -> Float)?, val bateria: ((Long) -> Float)?, val frames: Long,
    ) {
        /** Volumen general (dB ≤ 0) para que el 99,5 % de los bloques quede bajo 0,89 tras MSEB y Bajo MAX. */
        fun master(valores: FloatArray, g: Double, limpiar: Boolean): Double {
            val n = 4096
            val bloques = (frames / n).toInt()
            if (bloques < 4) return 0.0
            val paso = max(1, bloques / 150)
            val separar = (g != 0.0 || limpiar) && bajo != null && bateria != null
            val fB = Biquad2().also { it.fijar(Biquad2.coef(1, 120.0, 0.707, g, 44100.0)) }
            val fT = Biquad2().also { it.fijar(Biquad2.coef(1, 70.0, 0.707, 0.6 * g, 44100.0)) }
            val fR = Biquad2().also { it.fijar(Biquad2.coef(4, 80.0, 0.707, 0.0, 44100.0)) }
            val m = Mseb()
            val buf = FloatArray(n * 2)
            val picos = ArrayList<Float>()
            var k = 0
            while (k < bloques) {
                val ini = k.toLong() * n
                for (i in 0 until n) {
                    val x = ini + i
                    val y = if (separar) {
                        val vb = bajo!!(x).toDouble(); val vt = bateria!!(x).toDouble()
                        val resto = mezcla(x) - vb - vt
                        (if (limpiar) fR.proceso(resto, 0) else resto) + fB.proceso(vb, 0) + fT.proceso(vt, 0)
                    } else mezcla(x).toDouble()
                    buf[2 * i] = y.toFloat(); buf[2 * i + 1] = y.toFloat()
                }
                m.procesar(buf, n, valores)
                var p = 0f
                for (v in buf) p = max(p, abs(v))
                picos += p
                k += paso
            }
            picos.sort()
            val pico = picos[(picos.size * 0.995).toInt().coerceAtMost(picos.size - 1)] * 1.12  // +1 dB de margen estéreo
            return min(0.0, 20 * log10(0.89 / max(pico.toDouble(), 1e-6)))
        }
    }

    /**
     * Bajo MAX: la mayor subida del bajo (repisa de 120 Hz solo en la pista de bajo, y 60 % al golpe grave de la
     * batería) que no ensucie ni sature. Al resto de pistas se le limpian los graves (pasa altos de 80 Hz).
     * - No ensuciar: los graves de la mezcla no pasan de +6 dB sobre el promedio de referencia.
     * - No saturar: por el bajo, el volumen general baja como mucho 4 dB más (y nunca más de [PISO_BAJO_MAX] dB).
     * - Si la canción ya venía sin espacio (los otros realces se comían el margen), primero se suavizan los
     *   realces que compiten con el bajo (Textura, Impulso, Ext. bajos, Aire, Sobretonos) y se vuelve a intentar.
     */
    private fun bajoMaximo(valores: FloatArray, l: FloatArray, sim: Simulador): ExtraMseb {
        var dGraves = 0.0
        for (b in 3..7) dGraves += (l[b] - OBJETIVO[b])
        dGraves /= 5
        val topeBarro = (6.0 - dGraves).coerceIn(0.0, 12.0)
        val ganancias = doubleArrayOf(12.0, 11.0, 10.0, 9.0, 8.0, 7.0, 6.0, 5.0, 4.0, 3.0, 2.0)
        val compiten = intArrayOf(MsebInfo.TEXTURA_BAJOS, MsebInfo.IMPULSO, MsebInfo.EXT_BAJOS, MsebInfo.AIRE, MsebInfo.SOBRETONOS)
        var mejor: ExtraMseb? = null
        var mejorValores = valores.copyOf()
        val v = valores.copyOf()
        for (intento in 0 until 3) {
            val m0 = sim.master(v, 0.0, true)
            val piso = max(PISO_BAJO_MAX, m0 - 4.0)
            var hallado: ExtraMseb? = null
            for (g in ganancias) {
                if (g > topeBarro + 1e-9) continue
                if (mejor != null && g <= mejor.bajoMaxDb + 1e-9) break   // ya no mejora
                val m = sim.master(v, g, true)
                if (m >= piso) { hallado = ExtraMseb(g.toFloat(), true, medio(m)); break }
            }
            if (hallado != null) { mejor = hallado; mejorValores = v.copyOf() }
            if (mejor == null && intento == 2) mejor = ExtraMseb(0f, true, medio(max(PISO_BAJO_MAX, m0)))
            // Con 6 dB o más (o tope de barro alcanzado) ya está bien; si no, suavizar lo que compite
            if (mejor != null && (mejor.bajoMaxDb >= min(6.0, topeBarro) - 1e-9)) break
            var algo = false
            for (i in compiten) if (v[i] > 0f) { v[i] = redondo(v[i] * 0.5); algo = true }
            if (!algo) break
        }
        mejorValores.copyInto(valores)
        return mejor ?: ExtraMseb(0f, true, medio(max(PISO_BAJO_MAX, sim.master(valores, 0.0, true))))
    }

    /** Lo más que baja el volumen general en Bajo MAX (dB). */
    private const val PISO_BAJO_MAX = -8.0

    fun resumen(r: ResultadoIa): String {
        val e = r.extra
        val partes = ArrayList<String>()
        if (r.modo == ModoIa.BAJO_MAX) {
            partes += if (e.bajoMaxDb > 0) "bajo +${"%.0f".format(e.bajoMaxDb)} dB sin tocar voces ni instrumentos"
            else "no cabía más bajo sin ensuciar"
            if (e.limpiar) partes += "graves limpios en voces e instrumentos"
            if (e.masterDb < -0.4f) partes += "volumen general ${"%.1f".format(e.masterDb)} dB para no saturar"
        }
        return "IA ${r.modo.nombre}: " + (partes + resumen(r.valores)).joinToString(" · ")
    }

    /** Explicación corta de lo que hizo la IA (para mostrar en pantalla). */
    fun resumen(v: FloatArray): String {
        val partes = ArrayList<String>()
        for (i in 0 until MsebInfo.N) if (abs(v[i]) >= 15) {
            val hacia = if (v[i] > 0) MsebInfo.DERECHA[i] else MsebInfo.IZQUIERDA[i]
            partes += "${MsebInfo.TITULOS[i]} → ${hacia.lowercase()}"
        }
        return if (partes.isEmpty()) "La canción ya está muy equilibrada: casi no hubo que mover nada."
        else partes.joinToString(" · ")
    }
}
