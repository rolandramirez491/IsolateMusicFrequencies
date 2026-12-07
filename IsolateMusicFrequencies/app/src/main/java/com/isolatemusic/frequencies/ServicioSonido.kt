package com.isolatemusic.frequencies

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.isolatemusic.frequencies.audio.SonidoGlobal

/** Mantiene vivo el MSEB / sabor MQA de todo el celular (aunque se cierre la app) y escucha las apps de música. */
class ServicioSonido : Service() {
    companion object {
        private const val CANAL = "sonido_celular"
        private const val ID = 7
        private const val APAGAR = "apagar"
    }

    private val receptor = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val s = i.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, -1)
            when (i.action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> SonidoGlobal.abrirSesion(s)
                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> SonidoGlobal.cerrarSesion(s)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        SonidoGlobal.cargar(this)
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CANAL, "Sonido del celular", NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, ID, notificacion(),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0)
        val f = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        ContextCompat.registerReceiver(this, receptor, f, ContextCompat.RECEIVER_EXPORTED)
        SonidoGlobal.encender()
    }

    private fun notificacion(): Notification {
        val abrir = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val apagar = PendingIntent.getService(this, 1, Intent(this, ServicioSonido::class.java).setAction(APAGAR), PendingIntent.FLAG_IMMUTABLE)
        val modo = when (SonidoGlobal.estado.value.modo) { SonidoGlobal.MSEB -> "MSEB"; SonidoGlobal.MQA -> "sabor MQA"; else -> "" }
        return NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("Sonido del celular: $modo")
            .setContentText("Se aplica a todo lo que suena en el teléfono")
            .setContentIntent(abrir)
            .addAction(0, "Apagar", apagar)
            .setOngoing(true).setSilent(true)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == APAGAR) {
            SonidoGlobal.fijarModo(this, SonidoGlobal.APAGADO)
            stopSelf()
            return START_NOT_STICKY
        }
        getSystemService(NotificationManager::class.java).notify(ID, notificacion())
        SonidoGlobal.encender()
        return START_STICKY
    }

    override fun onDestroy() {
        try { unregisterReceiver(receptor) } catch (_: Exception) {}
        SonidoGlobal.apagarTodo()
        super.onDestroy()
    }
}
