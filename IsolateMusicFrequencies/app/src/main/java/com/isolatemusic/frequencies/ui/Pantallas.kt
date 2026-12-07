package com.isolatemusic.frequencies.ui

import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.isolatemusic.frequencies.audio.IaMezcla
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Surface
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.text.style.TextAlign
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.isolatemusic.frequencies.audio.Analisis
import com.isolatemusic.frequencies.audio.Analizador
import com.isolatemusic.frequencies.audio.Notas
import com.isolatemusic.frequencies.audio.SonidoGlobal
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.isolatemusic.frequencies.Biblioteca
import com.isolatemusic.frequencies.Cancion
import com.isolatemusic.frequencies.Mezcla
import com.isolatemusic.frequencies.Motor
import com.isolatemusic.frequencies.Pistas
import com.isolatemusic.frequencies.audio.Bandas
import com.isolatemusic.frequencies.audio.FftReal
import com.isolatemusic.frequencies.audio.MsebInfo
import com.isolatemusic.frequencies.audio.Letra
import com.isolatemusic.frequencies.audio.Letras
import com.isolatemusic.frequencies.Tarea
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import com.isolatemusic.frequencies.audio.Reproductor
import com.isolatemusic.frequencies.formatoTiempo
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import java.text.DateFormat
import java.util.Date
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

sealed class Pantalla {
    data object Inicio : Pantalla()
    data object Procesando : Pantalla()
    data class Mezclador(val id: String) : Pantalla()
}

object Nav {
    val pantalla = MutableStateFlow<Pantalla>(Pantalla.Inicio)
    fun ir(p: Pantalla) { pantalla.value = p }
}

fun minSeg(segundos: Double): String {
    val s = segundos.roundToInt()
    return "%d:%02d".format(s / 60, s % 60)
}

@Composable
fun AppRaiz() {
    val pantalla by Nav.pantalla.collectAsState()
    val mensaje by Motor.mensaje.collectAsState()
    val snack = remember { SnackbarHostState() }
    var pestana by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(mensaje) {
        val m = mensaje ?: return@LaunchedEffect
        Motor.avisar(null)
        snack.showSnackbar(m)
    }
    Scaffold(
        snackbarHost = { SnackbarHost(snack) }, containerColor = Fondo,
        bottomBar = { if (pantalla == Pantalla.Inicio) BarraMenu(pestana) { pestana = it } },
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (val p = pantalla) {
                Pantalla.Inicio -> when (pestana) {
                    0 -> PantallaInicio(0)
                    1 -> PantallaInicio(1)
                    2 -> PantallaSonido()
                    else -> PantallaAcerca()
                }
                Pantalla.Procesando -> PantallaProcesando()
                is Pantalla.Mezclador -> PantallaMezclador(p.id)
            }
        }
    }
}

/** Menú de abajo, como Moises. */
@Composable
private fun BarraMenu(sel: Int, cambiar: (Int) -> Unit) {
    NavigationBar(containerColor = Superficie) {
        listOf("🎵" to "Canciones", "💿" to "MQA", "🔊" to "Sonido", "⚙️" to "Más").forEachIndexed { i, (icono, titulo) ->
            NavigationBarItem(
                selected = sel == i, onClick = { cambiar(i) },
                icon = { Text(icono, fontSize = 22.sp) },
                label = { Text(titulo, fontSize = 12.sp, fontWeight = if (sel == i) FontWeight.Bold else FontWeight.Normal) },
                colors = NavigationBarItemDefaults.colors(
                    indicatorColor = Violeta.copy(alpha = 0.35f), selectedTextColor = Color.White, unselectedTextColor = TextoSuave,
                ),
            )
        }
    }
}

// ----------------------------------------------------------------------
// Inicio
// ----------------------------------------------------------------------

