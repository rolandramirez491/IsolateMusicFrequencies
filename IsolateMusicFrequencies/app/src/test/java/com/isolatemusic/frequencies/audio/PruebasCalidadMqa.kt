package com.isolatemusic.frequencies.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Solo se desdoblan los MQA que esconden calidad: máster de más kHz que el archivo. */
class PruebasCalidadMqa {
    @Test
    fun escondeCalidadSoloSiElMasterTieneMasKhz() {
        assertFalse(InfoMqa(44100, 44100, 0).escondeCalidad(44100))            // MQA-CD con máster de 44,1 kHz (Camino Largo)
        assertTrue(InfoMqa(192000, 48000, 0, 4, true).escondeCalidad(48000))   // máster de 192 kHz en un archivo de 48 kHz
        assertTrue(InfoMqa(96000, 48000, 0, 4, true).escondeCalidad(48000))
        assertTrue(InfoMqa(48000, 44100, 0).escondeCalidad(44100))
        assertFalse(InfoMqa(0, 0, 0).escondeCalidad(44100))                    // no dice de cuántos kHz es su máster
        assertTrue(Origen("u", "flac", "audio/flac", 48000, 24, 2, 0, 192000).escondeCalidad)
        assertFalse(Origen("u", "flac", "audio/flac", 44100, 16, 2, 0, 44100).escondeCalidad)
        assertFalse(Origen("u", "flac", "audio/flac", 44100, 16, 2, 0, 0).escondeCalidad)
    }
}
