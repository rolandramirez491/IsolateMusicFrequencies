package com.isolatemusic.frequencies.audio

import android.content.Context
import android.content.Intent
import android.media.audiofx.DynamicsProcessing
import android.util.Log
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
 * juegos…). Usa el procesador de dinámica de Android (DynamicsProcessing) en la mezcla de salida (sesión 0) y, si el
 * teléfono no lo deja, en cada app que anuncia su sesión de audio (como hacen los ecualizadores tipo Wavelet).
 * Es una cosa o la otra: MSEB o sabor MQA.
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
    )

    private val _estado = MutableStateFlow(Estado())
    val estado: StateFlow<Estado> = _estado

    private var dpGlobal: DynamicsProcessing? = null
    private val porSesion = HashMap<Int, DynamicsProcessing>()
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
                val f = min(centros[b].toDouble(), 22000.0)
                res[b] = (20 * log10(mag(f) / ref + 1e-9)).toFloat().coerceIn(-24f, 6f)
                if (centros[b] > 22050f) res[b] = res[b - 1]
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

    private fun nuevo(sesion: Int): DynamicsProcessing? = try {
        val cfg = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION, 2,
            true, BANDAS, false, 0, false, 0, true,
        ).build()
        DynamicsProcessing(Int.MAX_VALUE, sesion, cfg).also { aplicar(it) }
    } catch (e: Throwable) {
        Log.w(TAG, "no se pudo en la sesión $sesion: ${e.message}"); null
    }

    private fun aplicar(d: DynamicsProcessing) {
        val g = curva(_estado.value)
        val eq = DynamicsProcessing.Eq(true, true, BANDAS)
        for (i in 0 until BANDAS) eq.setBand(i, DynamicsProcessing.EqBand(true, cortes[i], g[i]))
        d.setPreEqAllChannelsTo(eq)
        // margen para que lo que se sube no sature; el limitador atrapa lo que quede
        d.setInputGainAllChannelsTo(-max(0f, g.maxOrNull() ?: 0f))
        d.setLimiterAllChannelsTo(DynamicsProcessing.Limiter(true, true, 0, 1f, 60f, 10f, -1f, 0f))
        d.enabled = true
    }

    /** Lo llama el servicio al arrancar: intenta la mezcla de todo el celular (sesión 0). */
    fun encender() {
        if (dpGlobal == null) dpGlobal = nuevo(0)
        _estado.value = _estado.value.copy(global = dpGlobal != null, sesiones = porSesion.size)
        aplicarATodos()
    }

    fun abrirSesion(s: Int) {
        if (s <= 0 || porSesion.containsKey(s)) return
        nuevo(s)?.let { porSesion[s] = it }
        _estado.value = _estado.value.copy(sesiones = porSesion.size)
    }

    fun cerrarSesion(s: Int) {
        porSesion.remove(s)?.let { try { it.release() } catch (_: Exception) {} }
        _estado.value = _estado.value.copy(sesiones = porSesion.size)
    }

    private fun aplicarATodos() {
        if (_estado.value.modo == APAGADO) return
        dpGlobal?.let { try { aplicar(it) } catch (e: Exception) { Log.w(TAG, "global", e) } }
        for (d in porSesion.values) try { aplicar(d) } catch (_: Exception) {}
    }

    fun apagarTodo() {
        try { dpGlobal?.release() } catch (_: Exception) {}
        dpGlobal = null
        for (d in porSesion.values) try { d.release() } catch (_: Exception) {}
        porSesion.clear()
        _estado.value = _estado.value.copy(global = null, sesiones = 0)
    }
}
