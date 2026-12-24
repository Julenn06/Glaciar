package com.julen.glaciar.domain

import kotlin.math.abs

/** [POLICY] no es una tabla de Android: son estados que se leen y se cambian con su propia orden. */
enum class SettingsTable(val id: String) { GLOBAL("global"), SECURE("secure"), SYSTEM("system"), POLICY("policy") }

data class SettingKey(val table: SettingsTable, val name: String)

/**
 * @param off lo que se pone al quitarlo cuando no hay un original al que volver. Null = se borra la clave; las reparaciones no lo
 * usan, porque solo se pueden deshacer.
 * @param requireExisting si el móvil no tiene la clave, el ajuste no se ofrece en vez de crearla.
 */
data class SettingTarget(val key: SettingKey, val value: String, val off: String?, val requireExisting: Boolean = false)

enum class TweakGroup { FLUIDITY, SCREEN, BATTERY, NETWORK, PRIVACY, NOTICES, DEVELOPER }

/** El nombre se guarda en la base de datos: no renombrar. */
enum class TweakId {
    FAST_ANIMATIONS, FREEZE_CACHED_APPS, NO_WINDOW_BLUR,
    NO_WIFI_SCAN, NO_BLUETOOTH_SCAN, NO_WIFI_WAKEUP, APP_STANDBY,
    NO_SUGGESTIONS, NO_DIAGNOSTICS, AD_BLOCK_DNS,
    NO_MEMORY_PROFILING, KEEP_ACTIVITIES, NO_DEBUG_MARKS, NO_SPEED_LIMIT,
    NO_IDLE_DATA, ADAPTIVE_BATTERY, NO_STAY_AWAKE, NO_ALWAYS_ON, NO_TAP_TO_WAKE, TETHER_OFFLOAD,
    NO_TEXTURES, SPEED_MODE, NO_SCREEN_WATCH, NO_PICKUP_WAKE, HIDE_GESTURE_LINE, SHOW_NET_SPEED, ANY_SPLIT,
    FAST_DOZE, DATA_SAVER, NO_WIFI_TO_DATA, NO_OPEN_WIFI_NOTICE,
    HIDE_LOCK_CONTENT, HIDE_PASSWORDS, NO_SCREEN_READING, CLIPBOARD_NOTICE, NO_CIRCLE_SEARCH, NO_SYSTEM_DOWNLOADS,
    NO_TOUCH_SOUND, NO_LOCK_SOUND, NO_CHARGE_SOUND, NO_TOUCH_VIBRATION, NO_KEY_VIBRATION, NO_BUBBLES, KEEP_NOTICE_HISTORY,
    NO_CHILD_LIMIT,
}

/**
 * @param recommended false = cambia algo que se nota o es cuestión de gustos: se ofrece, pero no entra en "aplicar todo".
 * @param repair arregla algo que nadie querría encender: solo se enseña si hace falta.
 */
data class Tweak(val id: TweakId, val group: TweakGroup, val recommended: Boolean, val targets: List<SettingTarget>, val repair: Boolean = false)

enum class TweakState { APPLIED, NOT_APPLIED, UNAVAILABLE }

object Tweaks {
    val dataSaverKey = SettingKey(SettingsTable.POLICY, "restrict_background")
    /** Lo que contesta `cmd netpolicy get restrict-background`, como «Restrict background status: enabled». Null = no se entiende. */
    fun dataSaver(output: String): String? = when (output.trim().substringAfterLast(' ')) { "enabled" -> "true"; "disabled" -> "false"; else -> null }

    private fun g(name: String, on: String, off: String?, requireExisting: Boolean = false) = SettingTarget(SettingKey(SettingsTable.GLOBAL, name), on, off, requireExisting)
    private fun s(name: String, on: String, off: String?, requireExisting: Boolean = false) = SettingTarget(SettingKey(SettingsTable.SECURE, name), on, off, requireExisting)
    private fun y(name: String, on: String, off: String?, requireExisting: Boolean = false) = SettingTarget(SettingKey(SettingsTable.SYSTEM, name), on, off, requireExisting)
    private fun tweak(id: TweakId, group: TweakGroup, vararg targets: SettingTarget, recommended: Boolean = false, repair: Boolean = false) =
        Tweak(id, group, recommended, targets.toList(), repair)

