package com.isolatemusic.frequencies.audio

import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.min

/**
 * FLAC propio (sin librerías): lector exacto bit a bit (sirve también para mirar los bits bajos, p. ej. MQA)
 * y codificador con predictor fijo de orden 0–4, decorrelación estéreo y Rice por particiones.
 */

/** Un bloque de metadatos FLAC tal cual (tipo + contenido), para copiarlo al archivo nuevo. */
class BloqueMeta(val tipo: Int, val datos: ByteArray)

class InfoFlac(
    val minBloque: Int, val maxBloque: Int, val sr: Int, val canales: Int, val bits: Int,
    val totalMuestras: Long, val md5: ByteArray, val bloques: List<BloqueMeta>,
) {
    companion object {
        const val STREAMINFO = 0
        const val VORBIS_COMMENT = 4
        const val PICTURE = 6
    }
}

// ----------------------------------------------------------------------
// Lectura de bits
// ----------------------------------------------------------------------

class LectorBits(private val ins: InputStream) {
    private val buf = ByteArray(1 shl 16)
    private var n = 0
    private var p = 0
    private var cache = 0L
    private var bits = 0
    /** Bytes consumidos del flujo (para saber dónde empieza cada cuadro). */
    var leidos = 0L
        private set

    fun byte(): Int {
        if (p == n) {
            n = ins.read(buf)
            p = 0
            if (n <= 0) { n = 0; return -1 }
        }
        leidos++
        return buf[p++].toInt() and 0xff
    }

    fun bits(k: Int): Long {
        if (k == 0) return 0
        while (bits < k) {
            val b = byte()
            if (b < 0) throw EOFException()
            cache = (cache shl 8) or b.toLong()
            bits += 8
        }
        bits -= k
        return (cache ushr bits) and ((1L shl k) - 1)
    }

    fun conSigno(k: Int): Long {
        if (k == 0) return 0
        val v = bits(k)
        return if (v and (1L shl (k - 1)) != 0L) v - (1L shl k) else v
    }

    fun unario(): Int {
        var c = 0
        while (true) {
            if (bits == 0) {
                val b = byte()
                if (b < 0) throw EOFException()
                cache = b.toLong(); bits = 8
            }
            val resto = cache and ((1L shl bits) - 1)
            if (resto == 0L) { c += bits; bits = 0; continue }
            val ceros = java.lang.Long.numberOfLeadingZeros(resto) - (64 - bits)
            c += ceros
            bits -= ceros + 1
            return c
        }
    }

    fun alinear() { bits -= bits % 8 }
    val alineado: Boolean get() = bits % 8 == 0
    fun bytes(k: Int): ByteArray = ByteArray(k) { bits(8).toByte() }
}

// ----------------------------------------------------------------------
// Lector FLAC
// ----------------------------------------------------------------------

/** Lee un FLAC entero, cuadro a cuadro, con las muestras exactas (enteros). Hasta 24 bits. */
class LectorFlac(ins: InputStream) {
    private val r = LectorBits(ins)
    val info: InfoFlac
    /** Muestras del último cuadro leído, por canal. */
    var muestras: Array<IntArray> = emptyArray()
        private set
    private var res = LongArray(0)

    init {
        // ID3v2 delante del FLAC (algunas tiendas lo ponen)
        var m = r.bytes(4)
        if (m[0] == 'I'.code.toByte() && m[1] == 'D'.code.toByte() && m[2] == '3'.code.toByte()) {
            val vf = r.bytes(2)   // revisión + banderas (la cabecera ID3 mide 10 bytes)
            val t = r.bytes(4).fold(0L) { a, b -> (a shl 7) or (b.toLong() and 0x7f) }
            val pie = if (vf[1].toInt() and 0x10 != 0) 10 else 0
            for (i in 0 until t + pie) r.bits(8)
            m = r.bytes(4)
        }
        require(String(m, Charsets.ISO_8859_1) == "fLaC") { "No es un archivo FLAC" }
        val bloques = ArrayList<BloqueMeta>()
        var ultimo = false
        var si: ByteArray? = null
        while (!ultimo) {
            ultimo = r.bits(1) == 1L
            val tipo = r.bits(7).toInt()
            val largo = r.bits(24).toInt()
            val d = r.bytes(largo)
            if (tipo == InfoFlac.STREAMINFO) si = d
            bloques += BloqueMeta(tipo, d)
        }
        val s = LectorBits(si!!.inputStream())
        val minB = s.bits(16).toInt(); val maxB = s.bits(16).toInt()
        s.bits(24); s.bits(24)
        val sr = s.bits(20).toInt(); val ch = s.bits(3).toInt() + 1; val bps = s.bits(5).toInt() + 1
        val total = s.bits(36)
        val md5 = s.bytes(16)
        info = InfoFlac(minB, maxB, sr, ch, bps, total, md5, bloques)
        require(bps <= 24) { "FLAC de $bps bits no soportado" }
    }

