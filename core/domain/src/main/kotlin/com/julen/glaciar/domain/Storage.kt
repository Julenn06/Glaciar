package com.julen.glaciar.domain

import kotlin.math.abs

enum class FileCategory { PHOTOS, VIDEOS, AUDIO, DOCUMENTS, INSTALLERS, ARCHIVES, OTHER;
    companion object {
        private val BY_EXTENSION: Map<String, FileCategory> = buildMap {
            listOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "dng", "raw", "avif", "bmp").forEach { put(it, PHOTOS) }
            listOf("mp4", "mkv", "mov", "webm", "3gp", "avi", "m4v", "ts").forEach { put(it, VIDEOS) }
            listOf("mp3", "m4a", "aac", "opus", "ogg", "flac", "wav", "amr").forEach { put(it, AUDIO) }
            listOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "epub", "csv", "odt").forEach { put(it, DOCUMENTS) }
            listOf("apk", "apks", "xapk", "apkm").forEach { put(it, INSTALLERS) }
            listOf("zip", "rar", "7z", "tar", "gz", "iso").forEach { put(it, ARCHIVES) }
        }
        fun of(file: FileEntry): FileCategory = BY_EXTENSION[file.extension] ?: OTHER
    }
}

/** Elemento directo de una carpeta. [file] solo existe si es un archivo; una carpeta suma todo lo que contiene. */
data class StorageNode(val name: String, val path: String, val bytes: Long, val count: Int, val file: FileEntry?)

object StorageMap {
    fun byCategory(files: List<FileEntry>): List<Pair<FileCategory, Long>> =
        files.groupingBy(FileCategory::of).fold(0L) { sum, f -> sum + f.size }.toList().filter { it.second > 0 }.sortedByDescending { it.second }

    /** Contenido directo de [folder], de mayor a menor. */
    fun children(files: List<FileEntry>, folder: String): List<StorageNode> {
        val prefix = "$folder/"
        class Sum(var bytes: Long = 0, var count: Int = 0, var file: FileEntry? = null)
        val sums = LinkedHashMap<String, Sum>()
        for (f in files) {
            if (!f.path.startsWith(prefix)) continue
            val slash = f.path.indexOf('/', prefix.length)
            val name = if (slash < 0) f.path.substring(prefix.length) else f.path.substring(prefix.length, slash)
            val sum = sums.getOrPut(name) { Sum() }
            sum.bytes += f.size; sum.count++
            if (slash < 0) sum.file = f
        }
        return sums.map { (name, s) -> StorageNode(name, prefix + name, s.bytes, s.count, s.file) }.sortedByDescending { it.bytes }
    }
}

enum class ChatMedia { VIDEOS, IMAGES, VOICE, AUDIO, DOCUMENTS, GIFS, STICKERS, STATUSES }

/** Archivos recibidos por mensajería. Lista cerrada de carpetas: las copias de seguridad de los chats nunca aparecen. */
object ChatRules {
    val packages = listOf("com.whatsapp", "com.whatsapp.w4b")
    private val FOLDERS = listOf(
        ".Statuses" to ChatMedia.STATUSES, "Animated Gifs" to ChatMedia.GIFS, "Voice Notes" to ChatMedia.VOICE, "Video Notes" to ChatMedia.VIDEOS,
        "Video" to ChatMedia.VIDEOS, "Images" to ChatMedia.IMAGES, "Audio" to ChatMedia.AUDIO, "Documents" to ChatMedia.DOCUMENTS, "Stickers" to ChatMedia.STICKERS,
    )

    /** Copias de seguridad de los chats, en la carpeta actual o en la antigua `/WhatsApp`. Perderlas es perder las conversaciones. */
    fun isBackup(path: String): Boolean = path.split('/').dropWhile { !it.startsWith("WhatsApp", ignoreCase = true) }
        // A cualquier profundidad: con varias cuentas cada una tiene las suyas en `accounts/<número>/Databases`.
        .drop(1).any { it.equals("Databases", ignoreCase = true) || it.equals("Backups", ignoreCase = true) }

    /** [root] es la raíz del almacenamiento. Null = no es un archivo multimedia de un chat y no se puede tocar. */
    fun classify(root: String, path: String): ChatMedia? {
        val parts = path.removePrefix("$root/Android/media/").takeIf { it != path }?.split('/') ?: return null
        // paquete / WhatsApp / Media / «WhatsApp Video» / … / archivo
        if (parts.size < 5 || parts[0] !in packages || parts[2] != "Media" || parts.any { it == ".." } || parts.last() == ".nomedia") return null
        return FOLDERS.firstOrNull { (name, _) -> parts[3] == name || parts[3].endsWith(" $name") }?.second
    }
}

/** Carpeta que dejó en Android/ una app que ya no está. */
data class Residue(val area: String, val packageName: String, val bytes: Long) {
    /** Android/media guarda fotos, audios y copias de seguridad: puede ser lo único que quede de ellas. */
    val mayHoldMemories: Boolean get() = area == "media"
}

object ResidueRules {
    val AREAS = listOf("data", "obb", "media")

