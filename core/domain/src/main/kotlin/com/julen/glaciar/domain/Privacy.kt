package com.julen.glaciar.domain

/**
 * Permisos delicados, por grupos completos: si quedara uno del grupo, Android podría devolver los demás sin preguntar.
 * El orden es el código que cruza al proceso privilegiado: añadir al final.
 */
enum class Sensitive(private val granting: List<String>, private val rest: List<String> = emptyList(), private val legacy: List<String> = emptyList(), val ops: List<String>) {
    LOCATION_ALWAYS(listOf("ACCESS_BACKGROUND_LOCATION"), ops = listOf("FINE_LOCATION", "COARSE_LOCATION")),
    LOCATION(listOf("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION"), listOf("ACCESS_BACKGROUND_LOCATION"), ops = listOf("FINE_LOCATION", "COARSE_LOCATION")),
    CAMERA(listOf("CAMERA"), ops = listOf("CAMERA")),
    MICROPHONE(listOf("RECORD_AUDIO"), ops = listOf("RECORD_AUDIO")),
    CONTACTS(listOf("READ_CONTACTS", "WRITE_CONTACTS"), listOf("GET_ACCOUNTS"), ops = listOf("READ_CONTACTS", "WRITE_CONTACTS")),
    SMS(listOf("READ_SMS", "RECEIVE_SMS", "SEND_SMS"), listOf("RECEIVE_MMS", "RECEIVE_WAP_PUSH"), ops = listOf("READ_SMS", "RECEIVE_SMS", "SEND_SMS")),
    CALLS(listOf("READ_CALL_LOG", "WRITE_CALL_LOG"), listOf("PROCESS_OUTGOING_CALLS"), ops = listOf("READ_CALL_LOG", "WRITE_CALL_LOG")),
    PHOTOS(
        listOf("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_MEDIA_VISUAL_USER_SELECTED"), listOf("ACCESS_MEDIA_LOCATION"), listOf("READ_EXTERNAL_STORAGE", "WRITE_EXTERNAL_STORAGE"),
        listOf("READ_MEDIA_IMAGES", "READ_MEDIA_VIDEO", "READ_EXTERNAL_STORAGE"),
    );

    /** Todo lo que hay que quitar, con el nombre completo que usa Android. */
    val names: List<String> get() = (granting + rest + legacy).map(::full)

    /** ¿Tiene acceso de verdad? Los permisos antiguos de archivos solo cuentan en apps hechas para Android 12 o anterior. */
    fun isHeld(granted: Set<String>, targetSdk: Int): Boolean = (granting + if (targetSdk <= LEGACY_SDK) legacy else emptyList()).any { full(it) in granted }

    /** ¿No queda nada del grupo que pueda devolver el acceso sin preguntar? */
    fun isGone(granted: Set<String>, targetSdk: Int): Boolean = (granting + rest + if (targetSdk <= LEGACY_SDK) legacy else emptyList()).none { full(it) in granted }

    private fun full(name: String) = "android.permission.$name"

    private companion object { const val LEGACY_SDK = 32 }
}

object AccessTimes {
    /** `Uid u0a204:` o `Uid 1000:`. Las apps duplicadas de Xiaomi viven en otro usuario con el mismo nombre de paquete. */
    private val UID = Regex("""^\s+Uid (?:u(\d+)a?\d*|(\d+)):""")
    private val PACKAGE = Regex("""^\s+Package (\S+):$""")
    private val AGE = Regex("""\(-((?:\d+(?:ms|[dhms]))+)\)""")
    private val PART = Regex("""(\d+)(ms|[dhms])""")

    fun isUseful(line: String): Boolean = "Access:" in line || line.trimStart().let { it.startsWith("Package ") || it.startsWith("Uid ") }

    /** Hace cuántos milisegundos usó cada app la operación por última vez, según `dumpsys appops --op X`. */
    fun parse(text: String, user: Int = 0): Map<String, Long> {
        val last = HashMap<String, Long>()
        var pkg: String? = null
        var mine = true
        for (line in text.lineSequence()) {
            UID.find(line)?.let { m -> mine = (m.groupValues[1].toIntOrNull() ?: ((m.groupValues[2].toIntOrNull() ?: 0) / 100_000)) == user; pkg = null }
            PACKAGE.find(line)?.let { pkg = it.groupValues[1] }
            val owner = pkg ?: continue
            if (!mine || "Access:" !in line) continue
            val age = AGE.find(line)?.groupValues?.get(1)?.let(::millis) ?: continue
            last.merge(owner, age, ::minOf)
        }
        return last
    }

    /** `paquete milisegundos` por línea, para cruzar entre procesos. */
    fun format(ages: Map<String, Long>): String = ages.entries.joinToString("\n") { "${it.key} ${it.value}" }
    fun unformat(text: String): Map<String, Long> = text.lineSequence().mapNotNull { line ->
        line.substringAfter(' ', "").toLongOrNull()?.let { line.substringBefore(' ') to it }
    }.toMap()

    private fun millis(text: String): Long = PART.findAll(text).sumOf { m ->
        m.groupValues[1].toLong() * when (m.groupValues[2]) { "d" -> 86_400_000L; "h" -> 3_600_000L; "m" -> 60_000L; "s" -> 1_000L; else -> 1L }
    }
}

object UidPolicyParser {
    /** `Restrict background blacklisted UIDs: 10123 10200`, o `none`. Null si no es esa respuesta. */
    fun restricted(text: String): Set<Int>? {
        if (!text.contains("UIDs:")) return null
        return text.substringAfter("UIDs:").trim().split(Regex("\\s+")).mapNotNull(String::toIntOrNull).toSet()
    }

    /** `package:com.x uid:10123` de `pm list packages -U`. Un uid compartido tiene varios paquetes: lo que se haga a uno les llega a todos. */
    fun sharing(packageName: String, text: String): Pair<Int, Set<String>>? {
        val uids = text.lineSequence().mapNotNull { line ->
            val name = line.trim().removePrefix("package:").substringBefore(" uid:", "").ifEmpty { return@mapNotNull null }
            line.substringAfter(" uid:").trim().substringBefore(',').toIntOrNull()?.let { name to it }
        }.toMap()
        val uid = uids[packageName]?.takeIf { it % 100_000 >= 10_000 } ?: return null
        return uid to uids.filterValues { it == uid }.keys
    }
}

/** Mensajes DNS mínimos para medir un servidor: una pregunta de tipo A y saber si la respuesta es la suya. */
object DnsMessage {
    fun query(id: Int, name: String): ByteArray {
        val out = ArrayList<Byte>(32)
        fun short(v: Int) { out += (v shr 8).toByte(); out += v.toByte() }
        short(id); short(0x0100); short(1); short(0); short(0); short(0)
        for (label in name.split('.')) {
            require(label.length in 1..63)
            out += label.length.toByte(); label.forEach { out += it.code.toByte() }
        }
        out += 0; short(1); short(1)
        return out.toByteArray()
    }

    /** Respuesta a esa pregunta, sin error y con al menos una dirección. */
    fun answers(id: Int, response: ByteArray): Boolean = response.size >= 12 &&
        (response[0].toInt() and 255 shl 8 or (response[1].toInt() and 255)) == id &&
        response[2].toInt() and 0x80 != 0 && response[3].toInt() and 0x0F == 0 &&
        (response[6].toInt() and 255 shl 8 or (response[7].toInt() and 255)) > 0
}