@Composable
fun PantallaInicio(seccion: Int = 0) {
    val ctx = LocalContext.current
    val canciones by Motor.canciones.collectAsState()
    val trabajo by Motor.trabajo.collectAsState()
    val musica by Motor.musicaTel.collectAsState()
    var borrar by remember { mutableStateOf<Cancion?>(null) }
    var filtro by remember { mutableStateOf("") }

    val permisoMusica = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
    else Manifest.permission.READ_EXTERNAL_STORAGE
    var tienePermiso by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, permisoMusica) == PackageManager.PERMISSION_GRANTED)
    }
    val pedirMusica = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        tienePermiso = ok
        if (ok) Motor.cargarMusicaTelefono()
    }
    val pedirNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    fun empezar(uri: Uri, titulo: String? = null) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) pedirNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        if (titulo != null) Motor.separar(uri, titulo) else Motor.separar(uri)
        Nav.ir(Pantalla.Procesando)
    }
    val elegir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Exception) {}
            empezar(uri)
        }
    }
    val elegirMqa = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            if (Build.VERSION.SDK_INT >= 33 &&
                ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) pedirNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
            Motor.desdoblarArchivos(uris)
        }
    }
    val lote by Motor.loteMqa.collectAsState()
    LaunchedEffect(tienePermiso) { if (tienePermiso && musica == null) Motor.cargarMusicaTelefono() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column {
                Text(if (seccion == 0) "Canciones" else "MQA", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                Spacer(Modifier.height(4.dp))
                Text(
                    if (seccion == 0) "Separa voz, batería, bajo, guitarra, piano y demás; mira los acordes, cambia el tono y la " +
                        "velocidad, y practica con metrónomo y bucle. Todo dentro de tu teléfono, sin internet."
                    else "Desdobla los MQA que esconden calidad, compáralos a ciegas y dale el sabor MQA a cualquier canción.",
                    color = TextoSuave, fontSize = 14.sp,
                )
            }
        }
        if (seccion == 0) trabajo?.let { t ->
            item {
                Card(
                    Modifier.fillMaxWidth().clickable { Nav.ir(Pantalla.Procesando) },
                    colors = CardDefaults.cardColors(containerColor = Superficie2),
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            when {
                                t.error != null -> "No se pudo separar: ${t.titulo}"
                                t.terminadoId != null -> "Lista: ${t.titulo}"
                                else -> "Separando: ${t.titulo}"
                            },
                            fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                        if (t.activo) {
                            Spacer(Modifier.height(8.dp))
                            LinearProgressIndicator(progress = { t.progreso }, Modifier.fillMaxWidth(), color = Violeta)
                            Spacer(Modifier.height(6.dp))
                            Text("${(t.progreso * 100).toInt()} % · toca para ver", color = TextoSuave, fontSize = 13.sp)
                        } else {
                            Text("Toca para ver", color = TextoSuave, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
        if (seccion == 0) item {
            Button(
                onClick = { elegir.launch(arrayOf("audio/*")) },
                modifier = Modifier.fillMaxWidth().height(58.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Violeta),
            ) { Text("🎵  Elegir canción para separar", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
        }
        if (seccion == 1) item {
            OutlinedButton(
                onClick = { elegirMqa.launch(arrayOf("audio/flac", "audio/x-flac", "audio/*")) },
                enabled = lote?.terminado != false,
                modifier = Modifier.fillMaxWidth(),
            ) { Text("🎚️  Desdoblar MQA (sin separar) → FLAC 24 bits / 352,8 kHz", color = Turquesa, fontWeight = FontWeight.SemiBold) }
            Text("Elige una o varias canciones MQA (o toda la carpeta). Solo se desdoblan las que esconden calidad " +
                "(máster de más kHz que el archivo); las demás se saltan. Cada una pesa unos 150 MB a 176,4 kHz o 300 MB a 352,8 kHz.", color = TextoSuave, fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp))
            SelectorFrecuenciaMqa()
        }
        if (seccion == 1) lote?.let { l -> item { TarjetaLoteMqa(l) } }
        if (seccion == 0 && canciones.isNotEmpty()) {
            item { Titulo("Canciones separadas (${canciones.size})") }
            items(canciones, key = { it.id }) { c ->
                Card(
                    Modifier.fillMaxWidth().clickable {
                        Motor.abrir(c); Nav.ir(Pantalla.Mezclador(c.id))
                    },
                    colors = CardDefaults.cardColors(containerColor = Superficie),
                ) {
                    Row(Modifier.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("🎚️", fontSize = 26.sp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(c.titulo, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val an = remember(c.id) { Analisis.leer(Analisis.archivo(c.carpeta)) }
                            Text(
                                "${minSeg(c.segundos)} · ${DateFormat.getDateInstance(DateFormat.SHORT).format(Date(c.fecha))}" +
                                    (an?.let { " · ${it.bpm.roundToInt()} BPM · ${Notas.corta(it.tonica, it.mayor)}" } ?: ""),
                                color = TextoSuave, fontSize = 13.sp,
                            )
                        }
                        TextButton(onClick = { borrar = c }) { Text("🗑", fontSize = 18.sp) }
                    }
                }
            }
        }
        if (seccion == 0) {
        item { Titulo("Música del teléfono") }
        if (!tienePermiso) {
            item {
                OutlinedButton(onClick = { pedirMusica.launch(permisoMusica) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Mostrar las canciones guardadas en el teléfono")
                }
            }
        } else {
            val lista = musica
            if (lista == null) {
                item { Text("Buscando canciones…", color = TextoSuave) }
            } else {
                item {
                    OutlinedTextField(
                        value = filtro, onValueChange = { filtro = it },
                        placeholder = { Text("Buscar por nombre o artista") },
                        singleLine = true, modifier = Modifier.fillMaxWidth(),
                    )
                }
                val f = filtro.trim()
                val visibles = if (f.isEmpty()) lista else lista.filter {
                    it.titulo.contains(f, true) || (it.artista?.contains(f, true) == true)
                }
                if (visibles.isEmpty()) item { Text("No hay canciones", color = TextoSuave) }
                items(visibles, key = { it.uri.toString() }) { m ->
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                            .clickable { empezar(m.uri, if (m.artista != null) "${m.artista} - ${m.titulo}" else m.titulo) }
                            .padding(horizontal = 6.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("🎵", fontSize = 20.sp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.titulo, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                listOfNotNull(m.artista, minSeg(m.duracionMs / 1000.0)).joinToString(" · "),
                                color = TextoSuave, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text("Separar", color = Turquesa, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        }
        if (seccion == 1) item { SeccionSaborMqa() }
        item { Spacer(Modifier.height(24.dp)) }
    }

    borrar?.let { c ->
        AlertDialog(
            onDismissRequest = { borrar = null },
            title = { Text("¿Borrar esta separación?") },
            text = { Text("Se borran las pistas separadas de \"${c.titulo}\". La canción original no se toca.") },
            confirmButton = { TextButton(onClick = { Motor.borrar(c); borrar = null }) { Text("Borrar") } },
            dismissButton = { TextButton(onClick = { borrar = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
fun Titulo(t: String) {
    Text(t, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(top = 8.dp))
}

// ----------------------------------------------------------------------
// Separando
// ----------------------------------------------------------------------

@Composable
fun PantallaProcesando() {
    val trabajo by Motor.trabajo.collectAsState()
    var ahora by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { ahora = System.currentTimeMillis(); delay(500) } }
    BackHandler { Nav.ir(Pantalla.Inicio) }

    val t = trabajo
    LaunchedEffect(t?.terminadoId) {
        val id = t?.terminadoId ?: return@LaunchedEffect
        val c = Biblioteca.buscar(Motor.app, id) ?: return@LaunchedEffect
        Motor.abrir(c)
        Motor.olvidarTrabajo()
        Nav.ir(Pantalla.Mezclador(id))
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        TextButton(onClick = { Nav.ir(Pantalla.Inicio) }) { Text("←  Inicio", color = TextoSuave) }
        if (t == null) {
            Text("No hay ninguna canción separándose.", color = TextoSuave)
            return@Column
        }
        Text(t.titulo, fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Color.White)
        if (t.error != null) {
            Text("No se pudo separar la canción:", color = Color(0xFFFF6B6B), fontWeight = FontWeight.SemiBold)
            Text(t.error, color = TextoSuave)
            Button(onClick = { Motor.olvidarTrabajo(); Nav.ir(Pantalla.Inicio) }) { Text("Volver") }
            return@Column
        }
        Text("${(t.progreso * 100).toInt()} %", fontSize = 56.sp, fontWeight = FontWeight.ExtraBold, color = Violeta)
        LinearProgressIndicator(
            progress = { t.progreso }, Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp)),
            color = Violeta, trackColor = Apagado,
        )
        Text(t.etapa, color = Color.White, fontSize = 16.sp)
        Text(
            "Tiempo: ${formatoTiempo(ahora - t.inicio)}" + (t.restanteMs?.let { " · faltan unos ${formatoTiempo(it)}" } ?: ""),
            color = TextoSuave,
        )
        Card(colors = CardDefaults.cardColors(containerColor = Superficie)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("¿Qué está pasando?", fontWeight = FontWeight.Bold)
                Text(
                    "Una inteligencia artificial (Hybrid Transformer Demucs) escucha la canción por partes " +
                        "y separa 6 pistas: voz, batería, bajo, guitarra, piano y otros instrumentos. " +
                        "Después puedes apagar cada una y también cada rango de frecuencias.",
                    color = TextoSuave, fontSize = 14.sp,
                )
                Text(
                    "Puedes apagar la pantalla o salir de la app: sigue trabajando y avisa en la notificación.",
                    color = TextoSuave, fontSize = 14.sp,
                )
            }
        }
        OutlinedButton(onClick = { Motor.cancelarSeparacion() }, modifier = Modifier.fillMaxWidth()) {
            Text("Cancelar")
        }
    }
}

// ----------------------------------------------------------------------
// Mezclador
// ----------------------------------------------------------------------

private class Preset(val nombre: String, val aplicar: (Mezcla) -> Mezcla)

private fun limpia(m: Mezcla) = Mezcla(cantantes = m.cantantes, msebOn = m.msebOn, mseb = m.mseb, extra = m.extra)
private fun soloPistas(m: Mezcla, vararg p: Int) = limpia(m).copy(pistaSolo = List(Pistas.N) { it in p })
private fun sinPistas(m: Mezcla, vararg p: Int) = limpia(m).copy(pistaOn = List(Pistas.N) { it !in p })

private fun presets(c: Cancion, cantantes: Boolean): List<Preset> {
    val v = Pistas.voces(c)
    val l = ArrayList<Preset>()
    l += Preset("Todo") { limpia(it) }
    l += Preset("Karaoke (sin voz)") { sinPistas(it, *v) }
    l += Preset("Solo voz") { soloPistas(it, *v) }
    if (c.vocesSeparadas) {
        val a = Pistas.nombre(Pistas.VOZ_A, cantantes).substringBefore(" /")
        val b = Pistas.nombre(Pistas.VOZ_B, cantantes).substringBefore(" /")
        l += Preset("Sin $a") { sinPistas(it, Pistas.VOZ_A) }
        l += Preset("Sin $b") { sinPistas(it, Pistas.VOZ_B) }
        l += Preset("Solo $a") { soloPistas(it, Pistas.VOZ_A) }
        l += Preset("Solo $b") { soloPistas(it, Pistas.VOZ_B) }
    }
    l += Preset("Sin batería") { sinPistas(it, Pistas.BATERIA) }
    l += Preset("Sin bajo ni sub-graves") { sinPistas(it, Pistas.BAJO).copy(bandaOn = List(Bandas.N) { b -> b != 0 }) }
    l += Preset("Solo batería") { soloPistas(it, Pistas.BATERIA) }
    l += Preset("Solo bajo") { soloPistas(it, Pistas.BAJO) }
    l += Preset("Solo guitarra") { soloPistas(it, Pistas.GUITARRA) }
    l += Preset("Solo piano") { soloPistas(it, Pistas.PIANO) }
    l += Preset("Solo sub-graves") { limpia(it).copy(bandaSolo = List(Bandas.N) { b -> b == 0 }) }
    return l
}

private fun <T> List<T>.con(i: Int, v: T): List<T> = mapIndexed { j, x -> if (j == i) v else x }

private const val BARRAS = 96

@Composable
fun PantallaMezclador(id: String) {
    val rep by Motor.reproductor.collectAsState()
    val mezcla by Motor.mezcla.collectAsState()
    val sonando by Motor.reproduciendo.collectAsState()
    val exportando by Motor.exportando.collectAsState()
    val tarea by Motor.tarea.collectAsState()
    val letraVersion by Motor.letraVersion.collectAsState()

    LaunchedEffect(id) {
        if (Motor.reproductor.value?.cancion?.id != id) {
            val c = Biblioteca.buscar(Motor.app, id)
            if (c == null) Nav.ir(Pantalla.Inicio) else Motor.abrir(c)
        }
    }
    fun salir() { Motor.cerrarCancion(); Nav.ir(Pantalla.Inicio) }
    BackHandler { salir() }

    val r = rep ?: return
    if (r.cancion.id != id) return

    // Datos en vivo (posición, niveles, espectro)
    var pos by remember { mutableLongStateOf(0L) }
    var arrastre by remember { mutableStateOf<Float?>(null) }
    val niveles = remember { mutableStateOf(FloatArray(Pistas.N)) }
    val barras = remember { mutableStateOf(FloatArray(BARRAS) { -90f }) }
    LaunchedEffect(r) { bucleVivo(r, { pos = it }, niveles, barras) }

    // ---- Como Moises: tempo, tonalidad y acordes; tono, velocidad, bucle A-B y metrónomo ----
    var analisis by remember(r) { mutableStateOf<Analisis?>(null) }
    var analizando by remember(r) { mutableStateOf(true) }
    var avanceAnalisis by remember(r) { mutableFloatStateOf(0f) }
    LaunchedEffect(r) {
        analisis = try {
            withContext(Dispatchers.IO) { Analizador.obtener(r.cancion) { avanceAnalisis = it } }
        } catch (e: Throwable) { android.util.Log.e("Analisis", "no se pudo analizar", e); null }
        analizando = false
        analisis?.let { r.pulsos = it.pulsos; r.primerFuerte = it.primerFuerte }
    }
    var tono by remember(r) { mutableIntStateOf(0) }
    var velocidad by remember(r) { mutableFloatStateOf(1f) }
    var metro by remember(r) { mutableStateOf(false) }
    var bucleA by remember(r) { mutableLongStateOf(-1L) }
    var bucleB by remember(r) { mutableLongStateOf(-1L) }
    var panel by remember(r) { mutableStateOf("") }
    LaunchedEffect(r, tono, velocidad) { r.fijarVelocidadTono(velocidad, tono) }
    LaunchedEffect(r, metro) { r.metronomo = metro }
    LaunchedEffect(r, bucleA, bucleB) { r.bucleA = bucleA; r.bucleB = bucleB }
    var pestana by rememberSaveable(id) { mutableIntStateOf(0) }
    val pestanas = listOf("🎛 Mezcla", "🎸 Acordes", "🎤 Letra", "📊 Frecuencias", "✨ MSEB", "💾 Guardar", "💿 MQA")

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp, end = 12.dp)) {
            TextButton(onClick = { salir() }) { Text("←", fontSize = 22.sp, color = Color.White) }
            Column(Modifier.weight(1f)) {
                Text(r.cancion.titulo, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                val a = analisis
                Text(
                    when {
                        a != null -> "${(a.bpm * velocidad).roundToInt()} BPM · ${Notas.tonalidad(a.tonica, a.mayor, tono)}"
                        analizando -> "Detectando tempo, tonalidad y acordes… ${(avanceAnalisis * 100).toInt()} %"
                        else -> ""
                    }, color = Turquesa, fontSize = 12.sp, maxLines = 1,
                )
            }
        }
        ScrollableTabRow(selectedTabIndex = pestana, containerColor = Fondo, contentColor = Color.White, edgePadding = 8.dp) {
            pestanas.forEachIndexed { i, t ->
                Tab(selected = pestana == i, onClick = { pestana = i }, text = {
                    Text(t, fontSize = 14.sp, fontWeight = if (pestana == i) FontWeight.Bold else FontWeight.Normal,
                        color = if (pestana == i) Color.White else TextoSuave)
                })
            }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Spacer(Modifier.height(10.dp))
            when (pestana) {
                0 -> {
                    FilterChip(
                        selected = mezcla.original,
                        onClick = { Motor.cambiarMezcla { it.copy(original = !it.original) } },
                        label = { Text(if (mezcla.original) "Escuchando la ORIGINAL" else "Comparar con la original") },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Turquesa, selectedLabelColor = Color.Black),
                    )
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (p in presets(r.cancion, mezcla.cantantes)) {
                            FilterChip(selected = false, onClick = { Motor.cambiarMezcla { m -> p.aplicar(m) } }, label = { Text(p.nombre) })
                        }
                    }
                    TarjetaIaMezcla(r.cancion)
                    Spacer(Modifier.height(8.dp))
                    Titulo("Instrumentos")
                    Text("Interruptor: encender / apagar · S: escuchar solo esa", color = TextoSuave, fontSize = 12.sp)
                    Spacer(Modifier.height(4.dp))
                    SeccionVoces(r.cancion, mezcla, tarea)
                    for (s in Pistas.ordenUi(r.cancion)) FilaPista(s, mezcla, niveles.value[s])
                }
                1 -> PanelAcordes(analisis, analizando, avanceAnalisis, pos, tono) { r.saltar(it) }
                2 -> {
                    val letra = remember(r.cancion.id, letraVersion) { Letras.leer(r.cancion.carpeta) }
                    PanelLetra(r, letra, tarea, pos)
                }
                3 -> {
                    Titulo("Frecuencias")
                    Text("Lo que suena ahora, de los graves (izquierda) a los agudos (derecha)", color = TextoSuave, fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    Espectro(barras.value, { mezcla.bandaSuena(it) })
                    EtiquetasFrecuencia()
                    Spacer(Modifier.height(6.dp))
                    for (b in 0 until Bandas.N) FilaBanda(b, mezcla)
                }
                4 -> {
                    SeccionMseb(mezcla)
                    Spacer(Modifier.height(12.dp))
                    val expM = exportando
                    if (expM != null) {
                        Text("Guardando la canción… ${(expM * 100).toInt()} %", color = TextoSuave)
                        LinearProgressIndicator(progress = { expM }, Modifier.fillMaxWidth(), color = Amarillo)
                    } else {
                        Button(
                            onClick = { Motor.guardarConMseb() }, modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Amarillo, contentColor = Color.Black),
                        ) { Text(if (mezcla.msebOn) "💾 Guardar canción con MSEB" else "💾 Guardar canción (MSEB apagado)", fontWeight = FontWeight.Bold) }
                        val formato = r.cancion.origen?.texto
                        Text(
                            (if (formato != null) "Mismo formato del original: $formato. " else "En el formato del archivo original (FLAC, M4A…). ") +
                                "Con las pistas, bandas y MSEB que estás escuchando. Se guarda en Música/IsolateMusicFrequencies",
                            color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                5 -> {
                    Titulo("Guardar")
                    Spacer(Modifier.height(6.dp))
                    val exp = exportando
                    if (exp != null) {
                        Text("Guardando… ${(exp * 100).toInt()} %", color = TextoSuave)
                        LinearProgressIndicator(progress = { exp }, Modifier.fillMaxWidth(), color = Turquesa)
                    } else {
                        var elegirFormato by remember { mutableStateOf(false) }
                        val guardarWav = rememberLauncherForActivityResult(CrearEnDescargas("audio/wav")) { d ->
                            if (d != null) Motor.exportarMezclaA(d, "wav")
                        }
                        val guardarFlac = rememberLauncherForActivityResult(CrearEnDescargas("audio/flac")) { d ->
                            if (d != null) Motor.exportarMezclaA(d, "flac")
                        }
                        Button(
                            onClick = { elegirFormato = !elegirFormato }, modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = Turquesa, contentColor = Color.Black),
                        ) { Text("Guardar lo que estoy escuchando…", fontWeight = FontWeight.SemiBold) }
                        if (elegirFormato) {
                            Text("¿En qué formato? Después eliges dónde guardarla.", color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                                OutlinedButton(onClick = { elegirFormato = false; guardarFlac.launch(Motor.nombreMezcla("flac")) }, modifier = Modifier.weight(1f)) {
                                    Text("FLAC 24 bits", color = Turquesa, fontWeight = FontWeight.SemiBold)
                                }
                                OutlinedButton(onClick = { elegirFormato = false; guardarWav.launch(Motor.nombreMezcla("wav")) }, modifier = Modifier.weight(1f)) {
                                    Text("WAV 16 bits", color = Color.White)
                                }
                            }
                            Text("FLAC: sin pérdida y pesa como la mitad. WAV: lo abre cualquier programa.", color = TextoSuave, fontSize = 12.sp)
                        }
                        Spacer(Modifier.height(6.dp))
                        OutlinedButton(onClick = { Motor.exportarPistas() }, modifier = Modifier.fillMaxWidth()) {
                            Text("Guardar las pistas por separado (WAV)")
                        }
                        Text("Las pistas por separado se guardan en Música/IsolateMusicFrequencies", color = TextoSuave, fontSize = 12.sp,
                            modifier = Modifier.padding(top = 4.dp))
                    }
                }
                else -> SeccionEspectros(id, exportando)
            }
            Spacer(Modifier.height(24.dp))
        }

        // ---- Reproductor fijo abajo (como Moises) ----
        Surface(color = Superficie, modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 8.dp)) {
                val mostrado = arrastre?.let { (it * r.frames).toLong() } ?: pos
                val a = analisis
                if (a != null && a.acordes.isNotEmpty()) {
                    val k = a.indiceEn(mostrado)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Notas.acorde(a.acordes[k].raiz, a.acordes[k].tipo, tono), color = Turquesa, fontSize = 22.sp, fontWeight = FontWeight.ExtraBold)
                        Spacer(Modifier.width(12.dp))
                        for (j in k + 1 until minOf(k + 5, a.acordes.size))
                            Text(Notas.acorde(a.acordes[j].raiz, a.acordes[j].tipo, tono) + "   ", color = TextoSuave, fontSize = 15.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(minSeg(mostrado / 44100.0), color = Color.White, fontSize = 12.sp)
                    Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                        Deslizador(
                            valor = arrastre ?: (pos.toFloat() / r.frames), rango = 0f..1f, color = Turquesa,
                            onCambio = { arrastre = it },
                            onFin = { arrastre?.let { r.saltar((it * r.frames).toLong()) }; arrastre = null },
                        )
                    }
                    Text(minSeg(r.frames / 44100.0), color = TextoSuave, fontSize = 12.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    ControlChico("Tono", if (tono > 0) "+$tono" else "$tono", tono != 0) { panel = if (panel == "tono") "" else "tono" }
                    ControlChico("Velocidad", "${(velocidad * 100).roundToInt()}%", velocidad != 1f) { panel = if (panel == "vel") "" else "vel" }
                    Box(
                        Modifier.size(58.dp).clip(CircleShape).background(Violeta)
                            .clickable { if (sonando) Motor.pausar() else Motor.reproducir() },
                        contentAlignment = Alignment.Center,
                    ) { Canvas(Modifier.size(58.dp)) { iconoPlay(sonando, Color.White) } }
                    ControlChico("Bucle", when { bucleB >= 0 -> "A·B"; bucleA >= 0 -> "A·?"; else -> "Off" }, bucleA >= 0) {
                        val p = r.posicion()
                        when {
                            bucleA < 0 -> bucleA = p
                            bucleB < 0 && p > bucleA + 22050 -> bucleB = p
                            else -> { bucleA = -1L; bucleB = -1L }
                        }
                    }
                    ControlChico("Metrónomo", if (metro) "On" else "Off", metro) { metro = !metro }
                }
                when (panel) {
                    "tono" -> Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                        OutlinedButton(onClick = { if (tono > -6) tono-- }) { Text("−", fontSize = 18.sp) }
                        Text("${if (tono > 0) "+" else ""}$tono semitonos", color = Color.White, modifier = Modifier.weight(1f), textAlign = TextAlign.Center)
                        OutlinedButton(onClick = { if (tono < 6) tono++ }) { Text("+", fontSize = 18.sp) }
                        TextButton(onClick = { tono = 0 }) { Text("0", color = Turquesa) }
                    }
                    "vel" -> Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        for (v in listOf(0.5f, 0.6f, 0.7f, 0.75f, 0.8f, 0.9f, 1f, 1.1f, 1.2f, 1.25f, 1.5f))
                            FilterChip(
                                selected = velocidad == v, onClick = { velocidad = v }, label = { Text("${(v * 100).roundToInt()}%") },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Turquesa, selectedLabelColor = Color.Black),
                            )
                    }
                }
                if (bucleA >= 0) Text(
                    if (bucleB < 0) "Bucle: A en ${minSeg(bucleA / 44100.0)}. Toca \"Bucle\" donde quieras el final (B)."
                    else "Repitiendo de ${minSeg(bucleA / 44100.0)} a ${minSeg(bucleB / 44100.0)}. Toca \"Bucle\" para quitarlo.",
                    color = TextoSuave, fontSize = 11.sp,
                )
            }
        }
    }
}

@Composable
private fun FilaPista(s: Int, m: Mezcla, nivel: Float) {
    val color = Color(Pistas.COLORES[s])
    val suena = m.pistaSuena(s)
    val nombre = Pistas.nombre(s, m.cantantes)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .background(if (suena) Superficie else Superficie.copy(alpha = 0.5f)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(42.dp).clip(CircleShape).background(color.copy(alpha = if (suena) 0.22f else 0.08f)),
            contentAlignment = Alignment.Center,
        ) { Text(Pistas.EMOJI[s], fontSize = 20.sp) }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    nombre, fontWeight = FontWeight.SemiBold, color = if (suena) Color.White else TextoSuave,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text("${(m.pistaVol[s] * 100).roundToInt()} %", color = TextoSuave, fontSize = 12.sp)
            }
            Spacer(Modifier.height(4.dp))
            Medidor(nivel, color, suena)
            Deslizador(
                valor = m.pistaVol[s], rango = 0f..1.5f, color = color, activo = suena, centro = null,
                onCambio = { v -> Motor.cambiarMezcla { it.copy(pistaVol = it.pistaVol.con(s, v)) } },
            )
        }
        Spacer(Modifier.width(6.dp))
        BotonSolo(m.pistaSolo[s], color) {
            Motor.cambiarMezcla { it.copy(pistaSolo = it.pistaSolo.con(s, !it.pistaSolo[s])) }
        }
        Spacer(Modifier.width(6.dp))
        Switch(
            checked = m.pistaOn[s],
            onCheckedChange = { v -> Motor.cambiarMezcla { it.copy(pistaOn = it.pistaOn.con(s, v)) } },
            colors = SwitchDefaults.colors(checkedTrackColor = color, checkedThumbColor = Color.White),
        )
    }
}

@Composable
private fun FilaBanda(b: Int, m: Mezcla) {
    val color = COLORES_BANDAS[b]
    val suena = m.bandaSuena(b)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp))
            .background(if (suena) Superficie else Superficie.copy(alpha = 0.5f)).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(if (suena) color else color.copy(alpha = 0.3f)))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(Bandas.NOMBRES[b], fontWeight = FontWeight.SemiBold, color = if (suena) Color.White else TextoSuave)
                    Text(Bandas.RANGOS[b], color = TextoSuave, fontSize = 12.sp)
                }
                val db = m.bandaDb[b]
                Text(if (db >= 0) "+%.0f dB".format(db) else "%.0f dB".format(db), color = TextoSuave, fontSize = 12.sp)
            }
            Deslizador(
                valor = m.bandaDb[b], rango = -24f..12f, color = color, activo = suena, centro = 0f,
                onCambio = { v ->
                    val redondo = (v * 2).roundToInt() / 2f
                    Motor.cambiarMezcla { it.copy(bandaDb = it.bandaDb.con(b, if (kotlin.math.abs(redondo) < 0.75f) 0f else redondo)) }
                },
            )
        }
        Spacer(Modifier.width(6.dp))
        BotonSolo(m.bandaSolo[b], color) {
            Motor.cambiarMezcla { it.copy(bandaSolo = it.bandaSolo.con(b, !it.bandaSolo[b])) }
        }
        Spacer(Modifier.width(6.dp))
        Switch(
            checked = m.bandaOn[b],
            onCheckedChange = { v -> Motor.cambiarMezcla { it.copy(bandaOn = it.bandaOn.con(b, v)) } },
            colors = SwitchDefaults.colors(checkedTrackColor = color, checkedThumbColor = Color.White),
        )
    }
}

