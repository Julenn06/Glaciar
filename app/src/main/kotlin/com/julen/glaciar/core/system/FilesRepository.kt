package com.julen.glaciar.core.system

import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.os.Environment
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.domain.ApkFacts
import com.julen.glaciar.domain.ChatMedia
import com.julen.glaciar.domain.ChatRules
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
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

data class FileScan(val junk: List<JunkFile>, val scannedFiles: Int)

/** @param paths archivos que ya no están, comprobado después de borrar. */
data class FileDeletion(val result: CleanResult, val paths: Set<String>)

data class ChatFile(val kind: ChatMedia, val file: FileEntry)

/** Busca y borra archivos del almacenamiento compartido. De Android/, donde mandan las apps, solo toca lo recibido por chat. */
class FilesRepository(private val context: Context, private val dao: GlaciarDao, private val io: CoroutineDispatcher) {
    private val root: File = Environment.getExternalStorageDirectory()

    val hasAccess: Boolean get() = Environment.isExternalStorageManager()

    val rootPath: String get() = root.path

    /** Archivos bajo [start], sin entrar en [skip]. Lo que se está escribiendo ahora mismo no aparece. */
    private suspend fun walk(start: File, skip: Set<Path>, onProgress: (Int) -> Unit = {}, onFolder: (Path) -> Unit = {}): List<FileEntry> {
        val files = ArrayList<FileEntry>()
        val job = coroutineContext
        if (!start.isDirectory) return files
        Files.walkFileTree(start.toPath(), object : SimpleFileVisitor<Path>() {
            override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                job.ensureActive()
                return if (dir in skip) FileVisitResult.SKIP_SUBTREE else FileVisitResult.CONTINUE
            }

            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                if (attrs.isRegularFile) {
                    val entry = FileEntry(file.toString(), attrs.size(), attrs.lastModifiedTime().toMillis())
                    if (!JunkRules.isPending(entry)) files += entry
                    if (files.size % 250 == 0) onProgress(files.size)
                }
                return FileVisitResult.CONTINUE
            }

            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE

            // Una carpeta puede desaparecer mientras se recorre; por defecto eso abortaría toda la búsqueda.
            override fun postVisitDirectory(dir: Path, exc: IOException?) = FileVisitResult.CONTINUE.also { onFolder(dir) }
        })
        onProgress(files.size)
        return files
    }

    /** Todo lo que se puede leer, para el mapa. Android/data y obb los cierra el sistema: se cuentan como parte de cada app. */
    suspend fun all(onProgress: (Int) -> Unit): List<FileEntry> = withContext(io) {
        walk(root, setOf(File(root, "Android/data").toPath(), File(root, "Android/obb").toPath()), onProgress)
    }

    suspend fun chats(): List<ChatFile> = withContext(io) {
        ChatRules.packages.flatMap { walk(File(root, "Android/media/$it"), emptySet()) }
            .mapNotNull { file -> ChatRules.classify(root.path, file.path)?.let { ChatFile(it, file) } }
    }

    /** Carpetas sin ningún archivo dentro, de dentro afuera. Las que Android crea de serie y las ocultas no cuentan. */
    suspend fun emptyFolders(): List<String> = withContext(io) {
        val base = root.toPath()
        val empty = LinkedHashSet<Path>()
        walk(root, setOf(File(root, "Android").toPath()), onFolder = { dir ->
            val name = base.relativize(dir).toString()
            val inside = dir.toFile().listFiles()
            if (name.isNotEmpty() && name !in STANDARD && name.split('/').none { it.startsWith('.') } && inside != null && inside.all { it.toPath() in empty }) empty.add(dir)
        })
        empty.map(Path::toString)
    }

    /** `File.delete` se niega si entretanto ha aparecido algo dentro, así que no puede llevarse ningún archivo. */
    suspend fun deleteEmpty(folders: List<String>): Int = withContext(io + NonCancellable) { folders.count { File(it).isDirectory && File(it).delete() } }

    suspend fun scan(onProgress: (Int) -> Unit): FileScan = withContext(io) {
        val files = walk(root, setOf(File(root, "Android").toPath()), onProgress).filter { !ChatRules.isBackup(it.path) }
        val job = coroutineContext
        val now = System.currentTimeMillis()
        val junk = LinkedHashMap<String, JunkFile>()
        // Primero la papelera: una copia que Android va a borrar sola no puede ser la que se conserva.
        files.filter(JunkRules::isTrashed).forEach { junk[it.path] = JunkFile(it, JunkKind.TRASHED, preselected = false) }
        files.filter { it.path !in junk && JunkRules.isApk(it) }.forEach { junk[it.path] = JunkRules.classifyApk(it, apkFacts(it.path)) }
        files.filter { it.path !in junk && JunkRules.isTemporary(it, now) }.forEach { junk[it.path] = JunkFile(it, JunkKind.TEMPORARY, preselected = false) }
        for (group in JunkRules.duplicateCandidates(files.filter { it.path !in junk })) {
            job.ensureActive()
            group.groupBy { quickHash(it) }.filter { it.key != null && it.value.size > 1 }.values
                .flatMap { same -> same.groupBy { job.ensureActive(); fullHash(it) }.filter { it.key != null && it.value.size > 1 }.values }
                .forEach { identical -> JunkRules.duplicates(identical).forEach { junk[it.file.path] = it } }
        }
        JunkRules.large(files, junk.values.toList()).forEach { junk[it.file.path] = it }
        JunkRules.oldDownloads(files, junk.values.toList(), "$rootPath/Download", now).forEach { junk[it.file.path] = it }
        FileScan(junk.values.sortedByDescending { it.file.size }, files.size)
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
        val gone = JunkRules.deletable(targets, ::isIntact).filter { junk ->
            val file = File(junk.file.path)
            // En un lote largo el original puede desaparecer a mitad: se vuelve a mirar antes de cada borrado.
            canDelete(junk.file) && isIntact(junk.file) && junk.keeper?.let(::isIntact) != false && file.delete() && !file.exists()
        }
        if (gone.isNotEmpty()) {
            MediaScannerConnection.scanFile(context, gone.map { it.file.path }.toTypedArray(), null, null)
            dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.FILES.name, bytes = gone.sumOf { it.file.size }, count = gone.size))
        }
        FileDeletion(CleanResult(gone.size == targets.size, gone.sumOf { it.file.size }, gone.size, targets.size), gone.mapTo(HashSet()) { it.file.path })
    }

    /** Dentro del almacenamiento compartido y fuera de Android/, salvo lo recibido por chat, y nunca una copia de seguridad. La ruta real descarta enlaces. */
    fun canDelete(entry: FileEntry): Boolean {
        val base = runCatching { root.canonicalPath }.getOrNull() ?: return false
        val path = runCatching { File(entry.path).canonicalPath }.getOrNull() ?: return false
        return path.startsWith("$base/") && !ChatRules.isBackup(path) && (!path.startsWith("$base/Android/") || ChatRules.classify(base, path) != null)
    }

    private fun isIntact(entry: FileEntry): Boolean {
        val file = File(entry.path)
        return file.isFile && file.length() == entry.size && file.lastModified() / 1000 == entry.modifiedAt / 1000
    }

    private companion object {
        val STANDARD = setOf("Alarms", "Audiobooks", "DCIM", "DCIM/Camera", "Documents", "Download", "Movies", "Music", "Notifications", "Pictures", "Podcasts", "Recordings", "Ringtones")
    }
}
