package com.isolatemusic.frequencies.audio

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

/**
 * Modelo karaoke (UVR MDX-Net KARA 2): a partir de la voz separada por Demucs saca lo que NO es la voz
 * principal, o sea la segunda voz / coros. Voz principal = voz − fondo.
 * Inferencia MDX clásica: n_fft 5120, salto 1024, 2048 bins, 256 cuadros, recorte n_fft/2 por trozo.
 */
class Karaoke(private val ctx: Context) : AutoCloseable {
    companion object {
        const val NFFT = 5120
        const val HOP = 1024
        const val DIMF = 2048
        const val DIMT = 256
        const val CHUNK = HOP * (DIMT - 1)     // 261120
        const val TRIM = NFFT / 2              // 2560
        const val GEN = CHUNK - 2 * TRIM       // 256000
        const val COMPENSA = 1.065f
        const val ENVOLVENTE = 1.875f          // suma de hann² con salto N/5
    }

    private val env = OrtEnvironment.getEnvironment()
    private var sesion: OrtSession? = null
    private var mapeado: ByteBuffer? = null
    private val pool = Executors.newFixedThreadPool(2)

    private fun directo(n: Int): FloatBuffer =
        ByteBuffer.allocateDirect(n * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

    private val bufIn = directo(4 * DIMF * DIMT)
    private val bufOut = directo(4 * DIMF * DIMT)
    private val entrada = FloatArray(4 * DIMF * DIMT)
    private val salida = FloatArray(4 * DIMF * DIMT)
    private val seg = Array(2) { FloatArray(CHUNK) }
    private val res = Array(2) { FloatArray(CHUNK + NFFT) }

    fun abrir(hilos: Int) {
        if (sesion != null) return
        val opts = OrtSession.SessionOptions()
        opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
        opts.setIntraOpNumThreads(hilos)
        val fd = ctx.assets.openFd("UVR_MDXNET_KARA_2.onnx")
        val m = fd.createInputStream().channel.use { it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
        fd.close()
        mapeado = m
        sesion = env.createSession(m, opts)
    }

    /**
     * @param voz float32 estéreo intercalado (la voz de Demucs)
     * @param fondo salida: float32 estéreo intercalado con la segunda voz / coros
     */
    fun separar(voz: File, frames: Long, fondo: File, progreso: (Float) -> Unit, cancelado: () -> Boolean) {
        val ses = sesion ?: error("karaoke no cargado")
        val tIn = OnnxTensor.createTensor(env, bufIn, longArrayOf(1, 4, DIMF.toLong(), DIMT.toLong()))
        val tOut = OnnxTensor.createTensor(env, bufOut, longArrayOf(1, 4, DIMF.toLong(), DIMT.toLong()))
        val raf = RandomAccessFile(voz, "r")
        val fb = raf.channel.map(FileChannel.MapMode.READ_ONLY, 0, frames * 8).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        val out = RandomAccessFile(fondo, "rw").also { it.setLength(0) }
        val esc = ByteBuffer.allocateDirect(GEN * 8).order(ByteOrder.LITTLE_ENDIAN)
        val inter = FloatArray(GEN * 2)
        try {
            var i = 0L
            while (i < frames) {
                if (cancelado()) throw Decodificador.Cancelado()
                for (q in 0 until CHUNK) {
                    val x = i - TRIM + q
                    if (x in 0 until frames) {
                        val ix = (2 * x).toInt()
                        seg[0][q] = fb.get(ix); seg[1][q] = fb.get(ix + 1)
                    } else {
                        seg[0][q] = 0f; seg[1][q] = 0f
                    }
                }
                pool.invokeAll(List(2) { c -> Callable { stft(c) } }).forEach { it.get() }
                bufIn.clear(); bufIn.put(entrada); bufIn.rewind()
                ses.run(mapOf("input" to tIn), mapOf("output" to tOut)).close()
                bufOut.rewind(); bufOut.get(salida)
                pool.invokeAll(List(2) { c -> Callable { istft(c) } }).forEach { it.get() }

                val n = min(GEN.toLong(), frames - i).toInt()
                for (q in 0 until n) {
                    inter[2 * q] = res[0][q + 2 * TRIM] / ENVOLVENTE * COMPENSA
                    inter[2 * q + 1] = res[1][q + 2 * TRIM] / ENVOLVENTE * COMPENSA
                }
                esc.clear(); esc.asFloatBuffer().put(inter, 0, n * 2); esc.limit(n * 8)
                while (esc.hasRemaining()) out.channel.write(esc)
                i += GEN
                progreso((i.toFloat() / frames).coerceAtMost(1f))
            }
        } finally {
            tIn.close(); tOut.close()
            out.close(); raf.close()
        }
    }

    private fun stft(c: Int) = MdxStft.stft(seg[c], entrada, c)
    private fun istft(c: Int) = MdxStft.istft(salida, c, res[c])

    override fun close() {
        sesion?.close(); sesion = null
        pool.shutdown()
    }
}

/** STFT / iSTFT de la inferencia MDX (aparte para poder probarlas en el PC). */
object MdxStft {
    private const val NFFT = Karaoke.NFFT
    private const val HOP = Karaoke.HOP
    private const val DIMF = Karaoke.DIMF
    private const val DIMT = Karaoke.DIMT
    private const val CHUNK = Karaoke.CHUNK
    private const val TRIM = Karaoke.TRIM
    private val ventana = FloatArray(NFFT) { (0.5 - 0.5 * cos(2.0 * PI * it / NFFT)).toFloat() }

    /** x: un canal del trozo (CHUNK muestras) → entrada [4][DIMF][DIMT], canal c (re = 2c, im = 2c+1). */
    fun stft(x: FloatArray, entrada: FloatArray, c: Int) {
        val fft = FftReal(NFFT)
        val marco = FloatArray(NFFT)
        val re = FloatArray(NFFT / 2 + 1); val im = FloatArray(NFFT / 2 + 1)
        val baseRe = (2 * c) * DIMF * DIMT
        val baseIm = (2 * c + 1) * DIMF * DIMT
        for (t in 0 until DIMT) {
            val ini = t * HOP - TRIM
            for (k in 0 until NFFT) {
                var j = ini + k
                if (j < 0) j = -j else if (j >= CHUNK) j = 2 * (CHUNK - 1) - j
                marco[k] = x[j] * ventana[k]
            }
            fft.directa(marco, 0, re, im)
            for (f in 0 until DIMF) {
                entrada[baseRe + f * DIMT + t] = re[f]
                entrada[baseIm + f * DIMT + t] = im[f]
            }
        }
    }

    /** salida [4][DIMF][DIMT] canal c → y (CHUNK + NFFT) con suma solapada; y[q + TRIM] = muestra q × 1,875. */
    fun istft(salida: FloatArray, c: Int, y: FloatArray) {
        val fft = FftReal(NFFT)
        val marco = FloatArray(NFFT)
        val re = FloatArray(NFFT / 2 + 1); val im = FloatArray(NFFT / 2 + 1)
        y.fill(0f)
        val baseRe = (2 * c) * DIMF * DIMT
        val baseIm = (2 * c + 1) * DIMF * DIMT
        for (t in 0 until DIMT) {
            for (f in 0 until DIMF) {
                re[f] = salida[baseRe + f * DIMT + t]
                im[f] = salida[baseIm + f * DIMT + t]
            }
            for (f in DIMF..NFFT / 2) { re[f] = 0f; im[f] = 0f }
            fft.inversa(re, im, marco, 0)
            val base = t * HOP
            for (k in 0 until NFFT) {
                val p = base + k
                if (p < y.size) y[p] += marco[k] * ventana[k]
            }
        }
    }
}