    /** Lee el siguiente cuadro. Devuelve cuántas muestras por canal trae (0 = fin). */
    fun siguiente(): Int {
        // Sincronía (0xFFF8 / 0xFFF9), alineada a byte
        var b0 = -1
        while (true) {
            val b = r.byte()
            if (b < 0) return 0
            if (b0 == 0xFF && (b == 0xF8 || b == 0xF9)) break
            b0 = b
        }
        val codBloque = r.bits(4).toInt()
        val codSr = r.bits(4).toInt()
        val codCanal = r.bits(4).toInt()
        val codBits = r.bits(3).toInt()
        r.bits(1)
        // número de cuadro/muestra en "UTF-8"
        var x = r.bits(8).toInt()
        var extra = 0
        while (x and 0x80 != 0) { extra++; x = x shl 1 and 0xff }
        if (extra > 1) for (i in 1 until extra) r.bits(8)
        val n = when (codBloque) {
            1 -> 192
            in 2..5 -> 576 shl (codBloque - 2)
            6 -> r.bits(8).toInt() + 1
            7 -> r.bits(16).toInt() + 1
            in 8..15 -> 256 shl (codBloque - 8)
            else -> info.maxBloque
        }
        when (codSr) { 12 -> r.bits(8); 13, 14 -> r.bits(16) }
        r.bits(8) // CRC-8
        val bps = when (codBits) { 1 -> 8; 2 -> 12; 4 -> 16; 5 -> 20; 6 -> 24; 7 -> 32; else -> info.bits }
        val canales = if (codCanal < 8) codCanal + 1 else 2
        if (muestras.size != canales || muestras[0].size < n) muestras = Array(canales) { IntArray(maxOf(n, info.maxBloque)) }
        for (c in 0 until canales) {
            val lateral = (codCanal == 8 && c == 1) || (codCanal == 9 && c == 0) || (codCanal == 10 && c == 1)
            subcuadro(muestras[c], n, if (lateral) bps + 1 else bps)
        }
        r.alinear()
        r.bits(16) // CRC-16
        val a = muestras
        when (codCanal) {
            8 -> for (i in 0 until n) a[1][i] = a[0][i] - a[1][i]
            9 -> for (i in 0 until n) a[0][i] = a[0][i] + a[1][i]
            10 -> for (i in 0 until n) {
                val s = a[1][i]
                val mid = (a[0][i] shl 1) or (s and 1)
                a[0][i] = (mid + s) shr 1
                a[1][i] = (mid - s) shr 1
            }
        }
        return n
    }

    private fun subcuadro(s: IntArray, n: Int, bpsIn: Int) {
        r.bits(1)
        val tipo = r.bits(6).toInt()
        var desperdicio = 0
        if (r.bits(1) == 1L) desperdicio = r.unario() + 1
        val bps = bpsIn - desperdicio
        when {
            tipo == 0 -> { val v = r.conSigno(bps).toInt(); s.fill(v, 0, n) }
            tipo == 1 -> for (i in 0 until n) s[i] = r.conSigno(bps).toInt()
            tipo in 8..12 -> {
                val orden = tipo - 8
                for (i in 0 until orden) s[i] = r.conSigno(bps).toInt()
                residuo(n, orden)
                when (orden) {
                    0 -> for (i in 0 until n) s[i] = res[i].toInt()
                    1 -> for (i in 1 until n) s[i] = (res[i] + s[i - 1]).toInt()
                    2 -> for (i in 2 until n) s[i] = (res[i] + 2L * s[i - 1] - s[i - 2]).toInt()
                    3 -> for (i in 3 until n) s[i] = (res[i] + 3L * s[i - 1] - 3L * s[i - 2] + s[i - 3]).toInt()
                    4 -> for (i in 4 until n) s[i] = (res[i] + 4L * s[i - 1] - 6L * s[i - 2] + 4L * s[i - 3] - s[i - 4]).toInt()
                }
            }
            tipo >= 32 -> {
                val orden = tipo - 31
                for (i in 0 until orden) s[i] = r.conSigno(bps).toInt()
                val prec = r.bits(4).toInt() + 1
                val corr = r.conSigno(5).toInt()
                val coef = LongArray(orden) { r.conSigno(prec) }
                residuo(n, orden)
                for (i in orden until n) {
                    var suma = 0L
                    for (j in 0 until orden) suma += coef[j] * s[i - 1 - j]
                    s[i] = (res[i] + (suma shr corr)).toInt()
                }
            }
            else -> error("Subcuadro FLAC reservado ($tipo)")
        }
        if (desperdicio > 0) for (i in 0 until n) s[i] = s[i] shl desperdicio
    }

