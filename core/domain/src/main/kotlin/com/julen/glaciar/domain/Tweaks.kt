package com.julen.glaciar.domain

enum class SettingsTable(val id: String) { GLOBAL("global"), SECURE("secure"), SYSTEM("system") }

data class SettingKey(val table: SettingsTable, val name: String)

/** [requireExisting]: clave propia de HyperOS; si el móvil no la tiene, el ajuste no se ofrece en vez de crearla. */
data class SettingTarget(val key: SettingKey, val value: String, val requireExisting: Boolean = false)

enum class TweakGroup { FLUIDITY, BATTERY, PRIVACY }

enum class TweakId {
    FAST_ANIMATIONS, FREEZE_CACHED_APPS, NO_WINDOW_BLUR,
    NO_WIFI_SCAN, NO_BLUETOOTH_SCAN, NO_WIFI_WAKEUP, APP_STANDBY,
    NO_SUGGESTIONS, NO_DIAGNOSTICS, AD_BLOCK_DNS,
}

/** @param recommended false = cambia algo que se nota o es cuestión de gustos: se ofrece, pero no entra en "aplicar todo". */
data class Tweak(val id: TweakId, val group: TweakGroup, val recommended: Boolean, val targets: List<SettingTarget>)

enum class TweakState { APPLIED, NOT_APPLIED, UNAVAILABLE }

object Tweaks {
    private fun g(name: String) = SettingKey(SettingsTable.GLOBAL, name)
    private fun s(name: String) = SettingKey(SettingsTable.SECURE, name)

    val all: List<Tweak> = listOf(
        Tweak(TweakId.FAST_ANIMATIONS, TweakGroup.FLUIDITY, true, listOf(
            SettingTarget(g("window_animation_scale"), "0.5"),
            SettingTarget(g("transition_animation_scale"), "0.5"),
            SettingTarget(g("animator_duration_scale"), "0.5"),
        )),
        Tweak(TweakId.FREEZE_CACHED_APPS, TweakGroup.FLUIDITY, true, listOf(SettingTarget(g("cached_apps_freezer"), "enabled"))),
        Tweak(TweakId.NO_WINDOW_BLUR, TweakGroup.FLUIDITY, false, listOf(SettingTarget(g("disable_window_blurs"), "1"))),
        Tweak(TweakId.NO_WIFI_SCAN, TweakGroup.BATTERY, true, listOf(SettingTarget(g("wifi_scan_always_enabled"), "0"))),
        Tweak(TweakId.NO_BLUETOOTH_SCAN, TweakGroup.BATTERY, true, listOf(SettingTarget(g("ble_scan_always_enabled"), "0"))),
        Tweak(TweakId.NO_WIFI_WAKEUP, TweakGroup.BATTERY, false, listOf(SettingTarget(g("wifi_wakeup_enabled"), "0"))),
        Tweak(TweakId.APP_STANDBY, TweakGroup.BATTERY, true, listOf(SettingTarget(g("app_standby_enabled"), "1"))),
        Tweak(TweakId.NO_SUGGESTIONS, TweakGroup.PRIVACY, true, listOf(
            SettingTarget(g("com.miui.home.setting_recommend_app"), "0", requireExisting = true),
            SettingTarget(g("toolbox_show_recommend"), "0", requireExisting = true),
        )),
        Tweak(TweakId.NO_DIAGNOSTICS, TweakGroup.PRIVACY, true, listOf(
            SettingTarget(s("upload_log_pref"), "0", requireExisting = true),
            SettingTarget(s("upload_debug_log_pref"), "0", requireExisting = true),
        )),
        Tweak(TweakId.AD_BLOCK_DNS, TweakGroup.PRIVACY, false, listOf(
            *DnsSwitch.targets(DnsSwitch.AD_BLOCK_HOST).map { (key, value) -> SettingTarget(key, value) }.toTypedArray(),
        )),
    )

    fun targetsFor(tweak: Tweak, current: Map<SettingKey, String?>): List<SettingTarget> =
        tweak.targets.filter { !it.requireExisting || current[it.key] != null }

