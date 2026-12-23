package com.julen.glaciar.domain

/** Uso de CPU de una app en la última ventana de `dumpsys cpuinfo`. 100 % = un núcleo entero. */
data class CpuUse(val packageName: String, val percent: Float)

object CpuInfoParser {
    private val LINE = Regex("^\\+?\\s*([0-9.]+)% \\d+/([A-Za-z][A-Za-z0-9_.]*)(?::[^:]*)?: ")

    /** Suma los procesos de cada paquete de [installed]; el resto (kernel, servicios nativos) no es accionable. */
    fun parse(dump: String, installed: Set<String>): List<CpuUse> {
        val totals = HashMap<String, Float>()
        for (raw in dump.lineSequence()) {
            val m = LINE.find(raw.trim()) ?: continue
            val pkg = m.groupValues[2]
            if (pkg !in installed) continue
            totals[pkg] = (totals[pkg] ?: 0f) + (m.groupValues[1].toFloatOrNull() ?: continue)
        }
        return totals.map { CpuUse(it.key, it.value) }.sortedByDescending { it.percent }
    }
}

/**
 * RAM física que solo ocupa esta app (RssAnon de /proc): lo que se recupera de verdad al cerrarla. El RSS que enseñan
 * otras apps cuenta varias veces las librerías compartidas. La memoria en swap tampoco se suma: ya está comprimida y en
 * las pruebas contarla triplicaba lo que luego subía la memoria disponible.
 */
data class AppMemory(val uid: Int, val privateBytes: Long, val processes: Int)

object ProcMemoryParser {
    /** Líneas `uid rssAnonKb`, una por proceso, tal como las emite el servicio privilegiado. */
    fun parse(lines: String): Map<Int, AppMemory> {
        val out = HashMap<Int, AppMemory>()
        for (line in lines.lineSequence()) {
            val p = line.split(' ')
            if (p.size != 2) continue
            val uid = p[0].toIntOrNull() ?: continue
            val anon = p[1].toLongOrNull() ?: continue
            val prev = out[uid]
            out[uid] = AppMemory(uid, (prev?.privateBytes ?: 0) + anon * 1024, (prev?.processes ?: 0) + 1)
        }
        return out
    }
}

/** Lee `dumpsys package dexopt`: qué apps siguen sin compilar para este móvil y por eso arrancan más despacio. */
object DexoptParser {
    private val HEADER = Regex("^\\[([A-Za-z0-9_.]+)]$")
    private val STATUS = Regex("^[a-z0-9_]+: \\[status=([a-z-]+)]")
    private val SLOW = setOf("verify", "extract", "run-from-apk", "run-from-vdex")

    /** Paquetes cuyo código principal no tiene compilación guiada por perfil. */
    fun notOptimized(dump: String): Set<String> {
        val seen = HashSet<String>()
        val slow = HashSet<String>()
        var pkg: String? = null
        for (raw in dump.lineSequence()) {
            val line = raw.trim()
            HEADER.find(line)?.let { pkg = it.groupValues[1] }
            val status = STATUS.find(line)?.groupValues?.get(1) ?: continue
            val current = pkg ?: continue
            // Solo cuenta la primera entrada (la APK base): los módulos secundarios cambian en cada arranque.
            if (seen.add(current) && status in SLOW) slow += current
        }
        return slow
    }
}
