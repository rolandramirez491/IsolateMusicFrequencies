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
) {
    fun pistaSuena(i: Int): Boolean = if (pistaSolo.any { it }) pistaSolo[i] else pistaOn[i]
    fun bandaSuena(i: Int): Boolean = if (bandaSolo.any { it }) bandaSolo[i] else bandaOn[i]

    fun gananciasPistas() = FloatArray(Pistas.N) { if (pistaSuena(it)) pistaVol[it] else 0f }
    fun gananciasBandas() = FloatArray(Bandas.N) {
        if (bandaSuena(it)) 10f.pow(bandaDb[it] / 20f) else 0f
    }

    /** Texto corto para el nombre del archivo exportado. */
    fun descripcion(): String {
        if (original) return "original"
        val partes = ArrayList<String>()
        val apagadas = Pistas.ORDEN_UI.filter { !pistaSuena(it) }
        val encendidas = Pistas.ORDEN_UI.filter { pistaSuena(it) }
        if (pistaSolo.any { it } || apagadas.size > encendidas.size) {
            partes += "solo " + encendidas.joinToString(" + ") { Pistas.NOMBRES[it].substringBefore(" /") }
        } else if (apagadas.isNotEmpty()) {
            partes += "sin " + apagadas.joinToString(", ") { Pistas.NOMBRES[it].substringBefore(" /") }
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

    @Volatile private var cancelar = false
    private var carpetaEnCurso: File? = null
    private var iniciado = false

    /** Hilos para el modelo (se puede forzar para pruebas). */
    @Volatile var hilosModelo: Int = 0

    fun iniciar(ctx: Context) {
        if (iniciado) return
        iniciado = true
        app = ctx.applicationContext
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
    @Suppress("unused")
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

                val f32 = Array(Pistas.N) { File(carpeta, Pistas.ARCHIVOS[it] + ".f32") }
                val tSep = System.currentTimeMillis()
                val r = separador.separar(mezcla, dec.frames, f32, { k, n ->
                    val restante = if (k > 0) (System.currentTimeMillis() - tSep) / k * (n - k) else null
                    _trabajo.value = Trabajo(
                        titulo, "Separando instrumentos… (parte ${min(k + 1, n)} de $n)",
                        0.04f + 0.92f * k / n, inicio, restante,
                    )
                }, { cancelar })
                separador.close(); separador = null
                Log.i(TAG, "separada en ${System.currentTimeMillis() - tSep} ms con $hilos hilos")

                _trabajo.value = Trabajo(titulo, "Guardando las pistas…", 0.96f, inicio)
                val pico = maxOf(dec.pico, r.picos.maxOrNull() ?: 0f)
                val escala = if (pico > 0.999f) 0.999f / pico else 1f
                for (s in 0 until Pistas.N) {
                    aPcm16(f32[s], File(carpeta, Pistas.ARCHIVOS[s] + ".pcm"), escala)
                    f32[s].delete()
                }
                aPcm16(mezcla, File(carpeta, "original.pcm"), escala)
                mezcla.delete()
                Biblioteca.guardarMeta(carpeta, titulo, dec.frames, escala)
                carpetaEnCurso = null
                refrescar()
                _trabajo.value = Trabajo(titulo, "¡Listo!", 1f, inicio, 0, terminadoId = carpeta.name)
                Log.i(TAG, "terminado en ${System.currentTimeMillis() - inicio} ms")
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
        _mezcla.value = Mezcla()
        aplicar(r, _mezcla.value)
        _reproductor.value = r
    }

    fun cerrarCancion() {
        pausar()
        _reproductor.value?.liberar()
        _reproductor.value = null
    }

    fun cambiarMezcla(f: (Mezcla) -> Mezcla) {
        val m = f(_mezcla.value)
        _mezcla.value = m
        _reproductor.value?.let { aplicar(it, m) }
    }

    private fun aplicar(r: Reproductor, m: Mezcla) {
        m.gananciasPistas().copyInto(r.gananciaPista)
        m.gananciasBandas().copyInto(r.gananciaBanda)
        r.original = m.original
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
                    app, r.cancion, m.gananciasPistas(), m.gananciasBandas(), m.original, m.descripcion(),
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

    fun exportarPistas() {
        val r = _reproductor.value ?: return
        if (_exportando.value != null) return
        _exportando.value = 0f
        alcance.launch(Dispatchers.IO) {
            try {
                val rutas = Exportador.exportarPistas(app, r.cancion) { _exportando.value = it }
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
