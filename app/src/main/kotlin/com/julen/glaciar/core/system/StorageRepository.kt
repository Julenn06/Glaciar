package com.julen.glaciar.core.system

import android.app.usage.StorageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.storage.StorageManager
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.Residue
import com.julen.glaciar.domain.ResidueRules
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

data class StorageSpace(val total: Long, val used: Long)

class StorageRepository(private val context: Context, private val privileged: Privileged, private val dao: GlaciarDao, private val io: CoroutineDispatcher) {
    suspend fun space(): StorageSpace? = withContext(io) {
        val stats = context.getSystemService(StorageStatsManager::class.java)
        runCatching { StorageSpace(stats.getTotalBytes(StorageManager.UUID_DEFAULT), stats.getTotalBytes(StorageManager.UUID_DEFAULT) - stats.getFreeBytes(StorageManager.UUID_DEFAULT)) }.getOrNull()
    }

    /** Null = no se pudo leer. Se cruza con la lista de apps de Android y con la del proceso privilegiado. */
    suspend fun leftovers(): List<Residue>? {
        val raw = privileged.read(Op.READ_LEFTOVERS) ?: return null
        val installed = withContext(io) {
            context.packageManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong())).mapTo(HashSet()) { it.packageName }
        }
        return ResidueRules.orphans(ResidueRules.parse(raw), installed)
    }

    /** Cuenta como borrado lo que el proceso privilegiado confirma y ya no aparece: una app reinstalada también desaparece de la lista. */
    suspend fun deleteLeftovers(targets: List<Residue>): CleanResult = withContext(NonCancellable) {
        val confirmed = targets.filter { target ->
            val op = when (target.area) { "data" -> Op.DELETE_DATA_LEFTOVER; "obb" -> Op.DELETE_OBB_LEFTOVER; else -> Op.DELETE_MEDIA_LEFTOVER }
            privileged.onPackage(op, target.packageName).ok
        }
        val left = leftovers()?.mapTo(HashSet()) { it.area to it.packageName }
        val gone = if (left == null) emptyList() else confirmed.filter { (it.area to it.packageName) !in left }
        val freed = gone.sumOf { it.bytes }
        if (gone.isNotEmpty()) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.LEFTOVERS.name, bytes = freed, count = gone.size))
        CleanResult(gone.size == targets.size, freed, gone.size, targets.size)
    }
}
