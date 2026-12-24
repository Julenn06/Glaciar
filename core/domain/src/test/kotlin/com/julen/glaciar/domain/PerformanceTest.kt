package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PerformanceTest {
    private fun samples(work: List<Double>) = work.mapIndexed { i, w -> StressSample(i + 3, w) }
    private fun score(work: List<Double>) = StressRules.score(samples(work))

    @Test fun `la prueba compara el principio con el final sin dejarse llevar por un segundo suelto`() {
        val steady = List(180) { 100.0 }
        assertEquals(StressScore(100, null), score(steady))
        assertEquals(StressScore(100, null), score(steady.mapIndexed { i, v -> if (i == 3 || i == 170) 10.0 else v }))
        assertEquals(StressScore(70, 103), score(List(100) { 100.0 } + List(80) { 70.0 }), "segundos reales, con el calentamiento")
        assertNull(score(List(180) { 0.0 }))
    }

    @Test fun `un tiron de unos segundos no es empezar a frenar`() {
        for (at in listOf(0, 60, 173)) assertEquals(StressScore(100, null), score(List(180) { if (it in at until at + 7) 50.0 else 100.0 }), "en el segundo $at")
    }

    @Test fun `un rendimiento a trompicones tambien es frenar`() {
        val jerky = List(100) { 100.0 } + List(80) { if (it % 5 == 4) 95.0 else 70.0 }
        assertEquals(70, score(jerky)?.sustained); assertTrue(score(jerky)?.slowedAfterS != null)
    }

    @Test fun `una prueba cortada no da resultado`() {
        assertNull(score(List(179) { 100.0 })); assertNull(score(List(61) { 100.0 }))
    }

    @Test fun `si rinde mas a mitad que al empezar no hay con que comparar`() {
        val uneven = samples(List(20) { 100.0 } + List(100) { 130.0 } + List(60) { 100.0 })
        assertTrue(StressRules.isUneven(uneven)); assertNull(StressRules.score(uneven))
        assertTrue(!StressRules.isUneven(samples(List(180) { if (it > 90) 105.0 else 100.0 })))
    }

    @Test fun `la prueba para antes de que el calor haga daño`() {
        assertNull(StressRules.mustStop(44.9f, 2, 50, charging = false))
        assertEquals(StressRules.Stop.BATTERY_HOT, StressRules.mustStop(45f, 0, 50, charging = false))
        assertEquals(StressRules.Stop.THERMAL, StressRules.mustStop(30f, 3, 50, charging = false))
        assertEquals(StressRules.Stop.BATTERY_LOW, StressRules.mustStop(30f, 0, 19, charging = false))
        assertEquals(StressRules.Stop.CHARGING, StressRules.mustStop(30f, 0, 80, charging = true))
        assertNull(StressRules.mustStop(30f, 0, 50, charging = false, skinC = 44.9f))
        assertEquals(StressRules.Stop.SKIN_HOT, StressRules.mustStop(30f, 0, 50, charging = false, skinC = 45f))
        assertEquals(StressRules.Stop.NO_SENSOR, StressRules.mustStop(null, 0, 50, charging = false))
        assertEquals(StressRules.Stop.SAVING, StressRules.mustStop(30f, 0, 50, charging = false, saving = true))
    }

    @Test fun `reconoce el perfil de cada juego`() {
        fun config(scale: String, fps: Int, mode: String = "custom") =
            "com.x current mode: $mode, available game modes: [standard,custom]\ncom.x interventions: \n[Name:com.x Modes: {4=[Game Mode:4,Scaling:$scale,Use Angle:false,Fps:$fps,Loading Boost Duration:-1]}]"
        val factory = "com.x current mode: standard, available game modes: [standard,custom]\ncom.x interventions: \n No intervention found for package com.x"
        assertEquals(GameReading(true, GameProfile.COOL), GameParser.read(config("0.75", 60)))
        assertEquals(GameReading(true, GameProfile.SHARP), GameParser.read(config("-1.0", 60)))
        assertEquals(GameReading(true, GameProfile.SAVER), GameParser.read(config("0.6", 30)))
        assertEquals(GameReading(true, null), GameParser.read(config("0.9", 60)), "puesto por otra app")
        assertEquals(GameReading(true, null), GameParser.read(config("0.75", 60, "standard")), "guardado pero sin activar")
        assertEquals(GameReading(false, null), GameParser.read(factory))
        assertEquals(GameReading(true, null), GameParser.read(factory.replace("mode: standard", "mode: battery")), "otro modo elegido fuera")
        assertNull(GameParser.read(factory.replace("No intervention", "{4=[formato nuevo]}")), "formato desconocido")
        assertNull(GameParser.read("cmd: Can't find service: game"), "sin respuesta válida no se dice «de fábrica»")
        val other = "Package com.x is not of game type, to use the game mode commands, it must specify game category"
        assertNull(GameParser.read(other)); assertEquals(true, GameParser.isSupported(other)); assertEquals(false, GameParser.isSupported("cmd: Can't find service: game"))
    }
}
