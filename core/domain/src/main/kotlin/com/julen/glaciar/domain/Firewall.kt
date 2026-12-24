package com.julen.glaciar.domain

/** @param on si Android está aplicando el corte; con false, los uid de [denied] navegan igual. */
data class FirewallNow(val on: Boolean, val denied: Set<Int>) {
    fun blocks(uid: Int): Boolean = on && uid in denied
}

/**
 * Corte de internet por app con el cortafuegos del propio Android (la cadena «OEM_DENY_3» del núcleo), sin VPN.
 * Lo lee de `dumpsys connectivity trafficcontroller`, que enseña lo que hay de verdad en el núcleo.
 */
object FirewallParser {
    private const val MATCH = "OEM_DENY_3_MATCH"
    private const val CONFIG = "current ownerMatch configuration:"
    private val RULE = Regex("""^\s*(\d+)\s+(.+)$""")

    /** Lo único que hace falta del volcado, que también lleva el tráfico de cada app. */
    fun isUseful(line: String): Boolean = CONFIG in line || MATCH in line

    /** Null si no es ese volcado: no se puede confundir «no lo sé» con «no hay nada cortado». */
    fun parse(text: String): FirewallNow? {
        val config = text.lineSequence().firstOrNull { CONFIG in it } ?: return null
        val denied = text.lineSequence().filter { CONFIG !in it }.mapNotNull { line ->
            RULE.find(line)?.destructured?.let { (uid, matches) -> uid.toIntOrNull()?.takeIf { MATCH in matches.split(' ') } }
        }.toSet()
        return FirewallNow(MATCH in config.substringAfter(CONFIG).split(' '), denied)
    }
}

/**
 * App a la que el usuario ha cortado internet. Lleva el uid porque una reinstalada tiene otro: esa es una decisión
 * nueva, y cortarla sin preguntar parecería una avería.
 */
data class CutRecord(val packageName: String, val uid: Int) {
    override fun toString() = "$packageName:$uid"

    companion object {
        fun parse(text: String): CutRecord? {
            val uid = text.substringAfter(':', "").toIntOrNull() ?: return null
            return CutRecord(text.substringBefore(':'), uid).takeIf { PackageNames.isValid(it.packageName) }
        }
    }
}

/** Lo que hay que hacer para que el núcleo quede como el usuario eligió. */
data class FirewallPlan(val turnOn: Boolean, val deny: Set<Int>) {
    companion object {
        /** El corte vive en el núcleo y se pierde al reiniciar. Solo añade: lo que haya cortado otra herramienta no se toca. */
        fun restore(wanted: Set<Int>, now: FirewallNow): FirewallPlan =
            if (wanted.isEmpty()) FirewallPlan(false, emptySet()) else FirewallPlan(!now.on, wanted - now.denied)
    }
}
