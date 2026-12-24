package com.julen.glaciar.domain

/** Ajuste con varios valores posibles, no solo sí o no. El nombre se guarda: no renombrar. */
enum class KnobId { ANIMATION_SPEED, HOME_ANIMATION, STEADY_REFRESH, TOUCH_HOLD, SCREEN_OFF }

/** @param defaultValue lo que aplica Android cuando la clave no existe. Null = no se sabe, y entonces no se afirma nada. */
data class Knob(val id: KnobId, val keys: List<SettingKey>, val options: List<String>, val defaultValue: String?, val requireExisting: Boolean = false) {
    /**
     * Las animaciones comparten apunte con la mejora «el doble de rápidas»: son las mismas claves y solo puede haber un
     * valor original.
     */
    val scope: String get() = if (id == KnobId.ANIMATION_SPEED) TweakId.FAST_ANIMATIONS.scope else "knob:$id"

    fun values(option: String): List<Pair<SettingKey, String>> = keys.map { it to option }
}

/** @param option la elegida de la lista, o null si el móvil tiene otro valor. @param raw ese valor, tal cual. */
data class KnobReading(val option: String?, val raw: String?)

val TweakId.scope: String get() = "tweak:$name"

object Knobs {
    private const val NO_LIMIT = "Infinity"
    const val AUTO = "0"

    /** @param maxHz la frecuencia más alta que admite esta pantalla. */
    fun all(maxHz: Int): List<Knob> = listOfNotNull(
        Knob(KnobId.ANIMATION_SPEED, listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale").map { SettingKey(SettingsTable.GLOBAL, it) }, listOf("0", "0.25", "0.5", "0.75", "1"), "1"),
        Knob(KnobId.HOME_ANIMATION, listOf(SettingKey(SettingsTable.SYSTEM, "miui_home_animation_rate")), listOf("0", "1", "2"), null, requireExisting = true),
        // Un número y no «Infinity», que es lo que escribe Android: HyperOS puede leerlo como entero.
        Knob(KnobId.STEADY_REFRESH, listOf(SettingsAllowList.minRefreshKey), listOf(AUTO, maxHz.toString()), AUTO).takeIf { maxHz > 60 },
        Knob(KnobId.TOUCH_HOLD, listOf(SettingKey(SettingsTable.SECURE, "long_press_timeout")), listOf("200", "250", "300", "400", "600"), "400"),
        Knob(KnobId.SCREEN_OFF, listOf(SettingKey(SettingsTable.SYSTEM, "screen_off_timeout")), listOf("15000", "30000", "60000", "120000", "300000", "600000"), null),
    )

    /**
     * HyperOS decide los hercios con sus propias claves y no hace caso al mínimo de Android. Comprobado en un Xiaomi 17
     * Ultra: con el mínimo a 120 la pantalla baja igual a 60 en reposo, y sin él sube igual a 120 al moverla.
     */
    fun vendorRunsRefresh(current: Map<SettingKey, String?>): Boolean = SettingsAllowList.vendorRefreshKeys.any { !current[it].isNullOrEmpty() }

    /** Null = este móvil no tiene ese ajuste, o lo tiene y no le hace caso. */
    fun read(knob: Knob, current: Map<SettingKey, String?>): KnobReading? {
        if (knob.id == KnobId.STEADY_REFRESH && vendorRunsRefresh(current)) return null
        if (knob.requireExisting && knob.keys.any { current[it] == null }) return null
        val values = knob.keys.map { current[it]?.ifEmpty { null } ?: knob.defaultValue }
        val same = values.first().takeIf { first -> values.all { Tweaks.sameValue(it, first) } } ?: return KnobReading(null, null)
        val top = knob.options.last()
        val option = if (knob.id == KnobId.STEADY_REFRESH) steady(same, top) else knob.options.firstOrNull { Tweaks.sameValue(it, same) }
        return KnobReading(option, same)
    }

    /** La pantalla da 120,00001: por encima de casi el tope es «siempre al máximo», lo escriba quien lo escriba. */
    private fun steady(value: String, top: String): String? {
        if (value == NO_LIMIT) return top
        val hz = value.toFloatOrNull() ?: return null
        return when { hz == 0f -> AUTO; hz >= top.toFloat() - 1 -> top; else -> null }
    }
}

/** Conjunto de ajustes para una forma de usar el móvil. */
enum class ProfileId { FLUID, BALANCED, SAVER }

/**
 * @param knobs valor buscado. @param limits lo mismo, pero solo si ahora es mayor: quien ya apaga la pantalla antes no
 * quiere que se la alarguen. @param on mejoras que activa. @param release las que quita si las puso Glaciar.
 */
data class Profile(val id: ProfileId, val knobs: Map<KnobId, String>, val limits: Map<KnobId, String>, val on: Set<TweakId>, val release: Set<TweakId>)

/** Lo que falta para estar en un modo. */
data class ProfileChanges(val knobs: Map<KnobId, String>, val on: List<Tweak>, val release: List<TweakId>) {
    val count: Int get() = knobs.size + on.size + release.size
}

object Profiles {
    private val recommended = Tweaks.all.filter { it.recommended }.map { it.id }.toSet()
    private val screenOffExtras = setOf(TweakId.NO_ALWAYS_ON, TweakId.NO_TAP_TO_WAKE, TweakId.NO_PICKUP_WAKE, TweakId.NO_SCREEN_WATCH, TweakId.FAST_DOZE)

