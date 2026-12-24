package com.julen.glaciar.core.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.Settings
import com.julen.glaciar.core.data.Preferences
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Una forma de llegar a una pantalla. Cada versión de HyperOS las mueve: por eso cada una tiene varias. */
sealed interface Door {
    data class Action(val name: String) : Door
    data class Screen(val packageName: String, val activity: String) : Door
    /** Opciones de desarrollador, llevando a la fila con esa clave de Android. */
    data class Developer(val key: String?) : Door
}

enum class PageGroup { SCREEN, SPEED, POWER, DEVELOPER, INSIDE, PRIVACY }

private fun center(activity: String) = Door.Screen("com.miui.securitycenter", "com.miui.$activity")
private fun settings(activity: String) = Door.Screen("com.android.settings", "com.android.settings.$activity")
private fun action(name: String) = Door.Action(name)

/** Pantallas útiles a las que cuesta llegar. El nombre se guarda en favoritos: no renombrar. */
enum class HiddenPage(val group: PageGroup, vararg val doors: Door) {
    REFRESH_RATE(
        PageGroup.SCREEN, action("miui.intent.action.SCREEN_REFRESH"), Door.Screen("com.xiaomi.misettings", "com.xiaomi.misettings.display.RefreshRate.RefreshRateActivity"),
        settings("display.ScreenFpsActivity"),
    ),
    RESOLUTION(PageGroup.SCREEN, settings("display.ScreenResolutionDialogActivity")),
    IMAGE_ENGINE(PageGroup.SCREEN, settings("display.ScreenEnhanceEngineActivity"), settings("display.ScreenEnhanceEngineMemcActivity")),
    ANTI_FLICKER(PageGroup.SCREEN, Door.Screen("com.xiaomi.misettings", "com.xiaomi.misettings.display.AntiFlickerMode.AntiFlickerActivity")),
    EXTRA_DIM(PageGroup.SCREEN, settings("Settings\$ReduceBrightColorsSettingsActivity"), action("android.settings.REDUCE_BRIGHT_COLORS_SETTINGS")),

    GAME_TURBO(PageGroup.SPEED, center("gamebooster.ui.GameBoosterMainActivity"), action("com.miui.gamebooster.action.ACCESS_MAINACTIVITY")),
    GAME_PERFORMANCE(PageGroup.SPEED, center("gamebooster.ui.PerformanceTabActivity")),
    MEMORY_EXTENSION(PageGroup.SPEED, action("miui.intent.action.MEMORY_EXTENSION")),
    ALL_APPS(PageGroup.SPEED, action(Settings.ACTION_MANAGE_ALL_APPLICATIONS_SETTINGS)),

    APP_SAVER(
        PageGroup.POWER, Door.Screen("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"),
        Door.Screen("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsContainerManagementActivity"),
    ),
    AUTOSTART(PageGroup.POWER, center("permcenter.autostart.AutoStartManagementActivity")),
    POWER_MODES(PageGroup.POWER, center("powercenter.PowerMainActivity"), action(Intent.ACTION_POWER_USAGE_SUMMARY)),
    CHARGING(PageGroup.POWER, center("powercenter.charge.ChargeFeatureActivity"), action("com.miui.powercenter.FAST_CHARGE")),
    DOZE_LIST(PageGroup.POWER, action(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)),

    DEVELOPER(PageGroup.DEVELOPER, Door.Developer(null)),
    // Su pantalla propia existe, pero Android 17 la desvía a la lista de apps: se entra por aquí.
    RUNNING_SERVICES(PageGroup.DEVELOPER, Door.Developer("running_apps")),
    DEV_STANDBY(PageGroup.DEVELOPER, Door.Developer("inactive_apps")),
    DEV_BACKGROUND(PageGroup.DEVELOPER, Door.Developer("background_check")),
    DEV_WIFI_SCAN(PageGroup.DEVELOPER, Door.Developer("wifi_scan_throttling")),
    DEV_LOG_SIZE(PageGroup.DEVELOPER, Door.Developer("select_logd_size")),
    DEV_GPU_DRIVER(PageGroup.DEVELOPER, Door.Developer("graphics_driver_dashboard")),
    DEV_CHILD_PROCESSES(PageGroup.DEVELOPER, Door.Developer("disable_phantom_process_monitor")),
    DEV_SHOW_RATE(PageGroup.DEVELOPER, Door.Developer("show_refresh_rate")),

    HARDWARE_TEST(PageGroup.INSIDE, Door.Screen("com.miui.cit", "com.miui.cit.CitLauncherActivity"), Door.Screen("com.miui.cit", "com.miui.cit.home.HomeActivity")),
    RADIO_INFO(PageGroup.INSIDE, Door.Screen("com.android.phone", "com.android.phone.settings.RadioInfo"), settings("RadioInfo")),
    BATTERY_INFO(PageGroup.INSIDE, settings("BatteryInfo")),
    NOTICE_HISTORY(PageGroup.INSIDE, action("android.settings.NOTIFICATION_HISTORY")),
    WIFI_CALLING(PageGroup.INSIDE, action("android.settings.WIFI_CALLING_SETTINGS")),

