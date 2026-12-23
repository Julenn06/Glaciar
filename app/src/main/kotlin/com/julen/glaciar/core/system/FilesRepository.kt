package com.julen.glaciar.core.system

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Environment
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.domain.ApkFacts
import com.julen.glaciar.domain.FileEntry
import com.julen.glaciar.domain.JunkFile
import com.julen.glaciar.domain.JunkKind
import com.julen.glaciar.domain.JunkRules
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.MessageDigest
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class FileScan(val junk: List<JunkFile>, val scannedFiles: Int, val scannedBytes: Long)

/** @param paths archivos que ya no están, comprobado después de borrar. */
data class FileDeletion(val result: CleanResult, val paths: Set<String>)

/** Busca archivos prescindibles en el almacenamiento compartido. Nunca entra en Android/: ahí mandan las apps. */
class FilesRepository(private val context: Context, private val dao: GlaciarDao, private val io: CoroutineDispatcher) {
    private val root: File = Environment.getExternalStorageDirectory()

    val hasAccess: Boolean get() = Environment.isExternalStorageManager()

    suspend fun scan(onProgress: (Int) -> Unit): FileScan = withContext(io) {
        val files = ArrayList<FileEntry>()
        val skip = File(root, "Android").toPath()
        val job = coroutineContext
        Files.walkFileTree(root.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                job.ensureActive()
                return if (dir == skip) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) {
                    files += FileEntry(file.toString(), attrs.size(), attrs.lastModifiedTime().toMillis())
                    if (files.size % 250 == 0) onProgress(files.size)
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE

            // Una carpeta puede desaparecer mientras se recorre; por defecto eso abortaría toda la búsqueda.
            override fun postVisitDirectory(dir: Path, exc: IOException?) = FileVisitResult.CONTINUE
        })
        onProgress(files.size)

        val now = System.currentTimeMillis()
        val junk = LinkedHashMap<String, JunkFile>()
        files.filter(JunkRules::isApk).forEach { junk[it.path] = JunkRules.classifyApk(it, apkFacts(it.path)) }
        files.filter { it.path !in junk && JunkRules.isTemporary(it, now) }.forEach { junk[it.path] = JunkFile(it, JunkKind.TEMPORARY, preselected = false) }
        for (group in JunkRules.duplicateCandidates(files.filter { it.path !in junk })) {
            job.ensureActive()
            group.groupBy { quickHash(it) }.filter { it.key != null && it.value.size > 1 }.values
                .flatMap { same -> same.groupBy { job.ensureActive(); fullHash(it) }.filter { it.key != null && it.value.size > 1 }.values }
                .forEach { identical -> JunkRules.duplicates(identical).forEach { junk[it.file.path] = it } }
        }
        JunkRules.large(files, junk.values.toList()).forEach { junk[it.file.path] = it }
        FileScan(junk.values.sortedByDescending { it.file.size }, files.size, files.sumOf { it.size })
    }

    private fun apkFacts(path: String): ApkFacts? {
        val pm = context.packageManager
        val archive = runCatching { pm.getPackageArchiveInfo(path, PackageManager.PackageInfoFlags.of(0)) }.getOrNull() ?: return null
        val installed = runCatching { pm.getPackageInfo(archive.packageName, PackageManager.PackageInfoFlags.of(0)).longVersionCode }.getOrNull()
        return ApkFacts(archive.packageName, archive.longVersionCode, installed)
    }

    /** Principio y final: descarta casi todos los falsos positivos sin leer vídeos enteros. */
    private fun quickHash(file: FileEntry): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        RandomAccessFile(file.path, "r").use { f ->
            val block = ByteArray(64 * 1024)
            digest.update(block, 0, f.read(block).coerceAtLeast(0))
            f.seek((file.size - block.size).coerceAtLeast(0))
            digest.update(block, 0, f.read(block).coerceAtLeast(0))
        }
        digest.digest().toHexString()
    }.getOrNull()

    private fun fullHash(file: FileEntry): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        File(file.path).inputStream().use { input ->
            val block = ByteArray(256 * 1024)
            while (true) { val n = input.read(block); if (n < 0) break; digest.update(block, 0, n) }
        }
        digest.digest().toHexString()
    }.getOrNull()

    /** Borra solo lo que sigue siendo exactamente lo que el usuario vio: mismo tamaño y fecha, dentro de la raíz. */
    suspend fun delete(targets: List<JunkFile>): FileDeletion = withContext(io + NonCancellable) {
        val rootPath = root.canonicalPath + File.separator
        val gone = JunkRules.deletable(targets, ::isIntact).filter { junk ->
            val file = File(junk.file.path)
            val path = runCatching { file.canonicalPath }.getOrNull() ?: return@filter false
            path.startsWith(rootPath) && !path.startsWith(rootPath + "Android" + File.separator) &&
                isIntact(junk.file) && file.delete() && !file.exists()
        }
        if (gone.isNotEmpty()) {
            MediaScannerConnection.scanFile(context, gone.map { it.file.path }.toTypedArray(), null, null)
            dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.FILES.name, bytes = gone.sumOf { it.file.size }, count = gone.size))
        }
        FileDeletion(CleanResult(gone.size == targets.size, gone.sumOf { it.file.size }, gone.size), gone.mapTo(HashSet()) { it.file.path })
    }

    private fun isIntact(entry: FileEntry): Boolean {
        val file = File(entry.path)
        return file.isFile && file.length() == entry.size && file.lastModified() / 1000 == entry.modifiedAt / 1000
    }
}
