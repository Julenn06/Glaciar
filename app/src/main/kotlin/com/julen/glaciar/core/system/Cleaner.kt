package com.julen.glaciar.core.system

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.storage.StorageManager
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.AppMemory
import com.julen.glaciar.domain.CpuInfoParser
import com.julen.glaciar.domain.CpuUse
import com.julen.glaciar.domain.ProcMemoryParser
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Diferencia medida entre antes y después. [ok] false = la orden no se pudo ejecutar. */
data class CleanResult(val ok: Boolean, val freedBytes: Long, val count: Int = 0)

/** Cachés, memoria y compilación: todo lo que se hace sobre el conjunto de apps. */
class Cleaner(
    context: Context,
    private val privileged: Privileged,
    private val dao: GlaciarDao,
    private val io: CoroutineDispatcher,
) {
    private val storage = context.getSystemService(StorageStatsManager::class.java)
    private val user = Process.myUserHandle()

    /** Suma de cachés de todas las apps según Android. Null sin acceso a los datos de uso. */
    suspend fun totalCache(): Long? = withContext(io) {
        runCatching { storage.queryStatsForUser(StorageManager.UUID_DEFAULT, user).cacheBytes }.getOrNull()
    }

    /**
     * Vacía las cachés con el mecanismo del propio sistema. No se puede elegir app: Android reserva el borrado
     * individual a sus Ajustes y, si lo pide `shell`, lo ignora sin avisar (comprobado en Android 17).
     */
    suspend fun trimCaches(automatic: Boolean = false): CleanResult = withContext(NonCancellable) {
        val before = totalCache()
        val result = privileged.onSystem(Op.TRIM_CACHES)
        delay(600) // installd termina de actualizar las cuotas un instante después.
        val after = totalCache()
        val freed = if (before != null && after != null) (before - after).coerceAtLeast(0) else 0
        if (result.ok && freed > 0) record(HistoryKind.CACHE, freed, 0, automatic)
        CleanResult(result.ok, freed)
    }

    suspend fun memoryByUid(): Map<Int, AppMemory>? = privileged.read(Op.READ_PROCESS_MEMORY)?.takeIf(String::isNotBlank)?.let(ProcMemoryParser::parse)

    /** Cierra procesos en segundo plano y vuelve a medir: solo cuenta la memoria que de verdad ha desaparecido. */
    suspend fun closeBackground(apps: List<AppInfo>, automatic: Boolean = false): CleanResult = withContext(NonCancellable) {
        val before = memoryByUid() ?: return@withContext CleanResult(false, 0)
        apps.forEach { privileged.onPackage(Op.CLOSE_BACKGROUND, it.packageName) }
        delay(900)
        val after = memoryByUid() ?: return@withContext CleanResult(false, 0)
        var freed = 0L
        var closed = 0
        apps.map { it.uid }.distinct().forEach { uid ->
            val was = before[uid]?.privateBytes ?: return@forEach
            val now = after[uid]?.privateBytes ?: 0
            // Una app viva puede encoger porque Android comprime su memoria: eso no lo ha liberado Glaciar.
            if (now < was / 2) { freed += was - now; closed++ }
        }
        if (closed > 0) record(HistoryKind.MEMORY, freed, closed, automatic)
        CleanResult(true, freed, closed)
    }

    suspend fun forceStop(packageName: String): Boolean = privileged.onPackage(Op.FORCE_STOP, packageName).ok

    suspend fun cpuUse(installed: Set<String>): List<CpuUse>? = privileged.read(Op.READ_CPU)?.let { CpuInfoParser.parse(it, installed) }

    suspend fun notOptimized(): Set<String>? = privileged.read(Op.READ_NOT_OPTIMIZED)?.lines()?.filter { it.isNotBlank() && it !in withoutProfile }?.toSet()

    /** Android no las compila porque aún no ha reunido perfil de uso: no se vuelven a ofrecer hasta reabrir la app. */
    @Volatile private var withoutProfile: Set<String> = emptySet()

    /** Compila según el perfil de uso y cuenta solo las apps cuyo estado cambió. */
    suspend fun compile(packages: List<String>, onProgress: (Int) -> Unit): CleanResult {
        val before = notOptimized() ?: return CleanResult(false, 0)
        var done = 0
        try {
            for (pkg in packages) {
                privileged.onPackage(Op.COMPILE, pkg)
                onProgress(++done)
            }
        } finally {
            withContext(NonCancellable) { compiledCount(before, packages)?.takeIf { it > 0 }?.let { record(HistoryKind.COMPILE, 0, it, false) } }
        }
        val after = notOptimized() ?: return CleanResult(false, 0)
        withoutProfile = withoutProfile + packages.filter { it in after }
        return CleanResult(true, 0, packages.count { it in before && it !in after })
    }

    private suspend fun compiledCount(before: Set<String>, packages: List<String>): Int? {
        val after = notOptimized() ?: return null
        return packages.count { it in before && it !in after }
    }

    private suspend fun record(kind: HistoryKind, bytes: Long, count: Int, automatic: Boolean) =
        dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = kind.name, bytes = bytes, count = count, automatic = automatic))
}