    ADS_ID(PageGroup.PRIVACY, action("com.google.android.gms.settings.ADS_PRIVACY")),
    REVOCATION(PageGroup.PRIVACY, action("miui.intent.action.APP_PERM_EDITOR_PRIVATE"), center("permcenter.privacymanager.SpecialPermissionInterceptActivity")),
    OVERLAYS(PageGroup.PRIVACY, action(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)),
    WRITE_SETTINGS(PageGroup.PRIVACY, action(Settings.ACTION_MANAGE_WRITE_SETTINGS)),
    NOTICE_ACCESS(PageGroup.PRIVACY, action(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)),
}

/** App del sistema y las pantallas suyas que se dejan abrir desde fuera. */
data class SystemScreens(val packageName: String, val label: String, val activities: List<String>)

/** @param title nombre que le da su app, o el de la clase si no le da ninguno propio. */
data class ScreenEntry(val packageName: String, val activity: String, val title: String) {
    val id: String get() = "$packageName/$activity"
}

/** Busca qué pantallas existen de verdad en este móvil. No necesita permisos especiales: solo abre lo que Android deja abrir. */
class ScreensRepository(private val context: Context, private val preferences: Preferences, private val io: CoroutineDispatcher) {
    private val pm get() = context.packageManager
    val pinned = preferences.pinnedScreens
    suspend fun pinnedNow(): Set<String> = pinned.first()

    /** Las fijadas desde el explorador que siguen existiendo tras una actualización. */
    suspend fun entries(ids: Set<String>): List<ScreenEntry> = withContext(io) {
        ids.filter { '/' in it }.mapNotNull { id ->
            val (packageName, activity) = id.split('/', limit = 2)
            if (intent(packageName, activity) == null) return@mapNotNull null
            titles(SystemScreens(packageName, pm.getApplicationLabel(pm.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))).toString(), listOf(activity))).firstOrNull()
        }.sortedBy { it.title.lowercase() }
    }

    suspend fun setPinned(id: String, value: Boolean) = preferences.setScreenPinned(id, value)

    fun isDeveloperOn(): Boolean = Settings.Global.getInt(context.contentResolver, Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1

    /** Las que hay en este móvil, con la forma de abrir cada una. */
    suspend fun available(): Map<HiddenPage, Intent> = withContext(io) {
        HiddenPage.entries.mapNotNull { page -> page.doors.firstNotNullOfOrNull(::intent)?.let { page to it } }.toMap()
    }

    private fun intent(door: Door): Intent? = when (door) {
        is Door.Screen -> intent(door.packageName, door.activity)
        is Door.Action -> Intent(door.name).takeIf(::opens)
        is Door.Developer -> Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).takeIf(::opens)?.apply {
            // Lo mismo que hace el buscador de Ajustes para bajar hasta una fila y resaltarla.
            if (door.key != null) putExtra(ROW, door.key).putExtra(ARGUMENTS, Bundle().apply { putString(ROW, door.key) })
        }
    }

    private fun opens(intent: Intent) = pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))?.activityInfo?.let(::isOpen) == true

    private fun isOpen(info: ActivityInfo) = info.exported && info.isEnabled && (info.permission == null || context.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)

    /** Null = no existe, está desactivada o su app no la deja abrir desde fuera. */
    fun intent(packageName: String, activity: String): Intent? {
        val component = ComponentName(packageName, activity)
        val info = try { pm.getActivityInfo(component, PackageManager.ComponentInfoFlags.of(0)) } catch (_: PackageManager.NameNotFoundException) { return null }
        return if (isOpen(info)) Intent(Intent.ACTION_MAIN).setComponent(component) else null
    }

    /** Todas las pantallas del sistema que se dejan abrir. Tarda un par de segundos: hay cientos de paquetes. */
    suspend fun explore(): List<SystemScreens> = withContext(io) {
        pm.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0)).filter { it.flags and ApplicationInfo.FLAG_SYSTEM != 0 && it.enabled }.mapNotNull { app ->
            ensureActive()
            val open = activities(app.packageName).filter(::isOpen).map { it.name }
            if (open.isEmpty()) null else SystemScreens(app.packageName, app.loadLabel(pm).toString(), open)
        }.sortedBy { it.label.lowercase() }
    }

    private fun activities(packageName: String): List<ActivityInfo> = try {
        pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(PackageManager.GET_ACTIVITIES.toLong())).activities?.toList().orEmpty()
    } catch (_: PackageManager.NameNotFoundException) { emptyList() }

    /** Los nombres se leen solo de la app que se mira: cada uno abre los recursos de su paquete. */
    suspend fun titles(app: SystemScreens): List<ScreenEntry> = withContext(io) {
        val open = app.activities.toHashSet()
        activities(app.packageName).filter { it.name in open }.map { info ->
            val label = info.loadLabel(pm).toString().trim()
            ScreenEntry(app.packageName, info.name, label.takeIf { it.isNotEmpty() && it != app.label && it != info.name } ?: shortName(info.name))
        }.sortedBy { it.title.lowercase() }
    }

    companion object {
        private const val ROW = ":settings:fragment_args_key"
        private const val ARGUMENTS = ":settings:show_fragment_args"

        fun shortName(activity: String): String = activity.substringAfterLast('.').substringAfterLast('$').removeSuffix("Activity").ifEmpty { activity.substringAfterLast('.') }
    }
}
