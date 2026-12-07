package com.isolatemusic.frequencies.audio

import android.content.Context
import android.net.Uri
import android.util.Log
import com.isolatemusic.frequencies.Cancion
import org.json.JSONObject
import java.io.File

/**
 * Decodificador y renderizador MQA de verdad (librería C de audioburro/mqa, licencia MIT, en libmqa_jni.so).
 */
object MqaNativo {
    init { System.loadLibrary("mqa_jni") }

    const val MIRANDO = 0
    const val DECODIFICANDO = 1
    const val NORMAL = 2

    @JvmStatic external fun adaptadorCrear(rate: Int, render: Int): Long
    @JvmStatic external fun adaptadorEmpujar(h: Long, buf: IntArray, n: Int): Int
    @JvmStatic external fun adaptadorSacar(h: Long, buf: IntArray, cap: Int): Int
    @JvmStatic external fun adaptadorDrenar(h: Long)
    @JvmStatic external fun adaptadorEstado(h: Long): Int
    @JvmStatic external fun adaptadorTasa(h: Long): Int
    @JvmStatic external fun adaptadorLiberar(h: Long)
    @JvmStatic external fun decCrear(rate: Int): Long
    @JvmStatic external fun decAlimentar(h: Long, buf: IntArray, desde: Int, n: Int): Int
    @JvmStatic external fun decCorrer(h: Long, buf: IntArray, cap: Int): Int
    @JvmStatic external fun decTerminar(h: Long)
    @JvmStatic external fun decPasados(h: Long): Long
    @JvmStatic external fun decLiberar(h: Long)
    @JvmStatic external fun renderCrear(ratio: Int, filtro: Int): Long
    @JvmStatic external fun renderCorrer(h: Long, ent: IntArray, n: Int, sal: IntArray): Int
    @JvmStatic external fun renderLiberar(h: Long)
}

/**
 * "Desdoblar MQA": hace lo mismo que un reproductor MQA (HiBy) y lo guarda en FLAC 24 bits a 8× la
 * frecuencia (352,8 kHz desde 44,1; 384 kHz desde 48), para escucharlo en cualquier aparato.
 * 1) Decodificador MQA (primer desdoble): si el flujo trae contenido plegado lo reconstruye (×2) y el
 *    renderizador MQA lo lleva a 8× con el filtro que eligió el estudio.
 * 2) Si el MQA no trae nada plegado (MQA-CD cuyo máster es de 44,1/48 kHz), el decodificador entrega la
 *    canción tal cual y el renderizador MQA la sobremuestrea ×2 y ×4 con el filtro del estudio.
 * Nada de MSEB: es solo MQA.
 */
object Desdoblador {
    private const val TAG = "Desdoblador"

    class Resultado(val ruta: String, val sr: Int, val decodifico: Boolean, val info: InfoMqa)

    /**
     * Cuántas veces la frecuencia del archivo: 4 = 176,4/192 kHz (lo máximo que reproduce Android: su lector FLAC
     * rechaza más de 192 kHz y da "MediaPlayer error -1"); 8 = 352,8/384 kHz, como lo muestra HiBy.
     */
    @Volatile var factor = 4

    fun desdoblar(ctx: Context, c: Cancion, uri: Uri, progreso: (Float) -> Unit): Resultado =
        desdoblar(ctx, c.titulo, uri, Espectro.archivo(c.carpeta), progreso) { false }

    /** Bytes que ocupará más o menos el FLAC desdoblado (medido: ~0,6 de 24 bits × 8 sin comprimir). */
    fun tamanoEstimado(cuadros: Long): Long = (cuadros * factor * 6 * 0.65).toLong()