    fun all(maxHz: Int): List<Profile> = listOf(
        Profile(
            ProfileId.FLUID, mapOf(KnobId.STEADY_REFRESH to "$maxHz", KnobId.HOME_ANIMATION to "2"), mapOf(KnobId.TOUCH_HOLD to "250"),
            Tweaks.all.filter { it.recommended && (it.group == TweakGroup.FLUIDITY || it.group == TweakGroup.DEVELOPER) }.map { it.id }.toSet(), screenOffExtras,
        ),
        Profile(ProfileId.BALANCED, mapOf(KnobId.STEADY_REFRESH to Knobs.AUTO, KnobId.HOME_ANIMATION to "2"), mapOf(KnobId.SCREEN_OFF to "120000"), recommended, screenOffExtras),
        Profile(
            ProfileId.SAVER, mapOf(KnobId.STEADY_REFRESH to Knobs.AUTO), mapOf(KnobId.SCREEN_OFF to "30000"),
            recommended + screenOffExtras + TweakId.NO_WIFI_WAKEUP + TweakId.NO_WINDOW_BLUR, emptySet(),
        ),
    )

    /**
     * Varios modos se pueden cumplir a la vez: manda el último elegido y, si no, del más ahorrador al normal.
     * @param met modos a los que no les falta nada.
     */
    fun active(met: Set<ProfileId>, last: ProfileId?): ProfileId? = last?.takeIf { it in met } ?: listOf(ProfileId.SAVER, ProfileId.FLUID, ProfileId.BALANCED).firstOrNull { it in met }

    fun changes(profile: Profile, tweaks: Map<TweakId, TweakState>, knobs: Map<KnobId, KnobReading>, ours: Set<TweakId>): ProfileChanges {
        val fixed = profile.knobs.filter { (id, value) -> knobs[id]?.let { it.option != value } ?: false }
        val lowered = profile.limits.filter { (id, value) ->
            val reading = knobs[id] ?: return@filter false
            // Sin saber cuánto hay ahora no se puede prometer que baje.
            val now = reading.raw?.toFloatOrNull() ?: return@filter false
            now > value.toFloat()
        }
        // Las animaciones van aquí y no por su lista de valores: así no se le suben a quien las tiene quitadas.
        val on = Tweaks.all.filter { it.id in profile.on && tweaks[it.id] == TweakState.NOT_APPLIED }
        return ProfileChanges(fixed + lowered, on, profile.release.filter { it in ours && tweaks[it] == TweakState.APPLIED })
    }
}

/**
 * Lo que se dejó puesto y ya no está: una actualización de HyperOS, un reinicio u otra app lo han cambiado.
 * @param chosen valor elegido de cada ajuste de varios valores.
 */
object Drift {
    /** @param turnedOff los de [ours] que Glaciar apagó en vez de encender. */
    fun tweaks(states: Map<TweakId, TweakState>, ours: Set<TweakId>, chosen: Map<KnobId, String>, turnedOff: Set<TweakId> = emptySet()): List<TweakId> = ours.filter {
        // El DNS tiene su propio seguimiento, y las animaciones pueden tener otro valor elegido a propósito.
        it != TweakId.AD_BLOCK_DNS && !(it == TweakId.FAST_ANIMATIONS && KnobId.ANIMATION_SPEED in chosen) &&
            states[it] == (if (it in turnedOff) TweakState.APPLIED else TweakState.NOT_APPLIED)
    }

    fun knobs(readings: Map<KnobId, KnobReading>, chosen: Map<KnobId, String>): List<KnobId> =
        chosen.filter { (id, value) -> readings[id]?.let { it.option != value } ?: false }.keys.toList()
}

data class DisplaySize(val width: Int, val height: Int) {
    val short: Int get() = minOf(width, height)
}

/** Lo que hay puesto encima de lo de fábrica. Null = lo de fábrica. Se guarda como texto para poder volver. */
data class DisplayOverride(val size: DisplaySize? = null, val dpi: Int? = null) {
    override fun toString() = "${size?.width ?: 0}x${size?.height ?: 0}@${dpi ?: 0}"

