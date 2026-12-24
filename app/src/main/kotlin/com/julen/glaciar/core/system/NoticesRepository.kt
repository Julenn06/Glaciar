package com.julen.glaciar.core.system

import android.Manifest
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.NoticeRules
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.UnusedApps
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** @param fixed imprescindible (teléfono, mensajes, Android): se ve cuánto avisa, pero no se silencia desde aquí. @param sharedWith apps a las que también alcanza. */
data class NoticeApp(val app: AppInfo, val count: Int, val allowed: Boolean, val fixed: Boolean, val sharedWith: List<String>, val byGlaciar: Boolean)

/** @param days los que cubre el recuento. */
data class Notices(val days: Int, val apps: List<NoticeApp>)

/** Cuántas notificaciones manda cada app, según el registro de uso de Android, y el permiso para mandarlas. */
class NoticesRepository(
    private val context: Context, private val privileged: Privileged, private val apps: AppsRepository, private val dao: GlaciarDao, private val preferences: Preferences, private val io: CoroutineDispatcher,
) {
    private val pm = context.packageManager

    /** Null = Android no ha dado el registro, que no es lo mismo que ninguna notificación. */
    suspend fun load(): Notices? = withContext(io) {
        val now = System.currentTimeMillis()
        val events = context.getSystemService(UsageStatsManager::class.java).queryEvents(now - NoticeRules.DAYS * UnusedApps.DAY, now) ?: return@withContext null
        val counts = HashMap<String, Int>()
        var first: Long? = null
        val event = UsageEvents.Event()
        while (events.getNextEvent(event)) {
            if (first == null) first = event.timeStamp
            if (event.eventType == NOTIFICATION_SHOWN) counts.merge(event.packageName, 1, Int::plus)
        }
        // El móvil siempre anota algo: sin un solo suceso no hay registro que leer.
        val since = first ?: return@withContext null
        val asking = pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong()))
            .filter { PERMISSION in it.requestedPermissions.orEmpty() }.mapTo(HashSet()) { it.packageName }
        val ours = preferences.muted()
        val essential = apps.activeRoles().essential
        val list = apps.load().filter { it.isEnabled && it.packageName in asking }.map { app ->
            val shared = apps.sharing(app)
            val fixed = (shared.keys + app.packageName).any { it in essential || ProtectedPackages.isProtected(it) }
            NoticeApp(app, counts[app.packageName] ?: 0, isAllowed(app.packageName), fixed, shared.values.toList(), app.packageName in ours)
        }
        Notices(NoticeRules.days(since, now), list)
    }

    fun isAllowed(packageName: String): Boolean = pm.checkPermission(PERMISSION, packageName) == PackageManager.PERMISSION_GRANTED

    /** Null si la app ni siquiera pide poder avisar. */
    suspend fun allowed(packageName: String): Boolean? = withContext(io) {
        runCatching { pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())) }.getOrNull()
            ?.takeIf { PERMISSION in it.requestedPermissions.orEmpty() }?.let { isAllowed(packageName) }
    }

    /** Vale lo que diga PackageManager después, no lo que responda la orden. */
    suspend fun setAllowed(app: AppInfo, on: Boolean): OpResult = withContext(io + NonCancellable) {
        if (!on) {
            // Como en Privacidad, cuentan los papeles imprescindibles: silenciar a un lector de notificaciones no rompe nada.
            val roles = apps.activeRoles()
            if (!roles.complete) return@withContext OpResult(false, "roles")
            val all = apps.sharing(app).keys + app.packageName
            if (all.any { it in roles.essential }) return@withContext OpResult(false, "role")
            if (all.any(ProtectedPackages::isProtected)) return@withContext OpResult(false, "protected")
        }
        val result = privileged.onPackage(if (on) Op.UNMUTE else Op.MUTE, app.packageName)
        val ok = isAllowed(app.packageName) == on
        if (ok) {
            preferences.setMuted(app.packageName, !on)
            dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = (if (on) HistoryKind.UNMUTED else HistoryKind.MUTED).name, count = 1, label = app.label))
        }
        OpResult(ok, result.detail)
    }

    private companion object {
        const val PERMISSION = Manifest.permission.POST_NOTIFICATIONS
        /** `UsageEvents.Event.NOTIFICATION_INTERRUPTION`, sin publicar en el SDK: un aviso nuevo o que ha cambiado a la vista. */
        const val NOTIFICATION_SHOWN = 12
    }
}