    fun state(tweak: Tweak, current: Map<SettingKey, String?>): TweakState {
        val targets = targetsFor(tweak, current)
        return when {
            targets.isEmpty() -> TweakState.UNAVAILABLE
            targets.all { matches(it, current[it.key]) } -> TweakState.APPLIED
            else -> TweakState.NOT_APPLIED
        }
    }

    /** Lo que falta por cambiar: lo que ya está bien no se toca ni se guarda para deshacerlo. */
    fun pendingTargets(tweak: Tweak, current: Map<SettingKey, String?>): List<SettingTarget> =
        targetsFor(tweak, current).filterNot { matches(it, current[it.key]) }

    private fun matches(target: SettingTarget, value: String?): Boolean {
        val effective = value ?: DEFAULTS[target.key.name] ?: return false
        // Quien tiene las animaciones a 0 (accesibilidad) ya va más rápido: subirlas a 0,5 sería empeorarlo.
        if (target.key.name.endsWith("_scale")) return (effective.toFloatOrNull() ?: return false) <= target.value.toFloat()
        return sameValue(effective, target.value)
    }

    /** Android guarda "0.5" o "0.50" según la versión: los números se comparan como números. */
    fun sameValue(a: String?, b: String?): Boolean {
        val x = a?.toFloatOrNull()
        val y = b?.toFloatOrNull()
        return if (x != null && y != null) x == y else a == b
    }

    /** Valor que aplica Android cuando la clave no existe (AOSP), solo donde es inequívoco. */
    private val DEFAULTS = mapOf("app_standby_enabled" to "1", "disable_window_blurs" to "0")
}

/**
 * Claves y valores que el proceso privilegiado acepta escribir. Todo lo demás se rechaza: ni un fallo en la app podría
 * usarlo para cambiar otro ajuste del sistema.
 */
object SettingsAllowList {
    private val SCALE = Regex("^(\\d{1,2}(\\.\\d{1,8})?|\\.\\d{1,8})$")
    private val FLAG = Regex("^-?\\d{1,3}$")
    private val FREEZER = Regex("^(enabled|disabled|device_default)$")
    private val DNS_MODE = Regex("^(off|opportunistic|hostname)$")
    private val HOST = Regex("^(?=.{4,253}$)([A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+[A-Za-z]{2,63}$")
    /** AOSP guarda tasas como "120.00001" o "Infinity" (sin límite): hay que poder devolverlas tal cual. */
    private val RATE = Regex("^(\\d{1,3}(\\.\\d{1,8})?|Infinity)$")

    /** Tasa de refresco: AOSP usa `system/peak_refresh_rate`; HyperOS añade las suyas en `secure`. */
    val refreshKeys = listOf(
        SettingKey(SettingsTable.SYSTEM, "peak_refresh_rate"),
        SettingKey(SettingsTable.SECURE, "miui_refresh_rate"),
        SettingKey(SettingsTable.SECURE, "user_refresh_rate"),
    )

    private val rules: Map<SettingKey, Regex> = buildMap {
        Tweaks.all.flatMap { it.targets }.forEach { t ->
            put(t.key, when {
                t.key.name.endsWith("_scale") -> SCALE
                t.key.name == "cached_apps_freezer" -> FREEZER
                t.key.name == "private_dns_mode" -> DNS_MODE
                t.key.name == "private_dns_specifier" -> HOST
                else -> FLAG
            })
        }
        refreshKeys.forEach { put(it, RATE) }
    }

    /** Quién rellena contraseñas, paga o hace de asistente. Android no deja leer algunas a una app; escribirlas, nunca. */
    val roleKeys = listOf(
        "autofill_service", "credential_service", "credential_service_primary", "assistant", "voice_interaction_service",
        "nfc_payment_default_component", "always_on_vpn_app",
    ).map { SettingKey(SettingsTable.SECURE, it) }

    fun canRead(key: SettingKey): Boolean = key in rules || key in roleKeys
    /** Un valor null significa borrar la clave (volver al valor de fábrica). */
    fun canWrite(key: SettingKey, value: String?): Boolean = rules[key]?.let { value == null || it.matches(value) } ?: false
}
