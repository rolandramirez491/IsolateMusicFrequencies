package com.isolatemusic.frequencies.audio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class PruebasFlac {
    private val d = File("C:/Users/rolan/AppData/Local/Temp/claude/s/626402192849/scratchpad/prueba")

    /** Lee todo el FLAC y devuelve (info, md5 de las muestras decodificadas, muestras intercaladas). */
    private fun leerTodo(f: File): Triple<InfoFlac, ByteArray, IntArray> {
        f.inputStream().buffered(1 shl 20).use { ins ->
            val l = LectorFlac(ins)
            val md5 = MessageDigest.getInstance("MD5")
            val bm = (l.info.bits + 7) / 8
            val todo = IntArray((l.info.totalMuestras * l.info.canales).toInt())
            var k = 0
            while (true) {
                val n = l.siguiente()
                if (n == 0) break
                val b = ByteArray(n * l.info.canales * bm)
                var j = 0
                for (i in 0 until n) for (c in 0 until l.info.canales) {
                    var v = l.muestras[c][i]
                    todo[k++] = v
                    for (q in 0 until bm) { b[j++] = v.toByte(); v = v shr 8 }
                }
                md5.update(b)
            }
            assertEquals(todo.size, k)
            return Triple(l.info, md5.digest(), todo)
        }
    }

    @Test fun leerYEscribirIgualBitABit() {
        for (nombre in listOf("vuelve24.flac", "mono96.flac", "vuelve.flac")) {
            val f = File(d, nombre)
            if (!f.exists()) continue
            val t0 = System.currentTimeMillis()
            val (info, md5, todo) = leerTodo(f)
            val tLeer = System.currentTimeMillis() - t0
            // El MD5 que trae el archivo debe coincidir con lo que decodificamos
            if (info.md5.any { it.toInt() != 0 }) assertArrayEquals("MD5 de $nombre", info.md5, md5)

            // Volver a codificar con los mismos metadatos
            val salida = File(d, "re_$nombre")
            val t1 = System.currentTimeMillis()
            EscritorFlac(salida, info.sr, info.canales, info.bits, info.bloques).use { w ->
                val ch = info.canales
                val bloque = 10000
                val m = Array(ch) { IntArray(bloque) }
                var i = 0
                val frames = todo.size / ch
                while (i < frames) {
                    val n = minOf(bloque, frames - i)
                    for (j in 0 until n) for (c in 0 until ch) m[c][j] = todo[(i + j) * ch + c]
                    w.escribir(m, n)
                    i += n
                }
            }
            val tEsc = System.currentTimeMillis() - t1
            val (info2, md52, todo2) = leerTodo(salida)
            assertArrayEquals(todo, todo2)
            assertArrayEquals("MD5 escrito", md52, info2.md5)
            assertArrayEquals(md5, md52)
            assertEquals(info.totalMuestras, info2.totalMuestras)
            println("FLAC $nombre: ${info.bits} bits ${info.sr} Hz ${info.canales} canales, leer $tLeer ms, " +
                "escribir $tEsc ms, ${f.length() / 1024} KB → ${salida.length() / 1024} KB, " +
                "metadatos ${info.bloques.map { it.tipo }} → ${info2.bloques.map { it.tipo }}")
        }
    }
}
