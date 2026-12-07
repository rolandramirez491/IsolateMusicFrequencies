package com.isolatemusic.frequencies

import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Log
import androidx.core.content.ContextCompat
import com.isolatemusic.frequencies.audio.Bandas
import com.isolatemusic.frequencies.audio.Decodificador
import com.isolatemusic.frequencies.audio.Exportador
import com.isolatemusic.frequencies.audio.Reproductor
import com.isolatemusic.frequencies.audio.Separador
import com.isolatemusic.frequencies.audio.Karaoke
import com.isolatemusic.frequencies.audio.IaMseb
import com.isolatemusic.frequencies.audio.ModoIa
import com.isolatemusic.frequencies.audio.ExtraMseb
import com.isolatemusic.frequencies.audio.MsebInfo
import com.isolatemusic.frequencies.audio.Letras
import com.isolatemusic.frequencies.audio.MascarasVoces
import com.isolatemusic.frequencies.audio.Voces
import com.isolatemusic.frequencies.audio.aMono16k
import com.isolatemusic.frequencies.audio.mapearPcm
import com.isolatemusic.frequencies.audio.monoF32
import com.isolatemusic.frequencies.audio.monoPcm
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** Estado de la mezcla que arma el usuario. */
data class Mezcla(
    val pistaOn: List<Boolean> = List(Pistas.N) { true },
    val pistaSolo: List<Boolean> = List(Pistas.N) { false },
    val pistaVol: List<Float> = List(Pistas.N) { 1f },
    val bandaOn: List<Boolean> = List(Bandas.N) { true },
    val bandaSolo: List<Boolean> = List(Bandas.N) { false },
    val bandaDb: List<Float> = List(Bandas.N) { 0f },
    val original: Boolean = false,
    /** Voz A/B por cantante (true) o voz principal / coros (false). */
    val cantantes: Boolean = true,
    /** MSEB: encendido y sus 10 controles (−100..100). */
    val msebOn: Boolean = false,
    val mseb: List<Float> = List(MsebInfo.N) { 0f },
    /** Bajo MAX, limpieza de graves y volumen general (los pone la IA). */
    val extra: ExtraMseb = ExtraMseb(),
) {
    fun pistaSuena(i: Int): Boolean = if (pistaSolo.any { it }) pistaSolo[i] else pistaOn[i]
    fun bandaSuena(i: Int): Boolean = if (bandaSolo.any { it }) bandaSolo[i] else bandaOn[i]

    fun gananciasPistas() = FloatArray(Pistas.N) { if (pistaSuena(it)) pistaVol[it] else 0f }
    fun gananciasBandas() = FloatArray(Bandas.N) {
        if (bandaSuena(it)) 10f.pow(bandaDb[it] / 20f) else 0f
    }

    /** Texto corto para el nombre del archivo exportado. */
    fun descripcion(c: Cancion): String {
        if (original) return "original"
        val partes = ArrayList<String>()
        val orden = Pistas.ordenUi(c).toList()
        val nombre = { i: Int -> Pistas.nombre(i, cantantes).substringBefore(" /") }
        val apagadas = orden.filter { !pistaSuena(it) }
        val encendidas = orden.filter { pistaSuena(it) }
        if (pistaSolo.any { it } || apagadas.size > encendidas.size) {
            partes += "solo " + encendidas.joinToString(" + ") { nombre(it) }
        } else if (apagadas.isNotEmpty()) {
            partes += "sin " + apagadas.joinToString(", ") { nombre(it) }
        }
        val bApagadas = (0 until Bandas.N).filter { !bandaSuena(it) }
        if (bApagadas.isNotEmpty()) partes += "sin " + bApagadas.joinToString(", ") { Bandas.NOMBRES[it] }
        return if (partes.isEmpty()) "mezcla" else partes.joinToString("; ")
    }
}

data class Trabajo(
    val titulo: String,
    val etapa: String,
    val progreso: Float,
    val inicio: Long,
    val restanteMs: Long? = null,
    val terminadoId: String? = null,
    val error: String? = null,
) {
    val activo: Boolean get() = terminadoId == null && error == null
}

/** Tarea sobre una canción ya separada (segunda voz o letra). */
data class Tarea(val id: String, val tipo: String, val texto: String, val progreso: Float)

data class MusicaTel(val uri: Uri, val titulo: String, val artista: String?, val duracionMs: Long)

object Motor {
    private const val TAG = "Motor"
    lateinit var app: Context
        private set
    val alcance = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _trabajo = MutableStateFlow<Trabajo?>(null)
    val trabajo: StateFlow<Trabajo?> = _trabajo
    private val _canciones = MutableStateFlow<List<Cancion>>(emptyList())
    val canciones: StateFlow<List<Cancion>> = _canciones
    private val _reproductor = MutableStateFlow<Reproductor?>(null)
    val reproductor: StateFlow<Reproductor?> = _reproductor
    private val _reproduciendo = MutableStateFlow(false)
    val reproduciendo: StateFlow<Boolean> = _reproduciendo
    private val _mezcla = MutableStateFlow(Mezcla())
    val mezcla: StateFlow<Mezcla> = _mezcla
    private val _exportando = MutableStateFlow<Float?>(null)
    val exportando: StateFlow<Float?> = _exportando
    private val _mensaje = MutableStateFlow<String?>(null)
    val mensaje: StateFlow<String?> = _mensaje
    private val _musicaTel = MutableStateFlow<List<MusicaTel>?>(null)
    val musicaTel: StateFlow<List<MusicaTel>?> = _musicaTel
    private val _tarea = MutableStateFlow<Tarea?>(null)
    val tarea: StateFlow<Tarea?> = _tarea
    /** Sube cada vez que se guarda una letra nueva (para recargarla en pantalla). */
    private val _letraVersion = MutableStateFlow(0)
    val letraVersion: StateFlow<Int> = _letraVersion
    @Volatile private var cancelarTarea = false

    @Volatile private var cancelar = false
    private var carpetaEnCurso: File? = null
    private var iniciado = false

