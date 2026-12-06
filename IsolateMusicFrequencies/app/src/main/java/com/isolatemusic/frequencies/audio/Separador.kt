package com.isolatemusic.frequencies.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.util.Log
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Separa una canción en 6 pistas con HTDemucs (Meta) corriendo con ONNX Runtime en el celular.
 * Reproduce exactamente `demucs.apply_model` (trozos de 7,8 s, 25 % de solape, ventana triangular).
 * La STFT/iSTFT se hacen aquí; el modelo ONNX recibe el audio y su espectro.
 */
class Separador(private val ctx: Context) : AutoCloseable {

    companion object {
        const val TAG = "Separador"
        const val SEG = 343980            // int(7.8 * 44100)
        const val NFFT = 4096
        const val HOP = 1024
        const val FR = NFFT / 2            // 2048 bins (se descarta Nyquist)
        const val T = 336                  // ceil(SEG / HOP)
        const val S = 6                    // pistas del modelo
        const val PAD = HOP / 2 * 3        // 1536
        val STRIDE = (0.75 * SEG).toInt()  // 257985
        const val NORM = 64f               // sqrt(NFFT)

        /** Orden de salida del modelo. */
        val FUENTES = arrayOf("drums", "bass", "other", "vocals", "guitar", "piano")
    }

    private val env = OrtEnvironment.getEnvironment()
    private var sesion: OrtSession? = null
    private var modeloMapeado: ByteBuffer? = null
    private val hilos = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    private val pool: ExecutorService = Executors.newFixedThreadPool(hilos)

    private val ventana = FloatArray(NFFT) { (0.5 - 0.5 * cos(2.0 * PI * it / NFFT)).toFloat() }

    private fun directo(n: Int): FloatBuffer =
        ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private val bufMix = directo(2 * SEG)
    private val bufMag = directo(4 * FR * T)
    private val bufSpec = directo(S * 4 * FR * T)
    private val bufWave = directo(S * 2 * SEG)
    private var tMix: OnnxTensor? = null
    private var tMag: OnnxTensor? = null
    private var tSpec: OnnxTensor? = null
    private var tWave: OnnxTensor? = null

    // Trabajo por hilo
    private val seg = Array(2) { FloatArray(SEG) }
    private val mag = FloatArray(4 * FR * T)