    /** A los 5 minutos de apagar la pantalla empieza a dormirse, y sin gastar en comprobar antes dónde está. */
    private const val DOZE_SOON = "inactive_to=300000,motion_inactive_to=60000,idle_after_inactive_to=60000"

    val all: List<Tweak> = listOf(
        tweak(
            TweakId.FAST_ANIMATIONS, TweakGroup.FLUIDITY,
            g("window_animation_scale", "0.5", "1"), g("transition_animation_scale", "0.5", "1"), g("animator_duration_scale", "0.5", "1"), recommended = true,
        ),
        tweak(TweakId.FREEZE_CACHED_APPS, TweakGroup.FLUIDITY, g("cached_apps_freezer", "enabled", "disabled"), recommended = true),
        tweak(TweakId.NO_WINDOW_BLUR, TweakGroup.FLUIDITY, g("disable_window_blurs", "1", "0")),
        // El interruptor «Texturas avanzadas» de HyperOS escribe las dos.
        tweak(TweakId.NO_TEXTURES, TweakGroup.FLUIDITY, s("background_blur_enable", "0", "1", true), s("material_style", "-1", "1", true)),
        tweak(TweakId.SPEED_MODE, TweakGroup.FLUIDITY, y("speed_mode", "1", "0", true)),

        tweak(TweakId.NO_ALWAYS_ON, TweakGroup.SCREEN, s("doze_always_on", "0", "1", true)),
        tweak(TweakId.NO_TAP_TO_WAKE, TweakGroup.SCREEN, s("double_tap_to_wake", "0", "1", true), s("wake_gesture_enabled", "0", "1", true)),
        tweak(TweakId.NO_PICKUP_WAKE, TweakGroup.SCREEN, y("pick_up_gesture_wakeup_mode", "0", "1", true)),
        tweak(TweakId.NO_SCREEN_WATCH, TweakGroup.SCREEN, s("adaptive_sleep", "0", "1", true)),
        tweak(TweakId.HIDE_GESTURE_LINE, TweakGroup.SCREEN, g("hide_gesture_line", "1", "0", true)),
        tweak(TweakId.SHOW_NET_SPEED, TweakGroup.SCREEN, y("status_bar_show_network_speed", "1", "0", true)),
        tweak(TweakId.ANY_SPLIT, TweakGroup.SCREEN, g("force_resizable_activities", "1", "0")),

        tweak(TweakId.FAST_DOZE, TweakGroup.BATTERY, g("device_idle_constants", DOZE_SOON, null)),
        tweak(TweakId.APP_STANDBY, TweakGroup.BATTERY, g("app_standby_enabled", "1", "0"), recommended = true),
        tweak(TweakId.ADAPTIVE_BATTERY, TweakGroup.BATTERY, g("adaptive_battery_management_enabled", "1", "0"), recommended = true),
        tweak(TweakId.NO_WIFI_SCAN, TweakGroup.BATTERY, g("wifi_scan_always_enabled", "0", "1"), recommended = true),
        tweak(TweakId.NO_BLUETOOTH_SCAN, TweakGroup.BATTERY, g("ble_scan_always_enabled", "0", "1"), recommended = true),
        // 7 es lo que pone Android: con cargador de pared, por USB o sin cable.
        tweak(TweakId.NO_STAY_AWAKE, TweakGroup.BATTERY, g("stay_on_while_plugged_in", "0", "7"), recommended = true),

        tweak(TweakId.NO_IDLE_DATA, TweakGroup.NETWORK, g("mobile_data_always_on", "0", "1"), recommended = true),
        tweak(TweakId.DATA_SAVER, TweakGroup.NETWORK, SettingTarget(dataSaverKey, "true", "false", requireExisting = true)),
        tweak(TweakId.NO_WIFI_TO_DATA, TweakGroup.NETWORK, y("wifi_assistant", "0", "1", true)),
        tweak(TweakId.NO_WIFI_WAKEUP, TweakGroup.NETWORK, g("wifi_wakeup_enabled", "0", "1")),
        tweak(TweakId.NO_OPEN_WIFI_NOTICE, TweakGroup.NETWORK, g("wifi_networks_available_notification_on", "0", "1", true)),
        tweak(TweakId.TETHER_OFFLOAD, TweakGroup.NETWORK, g("tether_offload_disabled", "0", "1")),

        tweak(TweakId.NO_DIAGNOSTICS, TweakGroup.PRIVACY, s("upload_log_pref", "0", "1", true), s("upload_debug_log_pref", "0", "1", true), recommended = true),
        tweak(TweakId.NO_SUGGESTIONS, TweakGroup.PRIVACY, g("com.miui.home.setting_recommend_app", "0", "1", true), g("toolbox_show_recommend", "0", "1", true), recommended = true),
        // Encenderlo y apagarlo lo lleva [DnsSwitch], que además comprueba que hay internet.
        Tweak(TweakId.AD_BLOCK_DNS, TweakGroup.PRIVACY, false, DnsSwitch.targets(DnsSwitch.AD_BLOCK_HOST).map { (key, value) -> SettingTarget(key, value, null) }),
        tweak(TweakId.HIDE_LOCK_CONTENT, TweakGroup.PRIVACY, s("lock_screen_allow_private_notifications", "0", "1", true)),
        tweak(TweakId.HIDE_PASSWORDS, TweakGroup.PRIVACY, y("show_password", "0", "1")),
        tweak(TweakId.CLIPBOARD_NOTICE, TweakGroup.PRIVACY, s("clipboard_show_access_notifications", "1", "0"), recommended = true),
        tweak(TweakId.NO_SCREEN_READING, TweakGroup.PRIVACY, s("assist_structure_enabled", "0", "1"), s("assist_screenshot_enabled", "0", "1")),
        tweak(TweakId.NO_CIRCLE_SEARCH, TweakGroup.PRIVACY, s("search_all_entrypoints_enabled", "0", "1", true)),

        tweak(TweakId.NO_TOUCH_VIBRATION, TweakGroup.NOTICES, y("haptic_feedback_enabled", "0", "1")),
        tweak(TweakId.NO_KEY_VIBRATION, TweakGroup.NOTICES, y("keyboard_vibration_enabled", "0", "1", true)),
        tweak(TweakId.NO_TOUCH_SOUND, TweakGroup.NOTICES, y("sound_effects_enabled", "0", "1")),
        tweak(TweakId.NO_LOCK_SOUND, TweakGroup.NOTICES, y("lockscreen_sounds_enabled", "0", "1")),
        tweak(TweakId.NO_CHARGE_SOUND, TweakGroup.NOTICES, s("charging_sounds_enabled", "0", "1")),
        tweak(TweakId.NO_BUBBLES, TweakGroup.NOTICES, s("notification_bubbles", "0", "1", true)),
        tweak(TweakId.KEEP_NOTICE_HISTORY, TweakGroup.NOTICES, s("notification_history_enabled", "1", "0")),

        // Opciones de desarrollador que solo gastan. HyperOS trae alguna encendida de fábrica.
        tweak(TweakId.NO_MEMORY_PROFILING, TweakGroup.DEVELOPER, g("force_enable_pss_profiling", "0", "1"), recommended = true),
        tweak(TweakId.NO_SYSTEM_DOWNLOADS, TweakGroup.DEVELOPER, g("ota_disable_automatic_update", "1", "0"), s("auto_download", "0", "1", true)),
        tweak(TweakId.NO_CHILD_LIMIT, TweakGroup.DEVELOPER, g("settings_enable_monitor_phantom_procs", "false", "true")),
        tweak(TweakId.KEEP_ACTIVITIES, TweakGroup.DEVELOPER, g("always_finish_activities", "0", null), recommended = true, repair = true),
        tweak(
            TweakId.NO_DEBUG_MARKS, TweakGroup.DEVELOPER,
            y("pointer_location", "0", null), y("show_touches", "0", null), g("enable_gpu_debug_layers", "0", null), recommended = true, repair = true,
        ),
        tweak(TweakId.NO_SPEED_LIMIT, TweakGroup.DEVELOPER, g("ingress_rate_limit_bytes_per_second", "-1", null), recommended = true, repair = true),
    )