    private fun residuo(n: Int, orden: Int) {
        if (res.size < n) res = LongArray(n)
        val metodo = r.bits(2).toInt()
        val bitsParam = if (metodo == 0) 4 else 5
        val escape = if (metodo == 0) 15 else 31
        val po = r.bits(4).toInt()
        val porPart = n shr po
        var i = orden
        for (p in 0 until (1 shl po)) {
            val cuantas = if (p == 0) porPart - orden else porPart
            val k = r.bits(bitsParam).toInt()
            if (k == escape) {
                val nb = r.bits(5).toInt()
                for (j in 0 until cuantas) res[i++] = r.conSigno(nb)
            } else {
                for (j in 0 until cuantas) {
                    val q = r.unario().toLong()
                    val u = (q shl k) or r.bits(k)
                    res[i++] = (u ushr 1) xor -(u and 1)
                }
            }
        }
    }

    companion object {
        /** Solo los metadatos (rápido): abre, lee la cabecera y cierra. */
        fun leerInfo(ins: InputStream): InfoFlac = ins.use { LectorFlac(it).info }
    }
}

// ----------------------------------------------------------------------
// Escritura de bits y CRC
// ----------------------------------------------------------------------

class EscritorBits(cap: Int = 1 shl 16) {
    var buf = ByteArray(cap)
    var largo = 0
        private set
    private var acc = 0L
    private var nb = 0

    private fun byte(b: Int) {
        if (largo == buf.size) buf = buf.copyOf(buf.size * 2)
        buf[largo++] = b.toByte()
    }

    fun poner(v: Long, k: Int) {
        if (k == 0) return
        if (k > 32) { poner(v ushr 32, k - 32); poner(v and 0xffffffffL, 32); return }
        acc = (acc shl k) or (v and ((1L shl k) - 1))
        nb += k
        while (nb >= 8) { nb -= 8; byte((acc ushr nb).toInt() and 0xff) }
    }

    fun unario(q: Long) {
        var z = q
        while (z >= 32) { poner(0, 32); z -= 32 }
        poner(1, (z + 1).toInt())
    }

    fun alinear() { if (nb > 0) poner(0, 8 - nb) }
    fun bytes(): ByteArray = buf.copyOf(largo)
}

object Crc {
    private val t8 = IntArray(256) { i ->
        var c = i
        repeat(8) { c = if (c and 0x80 != 0) (c shl 1) xor 0x07 else c shl 1 }
        c and 0xff
    }
    private val t16 = IntArray(256) { i ->
        var c = i shl 8
        repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x8005 else c shl 1 }
        c and 0xffff
    }
    fun crc8(b: ByteArray, desde: Int, hasta: Int): Int {
        var c = 0
        for (i in desde until hasta) c = t8[c xor (b[i].toInt() and 0xff)]
        return c
    }
    fun crc16(b: ByteArray, desde: Int, hasta: Int): Int {
        var c = 0
        for (i in desde until hasta) c = ((c shl 8) xor t16[(c ushr 8) xor (b[i].toInt() and 0xff)]) and 0xffff
        return c
    }
}

// ----------------------------------------------------------------------
// Codificador FLAC
// ----------------------------------------------------------------------

/**
 * Escribe un FLAC válido en [archivo] (necesita poder volver atrás para el STREAMINFO final).
 * [metadatos]: bloques a copiar del original (VORBIS_COMMENT, PICTURE…).
 * Las muestras se pasan como enteros ya cuantizados a [bits].
 */
