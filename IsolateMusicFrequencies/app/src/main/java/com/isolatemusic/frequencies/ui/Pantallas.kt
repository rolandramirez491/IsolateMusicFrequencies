package com.isolatemusic.frequencies.ui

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
    LaunchedEffect(mensaje) {
        val m = mensaje ?: return@LaunchedEffect
        Motor.avisar(null)
        snack.showSnackbar(m)
    }
    Scaffold(snackbarHost = { SnackbarHost(snack) }, containerColor = Fondo) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (val p = pantalla) {
                Pantalla.Inicio -> PantallaInicio()
                Pantalla.Procesando -> PantallaProcesando()
                is Pantalla.Mezclador -> PantallaMezclador(p.id)
            }
        }
    }
}

// ----------------------------------------------------------------------
// Inicio
// ----------------------------------------------------------------------

@Composable
fun PantallaInicio() {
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
    LaunchedEffect(tienePermiso) { if (tienePermiso && musica == null) Motor.cargarMusicaTelefono() }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column {
                Text("Isolate Music Frequencies", fontSize = 26.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                Spacer(Modifier.height(4.dp))
                Text(
                    "Desarma cualquier canción: voz, batería, bajo, guitarra, piano y demás instrumentos, " +
                        "y cada rango de frecuencias, desde los sub-graves hasta el brillo. Todo dentro de tu teléfono, sin internet.",
                    color = TextoSuave, fontSize = 14.sp,
                )
            }
        }
        trabajo?.let { t ->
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
        item {
            Button(
                onClick = { elegir.launch(arrayOf("audio/*")) },
                modifier = Modifier.fillMaxWidth().height(58.dp),
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Violeta),
            ) { Text("🎵  Elegir canción para separar", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
        }
        if (canciones.isNotEmpty()) {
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
                            Text(
                                "${minSeg(c.segundos)} · ${DateFormat.getDateInstance(DateFormat.SHORT).format(Date(c.fecha))}",
                                color = TextoSuave, fontSize = 13.sp,
                            )
                        }
                        TextButton(onClick = { borrar = c }) { Text("🗑", fontSize = 18.sp) }
                    }
                }
            }
        }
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

private class Preset(val nombre: String, val aplicar: () -> Mezcla)

private fun soloPista(p: Int) = Mezcla(pistaSolo = List(Pistas.N) { it == p })
private fun sinPistas(vararg p: Int) = Mezcla(pistaOn = List(Pistas.N) { it !in p })

private val PRESETS = listOf(
    Preset("Todo") { Mezcla() },
    Preset("Karaoke (sin voz)") { sinPistas(Pistas.VOZ) },
    Preset("Solo voz") { soloPista(Pistas.VOZ) },
    Preset("Sin batería") { sinPistas(Pistas.BATERIA) },
    Preset("Sin bajo ni sub-graves") {
        sinPistas(Pistas.BAJO).copy(bandaOn = List(Bandas.N) { it != 0 })
    },
    Preset("Solo batería") { soloPista(Pistas.BATERIA) },
    Preset("Solo bajo") { soloPista(Pistas.BAJO) },
    Preset("Solo guitarra") { soloPista(Pistas.GUITARRA) },
    Preset("Solo piano") { soloPista(Pistas.PIANO) },
    Preset("Solo sub-graves") { Mezcla(bandaSolo = List(Bandas.N) { it == 0 }) },
)

private fun <T> List<T>.con(i: Int, v: T): List<T> = mapIndexed { j, x -> if (j == i) v else x }

private const val BARRAS = 96

@Composable
fun PantallaMezclador(id: String) {
    val rep by Motor.reproductor.collectAsState()
    val mezcla by Motor.mezcla.collectAsState()
    val sonando by Motor.reproduciendo.collectAsState()
    val exportando by Motor.exportando.collectAsState()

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

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            TextButton(onClick = { salir() }) { Text("←", fontSize = 22.sp, color = Color.White) }
            Text(
                r.cancion.titulo, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
            )
        }

        // --- Reproductor ---
        Card(colors = CardDefaults.cardColors(containerColor = Superficie), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(62.dp).clip(CircleShape).background(Violeta)
                            .clickable { if (sonando) Motor.pausar() else Motor.reproducir() },
                        contentAlignment = Alignment.Center,
                    ) { Canvas(Modifier.size(62.dp)) { iconoPlay(sonando, Color.White) } }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        val mostrado = arrastre?.let { (it * r.frames).toLong() } ?: pos
                        Text(
                            "${minSeg(mostrado / 44100.0)} / ${minSeg(r.frames / 44100.0)}",
                            color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                        )
                        Deslizador(
                            valor = arrastre ?: (pos.toFloat() / r.frames), rango = 0f..1f, color = Turquesa,
                            onCambio = { arrastre = it },
                            onFin = { arrastre?.let { r.saltar((it * r.frames).toLong()) }; arrastre = null },
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = mezcla.original,
                        onClick = { Motor.cambiarMezcla { it.copy(original = !it.original) } },
                        label = { Text(if (mezcla.original) "Escuchando la ORIGINAL" else "Comparar con la original") },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Turquesa, selectedLabelColor = Color.Black),
                    )
                }
            }
        }

        // --- Atajos ---
        Spacer(Modifier.height(10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (p in PRESETS) {
                FilterChip(
                    selected = false,
                    onClick = { Motor.cambiarMezcla { p.aplicar() } },
                    label = { Text(p.nombre) },
                )
            }
        }

        // --- Instrumentos ---
        Spacer(Modifier.height(8.dp))
        Titulo("Instrumentos")
        Text("Interruptor: encender / apagar · S: escuchar solo esa", color = TextoSuave, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        for (s in Pistas.ORDEN_UI) {
            FilaPista(s, mezcla, niveles.value[s])
        }

        // --- Frecuencias ---
        Spacer(Modifier.height(12.dp))
        Titulo("Frecuencias")
        Text("Lo que suena ahora, de los graves (izquierda) a los agudos (derecha)", color = TextoSuave, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        Espectro(barras.value, { mezcla.bandaSuena(it) })
        EtiquetasFrecuencia()
        Spacer(Modifier.height(6.dp))
        for (b in 0 until Bandas.N) FilaBanda(b, mezcla)

        // --- Exportar ---
        Spacer(Modifier.height(12.dp))
        Titulo("Guardar")
        Spacer(Modifier.height(6.dp))
        val exp = exportando
        if (exp != null) {
            Text("Guardando… ${(exp * 100).toInt()} %", color = TextoSuave)
            LinearProgressIndicator(progress = { exp }, Modifier.fillMaxWidth(), color = Turquesa)
        } else {
            Button(
                onClick = { Motor.exportarMezcla() }, modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.buttonColors(containerColor = Turquesa, contentColor = Color.Black),
            ) { Text("Guardar lo que estoy escuchando (WAV)", fontWeight = FontWeight.SemiBold) }
            Spacer(Modifier.height(6.dp))
            OutlinedButton(onClick = { Motor.exportarPistas() }, modifier = Modifier.fillMaxWidth()) {
                Text("Guardar las 6 pistas por separado (WAV)")
            }
            Text("Se guardan en Música/IsolateMusicFrequencies", color = TextoSuave, fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp))
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun FilaPista(s: Int, m: Mezcla, nivel: Float) {
    val color = Color(Pistas.COLORES[s])
    val suena = m.pistaSuena(s)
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
                    Pistas.NOMBRES[s], fontWeight = FontWeight.SemiBold, color = if (suena) Color.White else TextoSuave,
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
