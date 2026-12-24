package com.julen.glaciar.core.system

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.CutRecord
import com.julen.glaciar.domain.FirewallNow
import com.julen.glaciar.domain.FirewallParser
import com.julen.glaciar.domain.FirewallPlan
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Corta wifi y datos a una app con el cortafuegos del núcleo de Android. No es una VPN: no gasta batería ni ve el
 * tráfico. A cambio se pierde al reiniciar, así que lo elegido se guarda y se repone en cuanto vuelve Shizuku.
 */
class FirewallRepository(
    private val context: Context, private val privileged: Privileged, private val apps: AppsRepository, private val preferences: Preferences,
    private val dao: GlaciarDao, private val io: CoroutineDispatcher,
) {
    private val pm = context.packageManager
    /** Reponer y cambiar no se pueden mezclar: uno encendería lo que el otro acaba de apagar. */
    private val mutex = Mutex()

    /** Lo que aplica el núcleo ahora mismo. Null = este móvil no lo tiene o no se ha podido leer. */
    suspend fun now(): FirewallNow? = privileged.read(Op.READ_FIREWALL)?.let(FirewallParser::parse)

    /** Apps que han pedido poder usar internet. */
    suspend fun online(): Set<String> = withContext(io) {
        pm.getPackagesHoldingPermissions(arrayOf(Manifest.permission.INTERNET), PackageManager.PackageInfoFlags.of(0)).mapTo(HashSet()) { it.packageName }
    }

    suspend fun setCut(app: AppInfo, on: Boolean): OpResult = withContext(NonCancellable) { mutex.withLock { if (on) cut(app) else open(app) } }

    private suspend fun cut(app: AppInfo): OpResult {
        (apps.sharing(app).keys + app.packageName).firstNotNullOfOrNull { apps.blocker(it) }?.let { return OpResult(false, it) }
        val before = now() ?: return OpResult(false, "unreadable")
        val record = CutRecord(app.packageName, app.uid)
        // Antes de tocar nada: si la app muere a medias, el corte que quede en el núcleo tiene que constar en algún sitio.
        preferences.addCut(record)
        if (before.blocks(app.uid)) return OpResult(true, "")
        val result = privileged.onPackage(Op.NET_BLOCK, app.packageName)
        if (result.ok && !before.on) turnOn()
        if (now()?.blocks(app.uid) == true) { record(HistoryKind.CUT, app); return OpResult(true, "") }
        if (app.uid !in before.denied) privileged.onPackage(Op.NET_ALLOW, app.packageName)
        // La nota solo se olvida si el núcleo confirma que no ha quedado cortada. Con Shizuku caído no se sabe, y olvidarla
        // dejaría a la app sin internet y sin nadie que lo dijera.
        if (now()?.let { app.uid !in it.denied } == true) { preferences.forgetCuts(listOf(record)); turnOffIfIdle() }
        return OpResult(false, result.detail)
    }

    private suspend fun open(app: AppInfo): OpResult {
        // Si no estaba cortada, Android responde con un error: lo que cuenta es cómo queda.
        val result = privileged.onPackage(Op.NET_ALLOW, app.packageName)
        val done = now()?.let { app.uid !in it.denied } == true
        if (done) {
            preferences.forgetCuts(preferences.cuts().filter { it.uid == app.uid })
            turnOffIfIdle()
            record(HistoryKind.UNCUT, app)
        }
        return OpResult(done, result.detail)
    }

    private suspend fun record(kind: HistoryKind, app: AppInfo) =
        dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = kind.name, count = 1, label = app.label))

    private suspend fun turnOn() {
        preferences.setFirewallOurs(true)
        privileged.onSystem(Op.FIREWALL_ON)
    }

    /** Solo si lo encendió Glaciar y ya no queda ninguna app instalada que lo use, sea de quien sea. */
    private suspend fun turnOffIfIdle() {
        if (!preferences.isFirewallOurs() || preferences.cuts().isNotEmpty()) return
        val now = now() ?: return
        if (now.on && now.denied.any(::inUse)) return
        if (!now.on || privileged.onSystem(Op.FIREWALL_OFF).ok) preferences.setFirewallOurs(false)
    }

    /** Repone lo que se haya perdido, normalmente tras reiniciar. @return cuántas apps siguen con internet sin deberlo. */
    suspend fun restore(): Int = withContext(io + NonCancellable) { mutex.withLock {
        val all = preferences.cuts()
        val current = all.filter { uidOf(it.packageName) == it.uid }
        // Una archivada conserva su identidad: al recuperarla tiene que seguir cortada.
        val gone = (all - current.toSet()).filter { uidOf(it.packageName, archived = true) != it.uid }
        if (gone.isNotEmpty()) preferences.forgetCuts(gone)
        if (current.isEmpty()) { turnOffIfIdle(); return@withLock 0 }
        val before = now() ?: return@withLock current.size
        val plan = FirewallPlan.restore(current.mapTo(HashSet()) { it.uid }, before)
        current.distinctBy { it.uid }.filter { it.uid in plan.deny }.forEach { privileged.onPackage(Op.NET_BLOCK, it.packageName) }
        if (plan.turnOn) turnOn()
        val after = now()
        val lost = current.count { after?.blocks(it.uid) != true }
        // Repuesto por otro camino (al abrir la app), el aviso de que faltaba ya no es verdad.
        if (lost == 0) NotificationManagerCompat.from(context).cancel(FirewallWorker.ID)
        lost
    } }

    /** Cortes de apps que siguen instaladas, sin necesitar Shizuku. */
    suspend fun pending(): Int = withContext(io) { preferences.cuts().count { uidOf(it.packageName) == it.uid } }

    /** Las que cortó Glaciar; las demás las habrá cortado otra herramienta. */
    suspend fun ours(): Set<Int> = preferences.cuts().mapTo(HashSet()) { it.uid }

    /** Android no deja preguntar por los uid de otro usuario: ante la duda, alguien lo usa. */
    private fun inUse(uid: Int): Boolean = try { pm.getPackagesForUid(uid) != null } catch (_: SecurityException) { true }

    private fun uidOf(packageName: String, archived: Boolean = false): Int? = try {
        pm.getPackageUid(packageName, PackageManager.PackageInfoFlags.of(if (archived && Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) PackageManager.MATCH_ARCHIVED_PACKAGES else 0L))
    } catch (_: PackageManager.NameNotFoundException) { null }
}