    /** Líneas `área paquete bytes` del proceso privilegiado. */
    fun parse(text: String): List<Residue> = text.lineSequence().mapNotNull { line ->
        val f = line.trim().split(' ')
        if (f.size != 3 || f[0] !in AREAS || !PackageNames.isValid(f[1])) null else Residue(f[0], f[1], f[2].toLongOrNull() ?: return@mapNotNull null)
    }.toList()

    /**
     * Carpetas sin app. El almacenamiento compartido no distingue mayúsculas, así que aquí tampoco: `com.Foo` es la
     * carpeta de `com.foo`. Los archivos de un chat no se ofrecen nunca: quien reinstala WhatsApp recupera de ahí su copia.
     */
    fun orphans(all: List<Residue>, installed: Set<String>): List<Residue> {
        val known = installed.mapTo(HashSet()) { it.lowercase() }
        return all.filter { it.packageName.lowercase() !in known && canDelete(it.area, it.packageName) }.sortedByDescending { it.bytes }
    }

    fun canDelete(area: String, packageName: String): Boolean {
        val name = packageName.lowercase()
        return area in AREAS && PackageNames.isValid(packageName) && !ProtectedPackages.isProtected(name) && !(area == "media" && name in ChatRules.packages)
    }
}

/** @param hash huella visual de 64 bits (dHash). */
data class PhotoPrint(val id: Long, val takenAt: Long, val pixels: Long, val bytes: Long, val hash: Long)

object SimilarPhotos {
    private const val WINDOW_MS = 10 * 60_000L
    private const val MAX_DISTANCE = 8
    /** Por debajo de esto la imagen es casi lisa y su huella no distingue nada: dos fotos oscuras parecerían la misma. */
    private const val MIN_CONTRAST = 24

    /** Compara el brillo de cada punto con el de su derecha en una miniatura de 9×8: aguanta recortes leves y compresión. */
    fun hash(luma: IntArray): Long? {
        require(luma.size == 72)
        if (luma.max() - luma.min() < MIN_CONTRAST) return null
        var bits = 0L
        for (y in 0 until 8) for (x in 0 until 8) bits = (bits shl 1) or (if (luma[y * 9 + x] > luma[y * 9 + x + 1]) 1L else 0L)
        return bits
    }

    fun distance(a: Long, b: Long): Int = java.lang.Long.bitCount(a xor b)

    /** Solo las que tienen otra foto cerca en el tiempo: el resto no puede formar grupo y no hace falta ni abrirlas. */
    fun <T> candidates(photos: List<T>, takenAt: (T) -> Long): List<T> {
        val sorted = photos.sortedBy(takenAt)
        return sorted.filterIndexed { i, p ->
            (i > 0 && takenAt(p) - takenAt(sorted[i - 1]) <= WINDOW_MS) || (i < sorted.lastIndex && takenAt(sorted[i + 1]) - takenAt(p) <= WINDOW_MS)
        }
    }

    /**
     * Agrupa tomas casi iguales hechas con pocos minutos de diferencia. En cada grupo va primero la que se conserva: más
     * resolución y, a igualdad, más peso. Todas se comparan con ella y no con su vecina: en una ráfaga larga cada foto se
     * parece a la siguiente, pero la primera y la última pueden no tener nada que ver.
     */
    fun groups(photos: List<PhotoPrint>): List<List<PhotoPrint>> {
        val byTime = photos.sortedBy { it.takenAt }
        val taken = BooleanArray(byTime.size)
        val best = compareByDescending<Int> { byTime[it].pixels }.thenByDescending { byTime[it].bytes }.thenBy { byTime[it].takenAt }
        return byTime.indices.sortedWith(best).mapNotNull { keeper ->
            if (taken[keeper]) return@mapNotNull null
            taken[keeper] = true
            val near = { i: Int -> i in byTime.indices && abs(byTime[i].takenAt - byTime[keeper].takenAt) <= WINDOW_MS }
            val alike = (generateSequence(keeper - 1) { it - 1 }.takeWhile(near) + generateSequence(keeper + 1) { it + 1 }.takeWhile(near))
                .filter { !taken[it] && distance(byTime[it].hash, byTime[keeper].hash) <= MAX_DISTANCE }.toList()
            alike.forEach { taken[it] = true }
            if (alike.isEmpty()) null else listOf(byTime[keeper]) + alike.sortedWith(best).map(byTime::get)
        }.sortedByDescending { g -> g.drop(1).sumOf { it.bytes } }
    }

    /**
     * De lo marcado, lo que se puede enviar a la papelera ahora. Si la foto que se iba a conservar ya no existe, las
     * demás del grupo dejan de sobrar: enviarlas todas haría perder la toma entera.
     */
    fun sendable(groups: List<List<Long>>, selected: Set<Long>, alive: Set<Long>): Set<Long> {
        val orphaned = groups.filter { g -> g.any { it !in selected && it !in alive } && g.none { it !in selected && it in alive } }.flatten().toSet()
        return selected.filterTo(HashSet()) { it in alive && it !in orphaned }
    }
}
