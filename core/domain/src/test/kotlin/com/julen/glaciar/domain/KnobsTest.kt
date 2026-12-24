package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class KnobsTest {
    private fun knob(id: KnobId) = Knobs.all(120).first { it.id == id }
    private fun keys(id: KnobId, vararg values: String?) = knob(id).keys.zip(values.toList()).toMap()
    private fun option(id: KnobId, vararg values: String?) = Knobs.read(knob(id), keys(id, *values))

    @Test fun `reconoce la opcion elegida y no inventa si el valor es otro`() {
        assertEquals(KnobReading("0.5", ".5"), option(KnobId.ANIMATION_SPEED, ".5", "0.5", "0.50"))
        assertEquals(KnobReading(null, null), option(KnobId.ANIMATION_SPEED, "1.0", "0.5", "0.5"))
        assertEquals(KnobReading("1", "1"), option(KnobId.ANIMATION_SPEED, null, null, null))
        assertEquals(KnobReading("600000", "600000"), option(KnobId.SCREEN_OFF, "600000"))
        assertEquals(KnobReading(null, "2147483647"), option(KnobId.SCREEN_OFF, "2147483647"))
        assertEquals(KnobReading(null, null), option(KnobId.SCREEN_OFF, null), "sin clave no se sabe cuánto tarda")
        assertNull(option(KnobId.HOME_ANIMATION, null), "un móvil sin esa clave de HyperOS no ofrece el ajuste")
    }

    @Test fun `pantalla al maximo la escriba quien la escriba`() {
        for (value in listOf("120", "120.0", "120.00001", "Infinity")) assertEquals("120", option(KnobId.STEADY_REFRESH, value)?.option, value)
        for (value in listOf("0", "0.0", null)) assertEquals("0", option(KnobId.STEADY_REFRESH, value)?.option, "$value")
        assertNull(option(KnobId.STEADY_REFRESH, "60")?.option)
    }

    @Test fun `si los hercios los lleva HyperOS no se ofrece un minimo que ignora`() {
        val min = mapOf<SettingKey, String?>(SettingsAllowList.minRefreshKey to "0")
        assertEquals("0", Knobs.read(knob(KnobId.STEADY_REFRESH), min)?.option)
        for (key in SettingsAllowList.vendorRefreshKeys) assertNull(Knobs.read(knob(KnobId.STEADY_REFRESH), min + (key to "120")), key.name)
        assertFalse(Knobs.vendorRunsRefresh(min + (SettingKey(SettingsTable.SYSTEM, "peak_refresh_rate") to "120")), "esa la tiene cualquier Android")
        val now = readings("0", "2", "0.5", "300", "60000") - KnobId.STEADY_REFRESH
        assertFalse(KnobId.STEADY_REFRESH in Profiles.changes(profile(ProfileId.FLUID), states(), now, emptySet()).knobs)
    }

    @Test fun `todas las opciones se pueden escribir y los valores reales del movil devolver`() {
        for (knob in Knobs.all(120)) for (option in knob.options) for ((key, value) in knob.values(option)) assertTrue(SettingsAllowList.canWrite(key, value), "$key=$value")
        for (tweak in Tweaks.all) for (t in tweak.targets) assertTrue(SettingsAllowList.canWrite(t.key, t.value), "${t.key}")
        for ((id, real) in listOf(KnobId.SCREEN_OFF to "2147483647", KnobId.TOUCH_HOLD to "1500", KnobId.STEADY_REFRESH to "Infinity")) assertTrue(SettingsAllowList.canWrite(knob(id).keys.first(), real))
        assertTrue(SettingsAllowList.canWrite(SettingKey(SettingsTable.GLOBAL, "ingress_rate_limit_bytes_per_second"), "1875000"))
        for (bad in listOf("1; reboot", "0", "-1", "500")) assertFalse(SettingsAllowList.canWrite(SettingKey(SettingsTable.SYSTEM, "screen_off_timeout"), bad), bad)
        for (bad in listOf("0", "-1", "50")) assertFalse(SettingsAllowList.canWrite(SettingKey(SettingsTable.SECURE, "long_press_timeout"), bad), bad)
        assertFalse(SettingsAllowList.canWrite(SettingKey(SettingsTable.GLOBAL, "adb_enabled"), "0"))
    }

    @Test fun `al pasar de una opcion a otra deshacer vuelve al valor del usuario`() = runBlocking {
        val key = knob(KnobId.TOUCH_HOLD).keys.first()
        val phone = FakePhone(key to "300")
        assertTrue(phone.settings.apply("k", listOf(key to "250"), phone.now()))
        assertTrue(phone.settings.apply("k", listOf(key to "200"), phone.now()))
        assertEquals("200", phone.values[key]); assertEquals(listOf("300"), phone.saved("k").map { it.value })
        assertTrue(phone.settings.restore("k")); assertEquals("300", phone.values[key])
    }

    @Test fun `si alguien lo cambio entretanto el original es el suyo`() = runBlocking {
        val key = knob(KnobId.TOUCH_HOLD).keys.first()
        val phone = FakePhone(key to "300")
        phone.settings.apply("k", listOf(key to "250"), phone.now())
        phone.values[key] = "600"
        assertTrue(phone.settings.apply("k", listOf(key to "200"), phone.now()))
        assertTrue(phone.settings.restore("k")); assertEquals("600", phone.values[key])
    }

    @Test fun `volver a mano al valor de antes no deja nada por deshacer`() = runBlocking {
        val key = knob(KnobId.TOUCH_HOLD).keys.first()
        val phone = FakePhone(key to "300")
        phone.settings.apply("k", listOf(key to "250"), phone.now())
        assertTrue(phone.settings.apply("k", listOf(key to "300"), phone.now()))
        assertEquals("300", phone.values[key]); assertTrue(phone.saved("k").isEmpty())
    }

    @Test fun `si falla a medias vuelve a la opcion anterior y nunca pierde el original`() = runBlocking {
        val key = knob(KnobId.TOUCH_HOLD).keys.first()
        val phone = FakePhone(key to "400")
        phone.settings.apply("k", listOf(key to "250"), phone.now())
        phone.writable = false
        assertFalse(phone.settings.apply("k", listOf(key to "200"), phone.now()))
        assertEquals("250", phone.values[key]); assertEquals(listOf("400"), phone.saved("k").map { it.value })
        phone.writable = true
        assertTrue(phone.settings.apply("k", listOf(key to "600"), phone.now()))
        assertTrue(phone.settings.restore("k")); assertEquals("400", phone.values[key])
    }

    @Test fun `si la app muere entre apuntar y escribir, o justo despues, el original sigue siendo el del usuario`() = runBlocking {
        val key = knob(KnobId.TOUCH_HOLD).keys.first()
        for (there in listOf("250", "200")) {
            val phone = FakePhone(key to there)
            phone.save("k", 0, OriginalSetting(key, "400", setOf("250", "200")))
            assertTrue(phone.settings.apply("k", listOf(key to "600"), phone.now()))
            assertTrue(phone.settings.restore("k")); assertEquals("400", phone.values[key], there)
        }
    }

    @Test fun `un apunte de la version anterior tambien vale`() = runBlocking {
        val key = knob(KnobId.ANIMATION_SPEED).keys.first()
        val phone = FakePhone(key to "0.5")
        phone.save("k", 0, OriginalSetting(key, "1.0"))
        assertTrue(phone.settings.apply("k", listOf(key to "0.25"), phone.now(), legacy = mapOf(key to "0.5")))
        assertTrue(phone.settings.restore("k")); assertEquals("1.0", phone.values[key])
    }

    @Test fun `la pantalla reescribe el valor con decimales y sigue siendo nuestro`() = runBlocking {
        val key = SettingsAllowList.minRefreshKey
        val phone = FakePhone(key to "0")
        phone.settings.apply("k", listOf(key to "120"), phone.now())
        phone.values[key] = "120.00001"
        assertTrue(phone.settings.apply("k", listOf(key to "60"), phone.now()))
        assertTrue(phone.settings.restore("k")); assertEquals("0", phone.values[key])
    }

    @Test fun `aceptar la orden sin obedecerla no cuenta como deshecho`() = runBlocking {
        val key = knob(KnobId.TOUCH_HOLD).keys.first()
        val phone = FakePhone(key to "400")
        phone.settings.apply("k", listOf(key to "250"), phone.now())
        phone.deaf = true
        assertFalse(phone.settings.restore("k")); assertEquals(listOf("400"), phone.saved("k").map { it.value })
        phone.deaf = false
        assertTrue(phone.settings.restore("k")); assertEquals("400", phone.values[key])
    }

    @Test fun `volver a poner lo que ha cambiado una actualizacion conserva el original`() = runBlocking {
        val key = knob(KnobId.TOUCH_HOLD).keys.first()
        val phone = FakePhone(key to "300")
        phone.settings.apply("k", listOf(key to "250"), phone.now())
        phone.values[key] = "400"
        assertTrue(phone.settings.apply("k", listOf(key to "250"), phone.now(), again = true))
        assertEquals("250", phone.values[key])
        assertTrue(phone.settings.restore("k")); assertEquals("300", phone.values[key])
    }

    @Test fun `si falla una clave las demas vuelven a lo que habia puesto la persona`() = runBlocking {
        val keys = knob(KnobId.ANIMATION_SPEED).keys
        val phone = FakePhone(*keys.map { it to "1.0" }.toTypedArray())
        phone.settings.apply("k", keys.map { it to "0.5" }, phone.now())
        phone.values[keys[0]] = "0.25"; phone.values[keys[1]] = "1.0"; phone.values[keys[2]] = "1.0"
        phone.locked += keys[2]
        assertFalse(phone.settings.apply("k", keys.map { it to "0.5" }, phone.now()))
        assertEquals(listOf("0.25", "1.0", "1.0"), keys.map { phone.values[it] })
    }

    @Test fun `una clave que el sistema recrea con su valor de fabrica cuenta como devuelta`() = runBlocking {
        val key = knob(KnobId.TOUCH_HOLD).keys.first()
        val phone = FakePhone(key to null)
        phone.settings.apply("k", listOf(key to "250"), phone.now())
        phone.remade = "400"
        assertTrue(phone.settings.restore("k")); assertEquals("400", phone.values[key]); assertTrue(phone.saved("k").isEmpty())
    }

    @Test fun `con orden no se toca el siguiente si el anterior no ha vuelto de verdad`() = runBlocking {
        val (host, mode) = DnsSwitch.keys
        val phone = FakePhone(host to null, mode to "off")
        phone.settings.apply("dns", DnsSwitch.targets("dns.google"), phone.now(), Link.ORDERED)
        phone.ignored += mode
        assertFalse(phone.settings.restore("dns", Link.ORDERED))
        assertEquals("dns.google", phone.values[host]); assertEquals(2, phone.saved("dns").size)
    }

    @Test fun `60 reescrito con decimales sigue siendo la frecuencia del modo frio`() {
        assertTrue(Tweaks.sameValue("60.000004", CoolingPolicy.SLOW_RATE)); assertFalse(Tweaks.sameValue("60.1", CoolingPolicy.SLOW_RATE))
    }

    private fun states(vararg off: TweakId) = Tweaks.all.associate { it.id to if (it.id in off) TweakState.NOT_APPLIED else TweakState.APPLIED }
    private fun readings(refresh: String, home: String, animation: String, touch: String, screen: String) = mapOf(
        KnobId.STEADY_REFRESH to KnobReading(refresh, refresh), KnobId.HOME_ANIMATION to KnobReading(home, home), KnobId.ANIMATION_SPEED to KnobReading(animation, animation),
        KnobId.TOUCH_HOLD to KnobReading(touch, touch), KnobId.SCREEN_OFF to KnobReading(screen, screen),
    )
    private fun profile(id: ProfileId) = Profiles.all(120).first { it.id == id }

    @Test fun `un modo solo cambia lo que falta y nunca alarga lo que ya es corto`() {
        val now = readings(refresh = "0", home = "2", animation = "0.25", touch = "300", screen = "600000")
        val fluid = Profiles.changes(profile(ProfileId.FLUID), states(TweakId.NO_MEMORY_PROFILING), now, emptySet())
        assertEquals(mapOf(KnobId.STEADY_REFRESH to "120", KnobId.TOUCH_HOLD to "250"), fluid.knobs)
        assertEquals(listOf(TweakId.NO_MEMORY_PROFILING), fluid.on.map { it.id })
        val noMotion = now + (KnobId.ANIMATION_SPEED to KnobReading(null, null)) + (KnobId.SCREEN_OFF to KnobReading(null, null))
        assertTrue(Profiles.changes(profile(ProfileId.SAVER), states(), noMotion, emptySet()).knobs.isEmpty(), "sin saber cuánto hay no promete bajarlo")
        val saver = Profiles.changes(profile(ProfileId.SAVER), states(), now + (KnobId.SCREEN_OFF to KnobReading("15000", "15000")), emptySet())
        assertEquals(0, saver.count, "15 s ya es menos que 30")
    }

    @Test fun `si se cumplen varios modos manda el ultimo elegido`() {
        // En HyperOS no hay mínimo de pantalla: tras «Máxima fluidez», «Equilibrado» no tiene nada que cambiar.
        val now = readings("0", "2", "0.5", "250", "60000") - KnobId.STEADY_REFRESH
        val met = ProfileId.entries.filter { Profiles.changes(profile(it), states(), now, emptySet()).count == 0 }.toSet()
        assertEquals(setOf(ProfileId.FLUID, ProfileId.BALANCED), met)
        assertEquals(ProfileId.BALANCED, Profiles.active(met, ProfileId.BALANCED)); assertEquals(ProfileId.FLUID, Profiles.active(met, ProfileId.FLUID))
        assertEquals(ProfileId.FLUID, Profiles.active(met, null)); assertEquals(ProfileId.FLUID, Profiles.active(met, ProfileId.SAVER), "el elegido ya no se cumple")
        assertNull(Profiles.active(emptySet(), ProfileId.FLUID))
    }

    @Test fun `un modo solo quita lo que puso Glaciar`() {
        val now = readings("120", "2", "0.5", "250", "60000")
        assertEquals(emptyList(), Profiles.changes(profile(ProfileId.FLUID), states(), now, emptySet()).release)
        assertEquals(listOf(TweakId.NO_ALWAYS_ON), Profiles.changes(profile(ProfileId.FLUID), states(), now, setOf(TweakId.NO_ALWAYS_ON)).release)
    }

    @Test fun `un movil sin una clave no cuenta como cambio pendiente`() {
        val now = readings("0", "2", "0.5", "300", "60000") - KnobId.HOME_ANIMATION
        assertEquals(0, Profiles.changes(profile(ProfileId.BALANCED), states(), now, emptySet()).count)
    }

    @Test fun `avisa de lo que se ha deshecho y no de lo elegido a proposito`() {
        val ours = setOf(TweakId.NO_WIFI_SCAN, TweakId.FAST_ANIMATIONS, TweakId.AD_BLOCK_DNS, TweakId.NO_IDLE_DATA)
        val states = states(TweakId.NO_WIFI_SCAN, TweakId.FAST_ANIMATIONS, TweakId.AD_BLOCK_DNS)
        assertEquals(listOf(TweakId.NO_WIFI_SCAN), Drift.tweaks(states, ours, mapOf(KnobId.ANIMATION_SPEED to "0.75")))
        assertEquals(listOf(TweakId.NO_WIFI_SCAN, TweakId.FAST_ANIMATIONS), Drift.tweaks(states, ours, emptyMap()))
        val now = readings("0", "2", "0.75", "300", "60000")
        assertEquals(listOf(KnobId.STEADY_REFRESH), Drift.knobs(now, mapOf(KnobId.STEADY_REFRESH to "120", KnobId.ANIMATION_SPEED to "0.75")))
    }

    private val xiaomi = DisplayNow(DisplaySize(1200, 2608), 480)

    @Test fun `lee la pantalla con y sin cambios`() {
        assertEquals(xiaomi, DisplayRules.parse("Physical size: 1200x2608", "Physical density: 480"))
        assertEquals(DisplayNow(DisplaySize(1200, 2608), 480, DisplayOverride(DisplaySize(1080, 2346), 432)), DisplayRules.parse("Physical size: 1200x2608\nOverride size: 1080x2346", "Physical density: 480\nOverride density: 432"))
        assertNull(DisplayRules.parse("Error", "Physical density: 480"))
    }

    @Test fun `bajar la resolucion mantiene el tamano de las cosas`() {
        assertEquals(DisplaySize(1080, 2346), DisplayRules.size(xiaomi.physical, 90))
        assertEquals(432, DisplayRules.dpi(480, 90, 100)); assertEquals(19, DisplayRules.fewerPixels(90)); assertEquals(0, DisplayRules.fewerPixels(100))
        for (scale in DisplayRules.SCALES) for (zoom in DisplayRules.zooms(xiaomi, scale)) {
            val now = xiaomi.copy(override = DisplayRules.target(xiaomi, scale, zoom))
            assertEquals(scale to zoom, DisplayRules.scaleOf(now) to DisplayRules.zoomOf(now))
        }
    }

    @Test fun `lo de fabrica se guarda y se recupera`() {
        assertEquals(DisplayOverride(), DisplayRules.target(xiaomi, 100, 100))
        for (saved in listOf(DisplayOverride(), DisplayOverride(dpi = 440), DisplayOverride(DisplaySize(1080, 2346), 432))) assertEquals(saved, DisplayOverride.parse("$saved"))
        assertNull(DisplayOverride.parse("1080x2346")); assertNull(DisplayOverride.parse(""))
        assertNull(DisplayRules.scaleOf(xiaomi.copy(override = DisplayOverride(DisplaySize(1000, 2000)))), "resolución de otra app")
    }

    @Test fun `el modo frio solo baja el minimo si estorba`() {
        for (value in listOf("120", "Infinity", "90.0")) assertTrue(CoolingPolicy.holdsFast(value), value)
        for (value in listOf("0", null, "60", "60.000004", "raro")) assertFalse(CoolingPolicy.holdsFast(value), "$value")
    }

    @Test fun `la velocidad elegida a mano no sale como pendiente`() {
        val states = states(TweakId.FAST_ANIMATIONS, TweakId.NO_IDLE_DATA, TweakId.TETHER_OFFLOAD)
        assertEquals(listOf(TweakId.FAST_ANIMATIONS, TweakId.NO_IDLE_DATA), Tweaks.pending(states, emptyMap()).map { it.id })
        assertEquals(listOf(TweakId.NO_IDLE_DATA), Tweaks.pending(states, mapOf(KnobId.ANIMATION_SPEED to "0.75")).map { it.id })
    }

    @Test fun `rechaza pantallas que dejarian el movil inutilizable`() {
        assertTrue(DisplayRules.isSafe(xiaomi, DisplaySize(1200, 2608), 480))
        assertFalse(DisplayRules.isSafe(xiaomi, DisplaySize(1200, 2608), 120), "sería una tableta")
        assertFalse(DisplayRules.isSafe(xiaomi, DisplaySize(1200, 2608), 800), "casi nada cabría")
        assertFalse(DisplayRules.isSafe(xiaomi, DisplaySize(300, 652), 120), "resolución que no está en la lista")
        assertTrue(DisplayRules.SCALES.all { 100 in DisplayRules.zooms(xiaomi, it) })
    }

    @Test fun `una pantalla de 60 Hz no ofrece subirla`() {
        assertTrue(Knobs.all(60).none { it.id == KnobId.STEADY_REFRESH }); assertTrue(Knobs.all(90).any { it.id == KnobId.STEADY_REFRESH })
    }

    @Test fun `ayudas de desarrollador olvidadas`() {
        assertEquals(listOf("debug.layout", "debug.hwui.profile"), DebugMarks.active("debug.layout=true\ndebug.hwui.overdraw=false\ndebug.hwui.profile=visual_bars\ndebug.egl.force_msaa=\nro.otra=true"))
        assertTrue(DebugMarks.active(DebugMarks.PROPERTIES.joinToString("\n") { "$it=" }).isEmpty())
    }

    @Test fun `tope de fotogramas de los juegos`() {
        assertFalse(GameCap.isLifted("\n60")); assertTrue(GameCap.isLifted("true\n60")); assertFalse(GameCap.isLifted("false\n"))
        assertEquals(60, GameCap.limit("\n")); assertEquals(60, GameCap.limit("true\n60")); assertNull(GameCap.limit("\n0"))
    }

    private class FakePhone(vararg start: Pair<SettingKey, String?>) : SettingsPort, OriginalStore {
        val values = start.toMap(HashMap())
        private val originals = LinkedHashMap<Pair<String, SettingKey>, OriginalSetting>()
        val settings = ReversibleSettings(this, this)
        fun now() = values.toMap()
        var writable = true
        /** Dice que sí a todo y no cambia nada. */
        var deaf = false
        /** Claves que rechazan la orden, y claves que la aceptan sin obedecer. */
        val locked = HashSet<SettingKey>()
        val ignored = HashSet<SettingKey>()
        /** Lo que pone el sistema al borrar una clave. */
        var remade: String? = null
        override suspend fun write(key: SettingKey, value: String?): Boolean {
            if (!writable || key in locked || !SettingsAllowList.canWrite(key, value)) return false
            if (!deaf && key !in ignored) values[key] = value ?: remade
            return true
        }
        override suspend fun read(keys: List<SettingKey>) = keys.associateWith { values[it] }
        override suspend fun save(scope: String, position: Int, original: OriginalSetting) { originals[scope to original.key] = original }
        override suspend fun saved(scope: String) = originals.filterKeys { it.first == scope }.values.toList()
        override suspend fun forget(scope: String) { originals.keys.removeAll { it.first == scope } }
        override suspend fun forget(scope: String, key: SettingKey) { originals.remove(scope to key) }
    }
}
