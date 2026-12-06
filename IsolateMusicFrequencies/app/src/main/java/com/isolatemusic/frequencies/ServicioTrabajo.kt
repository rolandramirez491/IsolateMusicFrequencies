package com.isolatemusic.frequencies

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Mantiene viva la app mientras separa una canción (puede tardar minutos) o mientras suena,
 * aunque se apague la pantalla. Muestra el avance en la notificación.
 */
class ServicioTrabajo : Service() {
    companion object {
        private const val CANAL = "trabajo"
        private const val ID = 1

        fun asegurar(ctx: Context) {
            try {
                ContextCompat.startForegroundService(ctx, Intent(ctx, ServicioTrabajo::class.java))
            } catch (_: Exception) {
            }
        }
    }

    private var wake: PowerManager.WakeLock? = null
    private var observador: Job? = null
    private var tipoActual = -1

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        crearCanal()
        actualizar(Motor.trabajo.value, Motor.tarea.value, Motor.reproduciendo.value, Motor.reproductor.value?.cancion?.titulo, Motor.loteMqa.value)
        if (observador == null) {
            observador = Motor.alcance.launch(Dispatchers.Main) {
                combine(Motor.trabajo, Motor.tarea, Motor.reproduciendo, Motor.reproductor, Motor.loteMqa) { t, ta, r, rep, l ->
                    actualizar(t, ta, r, rep?.cancion?.titulo, l)
                }.collect { }
            }
        }
        return START_NOT_STICKY
    }

    private fun actualizar(t: Trabajo?, tarea: Tarea?, sonando: Boolean, tituloSonando: String?, lote: Motor.LoteMqa? = null) {
        val mqa = lote != null && !lote.terminado
        val procesando = t?.activo == true || tarea != null || mqa
        if (!procesando && !sonando) {
            // Android exige startForeground() aunque no haya nada que hacer: si no, cierra la app
            if (tipoActual == -1) try {
                ServiceCompat.startForeground(this, ID, notificacion(t, tarea, false, false, null, null),
                    if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            } catch (_: Exception) {}
            soltarWake()
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }
        var tipo = 0
        if (procesando) tipo = tipo or if (Build.VERSION.SDK_INT >= 35)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        if (sonando) tipo = tipo or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK

        val n = notificacion(t, tarea, procesando, sonando, tituloSonando, if (mqa) lote else null)
        if (tipo != tipoActual) {
            try {
                ServiceCompat.startForeground(this, ID, n, tipo)
                tipoActual = tipo
            } catch (_: Exception) {
                getSystemService(NotificationManager::class.java).notify(ID, n)
            }
        } else {
            getSystemService(NotificationManager::class.java).notify(ID, n)
        }
        if (procesando) tomarWake() else soltarWake()
    }

    private fun notificacion(t: Trabajo?, tarea: Tarea?, procesando: Boolean, sonando: Boolean, tituloSonando: String?, lote: Motor.LoteMqa?): Notification {
        val abrir = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val b = NotificationCompat.Builder(this, CANAL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentIntent(abrir)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
        if (lote != null && t?.activo != true && tarea == null) {
            val p = (lote.hecho + lote.progreso) / lote.total
            b.setContentTitle("Desdoblando MQA ${lote.hecho + 1} de ${lote.total}")
                .setContentText("${lote.actual} · ${(lote.progreso * 100).toInt()} %")
                .setProgress(1000, (p * 1000).toInt(), false)
        } else if (procesando && t?.activo != true && tarea != null) {
            b.setContentTitle(tarea.texto)
                .setContentText("${(tarea.progreso * 100).toInt()} %")
                .setProgress(1000, (tarea.progreso * 1000).toInt(), false)
        } else if (procesando && t != null) {
            val pct = (t.progreso * 100).toInt()
            val resta = t.restanteMs?.let { " · faltan ${formatoTiempo(it)}" } ?: ""
            b.setContentTitle("Separando: ${t.titulo}")
                .setContentText("${t.etapa} $pct %$resta")
                .setProgress(1000, (t.progreso * 1000).toInt(), false)
        } else if (sonando) {
            b.setContentTitle("Reproduciendo")
                .setContentText(tituloSonando ?: "")
        }
        return b.build()
    }

    private fun crearCanal() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CANAL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CANAL, "Separación y reproducción", NotificationManager.IMPORTANCE_LOW)
            )
        }
    }

    private fun tomarWake() {
        if (wake?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "isolate:separar").also { it.acquire(6 * 60 * 60 * 1000L) }
    }

    private fun soltarWake() {
        wake?.let { if (it.isHeld) it.release() }
        wake = null
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        soltarWake()
        stopSelf()
    }

    override fun onDestroy() {
        observador?.cancel()
        observador = null
        soltarWake()
        super.onDestroy()
    }
}

fun formatoTiempo(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    return if (s >= 60) "${s / 60} min ${s % 60} s" else "$s s"
}