    /** Hilos para el modelo (se puede forzar para pruebas). */
    @Volatile var hilosModelo: Int = 0

    fun iniciar(ctx: Context) {
        if (iniciado) return
        iniciado = true
        app = ctx.applicationContext
        com.isolatemusic.frequencies.audio.Desdoblador.factor = app.getSharedPreferences("ajustes", Context.MODE_PRIVATE).getInt("mqa_factor", 4)
        Biblioteca.limpiarIncompletas(app, null)
        refrescar()
    }

    fun refrescar() { _canciones.value = Biblioteca.listar(app) }
    fun avisar(m: String?) { _mensaje.value = m }

    // ------------------------------------------------------------------
    // Separación
    // ------------------------------------------------------------------

    fun nombreDe(uri: Uri): String {
        var nombre: String? = null
        if (uri.scheme == "file") nombre = File(uri.path ?: "").name
        else try {
            app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) nombre = c.getString(0)
            }
        } catch (_: Exception) {}
        val n = nombre ?: uri.lastPathSegment ?: "Canción"
        return n.substringBeforeLast('.').ifBlank { n }
    }

    /**
     * Hilos para el modelo. Medido en el Reno 12 (2×A76 + 6×A55): con 8 hilos ≈ 7 s por parte de 7,8 s.
     * Por defecto se usan todos los núcleos (máx. 8); con el extra "hilos" se puede forzar otro valor.
     */
    private fun hilosRapidos(): Int {
        if (hilosModelo > 0) return hilosModelo
        return Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    }

    /** Solo los núcleos rápidos (todos menos el grupo más lento). Pendiente de comparar con el anterior. */
    private fun hilosSoloRapidos(): Int {
        val n = Runtime.getRuntime().availableProcessors()
        val frecs = (0 until n).mapNotNull { i ->
            try {
                File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            } catch (_: Exception) { null }
        }
        if (frecs.size != n || frecs.isEmpty()) return (n / 2).coerceAtLeast(2)
        val minima = frecs.min()
        val rapidos = frecs.count { it > minima }
        return (if (rapidos == 0) n else rapidos).coerceIn(2, 8)
    }

    fun separar(uri: Uri, titulo: String = nombreDe(uri)) {
        if (_trabajo.value?.activo == true) { avisar("Ya hay una canción separándose. Espera a que termine."); return }
        cancelar = false
        val inicio = System.currentTimeMillis()
        _trabajo.value = Trabajo(titulo, "Leyendo la canción…", 0f, inicio)
        ServicioTrabajo.asegurar(app)
        alcance.launch(Dispatchers.IO) {
            val carpeta = Biblioteca.nuevaCarpeta(app)
            carpetaEnCurso = carpeta
            var separador: Separador? = null
            try {
                val mezcla = File(carpeta, "mezcla.f32")
                val dec = Decodificador.decodificar(app, uri, mezcla, File(carpeta, "dec.f32"), { p ->
                    _trabajo.value = Trabajo(titulo, "Leyendo la canción…", 0.04f * p, inicio)
                }, { cancelar })
                val minutos = dec.frames / 44100.0 / 60
                require(minutos <= 60) { "La canción dura ${minutos.roundToInt()} min; el máximo es 60 min." }
                Log.i(TAG, "decodificada: ${dec.frames} cuadros en ${System.currentTimeMillis() - inicio} ms")

                _trabajo.value = Trabajo(titulo, "Preparando la inteligencia artificial…", 0.04f, inicio)
                separador = Separador(app)
                val hilos = hilosRapidos()
                separador.abrir(hilos)

                val f32 = Array(Separador.S) { File(carpeta, Pistas.ARCHIVOS[it] + ".f32") }
                val tSep = System.currentTimeMillis()
                val r = separador.separar(mezcla, dec.frames, f32, { k, n ->
                    val restante = if (k > 0) (System.currentTimeMillis() - tSep) / k * (n - k) else null
                    _trabajo.value = Trabajo(
                        titulo, "Separando instrumentos… (parte ${min(k + 1, n)} de $n)",
                        0.04f + 0.80f * k / n, inicio, restante,
                    )
                }, { cancelar })
                separador.close(); separador = null
                Log.i(TAG, "separada en ${System.currentTimeMillis() - tSep} ms con $hilos hilos")

                // Quién canta cada parte (Cantante 1 / 2) a partir de la voz completa
                _trabajo.value = Trabajo(titulo, "Reconociendo quién canta cada parte…", 0.84f, inicio)
                val voz16 = aMono16k(monoF32(f32[Pistas.VOZ], dec.frames), dec.frames)
                val mascaras = analizarCantantes(voz16, hilos) { p ->
                    _trabajo.value = Trabajo(titulo, "Reconociendo quién canta cada parte…", 0.84f + 0.11f * p, inicio)
                }

                _trabajo.value = Trabajo(titulo, "Guardando las pistas…", 0.96f, inicio)
                val pico = maxOf(dec.pico, r.picos.maxOrNull() ?: 0f)
                val escala = if (pico > 0.999f) 0.999f / pico else 1f
                for ((s, f) in f32.withIndex()) {
                    aPcm16(f, File(carpeta, Pistas.ARCHIVOS[s] + ".pcm"), escala)
                    f.delete()
                }
                mascaras.guardar(File(carpeta, "mascaras.bin"))
                aPcm16(mezcla, File(carpeta, "original.pcm"), escala)
                mezcla.delete()
                Biblioteca.guardarMeta(carpeta, titulo, dec.frames, escala)
                try { com.isolatemusic.frequencies.audio.Origenes.sondear(app, uri)?.let { Biblioteca.guardarOrigen(carpeta, it) } }
                catch (e: Exception) { Log.w(TAG, "origen", e) }
                carpetaEnCurso = null
                refrescar()
                _trabajo.value = Trabajo(titulo, "¡Listo!", 1f, inicio, 0, terminadoId = carpeta.name)
                Log.i(TAG, "terminado en ${System.currentTimeMillis() - inicio} ms")
                Biblioteca.buscar(app, carpeta.name)?.let { if (Equipo.letraAutomatica(app)) generarLetra(it, voz16) }
            } catch (e: Throwable) {
                Log.e(TAG, "falló la separación", e)
                carpeta.deleteRecursively()
                carpetaEnCurso = null
                _trabajo.value = if (e is Decodificador.Cancelado) null
                else Trabajo(titulo, "No se pudo separar", 0f, inicio, error = e.message ?: e.toString())
            } finally {
                try { separador?.close() } catch (_: Exception) {}
            }
        }
    }

    /** Máscaras de quién canta (huella de voz WeSpeaker) a partir de la voz mono de 16 kHz. */
    private fun analizarCantantes(voz16: FloatArray, hilos: Int, progreso: (Float) -> Unit): MascarasVoces {
        val t0 = System.currentTimeMillis()
        val m = Voces(app).use { v -> v.abrir(hilos); v.analizar(voz16, null, progreso) }
        Log.i(TAG, "cantantes listos en ${System.currentTimeMillis() - t0} ms")
        return m
    }

    /** salida = a − b (float32 estéreo); devuelve los picos de la salida y de b. */
    private fun restar(a: File, b: File, salida: File, frames: Long): FloatArray {
        val pa = RandomAccessFile(a, "r"); val pb = RandomAccessFile(b, "r")
        val fa = pa.channel.map(FileChannel.MapMode.READ_ONLY, 0, frames * 8).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val fb = pb.channel.map(FileChannel.MapMode.READ_ONLY, 0, frames * 8).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val picos = FloatArray(2)
        RandomAccessFile(salida, "rw").use { out ->
            out.setLength(0)
            val bloque = 1 shl 16
            val esc = ByteBuffer.allocateDirect(bloque * 8).order(ByteOrder.LITTLE_ENDIAN)
            var i = 0L
            while (i < frames * 2) {
                val n = min(bloque * 2L, frames * 2 - i).toInt()
                esc.clear()
                for (j in 0 until n) {
                    val vb = fb.get((i + j).toInt())
                    val v = fa.get((i + j).toInt()) - vb
                    esc.putFloat(v)
                    if (kotlin.math.abs(v) > picos[0]) picos[0] = kotlin.math.abs(v)
                    if (kotlin.math.abs(vb) > picos[1]) picos[1] = kotlin.math.abs(vb)
                }
                esc.flip()
                while (esc.hasRemaining()) out.channel.write(esc)
                i += n
            }
        }
        pa.close(); pb.close()
        return picos
    }

    /** Reconoce quién canta en una canción que se separó antes de tener esta función. */
    fun detectarVoces(c: Cancion) {
        if (_tarea.value != null || _trabajo.value?.activo == true) { avisar("Espera a que termine lo que está en curso."); return }
        cancelarTarea = false
        _tarea.value = Tarea(c.id, "voces", "Reconociendo quién canta cada parte…", 0f)
        ServicioTrabajo.asegurar(app)
        alcance.launch(Dispatchers.IO) {
            var voz16: FloatArray? = null
            try {
                voz16 = aMono16k(monoPcm(c.pista(Pistas.VOZ), c.escala), c.frames)
                val m = analizarCantantes(voz16, hilosRapidos()) { p ->
                    _tarea.value = Tarea(c.id, "voces", "Reconociendo quién canta cada parte…", p)
                }
                m.guardar(c.mascaras)
                reabrir(c, cantantes = true)
                avisar("Listo: ya puedes quitar a un cantante o al otro.")
            } catch (e: Throwable) {
                Log.e(TAG, "detectar voces", e)
                voz16 = null
                if (e !is Decodificador.Cancelado) avisar("No se pudo reconocer las voces: ${e.message}")
            } finally {
                _tarea.value = null
            }
            val v = voz16
            if (v != null && !Letras.archivo(c.carpeta).exists() && Equipo.letraAutomatica(app)) generarLetra(c, v)
        }
    }

    /** Modelo karaoke: separa la voz principal de los coros (se hace solo si el usuario lo pide). */
    fun separarCoros(c: Cancion) {
        if (_tarea.value != null || _trabajo.value?.activo == true) { avisar("Espera a que termine lo que está en curso."); return }
        cancelarTarea = false
        val texto = "Separando voz principal y coros…"
        _tarea.value = Tarea(c.id, "coros", texto, 0f)
        ServicioTrabajo.asegurar(app)
        alcance.launch(Dispatchers.IO) {
            val voz32 = File(c.carpeta, "voz_tmp.f32")
            val coros32 = File(c.carpeta, "coros_tmp.f32")
            val principal32 = File(c.carpeta, "principal_tmp.f32")
            val pTmp = File(c.carpeta, "principal.tmp"); val cTmp = File(c.carpeta, "coros.tmp")
            try {
                // voz.pcm → float32
                val sb = mapearPcm(c.pista(Pistas.VOZ))
                RandomAccessFile(voz32, "rw").use { out ->
                    out.setLength(0)
                    val k = 1f / (c.escala * 32768f)
                    val bloque = 1 shl 16
                    val esc = ByteBuffer.allocateDirect(bloque * 4).order(ByteOrder.LITTLE_ENDIAN)
                    var i = 0
                    val total = (c.frames * 2).toInt()
                    while (i < total) {
                        val n = min(bloque, total - i)
                        esc.clear()
                        for (j in 0 until n) esc.putFloat(sb.get(i + j) * k)
                        esc.flip(); while (esc.hasRemaining()) out.channel.write(esc)
                        i += n
                    }
                }
                val t0 = System.currentTimeMillis()
                Karaoke(app).use { k ->
                    k.abrir(hilosRapidos())
                    k.separar(voz32, c.frames, coros32, { _tarea.value = Tarea(c.id, "coros", texto, 0.95f * it) }, { cancelarTarea })
                }
                Log.i(TAG, "karaoke en ${System.currentTimeMillis() - t0} ms")
                restar(voz32, coros32, principal32, c.frames)
                aPcm16(principal32, pTmp, c.escala)
                aPcm16(coros32, cTmp, c.escala)
                require(pTmp.renameTo(c.pista(Pistas.VOZ_A)) && cTmp.renameTo(c.pista(Pistas.VOZ_B))) { "no se pudo guardar" }
                reabrir(c, cantantes = false)
                avisar("Listo: voz principal y coros separados.")
            } catch (e: Throwable) {
                Log.e(TAG, "coros", e)
                c.pista(Pistas.VOZ_A).delete(); c.pista(Pistas.VOZ_B).delete()
                if (e !is Decodificador.Cancelado) avisar("No se pudo separar los coros: ${e.message}")
            } finally {
                voz32.delete(); coros32.delete(); principal32.delete(); pTmp.delete(); cTmp.delete()
                _tarea.value = null
            }
        }
    }

    /** Si la canción está abierta, la vuelve a abrir para usar las pistas nuevas (y fija el modo de voces). */
    private fun reabrir(c: Cancion, cantantes: Boolean) {
        alcance.launch(Dispatchers.Main) {
            if (_reproductor.value?.cancion?.id == c.id) {
                val sonaba = _reproduciendo.value
                val pos = _reproductor.value?.posicion() ?: 0L
                cerrarCancion()
                Biblioteca.buscar(app, c.id)?.let {
                    abrir(it)
                    cambiarMezcla { m -> m.copy(cantantes = cantantes) }
                    _reproductor.value?.saltar(pos)
                    if (sonaba) reproducir()
                }
            }
        }
    }

    /** Transcribe la letra de la canción (desde su voz) y la guarda sincronizada. */
    fun generarLetra(c: Cancion, voz16: FloatArray? = null, precisa: Boolean = false) {
        if (_tarea.value != null) { avisar("Espera a que termine lo que está en curso."); return }
        cancelarTarea = false
        val texto = if (precisa) "Mejorando la letra…" else "Escribiendo la letra…"
        _tarea.value = Tarea(c.id, "letra", texto, 0f)
        ServicioTrabajo.asegurar(app)
        alcance.launch(Dispatchers.IO) {
            try {
                val t0 = System.currentTimeMillis()
                val v16 = voz16 ?: com.isolatemusic.frequencies.audio.aMono16k(
                    com.isolatemusic.frequencies.audio.monoPcm(c.pista(Pistas.VOZ), c.escala), c.frames)
                val letra = com.isolatemusic.frequencies.audio.Letras.generar(app.assets, v16, hilosWhisper(), precisa, { p ->
                    _tarea.value = Tarea(c.id, "letra", texto, p)
                }, { cancelarTarea })
                com.isolatemusic.frequencies.audio.Letras.guardar(c.carpeta, letra)
                _letraVersion.value++
                Log.i(TAG, "letra: ${letra.lineas.size} líneas en ${System.currentTimeMillis() - t0} ms")
                if (letra.lineas.isEmpty()) avisar("No se encontró letra cantada en esta canción.")
            } catch (e: Throwable) {
                Log.e(TAG, "letra", e)
                if (e !is Decodificador.Cancelado) avisar("No se pudo escribir la letra: ${e.message}")
            } finally {
                _tarea.value = null
            }
        }
    }

    fun cancelarTareaActual() { cancelarTarea = true }

    /** Whisper rinde mejor solo en los núcleos grandes (mínimo 4). */
    private fun hilosWhisper(): Int = maxOf(4, hilosSoloRapidos())

    fun cancelarSeparacion() { cancelar = true }
    fun olvidarTrabajo() { if (_trabajo.value?.activo != true) _trabajo.value = null }

    private fun aPcm16(entrada: File, salida: File, escala: Float) {
        RandomAccessFile(entrada, "r").use { rin ->
            RandomAccessFile(salida, "rw").use { rout ->
                rout.setLength(0)
                val total = rin.length() / 4
                val bloque = 1 shl 18
                val lee = ByteBuffer.allocateDirect(bloque * 4).order(ByteOrder.LITTLE_ENDIAN)
                val esc = ByteBuffer.allocateDirect(bloque * 2).order(ByteOrder.LITTLE_ENDIAN)
                val cin: FileChannel = rin.channel
                val cout: FileChannel = rout.channel
                var hechos = 0L
                while (hechos < total) {
                    val n = min(bloque.toLong(), total - hechos).toInt()
                    lee.clear(); lee.limit(n * 4)
                    while (lee.hasRemaining()) if (cin.read(lee) < 0) break
                    lee.flip()
                    esc.clear()
                    for (i in 0 until n) {
                        val v = (lee.getFloat() * escala * 32767f).roundToInt().coerceIn(-32768, 32767)
                        esc.putShort(v.toShort())
                    }
                    esc.flip()
                    while (esc.hasRemaining()) cout.write(esc)
                    hechos += n
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Reproducción
    // ------------------------------------------------------------------

    private var foco: AudioFocusRequest? = null
    private var ruidoRegistrado = false
    private val ruido = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, i: Intent?) { pausar() }
    }

    fun abrir(c: Cancion) {
        val actual = _reproductor.value
        if (actual?.cancion?.id == c.id) return
        cerrarCancion()
        val r = Reproductor(c)
        r.alTerminar = { _reproduciendo.value = false }
        _msebIaValores.value = null
        val guardado = leerMseb(c)
        _mezcla.value = guardado ?: Mezcla()
        aplicar(r, _mezcla.value)
        _reproductor.value = r
        _msebIa.value = _msebIaValores.value?.let { "Último ajuste: IA ${it.modo}" }
        // El MSEB NO se ajusta ni se enciende solo (pedido del usuario): lo activa él con el interruptor o un botón de IA
    }

    fun cerrarCancion() {
        pausar()
        _reproductor.value?.liberar()
        _reproductor.value = null
    }

    fun cambiarMezcla(f: (Mezcla) -> Mezcla) {
        val antes = _mezcla.value
        val m = f(antes)
        _mezcla.value = m
        _reproductor.value?.let { r ->
            aplicar(r, m)
            if (m.mseb != antes.mseb || m.msebOn != antes.msebOn || m.extra != antes.extra) guardarMseb(r.cancion, m)
        }
    }

    // ------------------------------------------------------------------
    // MSEB (ajustes por canción + IA local)
    // ------------------------------------------------------------------

    /** Lo último que puso la IA en una canción (para volver a eso después de "Todo en 0"). */
    data class IaGuardada(val modo: String, val valores: List<Float>, val extra: ExtraMseb)

    private val _msebIa = MutableStateFlow<String?>(null)
    /** Texto de lo que hizo la IA del MSEB ("Analizando…" mientras trabaja). */
    val msebIa: StateFlow<String?> = _msebIa
    private val _msebIaValores = MutableStateFlow<IaGuardada?>(null)
    val msebIaValores: StateFlow<IaGuardada?> = _msebIaValores

    private fun archivoMseb(c: Cancion) = File(c.carpeta, "mseb.json")

    private fun jsonExtra(j: org.json.JSONObject, e: ExtraMseb) =
        j.put("bm", e.bajoMaxDb.toDouble()).put("lg", e.limpiar).put("md", e.masterDb.toDouble())

    private fun leerExtra(j: org.json.JSONObject) = ExtraMseb(
        j.optDouble("bm", 0.0).toFloat(), j.optBoolean("lg", false), j.optDouble("md", 0.0).toFloat(),
    )

    private fun guardarMseb(c: Cancion, m: Mezcla) {
        try {
            val j = jsonExtra(org.json.JSONObject().put("on", m.msebOn)
                .put("v", org.json.JSONArray(m.mseb.map { it.toDouble() })), m.extra)
            _msebIaValores.value?.let { ia ->
                j.put("ia", jsonExtra(org.json.JSONObject().put("modo", ia.modo)
                    .put("v", org.json.JSONArray(ia.valores.map { it.toDouble() })), ia.extra))
            }
            archivoMseb(c).writeText(j.toString())
        } catch (_: Exception) {}
    }

    private fun leerMseb(c: Cancion): Mezcla? = try {
        val j = org.json.JSONObject(archivoMseb(c).readText())
        val a = j.getJSONArray("v")
        val valores = List(MsebInfo.N) { a.getDouble(it).toFloat() }
        val extra = leerExtra(j)
        val ia = j.optJSONObject("ia")
        _msebIaValores.value = when {
            ia != null -> {
                val v = ia.getJSONArray("v")
                IaGuardada(ia.optString("modo", "equilibrada"), List(MsebInfo.N) { v.getDouble(it).toFloat() }, leerExtra(ia))
            }
            j.optJSONArray("ia") != null -> {   // formato anterior: solo los valores
                val v = j.getJSONArray("ia")
                IaGuardada("equilibrada", List(MsebInfo.N) { v.getDouble(it).toFloat() }, ExtraMseb())
            }
            valores.any { it != 0f } -> IaGuardada("equilibrada", valores, extra)  // aún más antiguo
            else -> null
        }
        // Al abrir, el MSEB empieza APAGADO aunque se haya usado antes: así nada se guarda con MSEB sin que el usuario lo pida
        Mezcla(msebOn = false, mseb = valores, extra = extra)
    } catch (_: Exception) { null }

    /** Todo el MSEB en 0 (y sin Bajo MAX): para comparar con lo que hizo la IA. */
    fun msebEnCero() = cambiarMezcla { it.copy(mseb = List(MsebInfo.N) { 0f }, extra = ExtraMseb()) }

    /** Vuelve a lo último que hizo la IA (después de "Todo en 0" o de mover los controles a mano). */
    fun volverAMsebIa() {
        val ia = _msebIaValores.value ?: return
        cambiarMezcla { it.copy(msebOn = true, mseb = ia.valores, extra = ia.extra) }
    }

    /** La IA analiza la canción y mueve los controles del MSEB según el modo. */
    fun ajustarMsebConIa(modo: ModoIa = ModoIa.EQUILIBRADA) {
        val c = _reproductor.value?.cancion ?: return
        if (_msebIa.value?.startsWith("Analizando") == true) return
        _msebIa.value = "Analizando (${modo.nombre})…"
        alcance.launch(Dispatchers.Default) {
            try {
                val t0 = System.currentTimeMillis()
                val mez = monoPcm(c.original, c.escala)
                val voz = monoPcm(c.pista(Pistas.VOZ), c.escala)
                val bat = monoPcm(c.pista(Pistas.BATERIA), c.escala)
                val baj = monoPcm(c.pista(Pistas.BAJO), c.escala)
                val r = IaMseb.analizarModo(modo, mez, voz, { i -> mez(i) - voz(i) }, bat, baj, c.frames)
                Log.i(TAG, "IA MSEB ${modo.nombre} en ${System.currentTimeMillis() - t0} ms: " +
                    "${r.valores.joinToString()} | ${r.extra}")
                if (_reproductor.value?.cancion?.id == c.id) {
                    _msebIaValores.value = IaGuardada(modo.nombre, r.valores.toList(), r.extra)
                    cambiarMezcla { it.copy(msebOn = true, mseb = r.valores.toList(), extra = r.extra) }
                }
                _msebIa.value = IaMseb.resumen(r)
            } catch (e: Throwable) {
                Log.e(TAG, "IA MSEB", e)
                _msebIa.value = "No se pudo analizar: ${e.message}"
            }
        }
    }

    private fun aplicar(r: Reproductor, m: Mezcla) {
        m.gananciasPistas().copyInto(r.gananciaPista)
        m.gananciasBandas().copyInto(r.gananciaBanda)
        r.original = m.original
        r.cantantes = m.cantantes
        r.msebOn = m.msebOn
        m.mseb.toFloatArray().copyInto(r.msebValores)
        r.bajoMaxDb = m.extra.bajoMaxDb
        r.limpiarGraves = m.extra.limpiar
        r.masterDb = m.extra.masterDb
    }

    fun reproducir() {
        val r = _reproductor.value ?: return
        val am = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val pedido = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            )
            .setOnAudioFocusChangeListener { cambio ->
                if (cambio == AudioManager.AUDIOFOCUS_LOSS || cambio == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pausar()
            }
            .build()
        foco = pedido
        am.requestAudioFocus(pedido)
        if (!ruidoRegistrado) {
            ContextCompat.registerReceiver(
                app, ruido, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            ruidoRegistrado = true
        }
        r.reproducir()
        _reproduciendo.value = true
        ServicioTrabajo.asegurar(app)
    }

    fun pausar() {
        _reproductor.value?.pausar()
        _reproduciendo.value = false
        foco?.let { (app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it) }
        foco = null
        if (ruidoRegistrado) {
            try { app.unregisterReceiver(ruido) } catch (_: Exception) {}
            ruidoRegistrado = false
        }
    }

    fun borrar(c: Cancion) {
        if (_reproductor.value?.cancion?.id == c.id) cerrarCancion()
        Biblioteca.borrar(c)
        refrescar()
    }

    // ------------------------------------------------------------------
    // Exportar
    // ------------------------------------------------------------------

    fun exportarMezcla() {
        val r = _reproductor.value ?: return
        if (_exportando.value != null) return
        val m = _mezcla.value
        _exportando.value = 0f
        alcance.launch(Dispatchers.IO) {
            try {
                val ruta = Exportador.exportarMezcla(
                    app, r.cancion, m.gananciasPistas(), m.gananciasBandas(), m.original, m.cantantes,
                    m.descripcion(r.cancion), if (m.msebOn) m.mseb.toFloatArray() else null, m.extra,
                ) { _exportando.value = it }
                avisar("Guardado en $ruta")
            } catch (e: Exception) {
                Log.e(TAG, "exportar", e)
                avisar("No se pudo exportar: ${e.message}")
            } finally {
                _exportando.value = null
            }
        }
    }

    /** "Guardar lo que estoy escuchando" donde elija el usuario, en WAV o FLAC. */
    fun exportarMezclaA(destino: Uri, formato: String) {
        val r = _reproductor.value ?: return
        if (_exportando.value != null) return
        val m = _mezcla.value
        _exportando.value = 0f
        alcance.launch(Dispatchers.IO) {
            try {
                Exportador.exportarMezclaA(
                    app, destino, formato, r.cancion, m.gananciasPistas(), m.gananciasBandas(), m.original, m.cantantes,
                    if (m.msebOn) m.mseb.toFloatArray() else null, m.extra,
                ) { _exportando.value = it }
                avisar("Guardada en ${if (formato == "flac") "FLAC 24 bits" else "WAV 16 bits"} en el lugar que elegiste")
            } catch (e: Exception) {
                Log.e(TAG, "exportar", e)
                avisar("No se pudo guardar: ${e.message}")
            } finally {
                _exportando.value = null
            }
        }
    }

    /** Nombre sugerido para guardar lo que se escucha. */
    fun nombreMezcla(ext: String): String {
        val c = _reproductor.value?.cancion ?: return "mezcla.$ext"
        return "${c.titulo} - ${_mezcla.value.descripcion(c)}.$ext".replace(Regex("[\\\\/:*?\"<>|]"), "_")
    }
    /** "Guardar canción con MSEB": la canción entera, con lo que se escucha, en el mismo formato del original. */
    fun guardarConMseb() {
        val r = _reproductor.value ?: return
        if (_exportando.value != null) return
        val m = _mezcla.value
        _exportando.value = 0f
        alcance.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            try {
                var c = r.cancion
                var origen = c.origen
                var uri = origen?.uri?.let { Uri.parse(it) }
                if (uri != null && com.isolatemusic.frequencies.audio.Origenes.legible(app, uri)) {
                    // volver a mirar el archivo (por si cambió o el formato se anotó mal)
                    val nuevo = com.isolatemusic.frequencies.audio.Origenes.sondear(app, uri)
                    if (nuevo != null && nuevo != origen) { origen = nuevo; Biblioteca.guardarOrigen(c.carpeta, nuevo) }
                } else {
                    uri = com.isolatemusic.frequencies.audio.Origenes.buscarPorNombre(app, c.titulo)
                    origen = uri?.let { com.isolatemusic.frequencies.audio.Origenes.sondear(app, it) }
                    if (origen != null) { Biblioteca.guardarOrigen(c.carpeta, origen); c = Biblioteca.buscar(app, c.id) ?: c }
                    else uri = null
                }
                Log.i(TAG, "guardar con MSEB: origen=$origen")
                val ajustes = com.isolatemusic.frequencies.audio.Guardador.Ajustes(
                    m.gananciasPistas(), m.gananciasBandas(), m.cantantes,
                    if (m.msebOn) m.mseb.toFloatArray() else null, m.extra,
                )
                val ruta = com.isolatemusic.frequencies.audio.Guardador.guardar(app, c, uri, origen, ajustes) { _exportando.value = it }
                Log.i(TAG, "guardada con MSEB en ${System.currentTimeMillis() - t0} ms: $ruta")
                avisar(if (origen == null) "No encontré el archivo original: se guardó en FLAC 16 bits / 44,1 kHz en $ruta"
                    else "Guardada (${origen.texto}) en $ruta")
            } catch (e: Throwable) {
                Log.e(TAG, "guardar con MSEB", e)
                avisar("No se pudo guardar: ${e.message}")
            } finally {
                _exportando.value = null
            }
        }
    }

    // ------------------------------------------------------------------
    // Desdoblar MQA sin separar (una o varias canciones)
    // ------------------------------------------------------------------

    data class ResMqa(
        val titulo: String, val texto: String, val ok: Boolean, val espectros: File?,
        /** No se desdobló porque no esconde calidad ([uri] sirve para "Desdoblar igual"). */
        val saltada: Boolean = false, val uri: Uri? = null,
        /** Dónde quedó la desdoblada (para "Descargar" y la prueba a ciegas). */
        val ruta: String? = null,
    )
    data class LoteMqa(
        val total: Int, val hecho: Int, val actual: String, val progreso: Float,
        val resultados: List<ResMqa>, val terminado: Boolean,
    )

    private val _loteMqa = MutableStateFlow<LoteMqa?>(null)
    val loteMqa: StateFlow<LoteMqa?> = _loteMqa
    @Volatile private var cancelarLote = false

    fun cancelarLoteMqa() { cancelarLote = true }
    fun olvidarLoteMqa() { if (_loteMqa.value?.terminado == true) _loteMqa.value = null }

    /** 4 = 176,4/192 kHz (Android lo reproduce) u 8 = 352,8/384 kHz (como HiBy). */
    fun fijarFactorMqa(f: Int) {
        com.isolatemusic.frequencies.audio.Desdoblador.factor = f
        app.getSharedPreferences("ajustes", Context.MODE_PRIVATE).edit().putInt("mqa_factor", f).apply()
    }

    fun tituloDe(uri: Uri): String = nombreDe(uri)

    /** Uri de un archivo guardado por la app en Música (ruta "Música/IsolateMusicFrequencies/x.flac" o ruta absoluta). */
    fun uriDe(ruta: String): Uri? {
        if (ruta.startsWith("/")) return Uri.fromFile(File(ruta))
        val nombre = ruta.substringAfterLast('/')
        return try {
            app.contentResolver.query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Audio.Media._ID),
                "${MediaStore.Audio.Media.DISPLAY_NAME} = ?", arrayOf(nombre), null)?.use { c ->
                if (c.moveToFirst()) ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0)) else null
            }
        } catch (_: Exception) { null }
    }

    /** "Descargar": copia una canción guardada por la app al lugar que eligió el usuario. */
    fun descargar(ruta: String, destino: Uri) {
        avisar("Descargando ${ruta.substringAfterLast('/')}…")
        alcance.launch(Dispatchers.IO) {
            try {
                val u = uriDe(ruta) ?: error("no encontré $ruta")
                app.contentResolver.openInputStream(u)!!.use { i ->
                    app.contentResolver.openOutputStream(destino, "w")!!.use { o -> i.copyTo(o, 1 shl 20) }
                }
                avisar("Descargada: ${ruta.substringAfterLast('/')}, en el lugar que elegiste")
            } catch (e: Throwable) {
                Log.e(TAG, "descargar", e); avisar("No se pudo descargar: ${e.message}")
            }
        }
    }

    // "Volver canción a tipo MQA" (sabor MQA) -------------------------------------------------
    data class TrabajoSabor(val texto: String, val progreso: Float, val terminado: Boolean)
    private val _saborMqa = MutableStateFlow<TrabajoSabor?>(null)
    val saborMqa: StateFlow<TrabajoSabor?> = _saborMqa

    fun volverTipoMqa(entrada: Uri, destino: Uri, titulo: String) {
        if (_saborMqa.value?.terminado == false) return
        _saborMqa.value = TrabajoSabor("Preparando $titulo…", 0f, false)
        alcance.launch(Dispatchers.IO) {
            val tmp = File(app.cacheDir, "sabor_mqa.flac")
            try {
                val sr = com.isolatemusic.frequencies.audio.SaborMqa.convertir(app, entrada, tmp) { p ->
                    _saborMqa.value = TrabajoSabor("Dándole sabor MQA: $titulo", p * 0.9f, false)
                }
                _saborMqa.value = TrabajoSabor("Guardando donde elegiste…", 0.92f, false)
                app.contentResolver.openOutputStream(destino, "w")!!.use { o -> tmp.inputStream().use { it.copyTo(o, 1 shl 20) } }
                _saborMqa.value = TrabajoSabor("Lista: \"$titulo\" con sabor MQA, FLAC 24 bits / " +
                    "${com.isolatemusic.frequencies.audio.Origen.khz(sr)} kHz, guardada donde elegiste.", 1f, true)
            } catch (e: Throwable) {
                Log.e(TAG, "sabor MQA", e)
                _saborMqa.value = TrabajoSabor("No se pudo: ${e.message}", 1f, true)
            } finally { tmp.delete() }
        }
    }

    /** Carpeta de los espectros de las canciones desdobladas sin separar. */
    fun carpetaEspectrosMqa(): File = File(app.getExternalFilesDir(null) ?: app.filesDir, "mqa_espectros").also { it.mkdirs() }

    /** Solo desdobla los MQA que esconden calidad (máster de más kHz que el archivo); [forzar] = "Desdoblar igual". */
    fun desdoblarArchivos(uris: List<Uri>, forzar: Boolean = false) {
        if (uris.isEmpty() || _loteMqa.value?.terminado == false) return
        cancelarLote = false
        val res = ArrayList<ResMqa>()
        _loteMqa.value = LoteMqa(uris.size, 0, "", 0f, emptyList(), false)
        ServicioTrabajo.asegurar(app)
        alcance.launch(Dispatchers.IO) {
            for ((i, uri) in uris.withIndex()) {
                if (cancelarLote) break
                val titulo = nombreDe(uri)
                _loteMqa.value = LoteMqa(uris.size, i, titulo, 0f, res.toList(), false)
                val t0 = System.currentTimeMillis()
                try {
                    val inf = try {
                        com.isolatemusic.frequencies.audio.LectorFlac.leerInfo(com.isolatemusic.frequencies.audio.Origenes.abrir(app, uri))
                    } catch (_: Exception) { throw IllegalStateException("No es un FLAC") }
                    // ¿esconde calidad? Si el máster no tiene más kHz que el archivo no hay nada que desdoblar: se salta
                    val mqa = com.isolatemusic.frequencies.audio.Mqa.detectar(com.isolatemusic.frequencies.audio.Origenes.abrir(app, uri))
                        ?: throw IllegalStateException("No tiene MQA")
                    if (!forzar && !mqa.escondeCalidad(inf.sr)) {
                        Log.i(TAG, "MQA $titulo saltada: máster ${mqa.frecuenciaOriginal} Hz, archivo ${inf.sr} Hz")
                        res += ResMqa(titulo, mqa.textoSinCalidad(inf.sr) + " No se desdobló.", false, null, saltada = true, uri = uri)
                        continue
                    }
                    // ¿cabe? (el FLAC se arma en la memoria interna y luego se copia a Música)
                    val cuadros = inf.totalMuestras
                    val necesita = 2 * com.isolatemusic.frequencies.audio.Desdoblador.tamanoEstimado(cuadros) + (300L shl 20)
                    val libre = android.os.StatFs(app.cacheDir.path).availableBytes
                    require(libre >= necesita) { "No hay espacio: necesita ${necesita shr 20} MB y hay ${libre shr 20} MB libres" }
                    val esp = File(carpetaEspectrosMqa(), titulo.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(100) + ".json")
                    val r = com.isolatemusic.frequencies.audio.Desdoblador.desdoblar(app, titulo, uri, esp, { p ->
                        _loteMqa.value = LoteMqa(uris.size, i, titulo, p, res.toList(), false)
                    }) { cancelarLote }
                    Log.i(TAG, "MQA $titulo desdoblada en ${System.currentTimeMillis() - t0} ms: ${r.ruta}")
                    res += ResMqa(titulo, "FLAC 24 bits / ${com.isolatemusic.frequencies.audio.Origen.khz(r.sr)} kHz · " +
                        "máster MQA de ${com.isolatemusic.frequencies.audio.Origen.khz(r.info.frecuenciaOriginal)} kHz · ${r.ruta}", true, esp, uri = uri, ruta = r.ruta)
                } catch (e: Throwable) {
                    Log.e(TAG, "MQA $titulo", e)
                    if (e is Decodificador.Cancelado) break
                    res += ResMqa(titulo, e.message ?: e.toString(), false, null)
                }
            }
            _loteMqa.value = LoteMqa(uris.size, res.size, "", 1f, res.toList(), true)
            val listas = res.count { it.ok }; val saltadas = res.count { it.saltada }; val errores = res.size - listas - saltadas
            avisar(if (cancelarLote) "Desdoble MQA cancelado ($listas listas)" else buildString {
                append("MQA: $listas desdoblada${if (listas == 1) "" else "s"}")
                if (saltadas > 0) append(", $saltadas saltada${if (saltadas == 1) " (no esconde" else "s (no esconden"} calidad)")
                if (errores > 0) append(", $errores con error")
                if (listas > 0) append(" · en Música/IsolateMusicFrequencies")
            })
        }
    }

    /** "Desdoblar MQA": como un reproductor MQA, a FLAC 24 bits / 352,8 kHz (sin MSEB). */
    fun desdoblarMqa(forzar: Boolean = false) {
        val r = _reproductor.value ?: return
        val o = r.cancion.origen
        if (!forzar && o != null && o.esMqa && !o.escondeCalidad) {
            avisar("No esconde calidad: su máster es de ${com.isolatemusic.frequencies.audio.Origen.khz(o.mqaOriginal)} kHz y el archivo ya es de " +
                "${com.isolatemusic.frequencies.audio.Origen.khz(o.sr)} kHz. Toca \"Desdoblar igual\" si la quieres de todas formas.")
            return
        }
        if (_exportando.value != null) return
        _exportando.value = 0f
        alcance.launch(Dispatchers.IO) {
            val t0 = System.currentTimeMillis()
            try {
                val c = r.cancion
                var uri = c.origen?.uri?.let { Uri.parse(it) }
                if (uri == null || !com.isolatemusic.frequencies.audio.Origenes.legible(app, uri))
                    uri = com.isolatemusic.frequencies.audio.Origenes.buscarPorNombre(app, c.titulo)
                require(uri != null) { "No encontré el archivo original de la canción" }
                val res = com.isolatemusic.frequencies.audio.Desdoblador.desdoblar(app, c, uri) { _exportando.value = it }
                Log.i(TAG, "MQA desdoblada en ${System.currentTimeMillis() - t0} ms: ${res.ruta}")
                try { File(c.carpeta, "mqa_desdoblada.txt").writeText(res.ruta) } catch (_: Exception) {}
                avisar("MQA desdoblada a FLAC 24 bits / ${com.isolatemusic.frequencies.audio.Origen.khz(res.sr)} kHz en ${res.ruta}")
            } catch (e: Throwable) {
                Log.e(TAG, "desdoblar MQA", e)
                avisar("No se pudo desdoblar el MQA: ${e.message}")
            } finally {
                _exportando.value = null
            }
        }
    }

    fun exportarPistas() {
        val r = _reproductor.value ?: return
        if (_exportando.value != null) return
        _exportando.value = 0f
        alcance.launch(Dispatchers.IO) {
            try {
                val rutas = Exportador.exportarPistas(app, r.cancion, _mezcla.value.cantantes) { _exportando.value = it }
                avisar("Se guardaron ${rutas.size} pistas en Música/IsolateMusicFrequencies")
            } catch (e: Exception) {
                Log.e(TAG, "exportar pistas", e)
                avisar("No se pudo exportar: ${e.message}")
            } finally {
                _exportando.value = null
            }
        }
    }

    // ------------------------------------------------------------------
    // Música del teléfono
    // ------------------------------------------------------------------

    fun cargarMusicaTelefono() {
        alcance.launch(Dispatchers.IO) {
            val lista = ArrayList<MusicaTel>()
            try {
                val col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val proy = arrayOf(
                    MediaStore.Audio.Media._ID, MediaStore.Audio.Media.TITLE,
                    MediaStore.Audio.Media.ARTIST, MediaStore.Audio.Media.DURATION,
                )
                app.contentResolver.query(
                    col, proy, "${MediaStore.Audio.Media.DURATION} > 20000", null,
                    "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE ASC",
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val artista = c.getString(2)?.takeIf { it.isNotBlank() && it != "<unknown>" }
                        lista += MusicaTel(ContentUris.withAppendedId(col, id), c.getString(1) ?: "?", artista, c.getLong(3))
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "música del teléfono", e)
            }
            _musicaTel.value = lista
        }
    }
}
