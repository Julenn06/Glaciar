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
        assertTrue(phone.settings.apply("dns", dns, phone.values.toMap()))
        phone.log.clear()
        assertTrue(phone.settings.restore("dns"))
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
        assertFalse(noServer.settings.apply("dns", dns, noServer.values.toMap()))
        assertEquals("off", noServer.values[mode])
        val noMode = Phone(mutableMapOf(server to "dns.google", mode to "opportunistic"), broken = mode)
        assertFalse(noMode.settings.apply("dns", dns, noMode.values.toMap()))
        // El modo no se puede escribir ni devolver: se conserva lo guardado para reintentarlo.
        assertTrue(noMode.originals.isNotEmpty())
        noMode.broken = null
        assertTrue(noMode.settings.restore("dns"))
        assertEquals("dns.google", noMode.values[server])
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
