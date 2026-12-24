package com.julen.glaciar.core.system

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Una forma de llegar a una pantalla. Cada versión de HyperOS las mueve: por eso alguna tiene varias. */
sealed interface Door {
    data class Action(val name: String) : Door
    data class Screen(val packageName: String, val activity: String) : Door
}

private fun center(activity: String) = Door.Screen("com.miui.securitycenter", "com.miui.$activity")
private fun settings(activity: String) = Door.Screen("com.android.settings", "com.android.settings.$activity")
private fun action(name: String) = Door.Action(name)

/** Lo que una app no puede cambiar ni con Shizuku. Todo lo demás es un interruptor de Glaciar. */
enum class HiddenPage(vararg val doors: Door) {
    BATTERY_CARE(center("powercenter.nightcharge.ChargerProtectActivity")),
    CHARGING(center("powercenter.charge.ChargeFeatureActivity"), action("com.miui.powercenter.FAST_CHARGE")),
    MEMORY_EXTENSION(action("miui.intent.action.MEMORY_EXTENSION")),
    IMAGE_ENGINE(settings("display.ScreenEnhanceEngineActivity"), settings("display.ScreenEnhanceEngineMemcActivity")),
    REFRESH_BY_APP(Door.Screen("com.xiaomi.misettings", "com.xiaomi.misettings.display.RefreshRate.HighRefreshOptionsActivity")),
    GAME_TURBO(center("gamebooster.ui.GameBoosterMainActivity"), action("com.miui.gamebooster.action.ACCESS_MAINACTIVITY")),
    VENDOR_ADS(settings("ad.AdServiceSettings")),
    ADS_ID(action("com.google.android.gms.settings.ADS_PRIVACY")),
    NOTICE_HISTORY(action("android.settings.NOTIFICATION_HISTORY")),
    HARDWARE_TEST(Door.Screen("com.miui.cit", "com.miui.cit.CitLauncherActivity"), Door.Screen("com.miui.cit", "com.miui.cit.home.HomeActivity")),
}

/** Busca qué pantallas existen de verdad en este móvil. No necesita permisos especiales: solo abre lo que Android deja abrir. */
class ScreensRepository(private val context: Context, private val io: CoroutineDispatcher) {
    private val pm get() = context.packageManager

    /** Las que hay en este móvil, con la forma de abrir cada una. */
    suspend fun available(): Map<HiddenPage, Intent> = withContext(io) {
        HiddenPage.entries.mapNotNull { page -> page.doors.firstNotNullOfOrNull(::intent)?.let { page to it } }.toMap()
    }

    private fun intent(door: Door): Intent? = when (door) {
        is Door.Screen -> ComponentName(door.packageName, door.activity).let { component ->
            val info = try { pm.getActivityInfo(component, PackageManager.ComponentInfoFlags.of(0)) } catch (_: PackageManager.NameNotFoundException) { null }
            if (info != null && isOpen(info)) Intent(Intent.ACTION_MAIN).setComponent(component) else null
        }
        is Door.Action -> Intent(door.name).takeIf { intent ->
            pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))?.activityInfo?.let(::isOpen) == true
        }
    }

    private fun isOpen(info: ActivityInfo) = info.exported && info.isEnabled && (info.permission == null || context.checkSelfPermission(info.permission) == PackageManager.PERMISSION_GRANTED)
}