    companion object {
        private val FORMAT = Regex("(\\d{1,5})x(\\d{1,5})@(\\d{1,4})")
        fun parse(text: String): DisplayOverride? {
            val (w, h, dpi) = FORMAT.matchEntire(text)?.destructured ?: return null
            return DisplayOverride(DisplaySize(w.toInt(), h.toInt()).takeIf { it.width > 0 && it.height > 0 }, dpi.toInt().takeIf { it > 0 })
        }
    }
}

data class DisplayNow(val physical: DisplaySize, val physicalDpi: Int, val override: DisplayOverride = DisplayOverride()) {
    val size: DisplaySize get() = override.size ?: physical
    val dpi: Int get() = override.dpi ?: physicalDpi
}

object DisplayRules {
    /** Porcentaje de cada lado. Por debajo del 70 % el texto ya se ve borroso y casi no se ahorra más. */
    val SCALES = listOf(100, 90, 80, 70)
    /** Tamaño de lo que se ve: menos de 100 hace caber más cosas. */
    val ZOOMS = listOf(80, 90, 100, 110, 120)
    /** Lo que dura una prueba sin confirmar antes de volver sola. */
    const val TRIAL_SECONDS = 20
    /** Más estrecho rompe muchas apps; más ancho y el móvil se comporta como una tableta. */
    private val SHORT_SIDE_DP = 320..599

    private val SIZE = Regex("(Physical|Override) size: (\\d{3,5})x(\\d{3,5})")
    private val DENSITY = Regex("(Physical|Override) density: (\\d{2,4})")

    /** Respuestas de `wm size` y `wm density`. Null si no se entiende alguna. */
    fun parse(size: String, density: String): DisplayNow? {
        val sizes = SIZE.findAll(size).associate { it.groupValues[1] to DisplaySize(it.groupValues[2].toInt(), it.groupValues[3].toInt()) }
        val densities = DENSITY.findAll(density).associate { it.groupValues[1] to it.groupValues[2].toInt() }
        return DisplayNow(sizes["Physical"] ?: return null, densities["Physical"] ?: return null, DisplayOverride(sizes["Override"], densities["Override"]))
    }

    /** Pares: con un lado impar algunos codificadores de vídeo fallan al grabar la pantalla. */
    fun size(physical: DisplaySize, scale: Int) = DisplaySize(physical.width * scale / 200 * 2, physical.height * scale / 200 * 2)

    /** Densidad que mantiene el tamaño de las cosas a esa resolución, y luego el tamaño pedido. */
    fun dpi(physicalDpi: Int, scale: Int, zoom: Int): Int = Math.round(physicalDpi * scale / 100f * zoom / 100f)

    fun fewerPixels(scale: Int): Int = 100 - Math.round(scale * scale / 100f)

    /** Null = resolución puesta por otra app, que aquí no se sabría devolver. */
    fun scaleOf(now: DisplayNow): Int? = if (now.size == now.physical) 100 else SCALES.firstOrNull { size(now.physical, it) == now.size }

    fun zoomOf(now: DisplayNow): Int? {
        val scale = scaleOf(now) ?: return null
        return ZOOMS.firstOrNull { kotlin.math.abs(dpi(now.physicalDpi, scale, it) - now.dpi) <= 1 }
    }

    /** Lo que hay que poner para esa combinación. Lo que coincide con lo de fábrica se quita en vez de escribirse encima. */
    fun target(now: DisplayNow, scale: Int, zoom: Int) = DisplayOverride(
        size(now.physical, scale).takeIf { scale != 100 }, dpi(now.physicalDpi, scale, zoom).takeIf { it != now.physicalDpi },
    )

    /** Lo comprueba también el proceso privilegiado: fuera de esto el móvil podría quedar inutilizable. */
    fun isSafe(now: DisplayNow, size: DisplaySize, dpi: Int): Boolean =
        (size == now.physical || SCALES.any { size(now.physical, it) == size }) && dpi in 100..900 && size.short * 160 / dpi in SHORT_SIDE_DP

    /** Los tamaños que caben en este móvil a esa resolución. */
    fun zooms(now: DisplayNow, scale: Int): List<Int> = ZOOMS.filter { isSafe(now, size(now.physical, scale), dpi(now.physicalDpi, scale, it)) }
}

/** Ayudas para programar que se quedan encendidas sin querer: dibujan de más en todas las apps. */
object DebugMarks {
    val PROPERTIES = listOf(
        "debug.layout", "debug.hwui.overdraw", "debug.hwui.profile", "debug.hwui.show_dirty_regions", "debug.hwui.show_layers_updates",
        "debug.hwui.show_non_rect_clip", "debug.egl.force_msaa",
    )
    private val OFF = setOf("", "false", "0")

    /** @param out una línea «nombre=valor» por propiedad. */
    fun active(out: String): List<String> = out.lines().filter { it.substringBefore('=') in PROPERTIES && it.substringAfter('=', "").trim() !in OFF }.map { it.substringBefore('=') }
}

/** Tope de 60 fps que Android pone a los juegos que no piden más. */
object GameCap {
    const val DISABLED = "debug.graphics.game_default_frame_rate.disabled"
    const val RATE = "ro.surface_flinger.game_default_frame_rate_override"

    /** @param out las dos propiedades, una por línea y en ese orden. @return si el tope está quitado. */
    fun isLifted(out: String): Boolean = out.lineSequence().first().trim() == "true"
    /** Lo que Android usa si el fabricante no dice otra cosa es 60. Cero o negativo = este móvil no pone tope. */
    fun limit(out: String): Int? = (out.lineSequence().drop(1).firstOrNull()?.trim()?.toIntOrNull() ?: 60).takeIf { it > 0 }
}
