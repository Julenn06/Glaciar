package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ReversibleSettingsTest {
    private val server = SettingKey(SettingsTable.GLOBAL, "private_dns_specifier")
    private val mode = SettingKey(SettingsTable.GLOBAL, "private_dns_mode")
    private val rate = SettingKey(SettingsTable.SYSTEM, "peak_refresh_rate")
    private val miui = SettingKey(SettingsTable.SECURE, "miui_refresh_rate")
    private val user = SettingKey(SettingsTable.SECURE, "user_refresh_rate")
    private val dns = listOf(server to "dns.adguard-dns.com", mode to "hostname")

    /** Móvil de mentira: aplica las mismas reglas que el servicio privilegiado y puede fallar al escribir una clave. */
    private class Phone(val values: MutableMap<SettingKey, String?>, var broken: SettingKey? = null) : SettingsPort, OriginalStore {
        val log = mutableListOf<SettingKey>()
        val originals = LinkedHashMap<Pair<String, SettingKey>, Pair<Int, OriginalSetting>>()
        override suspend fun write(key: SettingKey, value: String?): Boolean {
            if (key == broken || !SettingsAllowList.canWrite(key, value)) return false
            log += key; values[key] = value
            return true
        }
        override suspend fun save(scope: String, position: Int, original: OriginalSetting) { originals[scope to original.key] = position to original }
        override suspend fun saved(scope: String) = originals.filterKeys { it.first == scope }.values.sortedBy { it.first }.map { it.second }
        override suspend fun forget(scope: String) { originals.keys.removeAll { it.first == scope } }
        override suspend fun forget(scope: String, key: SettingKey) { originals.remove(scope to key) }
        var readable = true
        override suspend fun read(keys: List<SettingKey>) = if (readable) keys.associateWith { values[it] } else null
        val settings = ReversibleSettings(this, this)
    }

    @Test fun `ida y vuelta de valores reales, tambien los raros`() = runBlocking {
        for (original in listOf("120", "120.0", "120.00001", "Infinity", null)) {
            val phone = Phone(mutableMapOf(rate to original))
            assertTrue(phone.settings.apply("frio", listOf(rate to "60"), phone.values.toMap()), "$original")
            assertEquals("60", phone.values[rate])
            assertTrue(phone.settings.restore("frio"))
            assertEquals(original, phone.values[rate])
            assertTrue(phone.originals.isEmpty())
        }
    }

    @Test fun `recupera un servidor DNS con mayusculas y trata el vacio como sin valor`() = runBlocking {
        val phone = Phone(mutableMapOf(server to "Mi-Movil-abc.dns.nextdns.io", mode to "off"))
        assertTrue(phone.settings.apply("dns", dns, phone.values.toMap(), Link.ORDERED))
        phone.log.clear()
        assertTrue(phone.settings.restore("dns", Link.ORDERED))
        assertEquals("Mi-Movil-abc.dns.nextdns.io", phone.values[server])
        assertEquals(listOf(mode, server), phone.log, "el modo se quita antes que su servidor")
        val empty = Phone(mutableMapOf(server to "", mode to "off"))
        assertTrue(empty.settings.apply("dns", dns, empty.values.toMap()))
        assertTrue(empty.settings.restore("dns"))
        assertEquals(null, empty.values[server])
    }

    @Test fun `no cambia nada que luego no pudiera devolver`() = runBlocking {
        val phone = Phone(mutableMapOf(rate to "valor raro"))
        assertFalse(phone.settings.apply("frio", listOf(rate to "60"), phone.values.toMap()))
        assertEquals("valor raro", phone.values[rate])
        assertTrue(phone.log.isEmpty() && phone.originals.isEmpty())
    }

    @Test fun `si falla a medias vuelve atras y no activa el modo sin servidor`() = runBlocking {
        val noServer = Phone(mutableMapOf(server to null, mode to "off"), broken = server)
        assertFalse(noServer.settings.apply("dns", dns, noServer.values.toMap(), Link.ORDERED))
        assertEquals("off", noServer.values[mode])
        val noMode = Phone(mutableMapOf(server to "dns.google", mode to "opportunistic"), broken = mode)
        assertFalse(noMode.settings.apply("dns", dns, noMode.values.toMap(), Link.ORDERED))
        // El modo nunca llegó a cambiar, así que no impide devolver el servidor.
        assertEquals("dns.google", noMode.values[server])
        assertTrue(noMode.originals.isEmpty())
    }

    @Test fun `el DNS se queda como esta si no se puede quitar antes el modo`() = runBlocking {
        val phone = Phone(mutableMapOf(server to null, mode to "off"))
        assertTrue(phone.settings.apply("dns", dns, phone.values.toMap(), Link.ORDERED))
        phone.broken = mode
        assertFalse(phone.settings.restore("dns", Link.ORDERED))
        assertEquals("dns.adguard-dns.com", phone.values[server], "sin servidor y con el modo puesto no hay internet")
        assertEquals(2, phone.originals.size)
        phone.broken = null
        assertTrue(phone.settings.restore("dns", Link.ORDERED))
        assertEquals("off", phone.values[mode]); assertEquals(null, phone.values[server])
    }

    @Test fun `una clave que no se deja escribir no bloquea las demas`() = runBlocking {
        val phone = Phone(mutableMapOf(rate to "120", miui to "120", user to "120"), broken = miui)
        assertTrue(phone.settings.apply("frio", listOf(rate, miui, user).map { it to "60" }, phone.values.toMap(), Link.LOOSE))
        assertEquals(listOf("60", "120", "60"), listOf(rate, miui, user).map { phone.values[it] })
        assertTrue(phone.settings.restore("frio", Link.LOOSE, ours = "60"))
        assertEquals(listOf("120", "120", "120"), listOf(rate, miui, user).map { phone.values[it] })
        assertTrue(phone.originals.isEmpty())
    }

    @Test fun `si una no vuelve, las demas si y se reintenta solo esa`() = runBlocking {
        val phone = Phone(mutableMapOf(rate to "120", miui to "120", user to "120"))
        assertTrue(phone.settings.apply("frio", listOf(rate, miui, user).map { it to "60" }, phone.values.toMap(), Link.LOOSE))
        phone.broken = miui
        assertFalse(phone.settings.restore("frio", Link.LOOSE, ours = "60"))
        assertEquals(listOf("120", "60", "120"), listOf(rate, miui, user).map { phone.values[it] })
        assertEquals(listOf(miui), phone.originals.keys.map { it.second })
        phone.broken = null
        assertTrue(phone.settings.restore("frio", Link.LOOSE, ours = "60"))
        assertEquals("120", phone.values[miui])
    }

    @Test fun `una devolucion tardia respeta lo que se ha elegido despues`() = runBlocking {
        val phone = Phone(mutableMapOf(rate to "120", miui to "120"))
        phone.settings.apply("frio", listOf(rate, miui).map { it to "60" }, phone.values.toMap(), Link.LOOSE)
        phone.values[rate] = "90"
        assertTrue(phone.settings.restore("frio", Link.LOOSE, ours = "60"))
        assertEquals("90", phone.values[rate]); assertEquals("120", phone.values[miui])
    }

    @Test fun `sin poder leer no se da nada por devuelto`() = runBlocking {
        val phone = Phone(mutableMapOf(rate to "120"))
        phone.settings.apply("frio", listOf(rate to "60"), phone.values.toMap())
        phone.readable = false
        assertFalse(phone.settings.restore("frio"))
        assertEquals(1, phone.originals.size)
    }

    @Test fun `deshacer devuelve el ultimo valor elegido por el usuario`() = runBlocking {
        val phone = Phone(mutableMapOf(rate to "120"))
        phone.settings.apply("frio", listOf(rate to "60"), phone.values.toMap())
        phone.values[rate] = "90" // Lo cambia a mano y después vuelve a aplicar.
        phone.settings.apply("frio", listOf(rate to "60"), phone.values.toMap())
        phone.settings.restore("frio")
        assertEquals("90", phone.values[rate])
        // HyperOS puede reescribir "60" como "60.0": no es un valor nuevo del usuario.
        phone.settings.apply("frio", listOf(rate to "60"), phone.values.toMap())
        phone.values[rate] = "60.0"
        phone.settings.apply("frio", listOf(rate to "60"), phone.values.toMap())
        phone.settings.restore("frio")
        assertEquals("90", phone.values[rate])
    }
}