    fun abrir(hilosModelo: Int) {
        if (sesion != null) return
        val t0 = System.currentTimeMillis()
        val opts = OrtSession.SessionOptions()
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        opts.setIntraOpNumThreads(hilosModelo)
        opts.setInterOpNumThreads(1)
        opts.setExecutionMode(OrtSession.SessionOptions.ExecutionMode.SEQUENTIAL)
        // El modelo va sin comprimir dentro del APK: se mapea a memoria sin copiarlo.
        val fd = ctx.assets.openFd("htdemucs_6s.onnx")
        val modelo = fd.createInputStream().channel.use { ch ->
            ch.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
        modeloMapeado = modelo
        sesion = env.createSession(modelo, opts)
        fd.close()
        tMix = OnnxTensor.createTensor(env, bufMix, longArrayOf(1, 2, SEG.toLong()))
        tMag = OnnxTensor.createTensor(env, bufMag, longArrayOf(1, 4, FR.toLong(), T.toLong()))
        tSpec = OnnxTensor.createTensor(env, bufSpec, longArrayOf(1, S.toLong(), 4, FR.toLong(), T.toLong()))
        tWave = OnnxTensor.createTensor(env, bufWave, longArrayOf(1, S.toLong(), 2, SEG.toLong()))
        Log.i(TAG, "modelo cargado en ${System.currentTimeMillis() - t0} ms, hilos=$hilosModelo")
    }

    class Salida(val picos: FloatArray)

    /**
     * @param mezcla archivo float32 estéreo intercalado a 44,1 kHz
     * @param salidas un archivo float32 estéreo intercalado por pista (orden [FUENTES])
     * @param progreso (trozos hechos, trozos totales)
     */
    fun separar(
        mezcla: File, frames: Long, salidas: Array<File>,
        progreso: (Int, Int) -> Unit, cancelado: () -> Boolean,
    ): Salida {
        val ses = sesion ?: error("modelo no cargado")
        val raf = RandomAccessFile(mezcla, "r")
        val fb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, frames * 8)
            .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()

        // Normalización global (igual que demucs: media y desviación de la mezcla mono).
        var suma = 0.0; var suma2 = 0.0
        for (i in 0 until frames) {
            val m = 0.5 * (fb.get((2 * i).toInt()) + fb.get((2 * i + 1).toInt()))
            suma += m; suma2 += m * m
        }
        val media = (suma / frames).toFloat()
        val desv = (sqrt(((suma2 - frames * (suma / frames) * (suma / frames)) / (frames - 1).coerceAtLeast(1))
            .coerceAtLeast(0.0)) + 1e-8).toFloat()

        val canales = salidas.map { f ->
            RandomAccessFile(f, "rw").also { it.setLength(0) }
        }
        val picos = FloatArray(S)
        val acc = Array(S * 2) { FloatArray(SEG) }
        val pesoAcc = FloatArray(SEG)
        val mitad = SEG / 2
        val peso = FloatArray(SEG) { i ->
            (if (i < mitad) (i + 1).toFloat() else (SEG - i).toFloat()) / mitad
        }
        val offsets = ArrayList<Long>()
        run { var o = 0L; while (o < frames) { offsets += o; o += STRIDE } }
        val totalTrozos = offsets.size
        val escritura = ByteBuffer.allocateDirect(STRIDE.coerceAtLeast(SEG) * 8).order(ByteOrder.LITTLE_ENDIAN)
        val inter = FloatArray(STRIDE.coerceAtLeast(SEG) * 2)

        try {
            progreso(0, totalTrozos)
            for ((k, off) in offsets.withIndex()) {
                if (cancelado()) throw Decodificador.Cancelado()
                val t0 = System.currentTimeMillis()
                val largo = min(SEG.toLong(), frames - off).toInt()
                val delta = SEG - largo
                val inicio = off - delta / 2

                // 1) Trozo normalizado (ceros fuera de la canción, como TensorChunk.padded).
                for (i in 0 until SEG) {
                    val p = inicio + i
                    if (p in 0 until frames) {
                        val ix = (2 * p).toInt()
                        seg[0][i] = (fb.get(ix) - media) / desv
                        seg[1][i] = (fb.get(ix + 1) - media) / desv
                    } else {
                        seg[0][i] = 0f; seg[1][i] = 0f
                    }
                }
                bufMix.clear(); bufMix.put(seg[0]); bufMix.put(seg[1]); bufMix.rewind()

                // 2) STFT (en paralelo por canal y mitades de tiempo).
                stft()
                bufMag.clear(); bufMag.put(mag); bufMag.rewind()
                val t1 = System.currentTimeMillis()

                // 3) Modelo.
                ses.run(mapOf("mix" to tMix!!, "mag" to tMag!!), mapOf("spec" to tSpec!!, "wave" to tWave!!)).close()
                val t2 = System.currentTimeMillis()

                // 4) iSTFT + rama temporal, recorte central y suma ponderada.
                val recorte = delta / 2
                val tareas = ArrayList<Callable<Unit>>()
                for (s in 0 until S) for (c in 0 until 2) {
                    tareas += Callable { istftPista(s, c, recorte, largo, peso, acc[s * 2 + c]) }
                }
                for (f in pool.invokeAll(tareas)) f.get()
                for (i in 0 until largo) pesoAcc[i] += peso[i]
                val t3 = System.currentTimeMillis()

                // 5) Lo que ya no va a cambiar se escribe a disco.
                val ultimo = k == totalTrozos - 1
                val listos = if (ultimo) largo else STRIDE
                for (s in 0 until S) {
                    val a0 = acc[s * 2]; val a1 = acc[s * 2 + 1]
                    var pico = picos[s]
                    for (i in 0 until listos) {
                        val w = pesoAcc[i]
                        val l = a0[i] / w * desv + media
                        val r = a1[i] / w * desv + media
                        inter[2 * i] = l; inter[2 * i + 1] = r
                        val al = abs(l); val ar = abs(r)
                        if (al > pico) pico = al
                        if (ar > pico) pico = ar
                    }
                    picos[s] = pico
                    escritura.clear()
                    escritura.asFloatBuffer().put(inter, 0, listos * 2)
                    escritura.limit(listos * 8)
                    val ch = canales[s].channel
                    while (escritura.hasRemaining()) ch.write(escritura)
                }
                if (!ultimo) {
                    val resto = SEG - STRIDE
                    for (a in acc) {
                        System.arraycopy(a, STRIDE, a, 0, resto)
                        a.fill(0f, resto, SEG)
                    }
                    System.arraycopy(pesoAcc, STRIDE, pesoAcc, 0, resto)
                    pesoAcc.fill(0f, resto, SEG)
                }
                Log.i(TAG, "trozo ${k + 1}/$totalTrozos: stft ${t1 - t0} ms, modelo ${t2 - t1} ms, " +
                        "istft ${t3 - t2} ms, total ${System.currentTimeMillis() - t0} ms")
                progreso(k + 1, totalTrozos)
            }
        } finally {
            canales.forEach { it.close() }
            raf.close()
        }
        return Salida(picos)
    }

