package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ControlTest {
    private val dump = """
        BPF map content:
          current ownerMatch configuration: 6152 STANDBY_MATCH OEM_DENY_3_MATCH BACKGROUND_MATCH
            10105 HAPPY_BOX_MATCH POWERSAVE_MATCH BACKGROUND_MATCH
            10162 OEM_DENY_3_MATCH
            10170 STANDBY_MATCH OEM_DENY_3_MATCH
          mStatsMapA: 10999 5 OEM_DENY_3_MATCHES
    """.trimIndent()

    @Test fun `lee lo cortado y si el corte esta activo`() {
        val now = FirewallParser.parse(dump)!!
        assertTrue(now.on); assertEquals(setOf(10162, 10170), now.denied); assertTrue(now.blocks(10162)); assertFalse(now.blocks(10105))
        assertEquals(now, FirewallParser.parse(dump.lines().filter(FirewallParser::isUseful).joinToString("\n")))
    }

    @Test fun `con la cadena apagada nada esta cortado aunque figure`() {
        val now = FirewallParser.parse(dump.replace("STANDBY_MATCH OEM_DENY_3_MATCH BACKGROUND", "STANDBY_MATCH BACKGROUND"))!!
        assertFalse(now.on); assertFalse(now.blocks(10162)); assertEquals(setOf(10162, 10170), now.denied)
    }

    @Test fun `un volcado que no lo dice no es un movil sin cortes`() {
        assertNull(FirewallParser.parse("")); assertNull(FirewallParser.parse("Can't find service: connectivity"))
    }

    @Test fun `al reiniciar se repone solo lo que falta`() {
        assertEquals(FirewallPlan(true, setOf(1, 2)), FirewallPlan.restore(setOf(1, 2), FirewallNow(false, emptySet())))
        assertEquals(FirewallPlan(false, setOf(2)), FirewallPlan.restore(setOf(1, 2), FirewallNow(true, setOf(1, 9))))
        assertEquals(FirewallPlan(false, emptySet()), FirewallPlan.restore(emptySet(), FirewallNow(false, setOf(9))))
    }

    @Test fun `la nota de un corte se lee igual que se escribe`() {
        val record = CutRecord("com.ejemplo.app", 10162)
        assertEquals(record, CutRecord.parse(record.toString()))
        listOf("", "com.ejemplo.app", "com.ejemplo.app:x", "malo; rm:1").forEach { assertNull(CutRecord.parse(it)) }
    }

    @Test fun `los avisos se reparten entre los dias que cubre el recuento`() {
        val day = UnusedApps.DAY
        assertEquals(7, NoticeRules.days(0, 30 * day)); assertEquals(7, NoticeRules.days(0, 7 * day)); assertEquals(2, NoticeRules.days(0, day + 1)); assertEquals(1, NoticeRules.days(5, 5))
        assertEquals(12, NoticeRules.perDay(84, 7)); assertEquals(1, NoticeRules.perDay(4, 7)); assertNull(NoticeRules.perDay(3, 7))
    }

    @Test fun `solo vale una apertura desde cero que haya salido bien`() {
        val cold = "Starting: Intent { cmp=a.b/.C }\nStatus: ok\nLaunchState: COLD\nActivity: a.b/.C\nTotalTime: 812\nWaitTime: 830\nComplete"
        assertEquals(812, StartupRules.coldMs(cold))
        assertNull(StartupRules.coldMs(cold.replace("COLD", "WARM"))); assertNull(StartupRules.coldMs(cold.replace("Status: ok", "Status: timeout"))); assertNull(StartupRules.coldMs("Error: Activity class does not exist."))
    }

    @Test fun `la pantalla de inicio tiene que ser de esa app`() {
        val answer = "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false\norg.mozilla.firefox/.App\n"
        assertEquals("org.mozilla.firefox/.App", StartupRules.component(answer, "org.mozilla.firefox"))
        assertNull(StartupRules.component(answer, "otra.app")); assertNull(StartupRules.component("No activity found", "otra.app")); assertNull(StartupRules.component("a.b/.C; reboot", "a.b"))
    }

    @Test fun `una diferencia que cabe en el ruido no es una mejora`() {
        fun change(before: Int, after: Int, spread: Int = 0) = StartupRules.change(Opening(before, spread), Opening(after, spread))
        assertEquals(-25, change(800, 600)); assertEquals(20, change(1000, 1200))
        assertNull(change(800, 770)); assertNull(change(100, 80))
        // Si entre aperturas ya varía 300 ms, bajar 200 no demuestra nada.
        assertNull(change(800, 600, spread = 300))
        assertEquals(Opening(700, 250), StartupRules.typical(listOf(900, 700, 650))); assertNull(StartupRules.typical(listOf(900, 700)))
    }

    @Test fun `solo entra carga si el contador sube`() {
        assertEquals(true, ChargeRules.rose(3_000_000, 3_020_000)); assertEquals(false, ChargeRules.rose(3_000_000, 2_990_000))
        assertNull(ChargeRules.rose(3_000_000, 3_000_000)); assertNull(ChargeRules.rose(null, 3_000_000))
    }

    @Test fun `la subida del principio no cuenta y a medias no hay resultado`() {
        val full = List(ChargeRules.RAMP_S) { 5f } + List(ChargeRules.DURATION_S - ChargeRules.RAMP_S) { 40f }
        assertEquals(40f, ChargeRules.average(full))
        assertNull(ChargeRules.average(full.take(40))); assertNull(ChargeRules.average(List(ChargeRules.DURATION_S) { 0f }))
    }
}
