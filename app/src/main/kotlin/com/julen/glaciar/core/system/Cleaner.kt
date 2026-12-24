package com.julen.glaciar.core.system

import android.app.usage.StorageStatsManager
import android.content.Context
import android.os.Process
import android.os.storage.StorageManager
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.AppMemory
import com.julen.glaciar.domain.CpuInfoParser
import com.julen.glaciar.domain.CpuUse
import com.julen.glaciar.domain.Opening
import com.julen.glaciar.domain.ProcMemoryParser
import com.julen.glaciar.domain.StartupRules
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Diferencia medida entre antes y después. [ok] false = la orden no se pudo ejecutar.
 * @param freedBytes null = se ha hecho, pero no se ha podido medir cuánto. @param asked los que se pidieron, para decir «3 de 5».
 */
data class CleanResult(val ok: Boolean, val freedBytes: Long?, val count: Int = 0, val asked: Int = count)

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
    suspend fun trimCaches(automatic: Boolean = false): CleanResult = measured {
        val before = totalCache()
        val result = privileged.onSystem(Op.TRIM_CACHES)
        delay(600) // installd termina de actualizar las cuotas un instante después.
        val after = totalCache()
        val freed = if (before != null && after != null) (before - after).coerceAtLeast(0) else null
        if (result.ok && freed != null && freed > 0) record(HistoryKind.CACHE, freed, 0, automatic)
        CleanResult(result.ok, freed)
    }

    private val mutex = Mutex()

    /** De una en una: el mantenimiento automático y un toque a la vez medirían los dos lo mismo y lo contarían doble. */
    private suspend fun <T> measured(block: suspend () -> T): T = withContext(NonCancellable) { mutex.withLock { block() } }

    suspend fun memoryByUid(): Map<Int, AppMemory>? = privileged.read(Op.READ_PROCESS_MEMORY)?.takeIf(String::isNotBlank)?.let(ProcMemoryParser::parse)

    /** Cierra procesos en segundo plano y vuelve a medir: solo cuenta la memoria que de verdad ha desaparecido. */
    suspend fun closeBackground(apps: List<AppInfo>, automatic: Boolean = false): CleanResult = measured {
        val before = memoryByUid() ?: return@measured CleanResult(false, null)
        apps.forEach { privileged.onPackage(Op.CLOSE_BACKGROUND, it.packageName) }
        delay(900)
        val after = memoryByUid() ?: return@measured CleanResult(false, null)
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

    suspend fun cpuUse(installed: Set<String>): List<CpuUse>? = privileged.read(Op.READ_CPU)?.let { CpuInfoParser.parse(it, installed) }

    suspend fun notOptimized(): Set<String>? = uncompiled()?.let { it - withoutProfile }

    private suspend fun uncompiled(): Set<String>? = privileged.read(Op.READ_NOT_OPTIMIZED)?.lines()?.filter(String::isNotBlank)?.toSet()

    /** «Success» solo dice que la orden acabó: sin perfil de uso Android deja la app igual. Cuenta lo que queda después. */
    suspend fun compile(app: AppInfo): OpResult = withContext(NonCancellable) {
        val before = uncompiled() ?: return@withContext OpResult(false, "")
        if (app.packageName !in before) return@withContext OpResult(false, "compiled")
        val result = privileged.onPackage(Op.COMPILE, app.packageName)
        val after = uncompiled() ?: return@withContext OpResult(false, "")
        if (app.packageName in after) return@withContext OpResult(false, if (result.ok) "no_profile" else result.detail)
        record(HistoryKind.COMPILE, 0, 1, false)
        OpResult(true, "")
    }

    /** Dos medidas a la vez se estorbarían, por ejemplo al salir de la pantalla y volver a entrar. */
    private val opening = Mutex()

    /**
     * Tiempo de apertura desde cero. Null si no se ha podido medir.
     * @param onRun cuántas aperturas van hechas.
     */
    suspend fun startup(app: AppInfo, onRun: (Int) -> Unit): Opening? = opening.withLock {
        val times = ArrayList<Int>()
        try {
            for (i in 0..StartupRules.MAX_TRIES) {
                val ms = StartupRules.coldMs(privileged.onPackage(Op.OPEN_COLD, app.packageName).detail)
                if (i > 0 && ms != null) times += ms
                onRun(times.size)
                if (times.size == StartupRules.RUNS) break
                delay(SETTLE_MS) // Lo que la app sigue haciendo tras abrirse estorbaría a la siguiente.
            }
        } finally {
            withContext(NonCancellable) { privileged.onSystem(Op.COME_BACK) }
        }
        StartupRules.typical(times)
    }

    /** Android no las compila porque aún no ha reunido perfil de uso: no se vuelven a ofrecer hasta reabrir la app. */
    @Volatile private var withoutProfile: Set<String> = emptySet()

    /** Compila según el perfil de uso y cuenta solo las apps cuyo estado cambió. */
    suspend fun compile(packages: List<String>, onProgress: (Int) -> Unit): CleanResult {
        val before = notOptimized() ?: return CleanResult(false, null)
        var done = 0
        var after: Set<String>? = null
        try {
            for (pkg in packages) {
                privileged.onPackage(Op.COMPILE, pkg)
                onProgress(++done)
            }
        } finally {
            // También si se cancela a mitad: lo ya compilado queda hecho y anotado.
            withContext(NonCancellable) {
                after = notOptimized()
                after?.let { now -> packages.count { it in before && it !in now } }?.takeIf { it > 0 }?.let { record(HistoryKind.COMPILE, 0, it, false) }
            }
        }
        val now = after ?: return CleanResult(false, null)
        withoutProfile = withoutProfile + packages.filter { it in now }
        return CleanResult(true, null, packages.count { it in before && it !in now }, packages.size)
    }

    private suspend fun record(kind: HistoryKind, bytes: Long, count: Int, automatic: Boolean) =
        dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = kind.name, bytes = bytes, count = count, automatic = automatic))

    private companion object { const val SETTLE_MS = 1_500L }
}
