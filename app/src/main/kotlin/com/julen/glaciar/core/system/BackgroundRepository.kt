package com.julen.glaciar.core.system

import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.Autostart
import com.julen.glaciar.domain.AutostartParser
import com.julen.glaciar.domain.DozeParser
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** @param autostart null si este móvil no tiene autoarranque gestionable (solo existe en HyperOS). */
data class BackgroundAccess(val exempt: Set<String>, val autostart: Set<String>?)

/** Privilegios que permiten a una app trabajar sin que la abras. */
class BackgroundRepository(private val privileged: Privileged, private val apps: AppsRepository, private val dao: GlaciarDao) {
    suspend fun load(): BackgroundAccess? {
        val exempt = privileged.read(Op.READ_DOZE_EXEMPT)?.let(DozeParser::userExempt) ?: return null
        val autostart = privileged.read(Op.READ_AUTOSTART) ?: return null
        return BackgroundAccess(exempt, AutostartParser.allowed(autostart))
    }

    /** De esta app y este usuario: la lista de todas mezcla las copias de «apps duales». */
    private suspend fun autostart(packageName: String): Autostart? =
        privileged.onPackage(Op.AUTOSTART_STATE, packageName).takeIf { it.ok }?.detail?.let(AutostartParser::state)

    /** Si [packageName] puede arrancar sola. Null si este móvil no lo gestiona: entonces puede. */
    suspend fun canAutostart(packageName: String): Boolean? = autostart(packageName)?.isOn

    /** Cada cambio se da por bueno solo si al volver a leer la lista el sistema lo confirma. */
    suspend fun setExempt(packageName: String, label: String, on: Boolean): OpResult = withContext(NonCancellable) {
        if (!on) apps.blocker(packageName)?.let { return@withContext OpResult(false, it) }
        val result = privileged.onPackage(if (on) Op.DOZE_EXEMPT else Op.DOZE_OPTIMIZE, packageName)
        val now = privileged.read(Op.READ_DOZE_EXEMPT)?.let(DozeParser::userExempt)
        finish(now != null && (packageName in now) == on, result, label, HistoryKind.DOZE.takeIf { !on })
    }

    suspend fun setAutostart(packageName: String, label: String, on: Boolean): OpResult = withContext(NonCancellable) {
        if (!on) apps.blocker(packageName)?.let { return@withContext OpResult(false, it) }
        val result = privileged.onPackage(if (on) Op.AUTOSTART_ON else Op.AUTOSTART_OFF, packageName)
        val now = autostart(packageName)
        finish(result.ok && now != null && (if (on) now.isOn else now.isOff), result, label, HistoryKind.AUTOSTART.takeIf { !on })
    }

    private suspend fun finish(verified: Boolean, result: OpResult, label: String, kind: HistoryKind?): OpResult {
        if (verified && kind != null) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = kind.name, count = 1, label = label))
        return OpResult(verified, result.detail)
    }
}
