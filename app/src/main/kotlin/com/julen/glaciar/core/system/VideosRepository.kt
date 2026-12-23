package com.julen.glaciar.core.system

import android.annotation.SuppressLint
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.media.MediaCodecInfo.CodecProfileLevel
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.graphics.scale
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4LocationData
import androidx.media3.container.Mp4TimestampData
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.domain.CopyRecord
import com.julen.glaciar.domain.VideoFacts
import com.julen.glaciar.domain.VideoRules
import com.julen.glaciar.domain.VideoSize
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

data class Video(val id: Long, val name: String, val folder: String, val takenAt: Long, val facts: VideoFacts) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id)
}

/** Una copia ya comprobada y guardada junto a su original, que sigue intacto. */
data class LightVideo(val original: Video, val copyId: Long, val copyBytes: Long) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, copyId)
}

/**
 * @param paired originales que ya tienen su copia ligera, de esta vez o de otra anterior.
 * @param unreadable cuántos no se han podido leer: sin decirlo parecería que no hay nada que comprimir.
 */
data class VideoLibrary(val videos: List<Video>, val paired: List<LightVideo>, val unreadable: Int)

/** Por qué un vídeo se ha quedado como estaba. */
class VideoKept(val problem: VideoRules.Problem) : Exception(problem.name)

/**
 * Recomprime vídeos con el codificador del móvil. El original no se toca nunca: la copia se comprueba entera antes de
 * guardarla, y mandar el original a la papelera es siempre una decisión aparte.
 */
@OptIn(UnstableApi::class)
class VideosRepository(private val context: Context, private val dao: GlaciarDao, private val preferences: Preferences, private val io: CoroutineDispatcher) {
    private val resolver = context.contentResolver
    private val parallel = io.limitedParallelism(4)
    private val known = ConcurrentHashMap<Long, VideoFacts>()

    /** Fuera de la caché: Glaciar u otra app podrían vaciarla a mitad. Lo que quede de un proceso muerto se borra al empezar. */
    private val workshop get() = File(context.noBackupFilesDir, "video").apply { mkdirs() }

    /** Los vídeos que pueden ocupar bastante menos, de mayor a menor. Los datos salen de cada archivo, no de la galería. */
    suspend fun load(onProgress: (Int, Int) -> Unit): VideoLibrary = coroutineScope {
        val all = withContext(io) { query(MediaStore.MATCH_EXCLUDE) }
        val sizes = all.associate { it.id to it.facts.bytes }
        val byId = all.associateBy { it.id }
        val records = preferences.lightVideos()
        val paired = records.filter { it.isIntact(sizes) }.mapNotNull { r -> byId[r.originalId]?.let { LightVideo(it, r.copyId, r.copyBytes) } }.sortedByDescending { it.original.facts.bytes }
        // Lo que está en la papelera puede volver; lo que ya no existe, no.
        val trashed = trashedIds()
        records.filter { r -> listOf(r.originalId, r.copyId).any { it !in sizes && it !in trashed } }.let { if (it.isNotEmpty()) preferences.forgetLightVideos(it) }
        val done = paired.mapTo(HashSet()) { it.original.id }
        val listed = all.filter { it.facts.bytes >= VideoRules.MIN_BYTES && it.id !in done }
        val checked = AtomicInteger()
        listed.map { video ->
            async(parallel) {
                val facts = known[video.id]?.takeIf { it.bytes == video.facts.bytes }
                    ?: runCatching { resolver.openFileDescriptor(video.uri, "r")?.use(::facts) }.getOrNull()?.also { known[video.id] = it }
                onProgress(checked.incrementAndGet(), listed.size)
                facts?.let { video.copy(facts = it) }
            }
        }.awaitAll().let { read -> VideoLibrary(read.filterNotNull(), paired, read.count { it == null }) }
    }

