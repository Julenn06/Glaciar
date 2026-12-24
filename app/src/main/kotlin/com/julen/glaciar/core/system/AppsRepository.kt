package com.julen.glaciar.core.system

import android.app.AppOpsManager
import android.app.WallpaperManager
import android.app.admin.DevicePolicyManager
import android.app.usage.StorageStats
import android.app.usage.StorageStatsManager
import android.app.usage.UsageStats
import android.app.usage.UsageStatsManager
import android.content.ContentValues
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Environment
import android.os.Process
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.MediaStore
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
import com.julen.glaciar.domain.FactoryExtras
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.SettingsAllowList
import com.julen.glaciar.domain.UnusedApps
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

enum class GoneKind { ARCHIVED, REMOVED }

/** @param source la tienda o app que la instaló; null si no consta. */
data class AppFacts(val version: String?, val updatedAt: Long, val source: String?, val archivable: Boolean)

data class GoneApp(val packageName: String, val label: String, val kind: GoneKind)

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

    /** Desde cuándo guarda Android el uso de las apps. Se actualiza en cada [load]. */
    @Volatile var historySince: Long = Long.MAX_VALUE
        private set

    /** Medir el tamaño de cada app es lo más caro: solo se repite si se pide o si la última medida ya es vieja. */
    private val sizes = ConcurrentHashMap<String, Pair<Long, StorageStats>>()

    private fun size(pkg: String, maxAge: Long): StorageStats? {
        val now = SystemClock.elapsedRealtime()
        sizes[pkg]?.let { (at, stats) -> if (now - at < maxAge) return stats }
        return runCatching { storage.queryStatsForPackage(StorageManager.UUID_DEFAULT, pkg, user) }.getOrNull()?.also { sizes[pkg] = now to it }
    }

    /** @param freshSizes vuelve a medir lo que ocupa cada app en vez de aceptar una medida reciente. */
    suspend fun load(freshSizes: Boolean = false): List<AppInfo> = withContext(io) {
        val access = checkUsageAccess()
        val now = System.currentTimeMillis()
        val used = if (access) usage.queryAndAggregateUsageStats(now - HISTORY_DAYS * UnusedApps.DAY, now) else emptyMap()
        historySince = used.values.minOfOrNull { it.firstTimeStamp } ?: Long.MAX_VALUE
        val launchable = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), PackageManager.ResolveInfoFlags.of(0)).mapTo(HashSet()) { it.activityInfo.packageName }
        coroutineScope {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0)).chunked(24).map { chunk ->
                async(parallel) {
                    chunk.mapNotNull { info ->
                        val app = info.applicationInfo ?: return@mapNotNull null
                        if (app.isResourceOverlay || info.packageName == context.packageName) return@mapNotNull null
                        val stats = if (access) size(info.packageName, if (freshSizes) 0 else SIZE_AGE_MS) else null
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
                            launchable = info.packageName in launchable,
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
        runCatching { iconOf(packageName).toBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888).asImageBitmap() }
            .getOrNull()?.also { icons.put(packageName, it) }
    }

    /** Las archivadas y las de fábrica quitadas no están instaladas, pero Android conserva su icono. */
    private fun iconOf(packageName: String): Drawable = runCatching { pm.getApplicationIcon(packageName) }.getOrElse {
        val archived = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) PackageManager.MATCH_ARCHIVED_PACKAGES else 0L
        runCatching { pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong())) }
            .getOrElse { pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(archived)) }.loadIcon(pm)
    }

    /**
     * Copia el instalador a Descargas, para poder volver a instalar justo esta versión. Una app en varias partes se
     * guarda en un `.apks`, el formato que entienden los instaladores. @return el nombre del archivo, o null si no se pudo.
     */
    suspend fun export(app: AppInfo): String? = withContext(io + NonCancellable) {
        val info = pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0))
        val source = info.applicationInfo ?: return@withContext null
        val parts = (listOf(source.sourceDir) + source.splitSourceDirs.orEmpty()).map(::File)
        val name = "${app.packageName}-${info.versionName?.replace(Regex("[^A-Za-z0-9._-]"), "_") ?: info.longVersionCode}" + if (parts.size == 1) ".apk" else ".apks"
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, if (parts.size == 1) "application/vnd.android.package-archive" else "application/octet-stream")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Glaciar")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
        try {
            resolver.openOutputStream(uri)!!.use { out ->
                if (parts.size == 1) parts.single().inputStream().use { it.copyTo(out) }
                else ZipOutputStream(out).use { zip ->
                    zip.setLevel(Deflater.NO_COMPRESSION) // Un APK ya va comprimido.
                    parts.forEach { part -> zip.putNextEntry(ZipEntry(part.name)); part.inputStream().use { it.copyTo(zip) }; zip.closeEntry() }
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }, null, null)
            resolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null } ?: name
        } catch (e: IOException) {
            resolver.delete(uri, null, null) // Una copia a medias parecería buena.
            null
        }
    }

    /** Lee del sistema quién cumple ahora una función que el usuario notaría si se parase. */
    suspend fun activeRoles(): ActiveRoles = withContext(io) {
        val found = HashSet<String>()
        var complete = true
        fun attempt(read: () -> Unit) { try { read() } catch (_: Exception) { complete = false } }
        val resolver = context.contentResolver
        fun components(value: String?) = value.orEmpty().split(':').mapNotNullTo(found) { it.substringBefore('/').takeIf(String::isNotBlank) }
        attempt { components(Settings.Secure.getString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD)) }
        // Trabajan sin abrirse nunca: autorrelleno, contraseñas, asistente, pago por contacto y VPN permanente. Android
        // esconde alguna a las apps normales; esas se leen con Shizuku y, si tampoco se puede, no se da por vacía.
        val hidden = SettingsAllowList.roleKeys.filter { key -> runCatching { components(Settings.Secure.getString(resolver, key.name)) }.isFailure }
        if (hidden.isNotEmpty()) privileged.readSettings(hidden)?.values?.forEach(::components) ?: run { complete = false }
        attempt { pm.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName?.let(found::add) }
        attempt { Telephony.Sms.getDefaultSmsPackage(context)?.let(found::add) }
        attempt { context.getSystemService(TelecomManager::class.java).defaultDialerPackage?.let(found::add) }
        val essential = found.toSet()
        attempt { components(Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)) }
        attempt { found += NotificationManagerCompat.getEnabledListenerPackages(context) }
        attempt { context.getSystemService(DevicePolicyManager::class.java).activeAdmins?.forEach { found += it.packageName } }
        attempt { WallpaperManager.getInstance(context).wallpaperInfo?.packageName?.let(found::add) }
        ActiveRoles(found, essential, complete)
    }

    /**
     * Por qué no se toca una app, o null si se puede. Se mira justo antes de actuar: entre ver la lista y pulsar puede
     * haberse convertido en el teclado, el asistente o la app de mensajes.
     */
    suspend fun blocker(packageName: String): String? {
        if (ProtectedPackages.isProtected(packageName)) return "protected"
        val roles = activeRoles()
        return if (!roles.complete) "roles" else if (packageName in roles.packages) "role" else null
    }

    /** Si Glaciar puede mostrar notificaciones. */
    fun canNotify(): Boolean = context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    /** Las demás apps con la misma identidad (paquete y nombre): Android aplica los permisos y el límite de datos a todas a la vez. */
    fun sharing(app: AppInfo): Map<String, String> = pm.getPackagesForUid(app.uid).orEmpty().filter { it != app.packageName }
        .associateWith { pkg -> runCatching { pm.getApplicationLabel(pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))).toString() }.getOrDefault(pkg) }

    /** Ejecuta y comprueba el estado real en PackageManager: el código de salida de `pm` no es fiable en Android 17. */
    suspend fun uninstall(app: AppInfo): OpResult {
        // De una app de fábrica solo se liberan sus datos: el programa sigue en la partición del sistema.
        val bytes = withContext(io) { size(app.packageName, 0) }?.let { if (app.isSystem) it.dataBytes else it.appBytes + it.dataBytes } ?: 0
        return act(app, Op.UNINSTALL, HistoryKind.UNINSTALL, bytes) { !isInstalled(app.packageName) }
    }

    /** Android borra el programa y deja el icono y los datos: al tocarlo, la tienda lo vuelve a descargar. */
    suspend fun archive(app: AppInfo): OpResult {
        val bytes = withContext(io) { size(app.packageName, 0) }?.appBytes ?: 0
        return act(app, Op.ARCHIVE, HistoryKind.ARCHIVE, bytes) { !isInstalled(app.packageName) && gonePackages().any { it.first.packageName == app.packageName && it.second == GoneKind.ARCHIVED } }
    }

    suspend fun facts(app: AppInfo): AppFacts? = withContext(io) {
        val info = runCatching { pm.getPackageInfo(app.packageName, PackageManager.PackageInfoFlags.of(0)) }.getOrNull() ?: return@withContext null
        val installer = runCatching { pm.getInstallSourceInfo(app.packageName).installingPackageName }.getOrNull()
        val source = installer?.let { runCatching { pm.getApplicationLabel(pm.getApplicationInfo(it, PackageManager.ApplicationInfoFlags.of(0))).toString() }.getOrDefault(it) }
        AppFacts(info.versionName, info.lastUpdateTime, source, isArchivable(app))
    }

    /** Desde Android 17, `pm` solo deja quitar una app de fábrica si se es root. Desactivarla sigue permitido. */
    val canRemoveFactory: Boolean get() = Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN || privileged.isRoot

    /** Solo se puede archivar lo que la tienda que la instaló sabe volver a bajar. */
    suspend fun isArchivable(app: AppInfo): Boolean = withContext(io) {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM && !app.isSystem && runCatching { pm.isAppArchivable(app.packageName) }.getOrDefault(false)
    }

    /** De fábrica, solo las que se pueden quitar desde aquí: Android trae otras sin instalar que nadie ha quitado. */
    private fun gonePackages(): List<Pair<PackageInfo, GoneKind>> = buildList {
        pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong())).forEach { info ->
            val app = info.applicationInfo ?: return@forEach
            if (app.flags and ApplicationInfo.FLAG_INSTALLED == 0 && app.flags and ApplicationInfo.FLAG_SYSTEM != 0 && info.packageName in FactoryExtras.catalog) add(info to GoneKind.REMOVED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(PackageManager.MATCH_ARCHIVED_PACKAGES)).forEach { if (it.archiveTimeMillis > 0) add(it to GoneKind.ARCHIVED) }
        }
    }

    /** Lo que ya no está pero se puede recuperar: apps archivadas y apps de fábrica quitadas para este usuario. */
    suspend fun gone(): List<GoneApp> = withContext(io) {
        gonePackages().distinctBy { it.first.packageName }.map { (info, kind) ->
            GoneApp(info.packageName, info.applicationInfo?.loadLabel(pm)?.toString()?.ifBlank { null } ?: info.packageName, kind)
        }.sortedBy { it.label.lowercase() }
    }

    /** Una archivada la descarga la tienda y tarda: el resultado solo dice que se le ha pedido. Ver [awaitBack]. */
    suspend fun bringBack(app: GoneApp): OpResult = withContext(NonCancellable) {
        val result = privileged.onPackage(if (app.kind == GoneKind.ARCHIVED) Op.UNARCHIVE else Op.INSTALL_EXISTING, app.packageName)
        val ok = if (app.kind == GoneKind.ARCHIVED) result.ok else withContext(io) { isInstalled(app.packageName) }
        if (ok && app.kind != GoneKind.ARCHIVED) recordBack(app)
        OpResult(ok, result.detail)
    }

    /** Espera a que la tienda acabe de instalarla. Si no llega a tiempo no se anota nada: puede haber pedido confirmación. */
    suspend fun awaitBack(app: GoneApp): Boolean = withContext(io) {
        val arrived = withTimeoutOrNull(BACK_TIMEOUT) { while (!isInstalled(app.packageName)) delay(2_000); true } == true
        if (arrived) recordBack(app)
        arrived
    }

    private suspend fun recordBack(app: GoneApp) =
        dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.BROUGHT_BACK.name, count = 1, label = app.label))

    /** Se comprueba con la marca «detenida» que pone Android, no con lo que responde la orden. */
    suspend fun forceStop(packageName: String): Boolean = withContext(NonCancellable) {
        if (blocker(packageName) != null) return@withContext false
        privileged.onPackage(Op.FORCE_STOP, packageName)
        withContext(io) { appInfo(packageName)?.let { it.flags and ApplicationInfo.FLAG_STOPPED != 0 } == true }
    }

    suspend fun disable(app: AppInfo): OpResult = act(app, Op.DISABLE, HistoryKind.DISABLE) { !isEnabled(app.packageName) }
    suspend fun enable(app: AppInfo): OpResult = act(app, Op.ENABLE, HistoryKind.ENABLE) { isEnabled(app.packageName) }
    suspend fun restrict(app: AppInfo): OpResult = act(app, Op.RESTRICT_BACKGROUND, HistoryKind.RESTRICT) { restrictedNow(app.packageName) }
    suspend fun allowBackground(app: AppInfo): OpResult = act(app, Op.ALLOW_BACKGROUND, null) { !restrictedNow(app.packageName) }

    private suspend fun act(app: AppInfo, op: Int, kind: HistoryKind?, bytes: Long = 0, done: () -> Boolean): OpResult = withContext(NonCancellable) {
        if (op != Op.ENABLE && op != Op.ALLOW_BACKGROUND) blocker(app.packageName)?.let { return@withContext OpResult(false, it) }
        val result = privileged.onPackage(op, app.packageName)
        val verified = withContext(io) { done() }
        if (verified && kind != null) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = kind.name, bytes = bytes, count = 1, label = app.label))
        OpResult(verified, result.detail)
    }

    private fun appInfo(pkg: String) = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
    private fun isInstalled(pkg: String) = appInfo(pkg) != null
    private fun isEnabled(pkg: String) = appInfo(pkg)?.enabled == true
    suspend fun isBackgroundRestricted(pkg: String): Boolean = withContext(io) { restrictedNow(pkg) }
    private fun restrictedNow(pkg: String) = appInfo(pkg)?.let(::isRestricted) == true

    private companion object {
        const val HISTORY_DAYS = 365
        const val BACK_TIMEOUT = 5 * 60_000L
        const val SIZE_AGE_MS = 120_000L
        const val ICON_PX = 128
    }
}
