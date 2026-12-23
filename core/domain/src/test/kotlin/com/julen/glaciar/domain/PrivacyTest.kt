package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PrivacyTest {
    @Test fun `los tiempos cruzan entre procesos sin perder nada`() {
        val ages = mapOf("com.a.b" to 1_368_471L, "com.c.d" to 0L)
        assertEquals(ages, AccessTimes.unformat(AccessTimes.format(ages)))
        assertEquals(emptyMap(), AccessTimes.unformat(AccessTimes.format(emptyMap())))
    }

    @Test fun `una linea rota no inventa un uso`() {
        assertEquals(mapOf("com.a.b" to 5L), AccessTimes.unformat("com.a.b 5\ncom.c.d\n\ncom.e.f nada"))
    }

    @Test fun `buscar no distingue tildes ni mayusculas`() {
        assertEquals("musica", "Música".searchKey())
        assertTrue("CAMARA".searchKey() in "Cámara Leica".searchKey())
    }

    @Test fun `el ultimo acceso es el mas reciente de todas las partes de la app`() {
        val dump = """
            |  Uid u0a204:
            |    Package com.google.android.gms:
            |      FINE_LOCATION (allow): 
            |        crisisalerts=[
            |          Access: [fg-s] 2026-12-23 18:01:26.870 (-22m48s471ms)
            |        ]
            |        gcm=[
            |          Access: [bg-s] 2026-12-20 17:55:58.290 (-3d1h0m0s5ms)
            |          Reject: [bg-s] 2026-12-23 18:20:00.000 (-1s0ms)
            |        ]
            |    Package com.otra.app:
            |      FINE_LOCATION (ignore): 
        """.trimMargin()
        assertEquals(mapOf("com.google.android.gms" to 1_368_471L), AccessTimes.parse(dump))
        assertEquals(AccessTimes.parse(dump), AccessTimes.parse(dump.lines().filter(AccessTimes::isUseful).joinToString("\n")))
    }

    @Test fun `la lista de uid distingue vacio de ilegible`() {
        assertEquals(emptySet(), UidPolicyParser.restricted("Restrict background blacklisted UIDs: none"))
        assertEquals(setOf(10123, 10200), UidPolicyParser.restricted("Restrict background blacklisted UIDs: 10123 10200"))
        assertNull(UidPolicyParser.restricted("Unknown command"))
        val list = "package:com.app.pro uid:10300\npackage:com.app uid:10301\npackage:com.app.socia uid:10301\npackage:android uid:1000"
        assertEquals(10301 to setOf("com.app", "com.app.socia"), UidPolicyParser.sharing("com.app", list))
        assertNull(UidPolicyParser.sharing("android", list)); assertNull(UidPolicyParser.sharing("app", list))
    }

    @Test fun `pregunta y respuesta dns`() {
        assertContentEquals(byteArrayOf(0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 1, 'a'.code.toByte(), 2, 'e'.code.toByte(), 's'.code.toByte(), 0, 0, 1, 0, 1), DnsMessage.query(0x1234, "a.es"))
        fun reply(id: Int, flags: Int, answers: Int) = byteArrayOf((id shr 8).toByte(), id.toByte(), 0x81.toByte(), flags.toByte(), 0, 1, 0, answers.toByte(), 0, 0, 0, 0)
        assertTrue(DnsMessage.answers(0x9234, reply(0x9234, 0x80, 1)))
        assertTrue(!DnsMessage.answers(0x9234, reply(0x9235, 0x80, 1)) && !DnsMessage.answers(1, reply(1, 0x83, 1)) && !DnsMessage.answers(1, reply(1, 0x80, 0)) && !DnsMessage.answers(1, ByteArray(3)))
        assertEquals(2.5, median(listOf(9.0, 1.0, 2.0, 3.0))); assertNull(median(emptyList()))
    }

    @Test fun `una app duplicada no cuenta como uso de la principal`() {
        val dump = "  Uid u0a10:\n    Package com.x:\n          Access: [top] x (-5h0m0s0ms)\n  Uid u999a10:\n    Package com.x:\n          Access: [top] x (-1s0ms)\n  Uid 1000:\n    Package android:\n          Access: [top] x (-2s0ms)"
        assertEquals(mapOf("com.x" to 18_000_000L, "android" to 2_000L), AccessTimes.parse(dump))
        assertEquals(mapOf("com.x" to 1_000L), AccessTimes.parse(dump, user = 999))
    }

    @Test fun `un permiso solo esta quitado si no queda nada de su grupo`() {
        fun p(vararg n: String) = n.map { "android.permission.$it" }.toSet()
        assertTrue(!Sensitive.CONTACTS.isHeld(p("GET_ACCOUNTS"), 36) && !Sensitive.CONTACTS.isGone(p("GET_ACCOUNTS"), 36))
        assertTrue(Sensitive.PHOTOS.isHeld(p("READ_EXTERNAL_STORAGE"), 32) && !Sensitive.PHOTOS.isHeld(p("READ_EXTERNAL_STORAGE"), 33) && Sensitive.PHOTOS.isGone(p("READ_EXTERNAL_STORAGE"), 33))
        assertTrue(Sensitive.LOCATION_ALWAYS.isGone(p("ACCESS_FINE_LOCATION"), 36) && !Sensitive.LOCATION.isGone(p("ACCESS_BACKGROUND_LOCATION"), 36))
        assertTrue(Sensitive.LOCATION_ALWAYS.names == listOf("android.permission.ACCESS_BACKGROUND_LOCATION"))
    }
}
