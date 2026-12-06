package com.isolatemusic.frequencies

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.core.content.IntentCompat
import com.isolatemusic.frequencies.ui.AppRaiz
import com.isolatemusic.frequencies.ui.Nav
import com.isolatemusic.frequencies.ui.Pantalla
import com.isolatemusic.frequencies.ui.Tema

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Motor.iniciar(this)
        if (savedInstanceState == null) manejar(intent)
        setContent { Tema { AppRaiz() } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        manejar(intent)
    }

    private fun manejar(i: Intent?) {
        if (i == null) return
        // Opciones para pruebas por adb
        i.getIntExtra("hilos", 0).let { if (it > 0) Motor.hilosModelo = it }
        // adb: --es letra <id> vuelve a escribir la letra de esa canción
        i.getStringExtra("letra")?.let { id ->
            Biblioteca.buscar(this, id)?.let { c -> Motor.abrir(c); Nav.ir(Pantalla.Mezclador(c.id)); Motor.generarLetra(c) }
        }
        i.getStringExtra("abrir")?.let { id ->
            Biblioteca.buscar(this, id)?.let { c -> Motor.abrir(c); Nav.ir(Pantalla.Mezclador(c.id)) }
        }
        // adb: --es guardar <id> abre la canción y la guarda con MSEB en su formato original
        i.getStringExtra("guardar")?.let { id ->
            Biblioteca.buscar(this, id)?.let { c -> Motor.abrir(c); Nav.ir(Pantalla.Mezclador(c.id)); Motor.guardarConMseb() }
        }
        // adb: --es desdoblar <id> abre la canción y desdobla su MQA a FLAC 24 bits / 352,8 kHz
        i.getStringExtra("desdoblar")?.let { id ->
            Biblioteca.buscar(this, id)?.let { c -> Motor.abrir(c); Nav.ir(Pantalla.Mezclador(c.id)); Motor.desdoblarMqa() }
        }
        // adb: --es mqa "<uri1>|<uri2>" desdobla esos MQA sin separarlos
        i.getStringExtra("mqa")?.let { s -> Motor.desdoblarArchivos(s.split("|").filter { it.isNotBlank() }.map { Uri.parse(it) }) }
        val uri: Uri? = when (i.action) {
            Intent.ACTION_VIEW -> i.data
            Intent.ACTION_SEND -> IntentCompat.getParcelableExtra(i, Intent.EXTRA_STREAM, Uri::class.java)
            else -> null
        }
        if (uri != null) {
            Motor.separar(uri, i.getStringExtra("titulo") ?: Motor.nombreDe(uri))
            Nav.ir(Pantalla.Procesando)
        }
    }
}