    private fun stft() {
        val partes = 4
        val porParte = (T + partes - 1) / partes
        val tareas = ArrayList<Callable<Unit>>()
        for (c in 0 until 2) for (p in 0 until partes) {
            tareas += Callable {
                val fft = FftReal(NFFT)
                val marco = FloatArray(NFFT)
                val re = FloatArray(FR + 1); val im = FloatArray(FR + 1)
                val x = seg[c]
                val baseRe = (2 * c) * FR * T
                val baseIm = (2 * c + 1) * FR * T
                val tFin = min(T, (p + 1) * porParte)
                for (t in p * porParte until tFin) {
                    val ini = t * HOP - PAD
                    for (n in 0 until NFFT) {
                        var i = ini + n
                        if (i < 0) i = -i else if (i >= SEG) i = 2 * (SEG - 1) - i
                        marco[n] = x[i] * ventana[n]
                    }
                    fft.directa(marco, 0, re, im)
                    for (f in 0 until FR) {
                        mag[baseRe + f * T + t] = re[f] / NORM
                        mag[baseIm + f * T + t] = im[f] / NORM
                    }
                }
            }
        }
        for (f in pool.invokeAll(tareas)) f.get()
    }

    private val trabajo = ThreadLocal.withInitial { TrabajoIstft() }

    private class TrabajoIstft {
        val fft = FftReal(NFFT)
        val planoRe = FloatArray(FR * T)
        val planoIm = FloatArray(FR * T)
        val re = FloatArray(FR + 1)
        val im = FloatArray(FR + 1)
        val marco = FloatArray(NFFT)
        val y = FloatArray(T * HOP + 3 * HOP)
        val onda = FloatArray(SEG)
    }

    private fun istftPista(s: Int, c: Int, recorte: Int, largo: Int, peso: FloatArray, acc: FloatArray) {
        val w = trabajo.get()!!
        val spec = bufSpec.duplicate()
        spec.position(((s * 4 + 2 * c) * FR) * T); spec.get(w.planoRe)
        spec.position(((s * 4 + 2 * c + 1) * FR) * T); spec.get(w.planoIm)
        val ond = bufWave.duplicate()
        ond.position((s * 2 + c) * SEG); ond.get(w.onda)

        val y = w.y
        y.fill(0f)
        w.re[FR] = 0f; w.im[FR] = 0f
        val escala = NORM / 1.5f   // normalized=True y suma de ventana² = 1,5 (Hann, salto N/4)
        for (t in 0 until T) {
            for (f in 0 until FR) {
                w.re[f] = w.planoRe[f * T + t]
                w.im[f] = w.planoIm[f * T + t]
            }
            w.fft.inversa(w.re, w.im, w.marco, 0)
            val base = t * HOP
            for (n in 0 until NFFT) y[base + n] += w.marco[n] * ventana[n] * escala
        }
        // Pista = rama temporal + iSTFT(rama de frecuencia), recortada al centro.
        for (i in 0 until largo) {
            val j = recorte + i
            acc[i] += peso[i] * (w.onda[j] + y[PAD + j])
        }
    }

    override fun close() {
        tMix?.close(); tMag?.close(); tSpec?.close(); tWave?.close()
        sesion?.close(); sesion = null
        pool.shutdown()
    }
}
