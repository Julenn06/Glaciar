package com.julen.glaciar.domain

import kotlin.math.abs

enum class SettingsTable(val id: String) { GLOBAL("global"), SECURE("secure"), SYSTEM("system") }

data class SettingKey(val table: SettingsTable, val name: String)

/** [requireExisting]: clave propia de HyperOS; si el móvil no la tiene, el ajuste no se ofrece en vez de crearla. */
data class SettingTarget(val key: SettingKey, val value: String, val requireExisting: Boolean = false)

/** @param hidden solo se enseña en «Ajustes ocultos»; los recomendados se aplican igual con los demás. */
enum class TweakGroup(val hidden: Boolean = false) { FLUIDITY, BATTERY, PRIVACY, PROCESSOR(true), POWER(true) }

/** El nombre se guarda en la base de datos: no renombrar. */
enum class TweakId {
    FAST_ANIMATIONS, FREEZE_CACHED_APPS, NO_WINDOW_BLUR,
    NO_WIFI_SCAN, NO_BLUETOOTH_SCAN, NO_WIFI_WAKEUP, APP_STANDBY,
    NO_SUGGESTIONS, NO_DIAGNOSTICS, AD_BLOCK_DNS,
    NO_MEMORY_PROFILING, KEEP_ACTIVITIES, NO_DEBUG_MARKS, NO_SPEED_LIMIT,
    NO_IDLE_DATA, ADAPTIVE_BATTERY, NO_STAY_AWAKE, NO_ALWAYS_ON, NO_TAP_TO_WAKE, TETHER_OFFLOAD,
}

/** @param recommended false = cambia algo que se nota o es cuestión de gustos: se ofrece, pero no entra en "aplicar todo". */
data class Tweak(val id: TweakId, val group: TweakGroup, val recommended: Boolean, val targets: List<SettingTarget>)

enum class TweakState { APPLIED, NOT_APPLIED, UNAVAILABLE }

object Tweaks {
    private fun g(name: String) = SettingKey(SettingsTable.GLOBAL, name)
    private fun s(name: String) = SettingKey(SettingsTable.SECURE, name)
    private fun y(name: String) = SettingKey(SettingsTable.SYSTEM, name)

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
        // Opciones de desarrollador que solo gastan. HyperOS trae alguna encendida de fábrica.
        Tweak(TweakId.NO_MEMORY_PROFILING, TweakGroup.PROCESSOR, true, listOf(SettingTarget(g("force_enable_pss_profiling"), "0"))),
        Tweak(TweakId.KEEP_ACTIVITIES, TweakGroup.PROCESSOR, true, listOf(SettingTarget(g("always_finish_activities"), "0"))),
        Tweak(TweakId.NO_DEBUG_MARKS, TweakGroup.PROCESSOR, true, listOf(
            SettingTarget(y("pointer_location"), "0"), SettingTarget(y("show_touches"), "0"), SettingTarget(g("enable_gpu_debug_layers"), "0"),
        )),
        Tweak(TweakId.NO_SPEED_LIMIT, TweakGroup.PROCESSOR, true, listOf(SettingTarget(g("ingress_rate_limit_bytes_per_second"), "-1"))),
        Tweak(TweakId.NO_IDLE_DATA, TweakGroup.POWER, true, listOf(SettingTarget(g("mobile_data_always_on"), "0"))),
        Tweak(TweakId.ADAPTIVE_BATTERY, TweakGroup.POWER, true, listOf(SettingTarget(g("adaptive_battery_management_enabled"), "1"))),
        Tweak(TweakId.NO_STAY_AWAKE, TweakGroup.POWER, true, listOf(SettingTarget(g("stay_on_while_plugged_in"), "0"))),
        Tweak(TweakId.NO_ALWAYS_ON, TweakGroup.POWER, false, listOf(SettingTarget(s("doze_always_on"), "0", requireExisting = true))),
        Tweak(TweakId.NO_TAP_TO_WAKE, TweakGroup.POWER, false, listOf(
            SettingTarget(s("double_tap_to_wake"), "0", requireExisting = true), SettingTarget(s("wake_gesture_enabled"), "0", requireExisting = true),
        )),
        Tweak(TweakId.TETHER_OFFLOAD, TweakGroup.POWER, false, listOf(SettingTarget(g("tether_offload_disabled"), "0"))),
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

