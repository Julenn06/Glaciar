package com.julen.glaciar.core.system

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Process
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.annotation.StringRes
import androidx.core.app.NotificationManagerCompat
import com.julen.glaciar.R
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.AccessTimes
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.Sensitive
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** @param lastUsedMs hace cuánto usó el permiso; null si Android no recuerda ningún uso. */
data class PermissionHolder(val app: AppInfo, val lastUsedMs: Long?, val sharedWith: Map<String, String> = emptyMap())

/** @param usesRead falso si no se pudo leer cuándo se usó: no es lo mismo que no haberlo usado. */
data class PermissionAudit(val holders: List<PermissionHolder>, val usesRead: Boolean)

/** Accesos que no son permisos normales y que se dan desde los ajustes de Android. */
enum class SpecialAccess(@StringRes val title: Int, @StringRes val text: Int, val settings: String, val op: String? = null, val permission: String? = null) {
    ACCESSIBILITY(R.string.special_accessibility, R.string.special_accessibility_text, Settings.ACTION_ACCESSIBILITY_SETTINGS),
    NOTIFICATIONS(R.string.special_notifications, R.string.special_notifications_text, Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
    ADMIN(R.string.special_admin, R.string.special_admin_text, Settings.ACTION_SECURITY_SETTINGS),
    OVERLAY(R.string.special_overlay, R.string.special_overlay_text, Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "android:system_alert_window", "android.permission.SYSTEM_ALERT_WINDOW"),
    INSTALL(R.string.special_install, R.string.special_install_text, Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "android:request_install_packages", "android.permission.REQUEST_INSTALL_PACKAGES"),
    FILES(R.string.special_files, R.string.special_files_text, Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION, "android:manage_external_storage", "android.permission.MANAGE_EXTERNAL_STORAGE"),
    USAGE(R.string.special_usage, R.string.special_usage_text, Settings.ACTION_USAGE_ACCESS_SETTINGS, AppOpsManager.OPSTR_GET_USAGE_STATS, "android.permission.PACKAGE_USAGE_STATS"),
}

class PrivacyRepository(
    private val context: Context, private val privileged: Privileged, private val apps: AppsRepository, private val dao: GlaciarDao, private val io: CoroutineDispatcher,
) {
    private val pm = context.packageManager

    /** Apps con cada permiso concedido. Las del sistema solo cuentan si se pueden abrir: el resto es el propio Android. */
    suspend fun audit(): Map<Sensitive, PermissionAudit> = withContext(io) {
        val infos = pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())).associateBy { it.packageName }
        val known = apps.load().filter { it.isEnabled && (!it.isSystem || it.launchable) }
        Sensitive.entries.associateWith { kind ->
            val holders = known.filter { app -> infos[app.packageName]?.let { kind.isHeld(it.granted(), it.targetSdk()) } == true }
            val ages = if (holders.isEmpty()) emptyMap() else privileged.takeIf { Process.myUid() / 100_000 == 0 }?.read(Op.READ_ACCESS + kind.ordinal)?.let(AccessTimes::unformat)
            PermissionAudit(
                holders.map { PermissionHolder(it, ages?.get(it.packageName), apps.sharing(it)) }
                    .sortedWith(compareByDescending<PermissionHolder> { it.lastUsedMs ?: Long.MAX_VALUE }.thenBy { it.app.label.lowercase() }),
                usesRead = ages != null,
            )
        }
    }

    private fun PackageInfo.granted(): Set<String> {
        val flags = requestedPermissionsFlags ?: return emptySet()
        return requestedPermissions.orEmpty().filterIndexedTo(HashSet()) { i, _ -> flags[i] and PackageInfo.REQUESTED_PERMISSION_GRANTED != 0 }
    }

    private fun PackageInfo.targetSdk() = applicationInfo?.targetSdkVersion ?: 0

    /** Se da por quitado cuando PackageManager, que es otra fuente, dice que la app ya no lo tiene. */
    suspend fun revoke(app: AppInfo, kind: Sensitive): OpResult = withContext(io + NonCancellable) {
        // Aquí solo cuentan los papeles imprescindibles: quitarle la ubicación a un lector de notificaciones es justo para lo que sirve esto.
        val roles = apps.activeRoles()
        if (!roles.complete) return@withContext OpResult(false, "roles")
        if ((apps.sharing(app).keys + app.packageName).any { it in roles.essential }) return@withContext OpResult(false, "role")
        val result = privileged.onPackage(Op.REVOKE + kind.ordinal, app.packageName)
        val info = runCatching { pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())) }.getOrNull()
        val ok = info != null && kind.isGone(info.granted(), info.targetSdk())
        if (ok) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.PERMISSION.name, label = app.label, count = 1))
        OpResult(ok, result.detail)
    }

    /** Sin decisión del usuario (modo por defecto) manda el permiso, que puede venir concedido de serie. */
    private fun AppOpsManager.allows(access: SpecialAccess, app: AppInfo): Boolean = when (runCatching { unsafeCheckOpNoThrow(access.op!!, app.uid, app.packageName) }.getOrNull()) {
        AppOpsManager.MODE_ALLOWED -> true
        AppOpsManager.MODE_DEFAULT -> pm.checkPermission(access.permission!!, app.packageName) == PackageManager.PERMISSION_GRANTED
        else -> false
    }

    suspend fun special(): Map<SpecialAccess, List<AppInfo>> = withContext(io) {
        val known = apps.load().filter { it.isEnabled && !it.isSystem }
        val ops = context.getSystemService(AppOpsManager::class.java)
        SpecialAccess.entries.associateWith { access ->
            val holders: Set<String> = when (access) {
                SpecialAccess.ACCESSIBILITY -> context.getSystemService(AccessibilityManager::class.java)
                    .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).mapTo(HashSet()) { it.resolveInfo.serviceInfo.packageName }
                SpecialAccess.NOTIFICATIONS -> NotificationManagerCompat.getEnabledListenerPackages(context)
                SpecialAccess.ADMIN -> context.getSystemService(DevicePolicyManager::class.java).activeAdmins.orEmpty().mapTo(HashSet()) { it.packageName }
                else -> known.filter { ops.allows(access, it) }.mapTo(HashSet()) { it.packageName }
            }
            known.filter { it.packageName in holders }.sortedBy { it.label.lowercase() }
        }
    }
}
