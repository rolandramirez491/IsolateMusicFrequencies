package com.isolatemusic.frequencies.audio

import android.content.Context
import android.content.Intent
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.os.Build
import android.util.Log
import androidx.annotation.RequiresApi
import androidx.core.content.ContextCompat
import com.isolatemusic.frequencies.ServicioSonido
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * "Sonido del celular": aplica el MSEB o el sabor MQA a TODO lo que suena en el teléfono (Spotify, YouTube, HiBy,
 * juegos…). En Android 9+ usa el procesador de dinámica de Android (DynamicsProcessing, 48 bandas + limitador) en la
 * mezcla de salida (sesión 0) y en cada app que anuncia su sesión de audio. En Android 8 (p. ej. HiBy R5 Gen 1) usa el
 * ecualizador del sistema (normalmente 5 bandas). Es una cosa o la otra: MSEB o sabor MQA.
 */
object SonidoGlobal {
    private const val TAG = "SonidoGlobal"
    const val APAGADO = 0
    const val MSEB = 1
    const val MQA = 2
    const val BANDAS = 48

    /** Cortes de las bandas, de 20 Hz a 20 kHz en escala logarítmica. */
    val cortes = FloatArray(BANDAS) { (20.0 * 1000.0.pow((it + 1.0) / BANDAS)).toFloat() }
    /** Centro de cada banda (donde se mide la curva). */
    val centros = FloatArray(BANDAS) { i -> val a = if (i == 0) 20f else cortes[i - 1]; sqrt(a * cortes[i]) }

    data class Estado(
        val modo: Int = APAGADO,
        val mseb: List<Float> = List(MsebInfo.N) { 0f },
        /** null = sin probar; true = se aplica a todo el celular; false = solo en apps que anuncian su sesión. */
        val global: Boolean? = null,
        val sesiones: Int = 0,
        val curva: List<Float> = List(BANDAS) { 0f },
        /** Bandas del ecualizador que se usa (48, o las del ecualizador del sistema en Android 8). */
        val bandasEfecto: Int = BANDAS,
    )

    private val _estado = MutableStateFlow(Estado())
    val estado: StateFlow<Estado> = _estado

    /** Un efecto de Android aplicado a una sesión de audio. */
    private interface Efecto { fun aplicar(curvaDb: FloatArray); fun liberar(); val bandas: Int }