    fun of(id: TweakId): Tweak = all.first { it.id == id }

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

    /** El estado que tendría si se devolviera lo guardado: dice si Glaciar lo encendió o lo apagó. */
    fun original(tweak: Tweak, current: Map<SettingKey, String?>, saved: List<OriginalSetting>): TweakState = state(tweak, current + saved.associate { it.key to it.value })

    /** Las reparaciones ya hechas no se enseñan: apagarlas sería estropear algo. */
    fun isShown(tweak: Tweak, state: TweakState?, ours: Boolean): Boolean = state != null && state != TweakState.UNAVAILABLE && (!tweak.repair || ours || state == TweakState.NOT_APPLIED)

    /**
     * Recomendadas que faltan. Lo que se ha elegido a propósito no está pendiente: ni otra velocidad de animación, ni
     * [declined], lo que se ha apagado con su interruptor.
     */
    fun pending(states: Map<TweakId, TweakState>, chosen: Map<KnobId, String>, declined: Set<TweakId> = emptySet()): List<Tweak> = all.filter {
        it.recommended && states[it.id] == TweakState.NOT_APPLIED && it.id !in declined && !(it.id == TweakId.FAST_ANIMATIONS && KnobId.ANIMATION_SPEED in chosen)
    }

    /** Lo que falta por cambiar: lo que ya está bien no se toca ni se guarda para deshacerlo. */
    fun pendingTargets(tweak: Tweak, current: Map<SettingKey, String?>): List<SettingTarget> =
        targetsFor(tweak, current).filterNot { matches(it, current[it.key]) }

