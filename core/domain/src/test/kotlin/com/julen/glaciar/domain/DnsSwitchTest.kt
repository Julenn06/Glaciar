package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class DnsSwitchTest {
    private val host = DnsSwitch.keys[0]; private val mode = DnsSwitch.keys[1]

    /** Móvil de mentira: ajustes, memoria persistente y una red donde solo funcionan [reachable]. */
    private inner class Phone(vararg initial: Pair<SettingKey, String?>, val reachable: Set<String> = setOf("dns.google", "one.one.one.one")) {
        val values = mutableMapOf(*initial)
        val saved = LinkedHashMap<SettingKey, OriginalSetting>()
        var mark = DnsMark()
        var writable = true
        var dieOnCheck = false
        val dns: DnsSwitch
        init {
            val store = object : OriginalStore {
                override suspend fun save(scope: String, position: Int, original: OriginalSetting) { saved[original.key] = original }
                override suspend fun saved(scope: String) = saved.values.toList()
                override suspend fun forget(scope: String) = saved.clear()
                override suspend fun forget(scope: String, key: SettingKey) { saved.remove(key) }
            }
            val memory = object : DnsMemory {
                override suspend fun get() = mark
                override suspend fun set(mark: DnsMark) { this@Phone.mark = mark }
            }
            val port = object : SettingsPort {
                override suspend fun write(key: SettingKey, value: String?) = writable.also { if (it) values[key] = value }
                override suspend fun read(keys: List<SettingKey>) = values.takeIf { writable }?.toMap()
            }
            dns = DnsSwitch(ReversibleSettings(port, store), store, memory, { values.takeIf { writable }?.toMap() }) {
                if (dieOnCheck) error("proceso muerto")
                it in reachable
            }
        }
        fun now() = values[mode] to values[host]
    }

    @Test fun `si no funciona vuelve al de antes`() = runBlocking {
        val phone = Phone(mode to "opportunistic", host to null)
        assertEquals(DnsOutcome.REVERTED, phone.dns.use("dns.adguard-dns.com"))
        assertEquals<Pair<String?, String?>>("opportunistic" to null, phone.now())
        assertEquals(DnsMark(), phone.mark); assertTrue(phone.saved.isEmpty())
    }

    @Test fun `si el nuevo no funciona se queda el que se habia elegido antes`() = runBlocking {
        val phone = Phone(mode to "opportunistic", host to null)
        assertEquals(DnsOutcome.CHANGED, phone.dns.use("dns.google")); assertEquals(DnsOutcome.REVERTED, phone.dns.use(DnsSwitch.AD_BLOCK_HOST))
        assertEquals<Pair<String?, String?>>("hostname" to "dns.google", phone.now()); assertEquals(DnsMark("dns.google"), phone.mark)
        assertTrue(phone.dns.undo()); assertEquals<Pair<String?, String?>>("opportunistic" to null, phone.now())
    }

    @Test fun `apagarlo vuelve al original y si tambien era el de AdGuard pasa al automatico`() = runBlocking {
        val ours = Phone(mode to "hostname", host to "mio.example", reachable = setOf(DnsSwitch.AD_BLOCK_HOST))
        assertEquals(DnsOutcome.CHANGED, ours.dns.use(DnsSwitch.AD_BLOCK_HOST)); assertTrue(ours.dns.off())
        assertEquals<Pair<String?, String?>>("hostname" to "mio.example", ours.now())
        val reinstalled = Phone(mode to "hostname", host to DnsSwitch.AD_BLOCK_HOST)
        assertTrue(reinstalled.dns.off()); assertEquals("opportunistic", reinstalled.values[mode])
        assertTrue(reinstalled.saved.isEmpty()); assertEquals(DnsMark(), reinstalled.mark)
        reinstalled.writable = false; reinstalled.values[mode] = "hostname"
        assertEquals(false, reinstalled.dns.off(), "sin poder leer no se da por apagado")
    }

    @Test fun `cambiar varias veces nunca pierde el original`() = runBlocking {
        val phone = Phone(mode to "hostname", host to "mio.example")
        assertEquals(DnsOutcome.CHANGED, phone.dns.use("dns.google")); assertEquals(DnsOutcome.CHANGED, phone.dns.use("one.one.one.one"))
        assertEquals<Pair<String?, String?>>("hostname" to "one.one.one.one", phone.now())
        assertTrue(phone.dns.undo()); assertEquals<Pair<String?, String?>>("hostname" to "mio.example", phone.now())
    }

    @Test fun `si la app muere mientras comprueba se resuelve al volver`() = runBlocking {
        val phone = Phone(mode to null, host to null, reachable = emptySet()).apply { dieOnCheck = true }
        runCatching { phone.dns.use("dns.google") }
        assertEquals<Pair<String?, String?>>("hostname" to "dns.google", phone.now()); assertTrue(phone.mark.unchecked)
        phone.dieOnCheck = false; phone.writable = false
        assertEquals(false, phone.dns.recover(), "sin Shizuku hay que reintentar"); assertTrue(phone.mark.unchecked)
        phone.writable = true
        assertTrue(phone.dns.recover()); assertEquals<Pair<String?, String?>>(null to null, phone.now())
    }

    @Test fun `si muere entre las dos escrituras recupera el servidor anterior`() = runBlocking {
        val phone = Phone(mode to "opportunistic", host to "mio.example")
        phone.saved[host] = OriginalSetting(host, "mio.example"); phone.values[host] = "dns.google"; phone.mark = DnsMark("dns.google", unchecked = true)
        assertTrue(phone.dns.recover())
        assertEquals<Pair<String?, String?>>("opportunistic" to "mio.example", phone.now()); assertTrue(phone.saved.isEmpty())
    }

    @Test fun `si al volver ya funciona se queda`() = runBlocking {
        val phone = Phone(mode to null, host to null).apply { dieOnCheck = true }
        runCatching { phone.dns.use("dns.google") }
        phone.dieOnCheck = false
        assertTrue(phone.dns.recover()); assertEquals<Pair<String?, String?>>("hostname" to "dns.google", phone.now()); assertEquals(DnsMark("dns.google"), phone.mark)
    }

    @Test fun `un DNS puesto a mano despues manda sobre lo guardado`() = runBlocking {
        val phone = Phone(mode to null, host to null)
        phone.dns.use("dns.google"); phone.values[host] = "nextdns.example"
        assertEquals(DnsOutcome.CHANGED, phone.dns.use("one.one.one.one"))
        assertTrue(phone.dns.undo()); assertEquals<Pair<String?, String?>>("hostname" to "nextdns.example", phone.now())
    }

    @Test fun `si a medias se pone a mano en automatico no se vuelve a tocar`() = runBlocking {
        val phone = Phone(mode to "hostname", host to "bloqueado.example", reachable = emptySet()).apply { dieOnCheck = true }
        runCatching { phone.dns.use("dns.google") }
        phone.dieOnCheck = false; phone.values[mode] = "opportunistic"
        assertTrue(phone.dns.recover()); assertEquals("opportunistic", phone.values[mode]); assertEquals(DnsMark(), phone.mark); assertTrue(phone.saved.isEmpty())
    }

    @Test fun `una vuelta atras cortada entre las dos escrituras se termina`() = runBlocking {
        val phone = Phone(mode to "off", host to null, reachable = emptySet())
        phone.saved[host] = OriginalSetting(host, null); phone.saved[mode] = OriginalSetting(mode, "off")
        phone.values[mode] = "off"; phone.values[host] = "dns.google"; phone.mark = DnsMark("dns.google", unchecked = true)
        assertTrue(phone.dns.recover()); assertEquals<Pair<String?, String?>>("off" to null, phone.now()); assertTrue(phone.saved.isEmpty())
    }

    @Test fun `sin poder devolver el anterior lo dice y no lo olvida`() = runBlocking {
        val phone = Phone(mode to null, host to null, reachable = setOf("dns.google"))
        assertEquals(DnsOutcome.CHANGED, phone.dns.use("dns.google"))
        phone.writable = false
        assertEquals(false, phone.dns.undo()); assertEquals(DnsOutcome.NOT_APPLIED, phone.dns.use("one.one.one.one"))
        phone.writable = true
        assertTrue(phone.dns.undo()); assertEquals<Pair<String?, String?>>(null to null, phone.now())
    }

    @Test fun `el ajuste puesto con una version anterior se puede deshacer`() = runBlocking {
        val phone = Phone(mode to "hostname", host to DnsSwitch.AD_BLOCK_HOST).apply { saved[host] = OriginalSetting(host, null); saved[mode] = OriginalSetting(mode, "off") }
        assertTrue(phone.dns.undo()); assertEquals<Pair<String?, String?>>("off" to null, phone.now())
    }
}
