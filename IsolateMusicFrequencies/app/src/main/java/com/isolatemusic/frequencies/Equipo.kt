package com.isolatemusic.frequencies

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File

/**
 * Qué puede hacer este equipo (celular o reproductor como el FiiO JM21 o el HiBy R5): procesador, RAM y Android.
 * Whisper se compiló dos veces: ARMv8.2 con producto punto/fp16 (Snapdragon 845 en adelante) y ARMv8.0 genérico
 * (Snapdragon 680 del JM21, 425 del HiBy R5 Gen 1…); se carga la que el procesador soporta.
 */
object Equipo {
    private val features: List<String> by lazy {
        try {
            File("/proc/cpuinfo").readLines().firstOrNull { it.startsWith("Features") }
                ?.substringAfter(":")?.trim()?.split(Regex("\\s+")) ?: emptyList()
        } catch (_: Exception) { emptyList() }
    }

    /** El procesador tiene las instrucciones ARMv8.2 (producto punto y media precisión). */
    val armv82: Boolean get() = "asimddp" in features && "asimdhp" in features

    fun ramGb(ctx: Context): Double {
        val mi = ActivityManager.MemoryInfo()
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).getMemoryInfo(mi)
        return mi.totalMem / 1073741824.0
    }

    /** La letra precisa (large-v3 turbo, ~1 GB en memoria) solo con 4 GB de RAM o más. */
    fun letraPrecisa(ctx: Context) = ramGb(ctx) >= 3.5 && tieneModelo(ctx, "ggml-large-v3-turbo-q5_0.bin")

    /** Con menos de 2,5 GB (HiBy R5 Gen 1) la letra no se escribe sola al separar: se pide con el botón. */
    fun letraAutomatica(ctx: Context) = ramGb(ctx) >= 2.5

    private fun tieneModelo(ctx: Context, n: String) = try { ctx.assets.openFd(n).close(); true } catch (_: Exception) { false }

    /** Android 9 o más: "Sonido del celular" con 48 bandas; Android 8: ecualizador básico del sistema. */
    val sonidoCompleto: Boolean get() = Build.VERSION.SDK_INT >= 28

    fun resumen(ctx: Context): String {
        val ram = ramGb(ctx)
        return "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · RAM %.1f GB · %s".format(
            ram, if (armv82) "procesador ARMv8.2" else "procesador ARMv8.0 (compatible)")
    }
}