class EscritorFlac(
    private val archivo: File, private val sr: Int, private val canales: Int, private val bits: Int,
    metadatos: List<BloqueMeta> = emptyList(), hilos: Int = Runtime.getRuntime().availableProcessors().coerceIn(1, 8),
) : AutoCloseable {
    companion object { const val BLOQUE = 4096; private const val LOTE = 64 }

    private val raf = RandomAccessFile(archivo, "rw").also { it.setLength(0) }
    private val md5 = MessageDigest.getInstance("MD5")
    private val pool: ExecutorService = Executors.newFixedThreadPool(hilos)
    private val pendientes = ArrayList<Array<IntArray>>()
    private val actual = Array(canales) { IntArray(BLOQUE) }
    private var enActual = 0
    private var numCuadro = 0L
    private var total = 0L
    private var minCuadro = Int.MAX_VALUE
    private var maxCuadro = 0
    private val posInfo: Long
    private val bytesMuestra = (bits + 7) / 8
    private val md5buf = ByteArray(BLOQUE * canales * bytesMuestra)

    init {
        require(canales in 1..2 && bits in 4..24)
        raf.write("fLaC".toByteArray(Charsets.ISO_8859_1))
        val extra = metadatos.filter { it.tipo != InfoFlac.STREAMINFO && it.tipo != 1 /*padding*/ && it.tipo != 3 /*seektable*/ }
        raf.write(byteArrayOf((if (extra.isEmpty()) 0x80 else 0).toByte(), 0, 0, 34))
        posInfo = raf.filePointer
        raf.write(ByteArray(34))
        for ((i, b) in extra.withIndex()) {
            val ultimo = i == extra.size - 1
            val l = b.datos.size
            raf.write(byteArrayOf(((if (ultimo) 0x80 else 0) or b.tipo).toByte(), (l shr 16).toByte(), (l shr 8).toByte(), l.toByte()))
            raf.write(b.datos)
        }
    }

    /** Agrega [n] muestras por canal. */
    fun escribir(m: Array<IntArray>, n: Int) {
        var hecho = 0
        while (hecho < n) {
            val cabe = min(BLOQUE - enActual, n - hecho)
            for (c in 0 until canales) System.arraycopy(m[c], hecho, actual[c], enActual, cabe)
            enActual += cabe; hecho += cabe
            if (enActual == BLOQUE) cerrarBloque()
        }
    }

    private fun cerrarBloque() {
        if (enActual == 0) return
        val b = Array(canales) { actual[it].copyOf(enActual) }
        // MD5 de las muestras (little-endian, intercaladas)
        var k = 0
        for (i in 0 until enActual) for (c in 0 until canales) {
            var v = b[c][i]
            for (j in 0 until bytesMuestra) { md5buf[k++] = v.toByte(); v = v shr 8 }
        }
        md5.update(md5buf, 0, k)
        total += enActual
        pendientes += b
        enActual = 0
        if (pendientes.size >= LOTE) vaciar()
    }

    private fun vaciar() {
        val base = numCuadro
        val tareas = pendientes.mapIndexed { i, b -> pool.submit(Callable { CodificadorCuadro.cuadro(base + i, b, sr, bits) }) }
        for (t in tareas) {
            val d = t.get()
            raf.write(d)
            minCuadro = min(minCuadro, d.size); maxCuadro = maxOf(maxCuadro, d.size)
        }
        numCuadro += pendientes.size
        pendientes.clear()
    }

    override fun close() {
        try {
            cerrarBloque()
            vaciar()
            val w = EscritorBits(64)
            val bloqueMin = if (total < BLOQUE) total.toInt().coerceAtLeast(16) else BLOQUE
            w.poner(bloqueMin.toLong(), 16); w.poner(BLOQUE.toLong(), 16)
            w.poner(if (minCuadro == Int.MAX_VALUE) 0 else minCuadro.toLong(), 24); w.poner(maxCuadro.toLong(), 24)
            w.poner(sr.toLong(), 20); w.poner((canales - 1).toLong(), 3); w.poner((bits - 1).toLong(), 5)
            w.poner(total, 36)
            for (b in md5.digest()) w.poner(b.toLong() and 0xff, 8)
            raf.seek(posInfo)
            raf.write(w.bytes())
        } finally {
            pool.shutdown()
            raf.close()
        }
    }
}

/** Codifica un cuadro FLAC (función pura, se usa en paralelo). */
object CodificadorCuadro {
    private fun codSr(sr: Int) = when (sr) {
        88200 -> 1; 176400 -> 2; 192000 -> 3; 8000 -> 4; 16000 -> 5; 22050 -> 6; 24000 -> 7
        32000 -> 8; 44100 -> 9; 48000 -> 10; 96000 -> 11; else -> 0
    }