@Composable
private fun EtiquetasFrecuencia() {
    BoxWithConstraints(Modifier.fillMaxWidth().height(16.dp)) {
        val w = maxWidth
        for ((f, t) in listOf(50.0 to "50", 100.0 to "100", 250.0 to "250", 500.0 to "500", 1000.0 to "1k",
            2000.0 to "2k", 5000.0 to "5k", 10000.0 to "10k")) {
            Text(
                t, color = TextoSuave, fontSize = 10.sp,
                modifier = Modifier.offset(x = w * frecAX(f) - 8.dp),
            )
        }
    }
}

/** Actualiza en cada cuadro la posición, los medidores y el espectro. */
private suspend fun bucleVivo(
    r: Reproductor,
    alPos: (Long) -> Unit,
    niveles: androidx.compose.runtime.MutableState<FloatArray>,
    barras: androidx.compose.runtime.MutableState<FloatArray>,
) {
    val n = Reproductor.ANALISIS
    val fft = FftReal(n)
    val ventana = FloatArray(n) { (0.5 - 0.5 * cos(2 * PI * it / n)).toFloat() }
    val x = FloatArray(n)
    val re = FloatArray(n / 2 + 1)
    val im = FloatArray(n / 2 + 1)
    val db = FloatArray(n / 2 + 1)
    val suave = FloatArray(BARRAS) { -90f }
    val binHz = 44100.0 / n
    var cuadro = 0
    while (true) {
        withFrameNanos { }
        alPos(r.posicion())
        cuadro++
        if (cuadro % 2 != 0) continue
        niveles.value = r.nivel.copyOf()
        if (!Motor.reproduciendo.value) {
            // En pausa el espectro cae suavemente.
            for (i in 0 until BARRAS) suave[i] = max(-90f, suave[i] - 3f)
            barras.value = suave.copyOf()
            continue
        }
        val p0 = r.anilloPos
        for (i in 0 until n) x[i] = r.anillo[(p0 + i) and (n - 1)] * ventana[i]
        fft.directa(x, 0, re, im)
        for (k in 0..n / 2) {
            val mag = sqrt(re[k] * re[k] + im[k] * im[k]) * 4f / n
            db[k] = if (mag < 1e-9f) -120f else 20f * log10(mag)
        }
        for (i in 0 until BARRAS) {
            val fa = 20.0 * Math.pow(1000.0, i.toDouble() / BARRAS)
            val fb = 20.0 * Math.pow(1000.0, (i + 1).toDouble() / BARRAS)
            val ka = (fa / binHz).toInt().coerceIn(0, n / 2)
            val kb = (fb / binHz).toInt().coerceIn(ka, n / 2)
            var v = -120f
            for (k in ka..kb) if (db[k] > v) v = db[k]
            suave[i] = if (v > suave[i]) v else max(v, suave[i] - 2.5f)
        }
        barras.value = suave.copyOf()
    }
}


// ----------------------------------------------------------------------
// Segunda voz
// ----------------------------------------------------------------------

@Composable
private fun SeccionVoces(c: Cancion, m: Mezcla, tarea: Tarea?) {
    if (c.vocesSeparadas) {
        Text("Separar la voz por:", color = TextoSuave, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = m.cantantes, onClick = { Motor.cambiarMezcla { it.copy(cantantes = true) } },
                label = { Text("Cantantes", maxLines = 1) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFFFF4D8D), selectedLabelColor = Color.Black),
            )
            FilterChip(
                selected = !m.cantantes,
                onClick = {
                    if (c.tieneCoros) Motor.cambiarMezcla { it.copy(cantantes = false) }
                    else if (tarea == null) Motor.separarCoros(c)
                },
                label = { Text("Principal y coros", maxLines = 1) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Color(0xFFFF4D8D), selectedLabelColor = Color.Black),
            )
        }
        if (tarea?.id == c.id && tarea.tipo == "coros") {
            Text("${tarea.texto} ${(tarea.progreso * 100).toInt()} % (tarda unos minutos; puedes seguir escuchando)",
                color = TextoSuave, fontSize = 12.sp)
            LinearProgressIndicator(progress = { tarea.progreso }, Modifier.fillMaxWidth(), color = Color(0xFFFF4D8D))
        } else {
            Text(
                if (m.cantantes) "Cantante 1 y 2: la app reconoce la voz de cada uno (para canciones a dúo)."
                else "Voz principal: la que va adelante · Segunda voz: coros y armonías.",
                color = TextoSuave, fontSize = 12.sp,
            )
        }
    } else if (tarea?.id == c.id && tarea.tipo == "voces") {
        Text("${tarea.texto} ${(tarea.progreso * 100).toInt()} %", color = TextoSuave, fontSize = 13.sp)
        LinearProgressIndicator(progress = { tarea.progreso }, Modifier.fillMaxWidth(), color = Color(0xFFFF4D8D))
    } else {
        OutlinedButton(onClick = { Motor.detectarVoces(c) }, modifier = Modifier.fillMaxWidth()) {
            Text("🎤  Separar las voces (reconocer a cada cantante)")
        }
    }
}

// ----------------------------------------------------------------------
// Letra sincronizada
// ----------------------------------------------------------------------

