package com.julen.glaciar.core.system

import android.content.ContentUris
import android.content.Context
import android.content.IntentSender
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.scale
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.domain.PhotoPrint
import com.julen.glaciar.domain.SimilarPhotos
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext

data class Photo(val id: Long, val name: String, val takenAt: Long, val bytes: Long, val pixels: Long, val isScreenshot: Boolean) {
    val uri: Uri get() = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)
}

/** Fotos según MediaStore. Nunca borra: las manda a la papelera de Android, de la que se pueden recuperar durante 30 días. */
class PhotosRepository(context: Context, private val dao: GlaciarDao, private val io: CoroutineDispatcher) {
    private val resolver = context.contentResolver
    private val parallel = io.limitedParallelism(4)
    private val thumbnails = object : LruCache<Uri, ImageBitmap>(32 * 1024) {
        override fun sizeOf(key: Uri, value: ImageBitmap) = value.width * value.height * 4 / 1024
    }

    suspend fun load(): List<Photo> = query(MediaStore.MATCH_EXCLUDE)

    private suspend fun query(trashed: Int): List<Photo> = withContext(io) {
        val columns = arrayOf(
            MediaStore.Images.Media._ID, MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.SIZE, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT, MediaStore.Images.Media.RELATIVE_PATH,
        )
        val args = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, trashed) }
        buildList {
            // Sin cursor no hay respuesta, que no es lo mismo que no tener fotos.
            val cursor = resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, args, null) ?: throw IOException("MediaStore no responde")
            cursor.use { c ->
                while (c.moveToNext()) {
                    val taken = c.getLong(2).takeIf { it > 0 } ?: (c.getLong(3) * 1000)
                    val folder = c.getString(7).orEmpty()
                    add(Photo(c.getLong(0), c.getString(1).orEmpty(), taken, c.getLong(4), c.getLong(5) * c.getLong(6), folder.contains("screenshot", ignoreCase = true)))
                }
            }
        }
    }

    fun cachedThumbnail(uri: Uri): ImageBitmap? = thumbnails[uri]

    /** De una foto o de un vídeo. */
    suspend fun thumbnail(uri: Uri): ImageBitmap? = cachedThumbnail(uri) ?: withContext(parallel) {
        runCatching { resolver.loadThumbnail(uri, Size(256, 256), null).asImageBitmap() }.getOrNull()?.also { thumbnails.put(uri, it) }
    }

    /** La foto a tamaño de pantalla: entera, una de 200 Mpx ocuparía 800 MB de memoria. */
    suspend fun picture(uri: Uri): ImageBitmap? = withContext(parallel) {
        runCatching {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                val scale = SCREEN_SIDE / maxOf(info.size.width, info.size.height).toFloat()
                if (scale < 1) decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1), (info.size.height * scale).toInt().coerceAtLeast(1))
            }.asImageBitmap()
        }.getOrNull()
    }

    /** Grupos de tomas casi iguales. Las capturas quedan fuera: dos chats distintos se parecen demasiado. */
    suspend fun similar(photos: List<Photo>, onProgress: (Int, Int) -> Unit): List<List<Photo>> = coroutineScope {
        val candidates = SimilarPhotos.candidates(photos.filter { !it.isScreenshot }) { it.takenAt }
        val done = AtomicInteger()
        val prints = candidates.map { photo ->
            async(parallel) {
                val print = hash(photo)?.let { PhotoPrint(photo.id, photo.takenAt, photo.pixels, photo.bytes, it) }
                onProgress(done.incrementAndGet(), candidates.size)
                print
            }
        }.awaitAll().filterNotNull()
        val byId = candidates.associateBy { it.id }
        withContext(parallel) { SimilarPhotos.groups(prints) }.map { group -> group.map { byId.getValue(it.id) } }
    }

    private fun hash(photo: Photo): Long? = runCatching {
        val small = resolver.loadThumbnail(photo.uri, Size(96, 96), null).copy(Bitmap.Config.ARGB_8888, false).scale(36, 32)
        val pixels = IntArray(36 * 32).also { small.getPixels(it, 0, 36, 0, 0, 36, 32) }
        // Media de bloques de 4×4: el ruido y la compresión se anulan antes de comparar.
        SimilarPhotos.hash(IntArray(72) { cell ->
            var sum = 0
            for (dy in 0 until 4) for (dx in 0 until 4) {
                val p = pixels[(cell / 9 * 4 + dy) * 36 + cell % 9 * 4 + dx]
                sum += (299 * (p shr 16 and 255) + 587 * (p shr 8 and 255) + 114 * (p and 255)) / 1000
            }
            sum / 16
        })
    }.getOrNull()

    /** Petición a Android para enviar a la papelera o, con [trash] false, recuperar. Con acceso a los archivos no pregunta. */
    suspend fun trashRequest(photos: List<Photo>, trash: Boolean): IntentSender = withContext(io) { MediaStore.createTrashRequest(resolver, photos.map { it.uri }, trash).intentSender }

    /** Lo que hay ahora mismo en la papelera. */
    suspend fun trashedIds(): Set<Long> = query(MediaStore.MATCH_ONLY).mapTo(HashSet()) { it.id }

    suspend fun recordTrashed(photos: List<Photo>) =
        dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.PHOTOS.name, bytes = photos.sumOf { it.bytes }, count = photos.size))

    companion object {
        /** Android rechaza peticiones con más elementos. */
        const val MAX_REQUEST = 2_000
        private const val SCREEN_SIDE = 1_600
    }
}