    private fun codBits(b: Int) = when (b) { 8 -> 1; 12 -> 2; 16 -> 4; 20 -> 5; 24 -> 6; else -> 0 }

    fun cuadro(num: Long, ch: Array<IntArray>, sr: Int, bits: Int): ByteArray {
        val n = ch[0].size
        val w = EscritorBits(n * ch.size * 4 + 64)
        // Elegir decorrelación estéreo
        var modo = ch.size - 1
        var a: IntArray = ch[0]; var b: IntArray? = if (ch.size > 1) ch[1] else null
        var bitsA = bits; var bitsB = bits
        if (ch.size == 2) {
            val l = ch[0]; val r = ch[1]
            val lado = IntArray(n) { l[it] - r[it] }
            val medio = IntArray(n) { (l[it] + r[it]) shr 1 }
            val cL = costoAprox(l); val cR = costoAprox(r); val cS = costoAprox(lado); val cM = costoAprox(medio)
            val opciones = longArrayOf(cL + cR, cL + cS, cS + cR, cM + cS)
            var mejor = 0
            for (i in 1..3) if (opciones[i] < opciones[mejor]) mejor = i
            when (mejor) {
                1 -> { modo = 8; a = l; b = lado; bitsB = bits + 1 }
                2 -> { modo = 9; a = lado; b = r; bitsA = bits + 1 }
                3 -> { modo = 10; a = medio; b = lado; bitsB = bits + 1 }
            }
        }
        // Cabecera
        w.poner(0xFFF8, 16)
        val cb = when { n == 4096 -> 12; n <= 256 -> 6; else -> 7 }
        w.poner(cb.toLong(), 4); w.poner(codSr(sr).toLong(), 4)
        w.poner(modo.toLong(), 4); w.poner(codBits(bits).toLong(), 3); w.poner(0, 1)
        utf8(w, num)
        if (cb == 6) w.poner((n - 1).toLong(), 8) else if (cb == 7) w.poner((n - 1).toLong(), 16)
        w.alinear()
        w.poner(Crc.crc8(w.buf, 0, w.largo).toLong(), 8)
        // Subcuadros
        subcuadro(w, a, bitsA)
        if (b != null) subcuadro(w, b, bitsB)
        w.alinear()
        w.poner(Crc.crc16(w.buf, 0, w.largo).toLong(), 16)
        return w.bytes()
    }

    private fun utf8(w: EscritorBits, v: Long) {
        when {
            v < 0x80 -> w.poner(v, 8)
            v < 0x800 -> { w.poner(0xC0L or (v shr 6), 8); w.poner(0x80L or (v and 0x3f), 8) }
            else -> {
                val nb = when { v < 0x10000 -> 3; v < 0x200000 -> 4; v < 0x4000000 -> 5; v < 0x80000000L -> 6; else -> 7 }
                val primero = if (nb == 7) 0xFE.toLong() else ((0xFF00 shr nb) and 0xFF).toLong() or (v shr (6 * (nb - 1)))
                w.poner(primero and 0xff, 8)
                for (i in nb - 2 downTo 0) w.poner(0x80L or ((v shr (6 * i)) and 0x3f), 8)
            }
        }
    }

    /** Residuo del predictor fijo de orden [o] en la posición i. */
    private fun res(x: IntArray, i: Int, o: Int): Long = when (o) {
        0 -> x[i].toLong()
        1 -> x[i].toLong() - x[i - 1]
        2 -> x[i].toLong() - 2L * x[i - 1] + x[i - 2]
        3 -> x[i].toLong() - 3L * x[i - 1] + 3L * x[i - 2] - x[i - 3]
        else -> x[i].toLong() - 4L * x[i - 1] + 6L * x[i - 2] - 4L * x[i - 3] + x[i - 4]
    }

    /** Estimación rápida de bits (mejor orden fijo, Rice de una partición). */
    private fun costoAprox(x: IntArray): Long {
        val n = x.size
        var mejor = Long.MAX_VALUE
        for (o in 0..min(4, n - 1)) {
            var s = 0L
            for (i in o until n) s += kotlin.math.abs(res(x, i, o))
            val m = (n - o).coerceAtLeast(1)
            val media = s / m
            val k = if (media <= 0) 0 else 63 - java.lang.Long.numberOfLeadingZeros(media)
            mejor = min(mejor, m.toLong() * (k + 2) + (s shr k))
        }
        return mejor
    }