@Composable
private fun PanelLetra(r: Reproductor, letra: Letra?, tarea: Tarea?, pos: Long) {
    Card(colors = CardDefaults.cardColors(containerColor = Superficie), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("Letra", fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(6.dp))
            when {
                tarea?.id == r.cancion.id && tarea.tipo == "letra" -> {
                    Text("${tarea.texto} ${(tarea.progreso * 100).toInt()} %  (puedes seguir escuchando)",
                        color = TextoSuave, fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { tarea.progreso }, Modifier.fillMaxWidth(), color = Turquesa)
                    TextButton(onClick = { Motor.cancelarTareaActual() }) { Text("Cancelar", color = TextoSuave) }
                }
                letra == null || letra.lineas.isEmpty() -> {
                    Text(
                        if (letra == null) "La app puede escuchar la voz y escribir la letra, sincronizada con la música."
                        else "No se encontró letra cantada.",
                        color = TextoSuave, fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    OutlinedButton(onClick = { Motor.generarLetra(r.cancion) }, enabled = tarea == null) {
                        Text(if (letra == null) "Escribir la letra" else "Intentar otra vez")
                    }
                }
                else -> {
                    LetraSincronizada(r, letra, pos)
                    if (!letra.precisa && tarea == null && com.isolatemusic.frequencies.Equipo.letraPrecisa(Motor.app)) {
                        TextButton(onClick = { Motor.generarLetra(r.cancion, precisa = true) }) {
                            Text("✨ Mejorar la letra (más exacta, tarda unos 10 minutos)", color = Turquesa, fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LetraSincronizada(r: Reproductor, letra: Letra, pos: Long) {
    val s = pos / 44100.0
    val actual = letra.lineaEn(s)
    val estado = rememberLazyListState()
    LaunchedEffect(actual) {
        if (actual >= 0) estado.animateScrollToItem((actual - 1).coerceAtLeast(0))
    }
    LazyColumn(state = estado, modifier = Modifier.fillMaxWidth().height(190.dp)) {
        itemsIndexed(letra.lineas) { i, l ->
            val esActual = i == actual
            val texto = buildAnnotatedString {
                for ((k, p) in l.palabras.withIndex()) {
                    val cantada = esActual && p.t0 <= s
                    withStyle(SpanStyle(color = when {
                        cantada -> Turquesa
                        esActual -> Color.White
                        i < actual -> TextoSuave.copy(alpha = 0.6f)
                        else -> TextoSuave
                    })) { append(p.texto) }
                    if (k < l.palabras.size - 1) append(" ")
                }
            }
            Text(
                texto,
                fontSize = if (esActual) 20.sp else 16.sp,
                fontWeight = if (esActual) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                    .clickable { r.saltar((l.t0 * 44100).toLong()) }
                    .padding(vertical = 4.dp, horizontal = 2.dp),
            )
        }
    }
    Text("Toca una línea para ir a esa parte", color = TextoSuave, fontSize = 11.sp)
}


// ----------------------------------------------------------------------
// MSEB
// ----------------------------------------------------------------------

private val Amarillo = Color(0xFFFFD60A)

@Composable
private fun SeccionMseb(m: Mezcla) {
    val ia by Motor.msebIa.collectAsState()
    val valoresIa by Motor.msebIaValores.collectAsState()
    val ceros = List(MsebInfo.N) { 0f }
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0B0B0D)), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("MSEB", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                    Text("Afinación del sonido en 10 dimensiones", color = TextoSuave, fontSize = 12.sp)
                }
                Switch(
                    checked = m.msebOn, onCheckedChange = { v -> Motor.cambiarMezcla { it.copy(msebOn = v) } },
                    colors = SwitchDefaults.colors(checkedTrackColor = Amarillo, checkedThumbColor = Color.Black),
                )
            }
            Spacer(Modifier.height(8.dp))
            // Los modos de la IA
            val ocupada = ia?.startsWith("Analizando") == true
            @Composable
            fun BotonIa(texto: String, modo: com.isolatemusic.frequencies.audio.ModoIa, mod: Modifier) {
                val elegido = valoresIa?.modo == modo.nombre
                Button(
                    onClick = { Motor.ajustarMsebConIa(modo) }, enabled = !ocupada, modifier = mod,
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (elegido) Amarillo else Color(0xFF2A2A1A),
                        contentColor = if (elegido) Color.Black else Amarillo,
                    ),
                ) { Text(texto, fontWeight = FontWeight.Bold, maxLines = 1, fontSize = 13.sp) }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BotonIa("✨ IA equilibrada", com.isolatemusic.frequencies.audio.ModoIa.EQUILIBRADA, Modifier.weight(1f))
                BotonIa("🔊 IA bajos", com.isolatemusic.frequencies.audio.ModoIa.BAJOS, Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                BotonIa("🌿 IA natural", com.isolatemusic.frequencies.audio.ModoIa.NATURAL, Modifier.weight(1f))
                BotonIa("💥 Bajo MAX IA", com.isolatemusic.frequencies.audio.ModoIa.BAJO_MAX, Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
            // Comparar: todo en 0 ↔ lo último que hizo la IA
            val iaV = valoresIa
            val enCero = m.mseb == ceros && m.extra == com.isolatemusic.frequencies.audio.ExtraMseb()
            val enIa = iaV != null && m.mseb == iaV.valores && m.extra == iaV.extra
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { Motor.msebEnCero() }, enabled = !enCero,
                    modifier = Modifier.weight(1f),
                ) { Text("Todo en 0", color = if (enCero) TextoSuave else Color.White, maxLines = 1) }
                OutlinedButton(
                    onClick = { Motor.volverAMsebIa() }, enabled = iaV != null && !enIa,
                    modifier = Modifier.weight(1f),
                ) { Text("↩ Lo de la IA", color = if (iaV != null && !enIa) Amarillo else TextoSuave, maxLines = 1) }
            }
            Text(
                when {
                    enCero && iaV != null -> "Escuchando sin MSEB (todo en 0). Toca \"↩ Lo de la IA\" para comparar."
                    enIa -> "Escuchando lo que ajustó la IA (${iaV!!.modo}). Toca \"Todo en 0\" para comparar."
                    iaV != null -> "Ajuste a mano. \"↩ Lo de la IA\" vuelve a lo último que hizo la IA."
                    else -> ""
                },
                color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp),
            )
            if (m.extra.bajoMaxDb > 0f || m.extra.limpiar) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "💥 Bajo MAX: bajo +${m.extra.bajoMaxDb.roundToInt()} dB" +
                        (if (m.extra.limpiar) " · graves limpios en voces e instrumentos" else "") +
                        (if (m.extra.masterDb < -0.4f) " · volumen general ${"%.1f".format(m.extra.masterDb)} dB" else ""),
                    color = Amarillo, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                )
            }
            ia?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    if (it.startsWith("Analizando")) "La IA está escuchando la canción… (${it.substringAfter("(").substringBefore(")")})" else it,
                    color = Amarillo.copy(alpha = 0.85f), fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(6.dp))
            for (i in 0 until MsebInfo.N) FilaMseb(i, m.mseb[i], m.msebOn)
        }
    }
}

@Composable
private fun FilaMseb(i: Int, valor: Float, activo: Boolean) {
    fun poner(v: Float) {
        val r = (v.coerceIn(-100f, 100f)).roundToInt().toFloat()
        Motor.cambiarMezcla { it.copy(mseb = it.mseb.con(i, r)) }
    }
    val tenue = if (activo) 1f else 0.4f
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Text("${MsebInfo.TITULOS[i]}: ${valor.roundToInt()}", color = Color.White.copy(alpha = tenue), fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold, modifier = Modifier.fillMaxWidth(),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("−", color = Amarillo.copy(alpha = tenue), fontSize = 26.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(CircleShape).clickable { poner(valor - 5) }.padding(horizontal = 10.dp))
            Deslizador(
                valor = valor, rango = -100f..100f, color = Amarillo, activo = activo, centro = 0f,
                modifier = Modifier.weight(1f),
                onCambio = { poner(it) },
            )
            Text("+", color = Amarillo.copy(alpha = tenue), fontSize = 26.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.clip(CircleShape).clickable { poner(valor + 5) }.padding(horizontal = 10.dp))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp)) {
            Text(MsebInfo.IZQUIERDA[i], color = TextoSuave.copy(alpha = tenue), fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(MsebInfo.DERECHA[i], color = TextoSuave.copy(alpha = tenue), fontSize = 11.sp, modifier = Modifier.weight(1f),
                textAlign = androidx.compose.ui.text.style.TextAlign.End)
        }
    }
}


// ----------------------------------------------------------------------
// Espectro MQA vs sin MQA
// ----------------------------------------------------------------------

class CurvaEspectro(val nombre: String, val sr: Int, val f: DoubleArray, val db: DoubleArray)

private fun leerEspectros(c: Cancion) = leerEspectros(com.isolatemusic.frequencies.audio.Espectro.archivo(c.carpeta))

/** Lo guardado al desdoblar: el MQA original, la desdoblada y la desdoblada sin lo escondido (solo el renderizador). */
class DatosEspectros(val original: CurvaEspectro, val guardada: CurvaEspectro, val base: CurvaEspectro?, val esconde: Boolean?)

fun leerEspectros(archivo: java.io.File): DatosEspectros? = try {
    val j = org.json.JSONObject(archivo.readText())
    fun curva(o: org.json.JSONObject): CurvaEspectro {
        val f = o.getJSONArray("f"); val d = o.getJSONArray("db")
        return CurvaEspectro(o.getString("nombre"), o.getInt("sr"), DoubleArray(f.length()) { f.getDouble(it) }, DoubleArray(d.length()) { d.getDouble(it) })
    }
    val orig = curva(j.getJSONObject("original"))
    val m = j.optInt("mqa", 0)
    DatosEspectros(orig, curva(j.getJSONObject("guardada")), j.optJSONObject("base")?.let { curva(it) },
        if (j.has("esconde")) j.getBoolean("esconde") else if (m > 0) m > orig.sr else null)
} catch (_: Exception) { null }

