package com.julen.glaciar.domain

import kotlin.math.abs
import kotlin.math.pow

/**
 * Lo que se sabe de un vídeo leyendo el propio archivo.
 * @param frameRate null = el archivo no lo dice.
 * @param extraTracks tiene otro idioma o subtítulos, que al recomprimir se perderían.
 */
data class VideoFacts(
    val bytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val frameRate: Double?,
    val hasAudio: Boolean,
    val isHdr: Boolean,
    val extraTracks: Boolean = false,
) {
    val shortSide: Int get() = minOf(width, height)
    val bitrate: Long get() = if (durationMs <= 0) 0 else bytes * 8_000 / durationMs
}

/** @param shortSide lado corto máximo; null conserva la resolución original. */
enum class VideoSize(val shortSide: Int?) { ORIGINAL(null), FULL_HD(1080), HD(720) }

/**
 * Cuándo merece la pena recomprimir un vídeo y cuándo el resultado se puede dar por bueno.
 * El original nunca se toca aquí: solo se decide si la copia vale para sustituirlo.
 */
object VideoRules {
    /** Los de cámara lenta guardan muchos más fotogramas a propósito: recomprimirlos los estropearía. */
    private const val MAX_FRAME_RATE = 62.0
    private const val DEFAULT_FRAME_RATE = 30.0

    /** Por debajo no compensa ni el tiempo ni la pérdida de calidad. */
    const val MIN_SAVING = 0.25
    const val MIN_BYTES = 10L * 1024 * 1024

    private const val REFERENCE_PIXELS = 1920.0 * 1080 * 30
    private const val REFERENCE_BITRATE = 7_000_000.0
    private const val AUDIO_BITRATE = 192_000L

    /** Lado corto con el que saldrá: nunca se amplía un vídeo. */
    fun shortSide(video: VideoFacts, size: VideoSize): Int = minOf(video.shortSide, size.shortSide ?: Int.MAX_VALUE)

    /**
     * Bits por segundo para HEVC. No crecen en proporción a los píxeles: cuanta más resolución, más se parecen los
     * píxeles vecinos y menos bits necesita cada uno.
     */
    fun targetBitrate(video: VideoFacts, size: VideoSize): Int {
        val scale = shortSide(video, size).toDouble() / video.shortSide
        val pixels = video.width * scale * video.height * scale * (video.frameRate ?: DEFAULT_FRAME_RATE)
        return (REFERENCE_BITRATE * (pixels / REFERENCE_PIXELS).pow(0.75)).toInt()
    }

    fun estimatedBytes(video: VideoFacts, size: VideoSize): Long =
        (targetBitrate(video, size) + if (video.hasAudio) AUDIO_BITRATE else 0) * video.durationMs / 8_000

    fun isCandidate(video: VideoFacts, size: VideoSize): Boolean =
        !video.extraTracks && video.shortSide > 0 && video.durationMs > 0 && video.bytes >= MIN_BYTES && (video.frameRate ?: DEFAULT_FRAME_RATE) <= MAX_FRAME_RATE &&
            estimatedBytes(video, size) <= video.bytes * (1 - MIN_SAVING)

    enum class Problem { NO_GAIN, DURATION, SIZE, AUDIO, COLOR, PICTURE }

    fun copyName(name: String): String = name.substringBeforeLast('.') + "_ligero.mp4"

    /** Null si la copia tiene todo lo que tenía el original y de verdad ocupa menos. */
    fun problem(original: VideoFacts, copy: VideoFacts, size: VideoSize): Problem? = when {
        // Un segundo o un 1 %: los contenedores redondean la duración a fotogramas enteros.
        abs(original.durationMs - copy.durationMs) > maxOf(1_000L, original.durationMs / 100) -> Problem.DURATION
        // Los codificadores redondean a múltiplos de 2 o de 16.
        abs(copy.shortSide - shortSide(original, size)) > 16 -> Problem.SIZE
        original.hasAudio && !copy.hasAudio -> Problem.AUDIO
        original.isHdr && !copy.isHdr -> Problem.COLOR
        copy.bytes > original.bytes * (1 - MIN_SAVING / 2) -> Problem.NO_GAIN
        else -> null
    }

    /** Diferencia media de brillo que deja una recompresión normal; una imagen verde, negra o desplazada la supera de largo. */
    private const val MAX_DIFFERENCE = 18

    fun looksAlike(before: IntArray, after: IntArray): Boolean =
        before.size == after.size && before.isNotEmpty() && difference(before, after) <= MAX_DIFFERENCE

    fun difference(before: IntArray, after: IntArray): Int = before.indices.sumOf { abs(before[it] - after[it]) } / before.size

    private val PLACE = Regex("""^([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""")

    /** «+40.4168-003.7038/» (ISO 6709) en latitud y longitud. */
    fun place(text: String?): Pair<Float, Float>? {
        val (latitude, longitude) = PLACE.find(text ?: return null)?.destructured ?: return null
        return (latitude.toFloat() to longitude.toFloat()).takeIf { (a, b) -> a in -90f..90f && b in -180f..180f }
    }
}

/**
 * Un original y su copia ligera, tal como quedaron al crearla. Se anota porque ni el nombre ni la duración prueban que un
 * vídeo sea copia de otro: WhatsApp numera igual los de dos cuentas distintas.
 */
data class CopyRecord(val originalId: Long, val originalBytes: Long, val copyId: Long, val copyBytes: Long) {
    /** Solo si los dos siguen en la galería y no han cambiado. [sizes] no incluye lo que está en la papelera. */
    fun isIntact(sizes: Map<Long, Long>): Boolean = sizes[originalId] == originalBytes && sizes[copyId] == copyBytes

    override fun toString(): String = "$originalId:$originalBytes:$copyId:$copyBytes"

    companion object {
        fun parse(text: String): CopyRecord? = text.split(':').map { it.toLongOrNull() ?: return null }.takeIf { it.size == 4 }?.let { (a, b, c, d) -> CopyRecord(a, b, c, d) }
    }
}