    /** Recomendadas que faltan. Quien ha elegido a propósito otra velocidad de animación no tiene nada pendiente. */
    fun pending(states: Map<TweakId, TweakState>, chosen: Map<KnobId, String>): List<Tweak> = all.filter {
        it.recommended && states[it.id] == TweakState.NOT_APPLIED && !(it.id == TweakId.FAST_ANIMATIONS && KnobId.ANIMATION_SPEED in chosen)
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

    /** Android guarda "0.5" o "0.50" según la versión, y la pantalla reescribe 120 como 120,00001: es el mismo valor. «Infinity» también vale. */
    fun sameValue(a: String?, b: String?): Boolean {
        val x = a?.toFloatOrNull()
        val y = b?.toFloatOrNull()
        return if (x != null && y != null) x == y || abs(x - y) < 0.001f else a == b
    }

    /** Valor que aplica Android cuando la clave no existe (AOSP), solo donde es inequívoco. */
    private val DEFAULTS = mapOf(
        "app_standby_enabled" to "1", "disable_window_blurs" to "0", "force_enable_pss_profiling" to "0", "always_finish_activities" to "0",
        "pointer_location" to "0", "show_touches" to "0", "enable_gpu_debug_layers" to "0", "ingress_rate_limit_bytes_per_second" to "-1",
        "mobile_data_always_on" to "1", "adaptive_battery_management_enabled" to "1", "stay_on_while_plugged_in" to "0", "tether_offload_disabled" to "0",
    )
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

    /** El límite de descarga va en bytes por segundo, y -1 es sin límite. */
    private val LONG_NUMBER = Regex("^-?\\d{1,10}$")

    /** Mínimo de la pantalla: por debajo no baja, aunque la imagen esté quieta. */
    val minRefreshKey = SettingKey(SettingsTable.SYSTEM, "min_refresh_rate")

    /** Tasa de refresco: AOSP usa `system/peak_refresh_rate`; HyperOS añade las suyas en `secure`. */
    val refreshKeys = listOf(
        SettingKey(SettingsTable.SYSTEM, "peak_refresh_rate"),
        SettingKey(SettingsTable.SECURE, "miui_refresh_rate"),
        SettingKey(SettingsTable.SECURE, "user_refresh_rate"),
    )
    /** Solo existen donde el fabricante lleva la pantalla a su manera. */
    val vendorRefreshKeys = refreshKeys.filter { it.table == SettingsTable.SECURE }

    private val rules: Map<SettingKey, Regex> = buildMap {
        Tweaks.all.flatMap { it.targets }.forEach { t ->
            put(t.key, when {
                t.key.name.endsWith("_scale") -> SCALE
                t.key.name == "cached_apps_freezer" -> FREEZER
                t.key.name == "private_dns_mode" -> DNS_MODE
                t.key.name == "private_dns_specifier" -> HOST
                t.key.name == "ingress_rate_limit_bytes_per_second" -> LONG_NUMBER
                else -> FLAG
            })
        }
        (refreshKeys + minRefreshKey).forEach { put(it, RATE) }
        put(SettingKey(SettingsTable.SYSTEM, "miui_home_animation_rate"), FLAG)
        // Con mínimo: a cero, cada toque sería una pulsación larga y la pantalla se apagaría nada más encenderla.
        put(SettingKey(SettingsTable.SECURE, "long_press_timeout"), Regex("^[1-9]\\d{2,4}$"))
        put(SettingKey(SettingsTable.SYSTEM, "screen_off_timeout"), Regex("^[1-9]\\d{3,9}$"))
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