    /**
     * Desdobla [uri] (un FLAC con MQA, no hace falta separarlo) y guarda el resultado en Música; [espectros] es
     * dónde se dejan los espectros para las gráficas de diferencia.
     */
    fun desdoblar(
        ctx: Context, titulo: String, uri: Uri, espectros: File, progreso: (Float) -> Unit, cancelado: () -> Boolean,
    ): Resultado {
        val info = Mqa.detectar(Origenes.abrir(ctx, uri)) ?: error("No tiene MQA")
        val tmp = File(ctx.cacheDir, "mqa").also { it.deleteRecursively(); it.mkdirs() }
        var ad = 0L; var dec = 0L; var r2 = 0L; var r4 = 0L; var r2b = 0L; var r4b = 0L
        try {
            val ins = Origenes.abrir(ctx, uri)
            val lector = LectorFlac(ins.buffered(1 shl 20))
            val sr = lector.info.sr
            require(lector.info.canales == 2) { "El MQA debe ser estéreo" }
            require(sr == 44100 || sr == 48000) { "MQA a $sr Hz no soportado" }
            val fac = factor
            val srSal = sr * fac
            val sube = 24 - lector.info.bits
            val total = lector.info.totalMuestras.coerceAtLeast(1)
            val salida = File(tmp, "salida.flac")
            val esc = EscritorFlac(salida, srSal, 2, 24, lector.info.bloques)
            val espOrig = Espectro(sr, 8192, total)
            val espSal = Espectro(srSal, 8192 * fac, total * fac)

            // Con contenido plegado: adaptador (decodifica ×2 y renderiza ×4). Sin él: decodificador directo (sale 1:1)
            // y luego el renderizador MQA ×2 y ×4 con el filtro del estudio.
            if (info.plegado) ad = MqaNativo.adaptadorCrear(sr, fac / 2) else dec = MqaNativo.decCrear(sr)
            require(ad != 0L || dec != 0L) { "No se pudo abrir el decodificador MQA" }
            Log.i(TAG, "MQA plegado=${info.plegado}, original ${info.frecuenciaOriginal} Hz, filtro ${info.filtroRender}")
            val filtro = info.filtroRender and 15
            r2 = MqaNativo.renderCrear(2, filtro); r4 = MqaNativo.renderCrear(fac / 2, filtro)   // r4: el segundo paso (×2 o ×4)
            // Con contenido plegado: la misma canción desdoblada SIN lo escondido (solo el renderizador MQA ×2 y ×4, con el
            // mismo filtro), para la gráfica "lo que agrega lo escondido" = con lo escondido menos sin lo escondido.
            // Sin contenido plegado el decodificador pasa 1:1, así que la salida ya ES la versión sin lo escondido.
            val espBase = if (ad != 0L) Espectro(srSal, 8192 * fac, total * fac) else null
            if (espBase != null) { r2b = MqaNativo.renderCrear(2, filtro); r4b = MqaNativo.renderCrear(fac / 2, filtro) }
            var base24 = IntArray(0); var base2 = IntArray(0); var base8 = IntArray(0); var fb = FloatArray(0)

            val cap = 1 shl 15
            val sacado = IntArray(cap * 2)
            var b24 = IntArray(0); var b2 = IntArray(0); var b8 = IntArray(0)
            var f = FloatArray(0)
            val canales = Array(2) { IntArray(cap * 8) }
            var decodifico = false
            var tasaDec = 0
            var escritos = 0L

            fun escribir(x: IntArray, n: Int) {
                if (canales[0].size < n) { canales[0] = IntArray(n); canales[1] = IntArray(n) }
                if (f.size < n * 2) f = FloatArray(n * 2)
                for (i in 0 until n) {
                    val l = x[2 * i].coerceIn(-8388608, 8388607); val r = x[2 * i + 1].coerceIn(-8388608, 8388607)
                    canales[0][i] = l; canales[1][i] = r
                    f[2 * i] = l / 8388608f; f[2 * i + 1] = r / 8388608f
                }
                espSal.agregar(f, n)
                esc.escribir(canales, n)
                escritos += n
            }

            fun sacar() {
                while (true) {
                    val k = if (ad != 0L) MqaNativo.adaptadorSacar(ad, sacado, cap) else MqaNativo.decCorrer(dec, sacado, cap)
                    if (k <= 0) return
                    val estado = if (ad != 0L) MqaNativo.adaptadorEstado(ad) else MqaNativo.NORMAL
                    if (tasaDec == 0) {
                        tasaDec = if (ad != 0L) MqaNativo.adaptadorTasa(ad) else sr
                        decodifico = estado == MqaNativo.DECODIFICANDO
                        Log.i(TAG, "MQA: estado $estado, sale a $tasaDec Hz, original ${info.frecuenciaOriginal} Hz, filtro $filtro")
                    }
                    if (b24.size < k * 2) b24 = IntArray(k * 2)
                    for (i in 0 until k * 2) b24[i] = sacado[i] shr 8
                    when {
                        srSal == tasaDec -> escribir(b24, k)
                        tasaDec == 2 * sr -> {   // decodificado a 2×: falta el segundo paso del render
                            if (b8.size < k * 8) b8 = IntArray(k * 8)
                            escribir(b8, MqaNativo.renderCorrer(r4, b24, k, b8))
                        }
                        else -> {   // tal cual a 44,1/48 kHz: render MQA ×2 y luego ×2 o ×4 con el filtro del estudio
                            if (b2.size < k * 4) b2 = IntArray(k * 4)
                            if (b8.size < k * 16) b8 = IntArray(k * 16)
                            val m2 = MqaNativo.renderCorrer(r2, b24, k, b2)
                            escribir(b8, MqaNativo.renderCorrer(r4, b2, m2, b8))
                        }
                    }
                }
            }

            var leidos = 0L
            var palabras = IntArray(0)
            var fo = FloatArray(0)
            while (true) {
                val n = lector.siguiente()
                if (n == 0) break
                if (palabras.size < n * 2) { palabras = IntArray(n * 2); fo = FloatArray(n * 2) }
                val l = lector.muestras[0]; val r = lector.muestras[1]
                for (i in 0 until n) {
                    val a = l[i] shl sube; val b = r[i] shl sube
                    palabras[2 * i] = a shl 8; palabras[2 * i + 1] = b shl 8
                    fo[2 * i] = a / 8388608f; fo[2 * i + 1] = b / 8388608f
                }
                espOrig.agregar(fo, n)
                if (espBase != null) {
                    if (base24.size < n * 2) { base24 = IntArray(n * 2); base2 = IntArray(n * 4); base8 = IntArray(n * 16); fb = FloatArray(n * 16) }
                    for (i in 0 until n) { base24[2 * i] = l[i] shl sube; base24[2 * i + 1] = r[i] shl sube }
                    val m2 = MqaNativo.renderCorrer(r2b, base24, n, base2)
                    val m8 = MqaNativo.renderCorrer(r4b, base2, m2, base8)
                    for (i in 0 until m8 * 2) fb[i] = base8[i].coerceIn(-8388608, 8388607) / 8388608f
                    espBase.agregar(fb, m8)
                }
                if (ad != 0L) require(MqaNativo.adaptadorEmpujar(ad, palabras, n) == 0) { "El decodificador MQA falló" }
                else {
                    var dado = 0
                    while (dado < n) {
                        val t = MqaNativo.decAlimentar(dec, palabras, dado, n - dado)
                        dado += t
                        val antes = escritos
                        sacar()
                        if (t == 0 && escritos == antes) error("El decodificador MQA se detuvo con los anillos llenos")
                    }
                }
                leidos += n
                if (cancelado()) throw Decodificador.Cancelado()
                sacar()
                progreso(0.97f * leidos / total)
            }
            if (ad != 0L) MqaNativo.adaptadorDrenar(ad) else MqaNativo.decTerminar(dec)
            sacar()
            if (dec != 0L) Log.i(TAG, "decodificador directo: ${MqaNativo.decPasados(dec)} de $leidos cuadros pasaron sin desdoblar")
            esc.close()
            ins.close()
            Log.i(TAG, "desdoblada: $leidos cuadros → $escritos a $srSal Hz (${salida.length() / 1048576} MB)")

            val nombreOrig = "MQA original (${Origen.khz(sr)} kHz / ${lector.info.bits} bits)"
            val nombreSal = "Desdoblada MQA (${Origen.khz(srSal)} kHz / 24 bits)"
            espectros.parentFile?.mkdirs()
            espectros.writeText(JSONObject()
                .put("original", espOrig.json(nombreOrig)).put("guardada", espSal.json(nombreSal))
                .apply {
                    put("base", (espBase ?: espSal).json("Sin lo escondido (solo el renderizador MQA)"))
                    put("esconde", info.escondeCalidad(sr))
                }
                .put("mqa", info.frecuenciaOriginal).put("decodifico", decodifico).put("filtro", filtro)
                .put("fecha", System.currentTimeMillis()).toString())
            val ruta = Exportador.publicar(ctx, "$titulo (MQA ${Origen.khz(srSal)} kHz)", "flac", "audio/flac", salida)
            progreso(1f)
            return Resultado(ruta, srSal, decodifico, info)
        } finally {
            if (ad != 0L) MqaNativo.adaptadorLiberar(ad)
            if (dec != 0L) MqaNativo.decLiberar(dec)
            if (r2 != 0L) MqaNativo.renderLiberar(r2)
            if (r4 != 0L) MqaNativo.renderLiberar(r4)
            if (r2b != 0L) MqaNativo.renderLiberar(r2b)
            if (r4b != 0L) MqaNativo.renderLiberar(r4b)
            tmp.deleteRecursively()
        }
    }
}