    private fun subcuadro(w: EscritorBits, x: IntArray, bps: Int) {
        val n = x.size
        // Constante
        var constante = true
        for (i in 1 until n) if (x[i] != x[0]) { constante = false; break }
        if (constante) { w.poner(0, 1); w.poner(0, 6); w.poner(0, 1); w.poner(x[0].toLong(), bps); return }

        var mejorOrden = -1; var mejorCosto = n.toLong() * bps  // verbatim
        var mejorPlan: PlanRice? = null
        val u = LongArray(n)
        for (o in 0..min(4, n - 1)) {
            for (i in o until n) { val r = res(x, i, o); u[i] = if (r >= 0) r shl 1 else ((-r) shl 1) - 1 }
            val plan = planRice(u, n, o)
            val costo = o.toLong() * bps + plan.bits
            if (costo < mejorCosto) { mejorCosto = costo; mejorOrden = o; mejorPlan = plan }
        }
        if (mejorOrden < 0) {
            w.poner(0, 1); w.poner(1, 6); w.poner(0, 1)
            for (i in 0 until n) w.poner(x[i].toLong(), bps)
            return
        }
        val o = mejorOrden; val plan = mejorPlan!!
        w.poner(0, 1); w.poner((8 + o).toLong(), 6); w.poner(0, 1)
        for (i in 0 until o) w.poner(x[i].toLong(), bps)
        for (i in o until n) { val r = res(x, i, o); u[i] = if (r >= 0) r shl 1 else ((-r) shl 1) - 1 }
        val rice2 = plan.params.any { it > 14 }
        w.poner(if (rice2) 1 else 0, 2)
        w.poner(plan.orden.toLong(), 4)
        val porPart = n shr plan.orden
        var i = o
        for (p in 0 until (1 shl plan.orden)) {
            val k = plan.params[p]
            w.poner(k.toLong(), if (rice2) 5 else 4)
            val fin = (p + 1) * porPart
            while (i < fin) {
                val v = u[i]
                w.unario(v ushr k)
                if (k > 0) w.poner(v and ((1L shl k) - 1), k)
                i++
            }
        }
    }

    private class PlanRice(val orden: Int, val params: IntArray, val bits: Long)

    private fun parametro(suma: Long, cuantas: Int): Pair<Int, Long> {
        if (cuantas <= 0) return Pair(0, 0L)
        var mejorK = 0; var mejor = Long.MAX_VALUE
        val media = suma / cuantas
        val k0 = if (media <= 0) 0 else 63 - java.lang.Long.numberOfLeadingZeros(media)
        for (k in maxOf(0, k0 - 1)..min(30, k0 + 1)) {
            val c = cuantas.toLong() * (k + 1) + (suma shr k)
            if (c < mejor) { mejor = c; mejorK = k }
        }
        return Pair(mejorK, mejor)
    }

    /** Elige el orden de partición (0–8) y el parámetro Rice de cada partición. */
    private fun planRice(u: LongArray, n: Int, o: Int): PlanRice {
        var maxOrden = 0
        while (maxOrden < 8 && n % (2 shl maxOrden) == 0 && (n shr (maxOrden + 1)) > o) maxOrden++
        // sumas en el orden más fino y luego se juntan de a dos
        var sumas = LongArray(1 shl maxOrden)
        val porPartMax = n shr maxOrden
        for (p in sumas.indices) {
            var s = 0L
            val ini = if (p == 0) o else p * porPartMax
            for (i in ini until (p + 1) * porPartMax) s += u[i]
            sumas[p] = s
        }
        var mejor: PlanRice? = null
        var orden = maxOrden
        while (orden >= 0) {
            val partes = 1 shl orden
            val porPart = n shr orden
            val params = IntArray(partes)
            var bits = 6L   // método + orden
            for (p in 0 until partes) {
                val cuantas = if (p == 0) porPart - o else porPart
                val (k, c) = parametro(sumas[p], cuantas)
                params[p] = k; bits += 4 + c
            }
            if (params.any { it > 14 }) bits += partes
            if (mejor == null || bits < mejor.bits) mejor = PlanRice(orden, params, bits)
            if (orden == 0) break
            sumas = LongArray(partes / 2) { sumas[2 * it] + sumas[2 * it + 1] }
            orden--
        }
        return mejor!!
    }
}