    private fun query(trashed: Int): List<Video> {
        val columns = arrayOf(
            MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.DATE_TAKEN, MediaStore.Video.Media.DATE_MODIFIED, MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION, MediaStore.Video.Media.WIDTH, MediaStore.Video.Media.HEIGHT,
        )
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, trashed)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.Video.Media.SIZE} DESC")
        }
        val cursor = resolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, columns, args, null) ?: throw IOException("MediaStore no responde")
        return cursor.use { c ->
            buildList {
                while (c.moveToNext()) {
                    val taken = c.getLong(3).takeIf { it > 0 } ?: (c.getLong(4) * 1000)
                    add(Video(c.getLong(0), c.getString(1).orEmpty(), c.getString(2).orEmpty(), taken, VideoFacts(c.getLong(5), c.getLong(6), c.getInt(7), c.getInt(8), null, hasAudio = false, isHdr = false)))
                }
            }
        }
    }

    private fun facts(file: ParcelFileDescriptor): VideoFacts? {
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        return try {
            extractor.setDataSource(file.fileDescriptor)
            retriever.setDataSource(file.fileDescriptor)
            val tracks = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val picture = tracks.firstOrNull { it.mime.startsWith("video/") } ?: return null
            val transfer = if (picture.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) picture.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else 0
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: return null
            val frames = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toDoubleOrNull()
            // En cámara lenta lo reproducido parece normal: manda la velocidad a la que se grabó.
            val captured = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toDoubleOrNull()
            VideoFacts(
                file.statSize, duration, picture.getInteger(MediaFormat.KEY_WIDTH), picture.getInteger(MediaFormat.KEY_HEIGHT),
                listOfNotNull(captured, frames?.takeIf { duration > 0 }?.let { it * 1000 / duration }).maxOrNull(),
                tracks.any { it.mime.startsWith("audio/") },
                transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084 || picture.mime == MediaFormat.MIMETYPE_VIDEO_DOLBY_VISION,
                tracks.count { it.mime.startsWith("audio/") } > 1 || tracks.any { t -> SUBTITLES.any { it in t.mime } },
            )
        } finally {
            extractor.release()
            retriever.release()
        }
    }

    private val MediaFormat.mime get() = getString(MediaFormat.KEY_MIME).orEmpty()

    private val encoders by lazy {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder && MediaFormat.MIMETYPE_VIDEO_HEVC in it.supportedTypes }.map { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC) }
    }

    /** Si este móvil puede codificarlo: sin esta pregunta se ofrecerían vídeos que iban a fallar después de un buen rato. */
    fun canEncode(facts: VideoFacts, size: VideoSize): Boolean {
        val scale = VideoRules.shortSide(facts, size).toDouble() / facts.shortSide
        val width = (facts.width * scale).toInt() / 2 * 2
        val height = (facts.height * scale).toInt() / 2 * 2
        return encoders.any { e ->
            val picture = e.videoCapabilities ?: return@any false
            // El codificador trabaja en horizontal y el giro va aparte, así que vale cualquiera de las dos orientaciones.
            (picture.isSizeSupported(width, height) || picture.isSizeSupported(height, width)) && VideoRules.targetBitrate(facts, size) in picture.bitrateRange &&
                (!facts.isHdr || e.profileLevels.any { it.profile == CodecProfileLevel.HEVCProfileMain10 || it.profile == CodecProfileLevel.HEVCProfileMain10HDR10 })
        }
    }

    /** Lo libre de verdad, sin contar la caché que Android podría vaciar: aquí conviene quedarse corto. */
    @SuppressLint("UsableSpace")
    fun freeSpace(): Long = context.noBackupFilesDir.usableSpace

    suspend fun clearWorkshop() = withContext(io) { workshop.listFiles()?.forEach { it.delete() } }

    /**
     * @param onSaved se llama en cuanto la copia está en la galería, aunque justo entonces se haya pedido parar: si se
     * devolviera al final, la cancelación se llevaría el resultado y la copia quedaría allí sin que nadie lo dijera.
     * @throws VideoKept si la copia no mejora el original o le falta algo. El original sigue igual pase lo que pase.
     */
    suspend fun compress(video: Video, size: VideoSize, onProgress: (Int) -> Unit, onSaved: (LightVideo) -> Unit) {
        val temp = File(workshop, "${video.id}.mp4")
        try {
            export(video, size, temp, onProgress)
            withContext(io) {
                val copy = ParcelFileDescriptor.open(temp, ParcelFileDescriptor.MODE_READ_ONLY).use(::facts) ?: throw VideoKept(VideoRules.Problem.PICTURE)
                VideoRules.problem(video.facts, copy, size)?.let { Log.i("Glaciar", "Copia descartada: $it. ${video.facts} -> $copy"); throw VideoKept(it) }
                if (!looksTheSame(video, temp)) throw VideoKept(VideoRules.Problem.PICTURE)
                // Desde aquí hasta el final sin cancelar: una copia a medio guardar ensuciaría la galería.
                withContext(NonCancellable) {
                    val light = publish(video, temp)
                    preferences.addLightVideo(CopyRecord(video.id, video.facts.bytes, light.copyId, light.copyBytes))
                    onSaved(light)
                }
            }
        } finally {
            withContext(NonCancellable + io) { temp.delete() }
        }
    }

    /** Media3 exige crearlo y manejarlo siempre desde el mismo hilo con Looper; el trabajo pesado va en los suyos. */
    private suspend fun export(video: Video, size: VideoSize, target: File, onProgress: (Int) -> Unit) = withContext(Dispatchers.Main) {
        val place = withContext(io) { place(video) }
        val encoder = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(VideoRules.targetBitrate(video.facts, size)).build()).build()
        val muxer = InAppMp4Muxer.Factory { entries ->
            // La galería ordena por esta fecha: sin ella, un vídeo de 2024 aparecería como grabado hoy.
            entries.removeAll { it is Mp4TimestampData || it is Mp4LocationData }
            val taken = Mp4TimestampData.unixTimeToMp4TimeSeconds(video.takenAt)
            entries += Mp4TimestampData(taken, taken)
            place?.let { (latitude, longitude) -> entries += Mp4LocationData(latitude, longitude) }
        }
        val transformer = Transformer.Builder(context).setVideoMimeType(MimeTypes.VIDEO_H265).setEncoderFactory(encoder).setMuxerFactory(muxer).build()
        val shortSide = VideoRules.shortSide(video.facts, size)
        val resize: List<Effect> = if (shortSide < video.facts.shortSide) listOf(Presentation.createForShortSide(shortSide)) else emptyList()
        val item = EditedMediaItem.Builder(MediaItem.fromUri(video.uri)).setEffects(Effects(emptyList(), resize)).build()
        val progress = launch {
            val holder = ProgressHolder()
            while (true) { delay(500); if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress) }
        }
        try {
            suspendCancellableCoroutine { wait ->
                transformer.addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) = wait.resume(Unit)
                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) = wait.resumeWithException(exportException)
                })
                transformer.start(item, target.path)
            }
        } finally {
            progress.cancel()
            // Si ya ha terminado no hace nada; si se ha cancelado, suelta el codificador, que es único en el móvil.
            transformer.cancel()
        }
    }

    private fun place(video: Video): Pair<Float, Float>? = MediaMetadataRetriever().run {
        try {
            // Sin pedir el original, Android entrega el vídeo con el lugar borrado aunque se tenga el permiso.
            resolver.openFileDescriptor(MediaStore.setRequireOriginal(video.uri), "r")?.use { setDataSource(it.fileDescriptor) }
            VideoRules.place(extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION))
        } catch (e: Exception) {
            Log.i("Glaciar", "Vídeo sin lugar: $e")
            null
        } finally {
            release()
        }
    }

    /** Compara el principio, la mitad y el final: los datos del archivo no dicen si la imagen ha salido verde o en negro. */
    private fun looksTheSame(video: Video, copy: File): Boolean {
        val before = MediaMetadataRetriever()
        val after = MediaMetadataRetriever()
        return try {
            before.setDataSource(context, video.uri)
            after.setDataSource(copy.path)
            var compared = 0
            listOf(0.02, 0.5, 0.95).all { point ->
                val at = (video.facts.durationMs * 1000 * point).toLong()
                val a = before.shades(at) ?: return@all true // Si el original no se deja leer ahí, no hay con qué comparar.
                compared++
                val b = after.shades(at)
                (b != null && VideoRules.looksAlike(a, b)).also { same -> if (!same) Log.i("Glaciar", "Imagen distinta en $point: ${b?.let { VideoRules.difference(a, it) }}") }
            } && compared > 0
        } catch (_: RuntimeException) {
            false
        } finally {
            before.release()
            after.release()
        }
    }

    private fun MediaMetadataRetriever.shades(at: Long): IntArray? {
        val frame = getScaledFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST, 64, 64) ?: return null
        val small = frame.copy(Bitmap.Config.ARGB_8888, false).scale(SHADES, SHADES)
        val pixels = IntArray(SHADES * SHADES).also { small.getPixels(it, 0, SHADES, 0, 0, SHADES, SHADES) }
        return IntArray(pixels.size) { i -> val p = pixels[i]; (299 * (p shr 16 and 255) + 587 * (p shr 8 and 255) + 114 * (p and 255)) / 1000 }
    }

    /** Aparece en la galería solo cuando está entera. */
    private fun publish(video: Video, file: File): LightVideo {
        val name = VideoRules.copyName(video.name)
        // Algunas carpetas (Descargas, las de otras apps) no admiten vídeos a través de la galería.
        val uri = insert(name, video.folder) ?: insert(name, FALLBACK) ?: throw IOException("la galería no admite el vídeo")
        try {
            resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } } ?: throw IOException("no se puede escribir")
            val written = resolver.openFileDescriptor(uri, "r")?.use { it.statSize }
            if (written != file.length()) throw IOException("copia incompleta: $written de ${file.length()}")
            if (resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null) != 1) throw IOException("la galería no ha aceptado la copia")
            return LightVideo(video, ContentUris.parseId(uri), written)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun insert(name: String, folder: String): Uri? = runCatching {
        resolver.insert(
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name); put(MediaStore.Video.Media.MIME_TYPE, MimeTypes.VIDEO_MP4)
                put(MediaStore.Video.Media.RELATIVE_PATH, folder); put(MediaStore.Video.Media.IS_PENDING, 1)
            },
        )
    }.getOrNull()

    /** Solo los originales cuya copia sigue en su sitio y entera: si se ha borrado, el original vuelve a ser el único. */
    suspend fun replaceable(videos: List<LightVideo>): List<LightVideo> = withContext(io) {
        // Abrir la copia no basta: Android también deja abrir lo que está en la papelera y se borrará solo.
        val sizes = query(MediaStore.MATCH_EXCLUDE).associate { it.id to it.facts.bytes }
        videos.filter { v ->
            CopyRecord(v.original.id, v.original.facts.bytes, v.copyId, v.copyBytes).isIntact(sizes) &&
                runCatching { resolver.openFileDescriptor(v.uri, "r")?.use { it.statSize } }.getOrNull() == v.copyBytes
        }.take(PhotosRepository.MAX_REQUEST)
    }

    suspend fun trashRequest(videos: List<LightVideo>): IntentSender = withContext(io) { MediaStore.createTrashRequest(resolver, videos.map { it.original.uri }, true).intentSender }

    suspend fun trashedIds(): Set<Long> = withContext(io) { query(MediaStore.MATCH_ONLY).mapTo(HashSet()) { it.id } }

    suspend fun recordReplaced(videos: List<LightVideo>) = dao.addHistory(
        HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.VIDEOS.name, bytes = videos.sumOf { it.original.facts.bytes - it.copyBytes }, count = videos.size),
    )

    private companion object {
        const val FALLBACK = "Movies/Glaciar/"
        const val SHADES = 16
        /** Trozos de los tipos con los que Android nombra las pistas de subtítulos. */
        val SUBTITLES = listOf("text/", "subrip", "tx3g", "ttml", "vobsub", "dvbsub", "pgs")
    }
}