    /** Lo que hay que escribir para quitarlo. */
    fun offTargets(tweak: Tweak, current: Map<SettingKey, String?>): List<Pair<SettingKey, String?>> = targetsFor(tweak, current).map { it.key to it.off }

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
        "show_password" to "1", "assist_structure_enabled" to "1", "assist_screenshot_enabled" to "1", "clipboard_show_access_notifications" to "1",
        "notification_history_enabled" to "0", "force_resizable_activities" to "0", "ota_disable_automatic_update" to "0",
        "settings_enable_monitor_phantom_procs" to "true", "haptic_feedback_enabled" to "1", "sound_effects_enabled" to "1", "lockscreen_sounds_enabled" to "1",
        "charging_sounds_enabled" to "1",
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

    private val BOOLEAN = Regex("^(true|false)$")
    /** Tiempos del reposo, como «inactive_to=300000,idle_after_inactive_to=60000». El fabricante puede traer los suyos, y hay que poder devolverlos. */
    private val IDLE_TIMES = Regex("^(?=.{3,1500}$)[a-z_]{1,60}=[0-9a-z.+-]{1,30}(,[a-z_]{1,60}=[0-9a-z.+-]{1,30})*$")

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
                t.key.name == "device_idle_constants" -> IDLE_TIMES
                t.key.name == "settings_enable_monitor_phantom_procs" || t.key.table == SettingsTable.POLICY -> BOOLEAN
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
    fun canWrite(key: SettingKey, value: String?): Boolean = rules[key]?.let { if (value == null) key.table != SettingsTable.POLICY else it.matches(value) } ?: false
}
