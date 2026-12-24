package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BatteryTest {
    private val dump = """
        9,h,0:RESET:TIME:1798044962122
        9,h,20,+Ws,Wsc=5
        9,0,i,uid,10190,com.android.systemui
        9,0,l,bt,0,7200000,3000000,7200000,3000000,1798044962122,3600000,900000,6000,-1,-1,0
        9,0,l,pws,6000,100.0,90,110
        9,0,l,pwi,scrn,40.0,1,0,0
        9,10190,l,pwi,uid,25.5,0,0,0
        9,10240,l,pwi,uid,10,0,0,0
        9,10241,l,pwi,uid,0,0,0,0
        9,10240,l,awl,600000,500000
        9,1000,l,awl,0,0
        9,1000,l,wl,NetworkStats,0,f,0,0,0,0,0,p,0,0,0,0,0
    """.trimIndent()

    @Test fun `lee consumo, tiempo despierto y capacidad`() {
        val u = BatteryStatsParser.parse(dump)!!
        assertEquals(6000, u.designMah)
        assertEquals(100.0, u.totalMah)
        assertEquals(mapOf(10190 to 25.5, 10240 to 10.0), u.byUid)
        assertEquals(mapOf(10240 to 600_000L), u.awake)
        assertEquals(0.25f, u.awakeShare)
    }

    @Test fun `sin muestra suficiente no se inventa un porcentaje`() {
        assertNull(BatteryStatsParser.parse("9,0,l,bt,0,5567,5567,5567,5567,1798044962122,0,0,3000,-1,-1,0")!!.awakeShare)
        assertNull(BatteryStatsParser.parse("nada"))
        assertFalse(BatteryStatsParser.isUseful("9,h,20,+Ws,Wsc=5"))
    }

    @Test fun `la salud sale de la carga real y descarta lecturas absurdas`() {
        assertEquals(5732, BatteryHealth.capacityMah(3_038_000, 53))
        assertEquals(95, BatteryHealth.percent(5732, 6000))
        assertNull(BatteryHealth.capacityMah(300_000, 5))
        assertNull(BatteryHealth.capacityMah(0, 80))
        assertNull(BatteryHealth.percent(9000, 6000))
        assertEquals(100, BatteryHealth.percent(6100, 6000))
    }

    @Test fun `vatios con microamperios y con miliamperios, sin importar el signo`() {
        assertEquals(4.0f, BatteryHealth.watts(-1_000_000, CurrentUnit.MICROAMPS, 4000))
        assertEquals(4.0f, BatteryHealth.watts(1000, CurrentUnit.MILLIAMPS, 4000))
    }

    @Test fun `listas de excepciones y autoarranque`() {
        assertEquals(setOf("com.a.b"), DozeParser.userExempt("system-excidle,com.android.vending,10155\nuser,com.a.b,10240\nuser,;rm,1"))
        assertEquals(setOf("com.a.b"), AutostartParser.allowed("com.a.b\n--\nNo operations.\n"))
        assertNull(AutostartParser.allowed("No operations.\n--\nNo operations."))
        assertNull(AutostartParser.allowed("java.lang.IllegalArgumentException: Bad operation #10008\n\tat android.os.Binder.execTransact(Binder.java:1301)\n--\n"))
        assertNull(AutostartParser.allowed("com.a"), "sin las dos lecturas no se afirma nada")
    }

    @Test fun `la lista de autoarranque es la que ensena HyperOS`() {
        assertEquals(setOf("com.sys", "com.c"), AutostartParser.allowed("com.sys\ncom.b\n--\ncom.sys\ncom.c"))
        assertEquals(setOf("com.sys", "com.a"), AutostartParser.allowed("com.sys\ncom.a\n--\nError: Unknown operation string: 10053"), "un MIUI antiguo solo tiene la primera")
    }

    @Test fun `autoarranque a medias no cuenta como hecho`() {
        fun state(first: String, second: String) = AutostartParser.state("MIUIOP(10008): $first; time=+1d1h4m19s204ms ago\n--\nMIUIOP(10053): $second")!!
        assertTrue(state("allow", "allow").isOn); assertTrue(state("ignore", "ignore").isOff)
        for (half in listOf(state("allow", "ignore"), state("ignore", "allow"))) { assertFalse(half.isOn); assertFalse(half.isOff) }
        val old = AutostartParser.state("MIUIOP(10008): ignore\n--\nError: Unknown operation string: 10053")!!
        assertTrue(old.isOff); assertNull(old.second)
        assertTrue(AutostartParser.state("MIUIOP(10008): ignore\n--\nNo operations.\nDefault mode: ignore")!!.isOff)
        for (unsure in listOf("", "MIUIOP(10008): ignore", "MIUIOP(10008): ignore\n--\n", "\n--\nMIUIOP(10053): ignore", "Error: Unknown operation string: 10008\n--\nError: Unknown operation string: 10053"))
            assertNull(AutostartParser.state(unsure), "una lectura que falla no puede parecer un cambio hecho: $unsure")
    }
}

class CurrentUnitTest {
    @Test fun `enchufado y lleno no se inventa una potencia`() {
        // 5 000 µA de goteo parecían 5 A: 20 W que no existían.
        assertEquals(null, BatteryHealth.unit(5_000, plugged = true, known = null))
        assertEquals(CurrentUnit.MICROAMPS, BatteryHealth.unit(-450_000, plugged = false, known = null))
        assertEquals(CurrentUnit.MICROAMPS, BatteryHealth.unit(5_000, plugged = true, known = CurrentUnit.MICROAMPS))
        assertEquals(CurrentUnit.MILLIAMPS, BatteryHealth.unit(-450, plugged = false, known = null))
        assertEquals(CurrentUnit.MICROAMPS, BatteryHealth.unit(900_000, plugged = true, known = CurrentUnit.MILLIAMPS), "una lectura grande corrige lo supuesto")
    }
}
