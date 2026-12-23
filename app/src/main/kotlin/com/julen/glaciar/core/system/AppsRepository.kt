package com.julen.glaciar.core.system

import android.app.AppOpsManager
import android.app.WallpaperManager
import android.app.admin.DevicePolicyManager
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Process
import android.os.storage.StorageManager
import android.provider.Settings
import android.provider.Telephony
import android.telecom.TelecomManager
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.app.NotificationManagerCompat
import androidx.core.graphics.drawable.toBitmap
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.ActiveRoles
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.UnusedApps
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

class AppsRepository(
    private val context: Context,
    private val privileged: Privileged,
    private val dao: GlaciarDao,
    private val io: CoroutineDispatcher,
) {
    private val pm = context.packageManager
    private val usage = context.getSystemService(UsageStatsManager::class.java)
    private val storage = context.getSystemService(StorageStatsManager::class.java)
    private val ops = context.getSystemService(AppOpsManager::class.java)
    private val user = Process.myUserHandle()
    /** Cargar etiquetas es lo más lento del inventario; solo cambian si cambia la app. */
    private val labels = ConcurrentHashMap<String, Pair<Long, String>>()
    private val icons = LruCache<String, ImageBitmap>(240)
    private val parallel = io.limitedParallelism(6)

    private val _usageAccess = MutableStateFlow(false)
    /** Android no avisa cuando cambia este permiso: se vuelve a mirar al volver a la app y tras concederlo. */
    val usageAccess: StateFlow<Boolean> = _usageAccess

    fun checkUsageAccess(): Boolean {
        val granted = ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName) == AppOpsManager.MODE_ALLOWED
        _usageAccess.value = granted
        return granted
    }

    suspend fun load(): List<AppInfo> = withContext(io) {
        val access = checkUsageAccess()
        val now = System.currentTimeMillis()
        val used = if (access) usage.queryAndAggregateUsageStats(now - HISTORY_DAYS * UnusedApps.DAY, now) else emptyMap()
        coroutineScope {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0)).chunked(24).map { chunk ->
                async(parallel) {
                    chunk.mapNotNull { info ->
                        val app = info.applicationInfo ?: return@mapNotNull null
                        if (app.isResourceOverlay || info.packageName == context.packageName) return@mapNotNull null
                        val stats = if (access) runCatching { storage.queryStatsForPackage(StorageManager.UUID_DEFAULT, info.packageName, user) }.getOrNull() else null
                        AppInfo(
                            packageName = info.packageName,
                            label = label(app, info.lastUpdateTime),
                            uid = app.uid,
                            isSystem = app.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                            isEnabled = app.enabled,
                            installedAt = info.firstInstallTime,
                            // Con acceso y sin registro: no se ha abierto en todo el historial (0), que no es "no lo sé" (null).
                            lastUsed = if (access) used[info.packageName]?.lastActivity() ?: 0 else null,
                            appBytes = stats?.appBytes,
                            // Android incluye la caché dentro de los datos.
                            dataBytes = stats?.dataBytes,
                            cacheBytes = stats?.cacheBytes,
                            backgroundRestricted = isRestricted(app),
                            disabledByUser = !app.enabled && disabledByUser(app.packageName),
                        )
                    }
                }
            }.awaitAll().flatten()
        }
    }

    /** También cuenta trabajar sin abrirse: música, VPN o un gestor de contraseñas no están abandonados. */
    private fun UsageStats.lastActivity(): Long = maxOf(0, lastTimeUsed, lastTimeVisible, lastTimeForegroundServiceUsed)

    private fun disabledByUser(pkg: String): Boolean = runCatching {
        pm.getApplicationEnabledSetting(pkg) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
    }.getOrDefault(false)

    private fun isRestricted(app: ApplicationInfo): Boolean = runCatching {
        ops.unsafeCheckOpNoThrow("android:run_any_in_background", app.uid, app.packageName) != AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    private fun label(app: ApplicationInfo, updatedAt: Long): String {
        labels[app.packageName]?.let { (at, text) -> if (at == updatedAt) return text }
        val text = app.loadLabel(pm).toString().ifBlank { app.packageName }
        labels[app.packageName] = updatedAt to text
        return text
    }

    fun cachedIcon(packageName: String): ImageBitmap? = icons.get(packageName)

    suspend fun icon(packageName: String): ImageBitmap? = cachedIcon(packageName) ?: withContext(parallel) {
        runCatching { pm.getApplicationIcon(packageName).toBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888).asImageBitmap() }
            .getOrNull()?.also { icons.put(packageName, it) }
    }

    /** Lee del sistema quién cumple ahora una función que el usuario notaría si se parase. */
    suspend fun activeRoles(): ActiveRoles = withContext(io) {
        val found = HashSet<String>()
        val resolver = context.contentResolver
        fun components(value: String?) = value.orEmpty().split(':').mapNotNullTo(found) { it.substringBefore('/').takeIf(String::isNotBlank) }
        runCatching { components(Settings.Secure.getString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD)) }
        // Trabajan sin abrirse nunca: autorrelleno, contraseñas, asistente, pago por contacto y VPN permanente.
        SILENT_ROLES.forEach { key -> runCatching { components(Settings.Secure.getString(resolver, key)) } }
        runCatching { pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.let(found::add) }
        runCatching { Telephony.Sms.getDefaultSmsPackage(context)?.let(found::add) }
        runCatching { context.getSystemService(TelecomManager::class.java).defaultDialerPackage?.let(found::add) }
        val essential = found.toSet()
        runCatching { components(Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)) }
        runCatching { found += NotificationManagerCompat.getEnabledListenerPackages(context) }
        runCatching { context.getSystemService(DevicePolicyManager::class.java).activeAdmins?.forEach { found += it.packageName } }
        runCatching { WallpaperManager.getInstance(context).wallpaperInfo?.packageName?.let(found::add) }
        ActiveRoles(found, essential)
    }

    /** Las demás apps con la misma identidad (paquete y nombre): Android aplica los permisos y el límite de datos a todas a la vez. */
    fun sharing(app: AppInfo): Map<String, String> = pm.getPackagesForUid(app.uid).orEmpty().filter { it != app.packageName }
        .associateWith { pkg -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))).toString() }.getOrDefault(pkg) }

    /** Ejecuta y comprueba el estado real en PackageManager: el código de salida de `pm` no es fiable en Android 17. */
    suspend fun uninstall(app: AppInfo): OpResult = act(app, Op.UNINSTALL, HistoryKind.UNINSTALL, app.totalBytes ?: 0) { !isInstalled(app.packageName) }
    suspend fun disable(app: AppInfo): OpResult = act(app, Op.DISABLE, HistoryKind.DISABLE) { !isEnabled(app.packageName) }
    suspend fun enable(app: AppInfo): OpResult = act(app, Op.ENABLE, HistoryKind.ENABLE) { isEnabled(app.packageName) }
    suspend fun restrict(app: AppInfo): OpResult = act(app, Op.RESTRICT_BACKGROUND, HistoryKind.RESTRICT) { restrictedNow(app.packageName) }
    suspend fun allowBackground(app: AppInfo): OpResult = act(app, Op.ALLOW_BACKGROUND, null) { !restrictedNow(app.packageName) }

    private suspend fun act(app: AppInfo, op: Int, kind: HistoryKind?, bytes: Long = 0, done: () -> Boolean): OpResult {
        if (op != Op.ENABLE && op != Op.ALLOW_BACKGROUND && (ProtectedPackages.isProtected(app.packageName) || app.packageName in activeRoles().packages)) {
            return OpResult(false, "protected")
        }
        val result = privileged.onPackage(op, app.packageName)
        val verified = withContext(io) { done() }
        if (verified && kind != null) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = kind.name, bytes = bytes, count = 1, label = app.label))
        return OpResult(verified, result.detail)
    }

    private fun appInfo(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
    private fun isInstalled(pkg: String) = appInfo(pkg) != null
    private fun isEnabled(pkg: String) = appInfo(pkg)?.enabled == true
    suspend fun isBackgroundRestricted(pkg: String): Boolean = withContext(io) { restrictedNow(pkg) }
    private fun restrictedNow(pkg: String) = appInfo(pkg)?.let(::isRestricted) == true

    private companion object {
        val SILENT_ROLES = listOf(
            "autofill_service", "credential_service", "credential_service_primary", "assistant", "voice_interaction_service",
            "nfc_payment_default_component", "always_on_vpn_app",
        )
        const val HISTORY_DAYS = 365
        const val ICON_PX = 128
    }
}
