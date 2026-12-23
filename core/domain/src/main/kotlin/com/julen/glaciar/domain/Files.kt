package com.julen.glaciar.domain

data class FileEntry(val path: String, val size: Long, val modifiedAt: Long) {
    val name: String get() = path.substringAfterLast('/')
    val extension: String get() = name.substringAfterLast('.', "").lowercase()
}

enum class JunkKind { APK_INSTALLED, APK_OTHER, TEMPORARY, LARGE, DUPLICATE }

data class JunkFile(val file: FileEntry, val kind: JunkKind, /** Solo se marca de serie lo que se puede volver a generar. */ val preselected: Boolean)

/** Lo que dice una APK suelta frente a lo instalado. */
data class ApkFacts(val packageName: String, val versionCode: Long, val installedVersionCode: Long?)

object JunkRules {
    const val LARGE_BYTES = 200L * 1024 * 1024
    private const val TEMP_MIN_AGE = 2 * UnusedApps.DAY
    private val TEMP_EXTENSIONS = setOf("tmp", "temp", "log", "crdownload", "part", "partial", "dmp")

    fun isApk(file: FileEntry): Boolean = file.extension == "apk"

    /** Restos de descargas y registros. Se exige antigüedad: uno reciente puede estar escribiéndose todavía. */
    fun isTemporary(file: FileEntry, now: Long): Boolean = file.extension in TEMP_EXTENSIONS && now - file.modifiedAt > TEMP_MIN_AGE

    /** Un instalador sobra cuando esa versión o una posterior ya está instalada. */
    fun classifyApk(file: FileEntry, facts: ApkFacts?): JunkFile {
        val redundant = facts?.installedVersionCode != null && facts.installedVersionCode >= facts.versionCode
        return JunkFile(file, if (redundant) JunkKind.APK_INSTALLED else JunkKind.APK_OTHER, preselected = redundant)
    }

    /** Solo merece la pena calcular el hash de archivos que comparten tamaño exacto. */
    fun duplicateCandidates(files: List<FileEntry>, minBytes: Long = 1024 * 1024): List<List<FileEntry>> =
        files.filter { it.size >= minBytes }.groupBy { it.size }.values.filter { it.size > 1 }

    /** De cada grupo idéntico se conserva la copia más antigua; el resto se propone, nunca se marca solo. */
    fun duplicates(identical: List<FileEntry>): List<JunkFile> =
        identical.sortedWith(compareBy({ it.modifiedAt }, { it.path.length }, { it.path })).drop(1)
            .map { JunkFile(it, JunkKind.DUPLICATE, preselected = false) }
}
