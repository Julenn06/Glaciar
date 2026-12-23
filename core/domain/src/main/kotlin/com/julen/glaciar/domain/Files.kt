package com.julen.glaciar.domain

data class FileEntry(val path: String, val size: Long, val modifiedAt: Long) {
    val name: String get() = path.substringAfterLast('/')
    val extension: String get() = name.substringAfterLast('.', "").lowercase()
}

enum class JunkKind { APK_INSTALLED, APK_OTHER, TEMPORARY, LARGE, OLD_DOWNLOAD, DUPLICATE, TRASHED }

/**
 * @param preselected solo se marca de serie lo que se puede volver a conseguir.
 * @param keeper en un duplicado, la copia que se conserva: si ella falta, este archivo deja de ser prescindible.
 */
data class JunkFile(val file: FileEntry, val kind: JunkKind, val preselected: Boolean, val keeper: FileEntry? = null)

/** Lo que dice una APK suelta frente a lo instalado. */
data class ApkFacts(val packageName: String, val versionCode: Long, val installedVersionCode: Long?)

object JunkRules {
    const val LARGE_BYTES = 200L * 1024 * 1024
    const val OLD_DAYS = 180
    private const val TEMP_MIN_AGE = 2 * UnusedApps.DAY
    private val TEMP_EXTENSIONS = setOf("tmp", "temp", "log", "crdownload", "part", "partial", "dmp")

    /** Ya está en la papelera de Android o de la galería, que la vacían solas: no cuenta como copia de nada. */
    fun isTrashed(file: FileEntry): Boolean = file.path.split('/').any { it.startsWith(".trash", ignoreCase = true) || it.startsWith(".recycle", ignoreCase = true) }

    private val TRASHED = Regex("""^\.trashed-(\d{1,11})-(.+)$""")

    /** Nombre original y día en que Android lo borra, que van en el propio nombre. Null en las papeleras de otras apps. */
    fun trashLabel(name: String): Pair<String, Long>? = TRASHED.find(name)?.destructured?.let { (until, original) -> original to until.toLong() * 1000 }

    /** Android marca así lo que todavía se está escribiendo. */
    fun isPending(file: FileEntry): Boolean = file.name.startsWith(".pending-")

    fun isApk(file: FileEntry): Boolean = file.extension == "apk"

    /**
     * Restos de descargas y registros. Se exige antigüedad: uno reciente puede estar escribiéndose todavía. Nunca se
     * marcan solos: por la extensión no se distingue un resto de una descarga en pausa o un registro propio.
     */
    fun isTemporary(file: FileEntry, now: Long): Boolean = file.extension in TEMP_EXTENSIONS && now - file.modifiedAt > TEMP_MIN_AGE

    /** Un instalador sobra cuando esa versión o una posterior ya está instalada. */
    fun classifyApk(file: FileEntry, facts: ApkFacts?): JunkFile {
        val redundant = facts?.installedVersionCode != null && facts.installedVersionCode >= facts.versionCode
        return JunkFile(file, if (redundant) JunkKind.APK_INSTALLED else JunkKind.APK_OTHER, preselected = redundant)
    }

    /** Solo merece la pena calcular el hash de archivos que comparten tamaño exacto. */
    fun duplicateCandidates(files: List<FileEntry>, minBytes: Long = 1024 * 1024): List<List<FileEntry>> =
        files.filter { it.size >= minBytes && !isTrashed(it) }.groupBy { it.size }.values.filter { it.size > 1 }

    /** De cada grupo idéntico se conserva la copia más antigua; el resto se propone, nunca se marca solo. */
    fun duplicates(identical: List<FileEntry>): List<JunkFile> {
        val sorted = identical.sortedWith(compareBy({ it.modifiedAt }, { it.path.length }, { it.path }))
        return sorted.drop(1).map { JunkFile(it, JunkKind.DUPLICATE, preselected = false, keeper = sorted.first()) }
    }

    /**
     * Lo que lleva meses suelto en [downloads]. Solo los archivos de esa carpeta: dentro de otra pueden formar parte de
     * algo, y lo descomprimido conserva fechas antiguas aunque sea de ayer.
     */
    fun oldDownloads(files: List<FileEntry>, found: Collection<JunkFile>, downloads: String, now: Long): List<JunkFile> {
        val taken = found.flatMapTo(HashSet()) { listOfNotNull(it.file.path, it.keeper?.path) }
        return files.filter { it.path.substringBeforeLast('/') == downloads && !it.name.startsWith('.') && now - it.modifiedAt > OLD_DAYS * UnusedApps.DAY && it.path !in taken }
            .map { JunkFile(it, JunkKind.OLD_DOWNLOAD, preselected = false) }
    }

    /** Archivos enormes que no están ya en [found]. La copia que se conserva de un duplicado tampoco se ofrece aquí. */
    fun large(files: List<FileEntry>, found: Collection<JunkFile>): List<JunkFile> {
        val taken = found.flatMapTo(HashSet()) { listOfNotNull(it.file.path, it.keeper?.path) }
        return files.filter { it.size >= LARGE_BYTES && it.path !in taken }.map { JunkFile(it, JunkKind.LARGE, preselected = false) }
    }

    /** Última barrera antes de borrar: un duplicado solo se borra si su original sigue ahí y no va en el mismo lote. */
    fun deletable(batch: List<JunkFile>, isIntact: (FileEntry) -> Boolean): List<JunkFile> {
        val going = batch.mapTo(HashSet()) { it.file.path }
        return batch.filter { junk -> junk.keeper?.let { it.path !in going && isIntact(it) } ?: true }
    }
}
