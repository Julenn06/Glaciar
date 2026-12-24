package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class TweakSwitchTest {
    /** Acepta lo mismo que el servicio privilegiado. [deaf]: el sistema da la orden por buena y no la obedece. */
    private class Phone(val values: MutableMap<SettingKey, String?>, val deaf: Set<SettingKey> = emptySet()) : SettingsPort, OriginalStore {
        val originals = LinkedHashMap<Pair<String, SettingKey>, OriginalSetting>()
        val settings = ReversibleSettings(this, this)
        override suspend fun write(key: SettingKey, value: String?): Boolean {
            if (!SettingsAllowList.canWrite(key, value)) return false
            if (key !in deaf) values[key] = value
            return true
        }
        override suspend fun read(keys: List<SettingKey>) = keys.associateWith { values[it] }
        override suspend fun save(scope: String, position: Int, original: OriginalSetting) { originals[scope to original.key] = original }
        override suspend fun saved(scope: String) = originals.filterKeys { it.first == scope }.values.toList()
        override suspend fun forget(scope: String) { originals.keys.removeAll { it.first == scope } }
        override suspend fun forget(scope: String, key: SettingKey) { originals.remove(scope to key) }

        suspend fun flip(tweak: Tweak, on: Boolean) = settings.flip(tweak, on, values.toMap())
        fun state(tweak: Tweak) = Tweaks.state(tweak, values)
        /** Glaciar lo apagó, en vez de encenderlo. */
        suspend fun isTurnedOff(tweak: Tweak) = saved(tweak.id.scope).let { it.isNotEmpty() && Tweaks.original(tweak, values, it) == TweakState.APPLIED }
    }

    /** El DNS lo lleva [DnsSwitch]. */
    private val switches = Tweaks.all.filter { it.id != TweakId.AD_BLOCK_DNS && !it.repair }

    @Test fun `cada interruptor se enciende y se apaga desde los dos lados y vuelve a lo que habia`() = runBlocking {
        for (tweak in switches) for (startOn in listOf(false, true)) {
            val start = tweak.targets.associate { it.key to (if (startOn) it.value else it.off) }
            val phone = Phone(start.toMutableMap())
            assertEquals(if (startOn) TweakState.APPLIED else TweakState.NOT_APPLIED, phone.state(tweak), "${tweak.id} al empezar")
            assertTrue(phone.flip(tweak, !startOn), "${tweak.id}")
            assertEquals(if (startOn) TweakState.NOT_APPLIED else TweakState.APPLIED, phone.state(tweak), "${tweak.id} cambiado")
            assertEquals(startOn, phone.isTurnedOff(tweak), "${tweak.id}: hay que saber en qué sentido se cambió")
            assertTrue(phone.flip(tweak, startOn))
            assertEquals(start, phone.values.toMap(), "${tweak.id} al volver")
            assertTrue(phone.originals.isEmpty(), "${tweak.id}: ya no queda nada que deshacer")
        }
    }

    @Test fun `al apagar vuelve el valor de la persona y no el de fabrica`() = runBlocking {
        val anim = Tweaks.of(TweakId.FAST_ANIMATIONS)
        val phone = Phone(anim.targets.associate { it.key to "0.75" }.toMutableMap())
        assertTrue(phone.flip(anim, true)); assertTrue(phone.flip(anim, false))
        assertTrue(phone.values.values.all { it == "0.75" })
    }

    @Test fun `quien las tenia quitadas del todo las recupera quitadas`() = runBlocking {
        val anim = Tweaks.of(TweakId.FAST_ANIMATIONS)
        val phone = Phone(anim.targets.associate { it.key to "0" }.toMutableMap())
        assertTrue(phone.flip(anim, false)); assertTrue(phone.values.values.all { it == "1" })
        assertTrue(phone.flip(anim, true)); assertTrue(phone.values.values.all { it == "0" })
    }

    @Test fun `solo una de las dos claves estaba puesta`() = runBlocking {
        val hints = Tweaks.of(TweakId.NO_SUGGESTIONS)
        val (home, toolbox) = hints.targets.map { it.key }
        val phone = Phone(mutableMapOf(home to "1", toolbox to "0"))
        assertTrue(phone.flip(hints, true)); assertEquals(TweakState.APPLIED, phone.state(hints)); assertFalse(phone.isTurnedOff(hints))
        assertTrue(phone.flip(hints, false)); assertEquals(mapOf(home to "1", toolbox to "0"), phone.values.toMap())
    }

    @Test fun `tras reinstalar la app se puede quitar lo que dejo puesto la anterior`() = runBlocking {
        val doze = Tweaks.of(TweakId.FAST_DOZE)
        val phone = Phone(doze.targets.associate { it.key to it.value }.toMutableMap())
        assertTrue(phone.flip(doze, false)); assertNull(phone.values.values.single())
    }

    @Test fun `los tiempos de reposo del fabricante se devuelven tal cual`() = runBlocking {
        val doze = Tweaks.of(TweakId.FAST_DOZE)
        val vendor = "light_after_inactive_to=30000,inactive_to=+15m0s0ms,idle_factor=2.0"
        val phone = Phone(mutableMapOf(doze.targets.single().key to vendor))
        assertTrue(phone.flip(doze, true)); assertEquals(TweakState.APPLIED, phone.state(doze))
        assertTrue(phone.flip(doze, false)); assertEquals(vendor, phone.values.values.single())
        // Si trae algo que luego no se podría escribir, no se toca.
        val odd = Phone(mutableMapOf(doze.targets.single().key to "inactive_to=1; reboot"))
        assertFalse(odd.flip(doze, true)); assertEquals("inactive_to=1; reboot", odd.values.values.single())
    }

    @Test fun `si el sistema no obedece el estado no cambia y el original no se pierde`() = runBlocking {
        val sound = Tweaks.of(TweakId.NO_TOUCH_SOUND)
        val key = sound.targets.single().key
        val phone = Phone(mutableMapOf(key to "1"), deaf = setOf(key))
        assertFalse(phone.flip(sound, true)); assertEquals(TweakState.NOT_APPLIED, phone.state(sound))
        assertTrue(phone.originals.isEmpty(), "no ha cambiado nada: guardarlo haría decir luego que alguien lo ha quitado")
    }

    @Test fun `apagar a medias no cuenta como apagado`() = runBlocking {
        val updates = Tweaks.of(TweakId.NO_SYSTEM_DOWNLOADS)
        val (ota, download) = updates.targets.map { it.key }
        // Puesto por Glaciar, y ahora una de las dos claves no se deja devolver.
        val phone = Phone(mutableMapOf(ota to "1", download to "0"), deaf = setOf(download))
        phone.originals[updates.id.scope to ota] = OriginalSetting(ota, "0", setOf("1")); phone.originals[updates.id.scope to download] = OriginalSetting(download, "1", setOf("0"))
        assertFalse(phone.flip(updates, false)); assertEquals("1", phone.originals.getValue(updates.id.scope to download).value, "se podrá reintentar")
        // Lo mismo sin originales: si no puede con las dos, deja las dos como estaban.
        val again = Phone(mutableMapOf(ota to "1", download to "0"), deaf = setOf(download))
        assertFalse(again.flip(updates, false)); assertEquals(mapOf(ota to "1", download to "0"), again.values.toMap()); assertTrue(again.originals.isEmpty())
    }

    @Test fun `lo que otro ha puesto entretanto es lo que se guarda`() = runBlocking {
        val anim = Tweaks.of(TweakId.FAST_ANIMATIONS)
        val phone = Phone(anim.targets.associate { it.key to "0.75" }.toMutableMap())
        assertTrue(phone.flip(anim, true))
        // La persona quita las animaciones desde Accesibilidad.
        for (key in phone.values.keys.toList()) phone.values[key] = "0"
        assertTrue(phone.flip(anim, false)); assertTrue(phone.values.values.all { it == "1" })
        assertTrue(phone.flip(anim, true)); assertTrue(phone.values.values.all { it == "0" }, "vuelve a lo suyo y no a lo de Glaciar")

        val doze = Tweaks.of(TweakId.FAST_DOZE); val key = doze.targets.single().key
        val reinstalled = Phone(mutableMapOf(key to doze.targets.single().value))
        assertTrue(reinstalled.flip(doze, false)); assertNull(reinstalled.values[key])
        assertTrue(reinstalled.flip(doze, true)); assertTrue(reinstalled.originals.isEmpty(), "la borró Glaciar: vuelve a lo de antes")
        assertTrue(reinstalled.flip(doze, false)); reinstalled.values[key] = "inactive_to=900000"
        assertTrue(reinstalled.flip(doze, true)); assertTrue(reinstalled.flip(doze, false)); assertEquals("inactive_to=900000", reinstalled.values[key])
    }

    @Test fun `lo apagado a proposito no esta pendiente ni se da por perdido`() {
        val off = setOf(TweakId.NO_WIFI_SCAN)
        val states = Tweaks.all.associate { it.id to if (it.id in off) TweakState.NOT_APPLIED else TweakState.APPLIED }
        assertEquals(listOf(TweakId.NO_WIFI_SCAN), Tweaks.pending(states, emptyMap()).map { it.id })
        assertTrue(Tweaks.pending(states, emptyMap(), declined = off).isEmpty())
        assertTrue(Drift.tweaks(states, off, emptyMap(), turnedOff = off).isEmpty())
        // Lo apagó Glaciar y algo lo ha vuelto a encender: eso sí se avisa.
        assertEquals(off.toList(), Drift.tweaks(states + (TweakId.NO_WIFI_SCAN to TweakState.APPLIED), off, emptyMap(), turnedOff = off))
    }

    @Test fun `una reparacion hecha no se enseña como interruptor`() {
        val fix = Tweaks.of(TweakId.KEEP_ACTIVITIES)
        assertFalse(Tweaks.isShown(fix, TweakState.APPLIED, ours = false))
        assertTrue(Tweaks.isShown(fix, TweakState.NOT_APPLIED, ours = false)); assertTrue(Tweaks.isShown(fix, TweakState.APPLIED, ours = true))
        assertTrue(Tweaks.isShown(Tweaks.of(TweakId.NO_WIFI_SCAN), TweakState.APPLIED, ours = false))
        assertFalse(Tweaks.isShown(Tweaks.of(TweakId.NO_DIAGNOSTICS), TweakState.UNAVAILABLE, ours = false)); assertFalse(Tweaks.isShown(fix, null, ours = true))
    }

    @Test fun `una reparacion se puede deshacer`() = runBlocking {
        for (tweak in Tweaks.all.filter { it.repair }) {
            val broken = tweak.targets.associate { it.key to "1" }
            val phone = Phone(broken.toMutableMap())
            assertEquals(TweakState.NOT_APPLIED, phone.state(tweak)); assertTrue(phone.flip(tweak, true)); assertEquals(TweakState.APPLIED, phone.state(tweak))
            assertTrue(phone.flip(tweak, false)); assertEquals<Map<SettingKey, String?>>(broken, phone.values.toMap())
        }
    }

    @Test fun `el catalogo es coherente`() {
        assertEquals(TweakId.entries.toSet(), Tweaks.all.map { it.id }.toSet()); assertEquals(TweakId.entries.size, Tweaks.all.size)
        val keys = Tweaks.all.flatMap { t -> t.targets.map { it.key } }
        assertEquals(keys.size, keys.toSet().size, "dos interruptores con la misma clave se pisarían el original")
        for (target in switches.flatMap { it.targets }) {
            assertTrue(SettingsAllowList.canWrite(target.key, target.off), "${target.key}")
            assertFalse(Tweaks.sameValue(target.value, target.off), "${target.key}: apagarlo no haría nada")
        }
    }

    @Test fun `ahorro de datos`() {
        assertEquals("true", Tweaks.dataSaver("Restrict background status: enabled\n")); assertEquals("false", Tweaks.dataSaver("Restrict background status: disabled"))
        assertNull(Tweaks.dataSaver("Unknown command: get")); assertNull(Tweaks.dataSaver(""))
        assertFalse(SettingsAllowList.canWrite(Tweaks.dataSaverKey, null), "no hay clave que borrar"); assertFalse(SettingsAllowList.canWrite(Tweaks.dataSaverKey, "1"))
        assertEquals(TweakState.UNAVAILABLE, Tweaks.state(Tweaks.of(TweakId.DATA_SAVER), emptyMap()))
    }
}