@Composable
private fun SeccionEspectros(id: String, exportando: Float?) {
    // se vuelve a leer la canción al terminar de guardar (el origen y los espectros pueden ser nuevos)
    val c = remember(id, exportando) { Biblioteca.buscar(Motor.app, id) } ?: return
    val datos = remember(id, exportando) { if (exportando == null) leerEspectros(c) else null }
    val esMqa = c.origen?.esMqa == true
    // dónde quedó la desdoblada de esta canción (para "Descargar" y la prueba a ciegas)
    val rutaDesdoblada = remember(id, exportando) {
        try { java.io.File(c.carpeta, "mqa_desdoblada.txt").takeIf { it.exists() }?.readText()?.trim() } catch (_: Exception) { null }
            ?: c.origen?.takeIf { it.esMqa }?.let { o ->
                // desdobladas antes de guardar la ruta: buscar por el nombre con que se guardan
                val r = "Música/IsolateMusicFrequencies/${c.titulo} (MQA ${com.isolatemusic.frequencies.audio.Origen.khz(o.srGuardado)} kHz).flac"
                r.takeIf { Motor.uriDe(it) != null }
            }
    }
    val elegirDestino = rememberLauncherForActivityResult(CrearEnDescargas("audio/flac")) { dest ->
        if (dest != null && rutaDesdoblada != null) Motor.descargar(rutaDesdoblada, dest)
    }
    val colA = Amarillo
    val colB = Turquesa
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0B0B0D)), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("Espectro MQA vs sin MQA", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            if (!esMqa) {
                Text("Esta canción no es MQA (no tiene la señal MQA escondida en sus bits).", color = TextoSuave,
                    fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
                return@Column
            }
            val o = c.origen!!
            Text("MQA ${o.bits} bits / ${com.isolatemusic.frequencies.audio.Origen.khz(o.sr)} kHz · máster declarado: " +
                "${com.isolatemusic.frequencies.audio.Origen.khz(o.mqaOriginal)} kHz", color = TextoSuave, fontSize = 12.sp,
                modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.height(8.dp))
            if (exportando != null) {
                Text("Trabajando… ${(exportando * 100).toInt()} %", color = TextoSuave)
                LinearProgressIndicator(progress = { exportando }, Modifier.fillMaxWidth(), color = Turquesa)
            } else if (!o.escondeCalidad) {
                Text("Este MQA no esconde calidad: su máster es de ${com.isolatemusic.frequencies.audio.Origen.khz(o.mqaOriginal)} kHz " +
                    "y el archivo ya es de ${com.isolatemusic.frequencies.audio.Origen.khz(o.sr)} kHz. Desdoblarlo no agrega nada: " +
                    "solo lo haría mucho más pesado (unos 300 MB).", color = Color.White, fontSize = 13.sp)
                OutlinedButton(onClick = { Motor.desdoblarMqa(forzar = true) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
                    Text("Desdoblar igual → FLAC 24 bits / ${com.isolatemusic.frequencies.audio.Origen.khz(o.srGuardado)} kHz", color = TextoSuave)
                }
            } else {
                SelectorFrecuenciaMqa(o.sr % 44100 == 0)
                Spacer(Modifier.height(6.dp))
                Button(
                    onClick = { Motor.desdoblarMqa() }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = Turquesa, contentColor = Color.Black),
                ) { Text("🎚️ Desdoblar MQA → FLAC 24 bits / ${com.isolatemusic.frequencies.audio.Origen.khz(o.srGuardado)} kHz", fontWeight = FontWeight.Bold) }
                Text("Su máster es de ${com.isolatemusic.frequencies.audio.Origen.khz(o.mqaOriginal)} kHz: esconde calidad. " +
                    "Como un reproductor MQA (HiBy): decodificador y renderizador MQA, sin MSEB. " +
                    "Se guarda en Música/IsolateMusicFrequencies para oírla en cualquier aparato.",
                    color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
            if (datos == null) {
                Text("Al desdoblar aparecen aquí los dos espectros: el MQA original y el desdoblado.",
                    color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            } else GraficasDiferencia(datos)
            // Al final: descargar y prueba a ciegas
            if (rutaDesdoblada != null && exportando == null) {
                Spacer(Modifier.height(10.dp))
                Text("Desdoblada: ${rutaDesdoblada.substringAfterLast('/')}", color = Color.White, fontSize = 13.sp)
                TextButton(onClick = { elegirDestino.launch(rutaDesdoblada.substringAfterLast('/')) }, contentPadding = PaddingValues(0.dp)) {
                    Text("⬇️ Descargar (elige dónde)", color = Turquesa, fontSize = 13.sp)
                }
                val ua = remember(o.uri) { Uri.parse(o.uri) }
                val ub = remember(rutaDesdoblada) { Motor.uriDe(rutaDesdoblada) }
                if (ub != null) PruebaCiegas(ua, ub, c)
                else Text("No encuentro la desdoblada en Música (¿la borraste?). Desdóblala otra vez.", color = TextoSuave, fontSize = 12.sp)
            }
        }
    }
}

/**
 * Las dos gráficas de "solo lo que cambia": 1) desdoblada menos original, hasta el límite de la original;
 * 2) por encima de ese límite, desdoblada con lo escondido del MQA menos desdoblada sin lo escondido (solo el renderizador).
 */
@Composable
fun GraficasDiferencia(datos: DatosEspectros) {
    val a = datos.original; val b = datos.guardada; val base = datos.base
    Column {
            Text("Solo se muestra lo que cambia: la desdoblada (${b.nombre.substringAfter("(").substringBefore(")")}) " +
                "menos el MQA original (${a.nombre.substringAfter("(").substringBefore(")")}).",
                color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
            val lim = a.sr / 2.0
            // Diferencia por frecuencia (mismas bandas de sexto de octava en las dos)
            val fd = ArrayList<Double>(); val dd = ArrayList<Double>()
            for (i in b.f.indices) {
                if (b.f[i] > lim * 0.999) break
                val j = a.f.indices.firstOrNull { kotlin.math.abs(a.f[it] - b.f[i]) < 0.5 } ?: continue
                fd += b.f[i]; dd += b.db[i] - a.db[j]
            }
            val etiqueta = android.graphics.Paint().apply { color = 0xFF9A9AA5.toInt(); textSize = 26f; isAntiAlias = true }
            val verde = Color(0xFF3DDC84); val rojo = Color(0xFFFF4D6D); val gris = Color(0xFF6A6A75)
            fun pasoBonito(x: Double): Double = listOf(0.25, 0.5, 1.0, 2.0, 3.0, 5.0, 10.0, 20.0, 30.0).firstOrNull { it >= x } ?: (Math.ceil(x / 10) * 10)

            // 1) Diferencia hasta el límite de la original, con zoom automático
            val maxAbs = dd.maxOfOrNull { kotlin.math.abs(it) } ?: 0.0
            val esc = pasoBonito(maxOf(0.5, maxAbs * 1.15))
            // Lo igual no se dibuja: el eje empieza un poco antes de la primera banda que cambia (≥ 0,2 dB)
            val umbral = maxOf(0.2, maxAbs * 0.03)
            val primera = dd.indices.firstOrNull { kotlin.math.abs(dd[it]) >= umbral }
            val fIni = if (primera == null) 20.0 else maxOf(20.0, fd[primera] / 1.6)
            fun fmtF(f: Double) = if (f >= 1000) "%.1f kHz".format(f / 1000) else "%.0f Hz".format(f)
            Spacer(Modifier.height(10.dp))
            Text("1) Diferencia de ${fmtF(fIni)} a ${"%.2f".format(lim / 1000)} kHz (zoom ±${if (esc < 1) "%.2f".format(esc) else "%.0f".format(esc)} dB)",
                color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            if (fIni > 20.0) Text("De 20 Hz a ${fmtF(fIni)} las dos son iguales: no se dibuja.", color = TextoSuave, fontSize = 12.sp)
            LeyendaColores(
                "la desdoblada (con MQA) tiene MÁS sonido que la original en esas frecuencias",
                "la desdoblada tiene MENOS sonido (el filtro del MQA le baja esos agudos)",
                "casi igual; la línea de 0 dB = las dos suenan igual",
            )
            Canvas(Modifier.fillMaxWidth().height(200.dp).padding(top = 4.dp).background(Color(0xFF15151A))) {
                val w = size.width; val h = size.height
                fun x(f: Double) = (kotlin.math.ln(f / fIni) / kotlin.math.ln(lim / fIni) * w).toFloat()
                fun y(d: Double) = ((esc - d.coerceIn(-esc, esc)) / (2 * esc) * h).toFloat()
                val marcas = doubleArrayOf(50.0, 100.0, 200.0, 500.0, 1000.0, 2000.0, 5000.0, 10000.0, 15000.0, 20000.0)
                    .filter { it > fIni * 1.05 && it < lim * 0.97 }.let { m -> if (m.size > 6) m.filterIndexed { i, _ -> i % 2 == 0 } else m }
                for (f in marcas) {
                    drawLine(Color(0xFF2A2A33), androidx.compose.ui.geometry.Offset(x(f), 0f), androidx.compose.ui.geometry.Offset(x(f), h), 1.5f)
                    drawContext.canvas.nativeCanvas.drawText(if (f >= 1000) "${(f / 1000).toInt()}k" else "${f.toInt()}", x(f) + 4, h - 6, etiqueta)
                }
                for (v in doubleArrayOf(-esc, -esc / 2, esc / 2, esc)) {
                    drawLine(Color(0xFF22222A), androidx.compose.ui.geometry.Offset(0f, y(v)), androidx.compose.ui.geometry.Offset(w, y(v)), 1f)
                    drawContext.canvas.nativeCanvas.drawText("${if (v > 0) "+" else ""}${if (esc < 2) "%.2f".format(v) else "%.1f".format(v)} dB", 6f, y(v) + (if (v > 0) 26f else -6f), etiqueta)
                }
                drawLine(Color(0xFF8A8A95), androidx.compose.ui.geometry.Offset(0f, y(0.0)), androidx.compose.ui.geometry.Offset(w, y(0.0)), 2f)
                drawContext.canvas.nativeCanvas.drawText("0 dB = igual", w - 200f, y(0.0) - 8, etiqueta)
                // relleno: verde donde la desdoblada tiene más, rojo donde tiene menos; gris si es casi igual
                for (i in 0 until fd.size - 1) {
                    if (fd[i + 1] < fIni) continue
                    val x0 = x(maxOf(fd[i], fIni)); val x1 = x(fd[i + 1])
                    val m = (dd[i] + dd[i + 1]) / 2
                    val col = if (kotlin.math.abs(m) < esc * 0.05) gris else if (m > 0) verde else rojo
                    val p = androidx.compose.ui.graphics.Path().apply {
                        moveTo(x0, y(0.0)); lineTo(x0, y(dd[i])); lineTo(x1, y(dd[i + 1])); lineTo(x1, y(0.0)); close()
                    }
                    drawPath(p, col.copy(alpha = 0.35f))
                    drawLine(col, androidx.compose.ui.geometry.Offset(x0, y(dd[i])), androidx.compose.ui.geometry.Offset(x1, y(dd[i + 1])), 4f)
                }
            }

            // 2) Por encima del límite de la original: lo que agrega LO ESCONDIDO del MQA = desdoblada con el decodificador
            //    menos la misma canción desdoblada sin lo escondido (solo el renderizador MQA). Lo igual no se dibuja.
            val f2 = ArrayList<Double>(); val d2 = ArrayList<Double>()
            if (base != null) for (i in b.f.indices) {
                if (b.f[i] <= lim * 1.001) continue
                val j = base.f.indices.firstOrNull { kotlin.math.abs(base.f[it] - b.f[i]) < 0.5 } ?: continue
                f2 += b.f[i]; d2 += b.db[i] - base.db[j]
            }
            val max2 = d2.maxOfOrNull { kotlin.math.abs(it) } ?: 0.0
            val umbral2 = maxOf(0.5, max2 * 0.03)
            val ini2 = d2.indices.firstOrNull { kotlin.math.abs(d2[it]) >= umbral2 }
            val fin2 = d2.indices.lastOrNull { kotlin.math.abs(d2[it]) >= umbral2 }
            val fTope = b.sr / 2.0
            val limTxt = "${"%.2f".format(lim / 1000)} kHz"
            if (fTope > lim * 1.01) {
                Spacer(Modifier.height(10.dp))
                if (base != null && ini2 != null && fin2 != null && f2.size >= 2) {
                    val fA = maxOf(lim, f2[ini2] / 1.25); val fB = minOf(fTope, f2[fin2] * 1.25)
                    val esc2 = pasoBonito(maxOf(1.0, max2 * 1.15))
                    Text("2) Lo que agrega lo escondido del MQA: de ${if (fA <= lim * 1.0001) limTxt else fmtF(fA)} a ${fmtF(fB)} " +
                        "(zoom ±${"%.0f".format(esc2)} dB)", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("Desdoblada con lo escondido menos desdoblada sin lo escondido (solo el renderizador MQA). " +
                        "Fuera de ese rango las dos son iguales: no se dibuja.",
                        color = TextoSuave, fontSize = 12.sp)
                    LeyendaColores(
                        "lo escondido del MQA AGREGA sonido en esas frecuencias (información del máster)",
                        "lo escondido QUITA sonido ahí (corrige lo que el renderizador pone de más)",
                        "casi igual; 0 dB = igual que sin lo escondido",
                    )
                    Canvas(Modifier.fillMaxWidth().height(200.dp).padding(top = 4.dp).background(Color(0xFF15151A))) {
                        val w = size.width; val h = size.height
                        fun x(f: Double) = (kotlin.math.ln(f / fA) / kotlin.math.ln(fB / fA) * w).toFloat()
                        fun y(d: Double) = ((esc2 - d.coerceIn(-esc2, esc2)) / (2 * esc2) * h).toFloat()
                        for (f in doubleArrayOf(24000.0, 30000.0, 40000.0, 50000.0, 70000.0, 100000.0, 150000.0)) if (f > fA * 1.03 && f < fB * 0.97) {
                            drawLine(Color(0xFF2A2A33), androidx.compose.ui.geometry.Offset(x(f), 0f), androidx.compose.ui.geometry.Offset(x(f), h), 1.5f)
                            drawContext.canvas.nativeCanvas.drawText("${(f / 1000).toInt()}k", x(f) + 4, h - 6, etiqueta)
                        }
                        for (v in doubleArrayOf(-esc2, -esc2 / 2, esc2 / 2, esc2)) {
                            drawLine(Color(0xFF22222A), androidx.compose.ui.geometry.Offset(0f, y(v)), androidx.compose.ui.geometry.Offset(w, y(v)), 1f)
                            drawContext.canvas.nativeCanvas.drawText("${if (v > 0) "+" else ""}${"%.1f".format(v)} dB", 6f, y(v) + (if (v > 0) 26f else -6f), etiqueta)
                        }
                        drawLine(Color(0xFF8A8A95), androidx.compose.ui.geometry.Offset(0f, y(0.0)), androidx.compose.ui.geometry.Offset(w, y(0.0)), 2f)
                        drawContext.canvas.nativeCanvas.drawText("0 dB = sin lo escondido", w - 300f, y(0.0) - 8, etiqueta)
                        for (i in 0 until f2.size - 1) {
                            if (f2[i + 1] < fA || f2[i] > fB) continue
                            val x0 = x(maxOf(f2[i], fA)); val x1 = x(minOf(f2[i + 1], fB))
                            val m = (d2[i] + d2[i + 1]) / 2
                            val col = if (kotlin.math.abs(m) < esc2 * 0.05) gris else if (m > 0) verde else rojo
                            val p = androidx.compose.ui.graphics.Path().apply {
                                moveTo(x0, y(0.0)); lineTo(x0, y(d2[i])); lineTo(x1, y(d2[i + 1])); lineTo(x1, y(0.0)); close()
                            }
                            drawPath(p, col.copy(alpha = 0.35f))
                            drawLine(col, androidx.compose.ui.geometry.Offset(x0, y(d2[i])), androidx.compose.ui.geometry.Offset(x1, y(d2[i + 1])), 4f)
                        }
                    }
                } else if (base != null) {
                    Text("2) Por encima de $limTxt lo escondido del MQA no agrega nada: la desdoblada es igual que sin lo escondido " +
                        "(lo que hay ahí lo pone el filtro del renderizador MQA). No se dibuja.", color = TextoSuave, fontSize = 12.sp)
                } else if (datos.esconde == false) {
                    Text("2) Este MQA no esconde nada por encima de $limTxt (su máster no tiene más kHz que el archivo): " +
                        "lo que hay ahí lo pone el filtro del renderizador MQA, igual que sin MQA. No se dibuja.", color = TextoSuave, fontSize = 12.sp)
                } else {
                    Text("2) Para ver lo que agrega lo escondido por encima de $limTxt, desdobla otra vez esta canción con esta versión.",
                        color = TextoSuave, fontSize = 12.sp)
                }
            }
            // Resumen con números
            val masDif = dd.indices.maxByOrNull { kotlin.math.abs(dd[it]) }
            val iguales = dd.count { kotlin.math.abs(it) < 0.1 }
            val k2 = if (ini2 != null) d2.indices.maxByOrNull { kotlin.math.abs(d2[it]) } else null
            val texto = buildString {
                append("$iguales de ${dd.size} bandas quedan iguales (menos de 0,1 dB). ")
                if (masDif != null) append("La mayor diferencia es ${"%+.1f".format(dd[masDif])} dB en ${fmtF(fd[masDif])}. ")
                if (k2 != null) append("Por encima de $limTxt, lo escondido cambia hasta ${"%+.1f".format(d2[k2])} dB en ${fmtF(f2[k2])}.")
            }
            Text(texto, color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun TarjetaLoteMqa(l: Motor.LoteMqa) {
    var abierta by remember(l.resultados.size) { mutableStateOf(l.resultados.indexOfLast { it.ok }) }
    var verSaltadas by remember { mutableStateOf(false) }
    val saltadas = l.resultados.filter { it.saltada }
    val agrupar = saltadas.size > 3
    var porDescargar by remember { mutableStateOf<String?>(null) }
    val elegirDestino = rememberLauncherForActivityResult(CrearEnDescargas("audio/flac")) { dest ->
        val rt = porDescargar
        if (dest != null && rt != null) Motor.descargar(rt, dest)
    }
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0B0B0D)), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (!l.terminado) "Desdoblando MQA ${l.hecho + 1} de ${l.total}"
                    else if (l.resultados.any { it.ok }) "MQA desdobladas" else "MQA revisadas",
                    fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.weight(1f),
                )
                if (l.terminado) TextButton(onClick = { Motor.olvidarLoteMqa() }) { Text("Cerrar", color = TextoSuave) }
                else TextButton(onClick = { Motor.cancelarLoteMqa() }) { Text("Cancelar", color = Color(0xFFFF4D6D)) }
            }
            if (!l.terminado) {
                Text(l.actual, color = TextoSuave, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                LinearProgressIndicator(progress = { (l.hecho + l.progreso) / l.total }, Modifier.fillMaxWidth().padding(top = 6.dp), color = Turquesa)
            }
            for ((i, r) in l.resultados.withIndex()) {
                if (r.saltada && agrupar) continue
                Spacer(Modifier.height(8.dp))
                Text((if (r.ok) "✅ " else if (r.saltada) "⏭️ " else "⚠️ ") + r.titulo, color = Color.White, fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold, modifier = Modifier.clickable { abierta = if (abierta == i) -1 else i })
                Text(r.texto, color = TextoSuave, fontSize = 12.sp)
                if (r.saltada) BotonDesdoblarIgual(r, l.terminado)
                if (r.ok && abierta == i) {
                    val d = remember(r.espectros) { r.espectros?.let { leerEspectros(it) } }
                    if (d != null) GraficasDiferencia(d)
                } else if (r.ok) Text("Toca el nombre para ver lo que cambia", color = Turquesa, fontSize = 12.sp)
                val ruta = r.ruta
                if (r.ok && ruta != null && l.terminado) {
                    TextButton(onClick = { porDescargar = ruta; elegirDestino.launch(ruta.substringAfterLast('/')) },
                        contentPadding = PaddingValues(0.dp)) { Text("⬇️ Descargar (elige dónde)", color = Turquesa, fontSize = 13.sp) }
                    val a = r.uri
                    val b = remember(ruta) { Motor.uriDe(ruta) }
                    if (a != null && b != null) PruebaCiegas(a, b)
                }
            }
            if (agrupar) {
                Spacer(Modifier.height(8.dp))
                Text("⏭️ ${saltadas.size} saltadas: no esconden calidad (su máster no tiene más kHz que el archivo)",
                    color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.clickable { verSaltadas = !verSaltadas })
                Text(if (verSaltadas) "Toca para ocultarlas" else "Toca para verlas", color = Turquesa, fontSize = 12.sp)
                if (verSaltadas) {
                    for (r in saltadas.take(100)) {
                        Spacer(Modifier.height(6.dp))
                        Text(r.titulo, color = Color.White, fontSize = 13.sp)
                        Text(r.texto, color = TextoSuave, fontSize = 12.sp)
                        BotonDesdoblarIgual(r, l.terminado)
                    }
                    if (saltadas.size > 100) Text("… y ${saltadas.size - 100} más", color = TextoSuave, fontSize = 12.sp)
                }
            }
        }
    }
}

/** "Desdoblar igual": un MQA que no esconde calidad pero que se quiere desdoblado de todas formas. */
@Composable
private fun BotonDesdoblarIgual(r: Motor.ResMqa, terminado: Boolean) {
    val u = r.uri ?: return
    if (terminado) TextButton(onClick = { Motor.desdoblarArchivos(listOf(u), forzar = true) }, contentPadding = PaddingValues(0.dp)) {
        Text("Desdoblar igual", color = Turquesa, fontSize = 13.sp)
    }
}


/** "Prueba a ciegas" (ABX): A = original, B = desdoblada, X = una de las dos al azar; 10 rondas. */
@Composable
private fun PruebaCiegas(a: Uri, b: Uri, cancion: Cancion? = null) {
    var abierta by remember { mutableStateOf(false) }
    TextButton(onClick = { abierta = !abierta }, contentPadding = PaddingValues(0.dp)) {
        Text(if (abierta) "🎧 Cerrar la prueba a ciegas" else "🎧 Prueba a ciegas: ¿notas la diferencia?", color = Turquesa, fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold)
    }
    if (abierta) PanelPruebaCiegas(a, b, cancion)
}

private const val SEG_ABX = 15.0

@Composable
private fun PanelPruebaCiegas(a: Uri, b: Uri, cancion: Cancion?) {
    // Partes: -1 = la canción entera (archivos de verdad); si está separada, cada instrumento por su lado
    val partes = buildList {
        add(-1 to "Todo")
        if (cancion != null) { add(Pistas.BATERIA to "Batería"); add(Pistas.VOZ to "Voz"); add(Pistas.BAJO to "Bajo (control)") }
    }
    var parte by remember(a, b) { mutableStateOf(-1) }
    val duracion = remember(a) { com.isolatemusic.frequencies.audio.PreparadorAbx.duracion(Motor.app, a) }
    var inicio by remember(a, b) { mutableStateOf(maxOf(0.0, duracion / 3)) }
    var trozo by remember(a, b) { mutableStateOf<com.isolatemusic.frequencies.audio.TrozoAbx?>(null) }
    var error by remember(a, b) { mutableStateOf<String?>(null) }
    LaunchedEffect(a, b, inicio, parte) {
        trozo = null; error = null
        try {
            trozo = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                if (parte < 0 || cancion == null) com.isolatemusic.frequencies.audio.PreparadorAbx.preparar(Motor.app, a, b, inicio, SEG_ABX)
                else com.isolatemusic.frequencies.audio.PreparadorAbx.prepararPista(Motor.app, cancion, parte, a, inicio, SEG_ABX)
            }
        } catch (e: Throwable) { error = e.message ?: e.toString() }
    }
    val rep = remember(trozo) { trozo?.let { com.isolatemusic.frequencies.audio.ReproductorAbx(it) } }
    androidx.compose.runtime.DisposableEffect(rep) { onDispose { rep?.liberar() } }
    var ronda by remember(parte) { mutableStateOf(1) }
    var aciertos by remember(parte) { mutableStateOf(0) }
    var desdobladaEsA by remember { mutableStateOf(kotlin.random.Random.nextBoolean()) }
    var sonando by remember { mutableStateOf("") }
    var avance by remember { mutableStateOf(0f) }
    var ultimo by remember(parte) { mutableStateOf("") }
    val tabla = remember(a, b) { androidx.compose.runtime.mutableStateMapOf<String, Int>() }
    LaunchedEffect(rep) {
        while (rep != null) {
            avance = rep.posicion.toFloat() / maxOf(1, trozo?.frames ?: 1)
            if (rep.fuente < 0 && sonando.isNotEmpty()) sonando = ""
            kotlinx.coroutines.delay(100)
        }
    }
    var realce by remember(a, b) { mutableStateOf(1f) }
    val tocadas = remember(a, b) { androidx.compose.runtime.mutableStateListOf<Int>() }
    LaunchedEffect(rep, realce) { rep?.realce = realce }
    val nombreParte = partes.first { it.first == parte }.second + if (realce > 1f) " ×${realce.toInt()}" else ""
    Column(Modifier.fillMaxWidth().background(Color(0xFF15151A)).padding(12.dp)) {
        Text("Cómo se hace", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text("1. Escucha A y escucha B: son los mismos 15 segundos. Una es sin MQA y la otra con MQA, pero no te digo cuál.",
            color = TextoSuave, fontSize = 13.sp)
        Text("2. Averigua cuál es la desdoblada (con MQA) y tócala abajo. Son 10 rondas; en cada una se vuelven a sortear.",
            color = TextoSuave, fontSize = 13.sp)
        Text("Cada vez que tocas A o B empieza desde el principio del tramo. Mejor con audífonos.", color = TextoSuave, fontSize = 12.sp)
        if (partes.size > 1) {
            Text("¿Qué escuchar?", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            // Los que aún no has tocado titilan
            // temporizador propio: funciona aunque el teléfono tenga las animaciones apagadas
            var fase by remember { mutableStateOf(false) }
            LaunchedEffect(tocadas.size < partes.size) { while (tocadas.size < partes.size) { kotlinx.coroutines.delay(550); fase = !fase } }
            val brillo = if (fase) 0.85f else 0.1f
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                for ((id, nombre) in partes) {
                    val sel = id == parte
                    val pendiente = id !in tocadas
                    OutlinedButton(onClick = { rep?.fuente = -1; sonando = ""; parte = id; if (id !in tocadas) tocadas.add(id) },
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                        border = androidx.compose.foundation.BorderStroke(if (pendiente) 2.dp else 1.dp,
                            if (pendiente) Amarillo.copy(alpha = 0.4f + brillo * 0.6f) else if (sel) Turquesa else Color(0xFF3A3A44)),
                        colors = ButtonDefaults.outlinedButtonColors(containerColor = when {
                            sel -> Turquesa.copy(alpha = 0.18f)
                            pendiente -> Amarillo.copy(alpha = brillo * 0.35f)
                            else -> Color.Transparent
                        })) {
                        Text(nombre, color = if (sel) Turquesa else if (pendiente) Color.White else TextoSuave, fontSize = 11.sp,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                }
            }
            if (tocadas.size < partes.size) Text("Los que titilan aún no los has probado.", color = Amarillo, fontSize = 11.sp)
            Text(when (parte) {
                Pistas.BATERIA -> "Batería sola: los platillos tienen muchos agudos; ahí es donde más actúa el MQA."
                Pistas.VOZ -> "Voz sola: fíjate en las \"s\" y en el aire de la voz."
                Pistas.BAJO -> "Bajo solo: el MQA no toca los graves. Aquí lo normal es acertar como al azar (unas 5 de 10)."
                else -> "La canción entera: el MQA original contra la desdoblada de verdad (con lo escondido)."
            }, color = TextoSuave, fontSize = 12.sp)
            if (parte >= 0) Text("Con MQA = la misma pista pasada por el renderizador MQA real con el filtro del estudio. " +
                "Lo escondido por encima de 24 kHz no se puede repartir por instrumento: solo está en \"Todo\".",
                color = TextoSuave, fontSize = 11.sp)
        }
        // Realzar la diferencia (para aprender a oírla)
        Text("Realzar la diferencia: ${if (realce <= 1f) "×1 (la de verdad)" else "×${realce.toInt()} (exagerada)"}",
            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
            for (k in listOf(1f, 2f, 4f, 8f)) {
                val sel = realce == k
                OutlinedButton(onClick = { realce = k; ronda = 1; aciertos = 0; ultimo = "" }, modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 2.dp, vertical = 6.dp),
                    colors = ButtonDefaults.outlinedButtonColors(containerColor = if (sel) Color(0xFFFF4D6D).copy(alpha = 0.18f) else Color.Transparent)) {
                    Text("×${k.toInt()}", color = if (sel) Color(0xFFFF4D6D) else TextoSuave, fontSize = 13.sp)
                }
            }
        }
        Text(if (realce <= 1f) "×1 es el MQA tal cual. Sube el realce para exagerar lo que cambia el MQA y aprender a oírlo; " +
                "después vuelve a ×1 y repite la prueba."
            else "La versión con MQA lleva su diferencia multiplicada por ${realce.toInt()}: ya no es la de verdad, sirve para entrenar el oído.",
            color = TextoSuave, fontSize = 12.sp)
        val tz = trozo
        if (error != null) { Text("No se pudo preparar la prueba: $error", color = Color(0xFFFF4D6D), fontSize = 12.sp); return@Column }
        if (tz == null || rep == null) {
            Text("Preparando 15 segundos de \"$nombreParte\" desde ${minSeg(inicio)}…", color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp), color = Turquesa)
            return@Column
        }
        fun parar() { rep.fuente = -1; sonando = "" }
        fun tocar(cual: String) {
            if (sonando == cual) { parar(); return }
            rep.reiniciar()   // cada A o B empieza desde el inicio del tramo
            rep.fuente = when (cual) { "A" -> if (desdobladaEsA) 1 else 0; "B" -> if (desdobladaEsA) 0 else 1; else -> 2 }
            sonando = cual
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Tramo: ${minSeg(tz.inicioSeg)} a ${minSeg(tz.inicioSeg + tz.frames.toDouble() / tz.sr)}", color = TextoSuave,
                fontSize = 12.sp, modifier = Modifier.weight(1f))
            TextButton(onClick = { parar(); inicio = if (inicio + 40 < duracion) inicio + 20 else 0.0 }) {
                Text("Otros 15 s", color = Turquesa, fontSize = 12.sp)
            }
        }
        LinearProgressIndicator(progress = { avance }, Modifier.fillMaxWidth(), color = Turquesa)
        @Composable
        fun Boton(c: String, texto: String, color: Color) {
            OutlinedButton(onClick = { tocar(c) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                colors = ButtonDefaults.outlinedButtonColors(containerColor = if (sonando == c) color.copy(alpha = 0.2f) else Color.Transparent)) {
                Text((if (sonando == c) "⏸  " else "▶  ") + texto, color = if (sonando == c) color else Color.White, fontSize = 15.sp)
            }
        }
        if (ronda <= 10) {
            Text("$nombreParte · ronda $ronda de 10 · llevas $aciertos bien", color = Color.White, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            Boton("A", "Escuchar A", Amarillo)
            Boton("B", "Escuchar B", Turquesa)
            Text("Ronda $ronda de 10 · ¿Cuál es la desdoblada (con MQA)?", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(top = 10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                for ((c, texto) in listOf("A" to "Es A", "B" to "Es B")) Button(onClick = {
                    val bien = (c == "A") == desdobladaEsA
                    if (bien) aciertos++
                    val era = if (desdobladaEsA) "A" else "B"
                    val sigue = if (ronda < 10) " · Ahora ronda ${ronda + 1} de 10: escucha A y B otra vez (se volvieron a sortear)." else ""
                    ultimo = (if (bien) "✅ ¡Bien! La desdoblada era $era" else "❌ No: la desdoblada era $era") + sigue
                    parar(); rep.reiniciar(); avance = 0f
                    if (ronda == 10) tabla[nombreParte] = aciertos
                    ronda++; desdobladaEsA = kotlin.random.Random.nextBoolean()
                }, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Violeta)) { Text(texto, fontSize = 13.sp) }
            }
            if (ultimo.isNotEmpty()) Text(ultimo, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
        } else {
            Text("$nombreParte: $aciertos de 10", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
            Text(when {
                aciertos >= 9 -> "Sí reconoces la desdoblada: la diferencia es real para tu oído (adivinando, esto sale 1 de cada 100 veces)."
                aciertos == 8 -> "Probablemente la reconoces (adivinando, 8 de 10 sale 1 de cada 18 veces). Repite para confirmar."
                else -> "Con $aciertos de 10 no se puede decir que las distingas: adivinando al azar también sale algo así."
            }, color = TextoSuave, fontSize = 13.sp)
            TextButton(onClick = { parar(); ronda = 1; aciertos = 0; ultimo = ""; desdobladaEsA = kotlin.random.Random.nextBoolean() }) {
                Text("Repetir \"$nombreParte\"", color = Turquesa)
            }
        }
        if (tabla.isNotEmpty()) {
            Text("Resultados", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            for ((n, v) in tabla) Text("$n: $v de 10" + if (v >= 9) "  ✅ la distingues" else if (v == 8) "  · probablemente" else "  · como al azar",
                color = TextoSuave, fontSize = 13.sp)
        }
        // Fuera de la prueba: escuchar solo lo que cambia
        Spacer(Modifier.height(10.dp))
        Text("Para aprender qué buscar (no cuenta en la prueba):", color = TextoSuave, fontSize = 12.sp)
        Boton("D", "Escuchar lo que cambia el MQA (subido ${"%.0f".format(tz.subidaDb)} dB)", Color(0xFFFF4D6D))
    }
}
/** "Volver canción a tipo MQA": lo último de Inicio. */
@Composable
private fun SeccionSaborMqa() {
    val estado by Motor.saborMqa.collectAsState()
    var entrada by remember { mutableStateOf<Pair<Uri, String>?>(null) }
    val elegirDestino = rememberLauncherForActivityResult(CrearEnDescargas("audio/flac")) { dest ->
        val e = entrada
        if (dest != null && e != null) Motor.volverTipoMqa(e.first, dest, e.second)
    }
    val elegirCancion = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u ->
        if (u != null) {
            val t = Motor.tituloDe(u).substringBeforeLast('.')
            entrada = u to t
            elegirDestino.launch("$t (sabor MQA).flac")
        }
    }
    Card(colors = CardDefaults.cardColors(containerColor = Color(0xFF0B0B0D)), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp)) {
            Text("🎚️ Volver canción a tipo MQA", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { elegirCancion.launch(arrayOf("audio/flac", "audio/x-flac", "audio/*")) },
                enabled = estado?.terminado != false, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Turquesa, contentColor = Color.Black),
            ) { Text("Elegir canción y dónde guardarla", fontWeight = FontWeight.Bold) }
            estado?.let { s ->
                Text(s.texto, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                if (!s.terminado) LinearProgressIndicator(progress = { s.progreso }, Modifier.fillMaxWidth().padding(top = 4.dp), color = Turquesa)
            }
            Text("Le da a la canción el sabor del MQA (Master Quality Authenticated): pasa por el mismo filtro del renderizador " +
                "MQA que usan reproductores como HiBy, que suaviza un poco los agudos más altos y cambia cómo suenan los ataques. " +
                "No agrega información del máster: eso solo lo tienen los MQA que esconden calidad. Sale en FLAC 24 bits a " +
                "352,8 kHz (384 kHz si la canción es de 48 kHz) y la guardas donde quieras. Por ahora acepta FLAC de 44,1 o 48 kHz.",
                color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

/** Elegir a qué frecuencia se guarda el MQA desdoblado. */
@Composable
fun SelectorFrecuenciaMqa(familia441: Boolean = true) {
    var f by remember { mutableStateOf(com.isolatemusic.frequencies.audio.Desdoblador.factor) }
    val a = if (familia441) "176,4" else "192"; val b = if (familia441) "352,8" else "384"
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
        for ((valor, texto) in listOf(4 to "$a kHz\nmáximo para celular", 8 to "$b kHz\nmáximo para reproductor DAC")) {
            val elegido = f == valor
            OutlinedButton(
                onClick = { f = valor; Motor.fijarFactorMqa(valor) }, modifier = Modifier.weight(1f),
                colors = ButtonDefaults.outlinedButtonColors(containerColor = if (elegido) Turquesa.copy(alpha = 0.18f) else Color.Transparent),
            ) { Text(texto, color = if (elegido) Turquesa else TextoSuave, fontSize = 12.sp, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        }
    }
    Text(if (f == 8) "Ojo: Android no reproduce FLAC de más de 192 kHz (da \"MediaPlayer error\"). Úsalo en HiBy o en un DAC."
        else "Guarda todo lo que esconde un MQA de 96 kHz y se reproduce en cualquier Android.",
        color = TextoSuave, fontSize = 11.sp)
}
/** "Guardar como" que abre en la carpeta Descargas (y no en la última carpeta usada, p. ej. la de los MQA). */
class CrearEnDescargas(mime: String) : ActivityResultContracts.CreateDocument(mime) {
    override fun createIntent(context: android.content.Context, input: String): Intent =
        super.createIntent(context, input).putExtra(
            android.provider.DocumentsContract.EXTRA_INITIAL_URI,
            Uri.parse("content://com.android.externalstorage.documents/document/primary%3ADownload"),
        )
}
/** Qué significa cada color en las gráficas de diferencia. */
@Composable
private fun LeyendaColores(verde: String, rojo: String, gris: String) {
    Column(Modifier.padding(top = 4.dp, bottom = 2.dp)) {
        for ((col, nombre, texto) in listOf(
            Triple(Color(0xFF3DDC84), "Verde", verde), Triple(Color(0xFFFF4D6D), "Rojo", rojo), Triple(Color(0xFF6A6A75), "Gris", gris),
        )) Row(verticalAlignment = Alignment.Top, modifier = Modifier.padding(top = 2.dp)) {
            Box(Modifier.padding(top = 3.dp).size(12.dp).background(col))
            Text("  $nombre: $texto", color = TextoSuave, fontSize = 12.sp)
        }
    }
}

// ----------------------------------------------------------------------
// v2.0: controles tipo Moises, acordes, Sonido del celular y "Más"
// ----------------------------------------------------------------------

@Composable
private fun ControlChico(titulo: String, valor: String, activo: Boolean, onClick: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 6.dp, vertical = 4.dp),
    ) {
        Text(valor, color = if (activo) Turquesa else Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        Text(titulo, color = TextoSuave, fontSize = 11.sp)
    }
}

/** Acordes como en Moises: el que suena, los que siguen y los compases (toca uno para ir ahí). */
@Composable
private fun PanelAcordes(a: Analisis?, analizando: Boolean, avance: Float, pos: Long, tono: Int, saltar: (Long) -> Unit) {
    if (a == null) {
        Text(if (analizando) "Detectando los acordes… ${(avance * 100).toInt()} %" else "No se pudieron detectar los acordes de esta canción.",
            color = TextoSuave)
        if (analizando) LinearProgressIndicator(progress = { avance }, Modifier.fillMaxWidth().padding(top = 6.dp), color = Turquesa)
        return
    }
    if (a.acordes.isEmpty()) { Text("No se encontraron acordes.", color = TextoSuave); return }
    val k = a.indiceEn(pos)
    Card(colors = CardDefaults.cardColors(containerColor = Superficie2), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Ahora", color = TextoSuave, fontSize = 12.sp)
                Text(Notas.acorde(a.acordes[k].raiz, a.acordes[k].tipo, tono), color = Turquesa, fontSize = 52.sp, fontWeight = FontWeight.ExtraBold)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("Luego", color = TextoSuave, fontSize = 12.sp)
                for (j in k + 1 until minOf(k + 3, a.acordes.size))
                    Text(Notas.acorde(a.acordes[j].raiz, a.acordes[j].tipo, tono), color = Color.White, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Text("Tonalidad (IA): ${Notas.tonalidad(a.tonica, a.mayor, tono)} · ${(a.confianza * 100).roundToInt()} % segura · ${a.bpm.roundToInt()} BPM" +
        (if (tono != 0) " · transpuesto ${if (tono > 0) "+" else ""}$tono" else ""), color = Color.White, fontSize = 14.sp)
    Text("Detectados en tu celular con las pistas separadas (acordes mayores y menores). Al cambiar el tono, los acordes se transponen. " +
        "Toca un pulso para ir ahí.", color = TextoSuave, fontSize = 12.sp)
    Spacer(Modifier.height(10.dp))
    Titulo("Compases")
    val ps = a.pulsos
    if (ps.isEmpty()) return
    var actual = 0
    for (i in ps.indices) if (ps[i] <= pos) actual = i
    val inicio = a.primerFuerte % 4
    val compasActual = if (actual < inicio) 0 else (actual - inicio) / 4
    val desde = maxOf(0, compasActual - 2)
    val totalCompases = (ps.size - inicio + 3) / 4
    var ultimo = ""
    for (c in desde until minOf(totalCompases, desde + 12)) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("${c + 1}", color = TextoSuave, fontSize = 11.sp, modifier = Modifier.width(30.dp))
            for (q in 0 until 4) {
                val i = inicio + c * 4 + q
                val existe = i < ps.size
                val nombre = if (existe) a.acordes[a.indiceEn(ps[i])].let { Notas.acorde(it.raiz, it.tipo, tono) } else ""
                val mostrar = if (nombre != ultimo || q == 0) nombre else "·"
                if (existe) ultimo = nombre
                val activo = i == actual
                Box(
                    Modifier.weight(1f).padding(2.dp).clip(RoundedCornerShape(8.dp))
                        .background(if (activo) Turquesa else Superficie)
                        .clickable(enabled = existe) { saltar(ps[i]) }.padding(vertical = 9.dp),
                    contentAlignment = Alignment.Center,
                ) { Text(mostrar, color = if (activo) Color.Black else Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
            }
        }
    }
    Text("Compás ${compasActual + 1} de $totalCompases", color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
}

/** "Sonido del celular": MSEB o sabor MQA para TODO lo que suena en el teléfono. */
@Composable
fun PantallaSonido() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { SonidoGlobal.cargar(ctx) }
    val e by SonidoGlobal.estado.collectAsState()
    val pedirNotif = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Sonido del celular", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
        Spacer(Modifier.height(4.dp))
        Text("Aplica el MSEB o el sabor MQA a todo lo que suena en el teléfono: Spotify, YouTube, HiBy, TikTok, juegos… " +
            "Es una cosa o la otra. Sigue funcionando con la app cerrada (verás un aviso en las notificaciones para apagarlo).",
            color = TextoSuave, fontSize = 14.sp)
        Spacer(Modifier.height(12.dp))
        for ((m, titulo, texto) in listOf(
            Triple(SonidoGlobal.APAGADO, "Apagado", "El celular suena normal."),
            Triple(SonidoGlobal.MSEB, "✨ MSEB", "Tu ecualizador MSEB (temperatura, bajos, grosor, voz, sobretonos, aire…) en todo el sonido."),
            Triple(SonidoGlobal.MQA, "💿 Sabor MQA", "El filtro del renderizador MQA: suaviza un poco los agudos más altos, como suenan tus MQA."),
        )) {
            val sel = e.modo == m
            Card(
                colors = CardDefaults.cardColors(containerColor = if (sel) Violeta.copy(alpha = 0.35f) else Superficie),
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).clickable {
                    if (m != SonidoGlobal.APAGADO && Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) pedirNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
                    SonidoGlobal.fijarModo(ctx, m)
                },
            ) {
                Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(if (sel) "◉" else "○", color = if (sel) Turquesa else TextoSuave, fontSize = 24.sp)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(titulo, fontWeight = FontWeight.Bold, color = Color.White, fontSize = 17.sp)
                        Text(texto, color = TextoSuave, fontSize = 13.sp)
                    }
                }
            }
        }
        if (e.modo != SonidoGlobal.APAGADO) {
            Text(
                when (e.global) {
                    true -> "✅ Activo en todo el celular."
                    false -> "⚠️ Este celular no deja ecualizar la salida completa: se aplica en las apps que lo permiten " +
                        "(${e.sesiones} ahora). Spotify, YouTube Music, HiBy y Poweramp sí lo permiten."
                    null -> "Activando…"
                }, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp),
            )
        }
        Spacer(Modifier.height(10.dp))
        Titulo("Curva que se aplica")
        GraficaCurva(e.curva)
        if (e.modo == SonidoGlobal.MSEB) {
            Spacer(Modifier.height(8.dp))
            Titulo("MSEB para todo el celular")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                OutlinedButton(onClick = {
                    val m = Motor.mezcla.value.mseb
                    SonidoGlobal.fijarMseb(ctx, List(MsebInfo.N) { m[it] })
                }, modifier = Modifier.weight(1f)) { Text("Copiar de mi canción", fontSize = 13.sp) }
                OutlinedButton(onClick = { SonidoGlobal.fijarMseb(ctx, List(MsebInfo.N) { 0f }) }, modifier = Modifier.weight(1f)) {
                    Text("Todo en 0", fontSize = 13.sp)
                }
            }
            for (i in 0 until MsebInfo.N) {
                if (i == MsebInfo.IMPULSO) continue
                Text("${MsebInfo.TITULOS[i]}: ${e.mseb[i].roundToInt()}", color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                Deslizador(
                    valor = e.mseb[i], rango = -100f..100f, color = Turquesa, centro = 0f,
                    onCambio = { x -> SonidoGlobal.fijarMseb(ctx, e.mseb.toMutableList().also { it[i] = ((x / 5).roundToInt() * 5).toFloat() }) },
                )
            }
            Text("Aquí va la parte de ecualizador del MSEB. La respuesta de impulso y el de-esser necesitan la canción entera, " +
                "por eso solo están dentro de la app.", color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        if (e.modo == SonidoGlobal.MQA) {
            Text("Es la respuesta del filtro del renderizador MQA (el de casi todos tus MQA), medida en la librería MQA: plano hasta " +
                "unos 15 kHz y luego baja un poco, como tus MQA de 44,1 kHz. Lo que no se puede copiar con un ecualizador es cómo trata " +
                "los ataques; para eso está \"Volver canción a tipo MQA\" en el menú MQA.", color = TextoSuave, fontSize = 12.sp,
                modifier = Modifier.padding(top = 6.dp))
        }
        Text("Ojo: si escuchas en esta app con el MSEB encendido y aquí también, se aplica dos veces.", color = TextoSuave,
            fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun GraficaCurva(curva: List<Float>) {
    val etiqueta = remember { android.graphics.Paint().apply { color = 0xFF9A9AA5.toInt(); textSize = 26f; isAntiAlias = true } }
    Canvas(Modifier.fillMaxWidth().height(150.dp).padding(top = 4.dp).clip(RoundedCornerShape(12.dp)).background(Superficie)) {
        val w = size.width; val h = size.height
        val esc = 12f
        fun y(d: Float) = h / 2 - d.coerceIn(-esc, esc) / esc * (h / 2 - 10f)
        drawLine(Color(0xFF3A3E4C), androidx.compose.ui.geometry.Offset(0f, h / 2), androidx.compose.ui.geometry.Offset(w, h / 2), 2f)
        for (f in listOf(100.0, 1000.0, 10000.0)) {
            val x = frecAX(f) * w
            drawLine(Color(0xFF2A2A33), androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Offset(x, h), 1.5f)
            drawContext.canvas.nativeCanvas.drawText(if (f >= 1000) "${(f / 1000).toInt()}k" else "${f.toInt()}", x + 4, h - 6, etiqueta)
        }
        drawContext.canvas.nativeCanvas.drawText("+12 dB", 6f, 26f, etiqueta)
        drawContext.canvas.nativeCanvas.drawText("−12 dB", 6f, h - 8, etiqueta)
        val p = androidx.compose.ui.graphics.Path()
        curva.forEachIndexed { i, d ->
            val x = frecAX(SonidoGlobal.centros[i].toDouble()) * w
            if (i == 0) p.moveTo(x, y(d)) else p.lineTo(x, y(d))
        }
        drawPath(p, Turquesa, style = androidx.compose.ui.graphics.drawscope.Stroke(width = 5f))
    }
}

/** "Más": la app, las IA que corren en el celular y cómo se usa. */
@Composable
fun PantallaAcerca() {
    val ctx = LocalContext.current
    val version = remember { try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { "" } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Más", fontSize = 30.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
        Text("Isolate Music Frequencies $version", color = TextoSuave, fontSize = 14.sp)
        Spacer(Modifier.height(12.dp))
        Titulo("Tu equipo")
        val eq = remember { com.isolatemusic.frequencies.Equipo.resumen(ctx) }
        val ram = remember { com.isolatemusic.frequencies.Equipo.ramGb(ctx) }
        Card(colors = CardDefaults.cardColors(containerColor = Superficie), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
            Column(Modifier.padding(12.dp)) {
                Text(eq, color = Color.White, fontSize = 13.sp)
                Text(buildString {
                    append(if (ram >= 3.5) "✅ Separar, letra rápida y letra precisa." else if (ram >= 2.5) "✅ Separar y letra rápida (la letra precisa necesita 4 GB de RAM)."
                        else "⚠️ Con menos de 3 GB de RAM separar puede quedarse sin memoria o tardar mucho; lo demás funciona.")
                    append("\n")
                    append(if (com.isolatemusic.frequencies.Equipo.sonidoCompleto) "✅ Sonido del celular con 48 bandas."
                        else "✅ Sonido del celular con el ecualizador básico de Android 8 (menos bandas).")
                    append("\n✅ Desdoble MQA, sabor MQA, prueba a ciegas, acordes, tono, velocidad, bucle y metrónomo.")
                }, color = TextoSuave, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }
        Spacer(Modifier.height(12.dp))
        Titulo("Inteligencia artificial en tu celular")
        for ((n, d) in listOf(
            "HTDemucs 6 pistas (Meta)" to "Separa voz, batería, bajo, guitarra, piano y otros.",
            "WeSpeaker ResNet34" to "Reconoce la voz de cada cantante (Cantante 1 y 2).",
            "UVR MDX-Net Karaoke 2" to "Separa la voz principal de los coros.",
            "Whisper small" to "Letra sincronizada rápida.",
            "Whisper large-v3 turbo" to "\"Mejorar la letra\": casi perfecta.",
        )) {
            Card(colors = CardDefaults.cardColors(containerColor = Superficie), modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text(n, color = Color.White, fontWeight = FontWeight.SemiBold)
                    Text(d, color = TextoSuave, fontSize = 13.sp)
                }
            }
        }
        Text("Además, sin IA: tempo (BPM), pulsos, tonalidad y acordes se calculan con las pistas separadas; el desdoble y el " +
            "sabor MQA usan el decodificador y renderizador MQA reales. Todo sin internet.", color = TextoSuave, fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(12.dp))
        Titulo("Cómo practicar (como en Moises)")
        Text("• Abre una canción separada: abajo tienes Tono (transponer ±6 semitonos), Velocidad (50–150 % sin cambiar el tono), " +
            "Bucle A-B y Metrónomo sincronizado con la canción.\n" +
            "• Pestaña Acordes: el acorde que suena, los siguientes y los compases.\n" +
            "• Pestaña Mezcla: apaga o deja sola cada pista (karaoke, sin batería, solo bajo…).",
            color = Color.White, fontSize = 13.sp)
        Spacer(Modifier.height(24.dp))
    }
}

/** IA de mezcla: cuánto debe sonar la voz frente a los instrumentos y quién le tapa la presencia. */
@Composable
private fun TarjetaIaMezcla(c: Cancion) {
    var res by remember(c.id) { mutableStateOf<IaMezcla.Resultado?>(null) }
    var calculando by remember(c.id) { mutableStateOf(false) }
    var error by remember(c.id) { mutableStateOf<String?>(null) }
    val alcance = rememberCoroutineScope()
    Card(colors = CardDefaults.cardColors(containerColor = Superficie2), modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Column(Modifier.padding(14.dp)) {
            Text("🤖 IA de mezcla: la voz frente a los instrumentos", fontWeight = FontWeight.Bold, color = Color.White, fontSize = 16.sp)
            Text("Escucha las pistas separadas: mide qué tan fuerte queda la voz frente al resto y qué instrumentos le tapan la " +
                "presencia (1–4 kHz) mientras se canta, y te propone el balance con que suena más clara.", color = TextoSuave, fontSize = 12.sp)
            val r0 = res
            if (r0 == null) {
                Button(
                    onClick = {
                        calculando = true; error = null
                        alcance.launch {
                            try { res = withContext(Dispatchers.Default) { IaMezcla.calcular(c) } } catch (e: Exception) { error = e.message }
                            calculando = false
                        }
                    },
                    enabled = !calculando, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Violeta),
                ) { Text(if (calculando) "Escuchando la canción…" else "Calcular la mejor mezcla", fontWeight = FontWeight.SemiBold) }
                error?.let { Text(it, color = Color(0xFFFF4D6D), fontSize = 12.sp) }
            } else {
                Text(r0.texto, color = Color.White, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                    Button(
                        onClick = { Motor.cambiarMezcla { m -> m.copy(pistaVol = List(Pistas.N) { i -> IaMezcla.factor(r0, i).coerceIn(0f, 1.5f) }) } },
                        modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Turquesa, contentColor = Color.Black),
                    ) { Text("Aplicar", fontWeight = FontWeight.Bold) }
                    OutlinedButton(onClick = { Motor.cambiarMezcla { m -> m.copy(pistaVol = List(Pistas.N) { 1f }) } }, modifier = Modifier.weight(1f)) {
                        Text("Todo al 100 %")
                    }
                }
            }
        }
    }
}