    @RequiresApi(28)
    private class EfectoDp(sesion: Int) : Efecto {
        private val d = DynamicsProcessing(
            Int.MAX_VALUE, sesion,
            DynamicsProcessing.Config.Builder(DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2, true, BANDAS,
                false, 0, false, 0, true).build(),
        )
        override val bandas = BANDAS
        override fun aplicar(curvaDb: FloatArray) {
            val eq = DynamicsProcessing.Eq(true, true, BANDAS)
            for (i in 0 until BANDAS) eq.setBand(i, DynamicsProcessing.EqBand(true, cortes[i], curvaDb[i]))
            d.setPreEqAllChannelsTo(eq)
            // margen para que lo que se sube no sature; el limitador atrapa lo que quede
            d.setInputGainAllChannelsTo(-max(0f, curvaDb.maxOrNull() ?: 0f))
            d.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f))
            d.enabled = true
        }
        override fun liberar() = d.release()
    }

    /** Android 8: ecualizador del sistema; cada banda toma la curva en su frecuencia central. */
    private class EfectoEq(sesion: Int) : Efecto {
        private val e = Equalizer(Int.MAX_VALUE, sesion)
        override val bandas = e.numberOfBands.toInt()
        override fun aplicar(curvaDb: FloatArray) {
            val (minMb, maxMb) = e.bandLevelRange.let { it[0] to it[1] }
            for (b in 0 until bandas) {
                val f = e.getCenterFreq(b.toShort()) / 1000f
                var k = 0; while (k < BANDAS - 1 && centros[k] < f) k++
                val mb = (curvaDb[k] * 100).toInt().coerceIn(minMb.toInt(), maxMb.toInt())
                e.setBandLevel(b.toShort(), mb.toShort())
            }
            e.enabled = true
        }
        override fun liberar() = e.release()
    }

    private var efectoGlobal: Efecto? = null
    private val porSesion = HashMap<Int, Efecto>()
    private var curvaMqa: FloatArray? = null
    private var cargado = false

    fun cargar(ctx: Context) {
        if (cargado) return
        cargado = true
        val p = ctx.getSharedPreferences("sonido", Context.MODE_PRIVATE)
        val v = List(MsebInfo.N) { p.getFloat("mseb$it", 0f) }
        _estado.value = _estado.value.copy(modo = p.getInt("modo", APAGADO), mseb = v)
        _estado.value = _estado.value.copy(curva = curva(_estado.value).toList())
    }

    private fun guardar(ctx: Context) {
        val e = _estado.value
        ctx.getSharedPreferences("sonido", Context.MODE_PRIVATE).edit().apply {
            putInt("modo", e.modo); e.mseb.forEachIndexed { i, x -> putFloat("mseb$i", x) }
        }.apply()
    }

    /** Elegir MSEB, sabor MQA o apagado (arranca o para el servicio que lo mantiene activo). */
    fun fijarModo(ctx: Context, modo: Int) {
        cargar(ctx)
        _estado.value = _estado.value.copy(modo = modo)
        _estado.value = _estado.value.copy(curva = curva(_estado.value).toList())
        guardar(ctx)
        val i = Intent(ctx, ServicioSonido::class.java)
        if (modo == APAGADO) ctx.stopService(i) else { ContextCompat.startForegroundService(ctx, i); aplicarATodos() }
    }

    fun fijarMseb(ctx: Context, valores: List<Float>) {
        _estado.value = _estado.value.copy(mseb = valores)
        _estado.value = _estado.value.copy(curva = curva(_estado.value).toList())
        guardar(ctx)
        aplicarATodos()
    }

    // ------------------------------------------------------------------ curvas

    /** Curva del MSEB (solo su parte de ecualizador: lo dinámico necesita la canción) en dB por banda. */
    private fun curvaMseb(v: List<Float>): FloatArray = FloatArray(BANDAS) { b ->
        var db = 0.0
        for (e in Biquad2.ETAPAS) {
            val ctrl = e[0].toInt(); val x = v[ctrl] / 100.0
            if (x == 0.0) continue
            val c = Biquad2.coef(e[1].toInt(), e[2], e[3], e[4] * x, 48000.0)
            db += Biquad2.respuestaDb(c, centros[b].toDouble(), 48000.0)
        }
        db.toFloat()
    }

    /**
     * Sabor MQA: la respuesta real del renderizador MQA (filtro 4, el de casi todos los MQA), medida con un impulso en la
     * librería MQA y referida a 1 kHz. A 44,1 kHz, como los MQA del usuario: plano hasta ~15 kHz y luego baja unos dB.
     */
    private fun medirCurvaMqa(): FloatArray {
        curvaMqa?.let { return it }
        val res = FloatArray(BANDAS)
        try {
            val r = MqaNativo.renderCrear(2, SaborMqa.FILTRO)
            val n = 4096
            val ent = IntArray(n * 2); ent[400] = 1 shl 21; ent[401] = 1 shl 21
            val sal = IntArray(n * 4)
            val m = MqaNativo.renderCorrer(r, ent, n, sal)
            MqaNativo.renderLiberar(r)
            val nf = 8192
            val fft = FftReal(nf)
            val x = FloatArray(nf); for (i in 0 until min(m, nf)) x[i] = sal[2 * i].toFloat()
            val re = FloatArray(nf / 2 + 1); val im = FloatArray(nf / 2 + 1)
            fft.directa(x, 0, re, im)
            val srSal = 88200.0
            fun mag(f: Double): Double { val k = (f * nf / srSal).toInt().coerceIn(1, nf / 2); return sqrt((re[k] * re[k] + im[k] * im[k]).toDouble()) }
            val ref = mag(1000.0).coerceAtLeast(1e-9)
            for (b in 0 until BANDAS) {
                res[b] = if (centros[b] > 22050f && b > 0) res[b - 1]
                else (20 * log10(mag(centros[b].toDouble()) / ref + 1e-9)).toFloat().coerceIn(-24f, 6f)
            }
        } catch (e: Throwable) {
            Log.e(TAG, "curva MQA", e)
        }
        curvaMqa = res
        return res
    }

    fun curva(e: Estado): FloatArray = when (e.modo) {
        MSEB -> curvaMseb(e.mseb)
        MQA -> medirCurvaMqa()
        else -> FloatArray(BANDAS)
    }

    // ------------------------------------------------------------------ efecto de Android

    private fun nuevo(sesion: Int): Efecto? = try {
        (if (Build.VERSION.SDK_INT >= 28) EfectoDp(sesion) else EfectoEq(sesion)).also { it.aplicar(curva(_estado.value)) }
    } catch (e: Throwable) {
        Log.w(TAG, "no se pudo en la sesión $sesion: ${e.message}"); null
    }

    /** Lo llama el servicio al arrancar: intenta la mezcla de todo el celular (sesión 0). */
    fun encender() {
        if (efectoGlobal == null) efectoGlobal = nuevo(0)
        _estado.value = _estado.value.copy(global = efectoGlobal != null, sesiones = porSesion.size,
            bandasEfecto = efectoGlobal?.bandas ?: porSesion.values.firstOrNull()?.bandas ?: BANDAS)
        aplicarATodos()
    }

    fun abrirSesion(s: Int) {
        if (s <= 0 || porSesion.containsKey(s)) return
        nuevo(s)?.let { porSesion[s] = it }
        _estado.value = _estado.value.copy(sesiones = porSesion.size)
    }

    fun cerrarSesion(s: Int) {
        porSesion.remove(s)?.let { try { it.liberar() } catch (_: Exception) {} }
        _estado.value = _estado.value.copy(sesiones = porSesion.size)
    }

    private fun aplicarATodos() {
        if (_estado.value.modo == APAGADO) return
        val c = curva(_estado.value)
        efectoGlobal?.let { try { it.aplicar(c) } catch (e: Exception) { Log.w(TAG, "global", e) } }
        for (d in porSesion.values) try { d.aplicar(c) } catch (_: Exception) {}
    }

    fun apagarTodo() {
        try { efectoGlobal?.liberar() } catch (_: Exception) {}
        efectoGlobal = null
        for (d in porSesion.values) try { d.liberar() } catch (_: Exception) {}
        porSesion.clear()
        _estado.value = _estado.value.copy(global = null, sesiones = 0)
    }
}
