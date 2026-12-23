package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VideoRulesTest {
    /** Un minuto en 4K a 30 fps y 48 Mbps, como los graba la cámara. */
    private val uhd = VideoFacts(360_000_000, 60_000, 3840, 2160, 30.0, hasAudio = true, isHdr = false)

    @Test fun `un 4K pierde mas de la mitad sin cambiar de resolucion`() {
        assertTrue(VideoRules.isCandidate(uhd, VideoSize.ORIGINAL))
        assertTrue(VideoRules.estimatedBytes(uhd, VideoSize.ORIGINAL) < uhd.bytes / 2)
        assertEquals(2160, VideoRules.shortSide(uhd, VideoSize.ORIGINAL))
    }

    @Test fun `bajar a Full HD ocupa menos que dejarlo en 4K`() =
        assertTrue(VideoRules.estimatedBytes(uhd, VideoSize.FULL_HD) < VideoRules.estimatedBytes(uhd, VideoSize.ORIGINAL))

    @Test fun `un video ya pequeno nunca se amplia ni se ofrece`() {
        val small = VideoFacts(12_000_000, 60_000, 1280, 720, 30.0, hasAudio = true, isHdr = false)
        assertEquals(720, VideoRules.shortSide(small, VideoSize.FULL_HD))
        assertFalse(VideoRules.isCandidate(small, VideoSize.FULL_HD))
    }

    @Test fun `la camara lenta no se toca`() = assertFalse(VideoRules.isCandidate(uhd.copy(frameRate = 240.0), VideoSize.FULL_HD))

    @Test fun `sin duracion o sin tamano no se ofrece`() {
        assertFalse(VideoRules.isCandidate(uhd.copy(durationMs = 0), VideoSize.ORIGINAL))
        assertFalse(VideoRules.isCandidate(uhd.copy(width = 0, height = 0), VideoSize.ORIGINAL))
    }

    @Test fun `una copia incompleta nunca se da por buena`() {
        val copy = uhd.copy(bytes = 120_000_000)
        assertNull(VideoRules.problem(uhd, copy, VideoSize.ORIGINAL))
        assertEquals(VideoRules.Problem.DURATION, VideoRules.problem(uhd, copy.copy(durationMs = 40_000), VideoSize.ORIGINAL))
        assertEquals(VideoRules.Problem.AUDIO, VideoRules.problem(uhd, copy.copy(hasAudio = false), VideoSize.ORIGINAL))
        assertEquals(VideoRules.Problem.SIZE, VideoRules.problem(uhd, copy.copy(width = 1920, height = 1080), VideoSize.ORIGINAL))
        assertEquals(VideoRules.Problem.COLOR, VideoRules.problem(uhd.copy(isHdr = true), copy, VideoSize.ORIGINAL))
        assertEquals(VideoRules.Problem.NO_GAIN, VideoRules.problem(uhd, copy.copy(bytes = 350_000_000), VideoSize.ORIGINAL))
    }

    @Test fun `girar el video no cuenta como cambiar de tamano`() =
        assertNull(VideoRules.problem(uhd, uhd.copy(bytes = 90_000_000, width = 1080, height = 1920), VideoSize.FULL_HD))

    @Test fun `una imagen verde o desplazada no pasa por la original`() {
        val scene = IntArray(256) { it }
        assertTrue(VideoRules.looksAlike(scene, IntArray(256) { (it + 6).coerceAtMost(255) }))
        assertFalse(VideoRules.looksAlike(scene, IntArray(256) { 100 })); assertFalse(VideoRules.looksAlike(scene, IntArray(256)))
        assertFalse(VideoRules.looksAlike(scene, IntArray(0)))
    }

    @Test fun `un original solo sobra si su copia sigue en la galeria y entera`() {
        val pair = CopyRecord(1, 100, 2, 40)
        assertTrue(pair.isIntact(mapOf(1L to 100L, 2L to 40L, 3L to 7L)))
        assertFalse(pair.isIntact(mapOf(1L to 100L)), "la copia está en la papelera"); assertFalse(pair.isIntact(mapOf(1L to 100L, 2L to 39L)))
        assertFalse(pair.isIntact(mapOf(1L to 90L, 2L to 40L)), "el original ha cambiado después"); assertFalse(pair.isIntact(emptyMap()))
        assertEquals(pair, CopyRecord.parse(pair.toString())); assertNull(CopyRecord.parse("1:2:3")); assertNull(CopyRecord.parse("a:1:2:3")); assertNull(CopyRecord.parse(""))
    }

    @Test fun `un video con dos idiomas o subtitulos no se ofrece`() {
        val movie = VideoFacts(900L shl 20, 60_000, 1920, 1080, 30.0, hasAudio = true, isHdr = false)
        assertTrue(VideoRules.isCandidate(movie, VideoSize.ORIGINAL)); assertFalse(VideoRules.isCandidate(movie.copy(extraTracks = true), VideoSize.ORIGINAL))
        assertEquals("a.b_ligero.mp4", VideoRules.copyName("a.b.mov"))
    }

    @Test fun `el lugar se lee con y sin altura`() {
        assertEquals(40.4168f to -3.7038f, VideoRules.place("+40.4168-003.7038/")); assertEquals(-33.5f to 151.25f, VideoRules.place("-33.5000+151.2500+012.0/"))
        assertNull(VideoRules.place(null)); assertNull(VideoRules.place("+0")); assertNull(VideoRules.place("+95.0+010.0/"))
    }
}
