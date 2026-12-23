package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SystemParsersTest {
    /** Recorte real de un Xiaomi 17 Ultra (HyperOS 4, Android 17). */
    private val thermal = """
        Thermal Status: 0
        Cached temperatures:
        	Temperature{mValue=91.1, mType=0, mName=CPU7, mStatus=0}
        	Temperature{mValue=30.4642, mType=3, mName=skin, mStatus=0}
        HAL Ready: true
        HAL connection:
        	ThermalHAL AIDL 3  connected: yes
        Current temperatures from HAL:
        	Temperature{mValue=3.92, mType=6, mName=vbat, mStatus=3}
        	Temperature{mValue=31.3, mType=2, mName=battery, mStatus=0}
        	Temperature{mValue=28.84008, mType=3, mName=skin, mStatus=0}
        	Temperature{mValue=37.2, mType=1, mName=GPU9, mStatus=0}
        	Temperature{mValue=36.4, mType=1, mName=GPU4, mStatus=0}
        	Temperature{mValue=38.4, mType=0, mName=CPU4, mStatus=0}
        	Temperature{mValue=-273.0, mType=0, mName=CPU9, mStatus=0}
        	Temperature{mValue=37.4, mType=0, mName=CPU7, mStatus=0}
        Current cooling devices from HAL:
        	CoolingDevice{mValue=3, mType=3, mName=gpu}
        Temperature static thresholds from HAL:
        	TemperatureThreshold{mType=0, mName=CPU4, mHotThrottlingThresholds=[NaN, NaN, NaN, 105.0, NaN, NaN, 125.0], mColdThrottlingThresholds=[NaN]}
        	TemperatureThreshold{mType=3, mName=skin, mHotThrottlingThresholds=[NaN, 48.0, 49.0, 50.0, 60.0, 61.0, 90.0], mColdThrottlingThresholds=[NaN]}
    """.trimIndent()

    @Test fun `usa los sensores actuales y no la cache caducada`() {
        val r = ThermalParser.parse(thermal)
        assertEquals(38.4f, r.cpuMax)
        assertEquals(37.2f, r.gpuMax)
        assertEquals(31.3f, r.battery)
        assertEquals(28.84008f, r.skin)
        assertEquals(48f, r.skinThrottle)
        assertEquals(0, r.status)
    }

    @Test fun `sin datos no inventa temperaturas`() {
        val r = ThermalParser.parse("Permission Denial")
        assertNull(r.battery); assertNull(r.cpuMax); assertNull(r.skinThrottle)
    }

    @Test fun `el modo frio termina solo cuando la bajada se mantiene`() {
        assertEquals(36f, CoolingPolicy.target(40f))
        assertEquals(32f, CoolingPolicy.target(33f))
        assertNull(CoolingPolicy.target(32.5f))
        assertNull(CoolingPolicy.target(28f))
        assertFalse(CoolingPolicy.isDone(listOf(35f), 36f))
        assertFalse(CoolingPolicy.isDone(listOf(35f, 35f, 35f, 37f, 35f, 35f), 36f))
        assertTrue(CoolingPolicy.isDone(List(6) { 35.9f }, 36f))
    }

    @Test fun `suma la cpu de los procesos de cada app e ignora el kernel`() {
        val dump = """
            Load: 10.29 / 9.43 / 9.15
            CPU usage from 58681ms to 35822ms ago (2026-12-23 16:17:11.239 to 2026-12-23 16:17:34.098):
              13% 4104/system_server: 5.8% user + 7.5% kernel / faults: 25294 minor 6 major
              4.5% 21730/com.miui.home: 3.3% user + 1.2% kernel / faults: 7952 minor 9 major
              2% 17627/com.google.android.gms: 1.2% user + 0.7% kernel
              1.5% 17700/com.google.android.gms:persistent: 1.2% user + 0.3% kernel
              0.5% 25732/kworker/u33:9-async: 0% user + 0.5% kernel
             +0% 999/com.nuevo.app: 0% user + 0% kernel
        """.trimIndent()
        val r = CpuInfoParser.parse(dump, setOf("com.miui.home", "com.google.android.gms"))
        assertEquals(listOf(CpuUse("com.miui.home", 4.5f), CpuUse("com.google.android.gms", 3.5f)), r)
    }

    @Test fun `la memoria privada suma los procesos del mismo uid`() {
        val r = ProcMemoryParser.parse("10180 1000\n10180 500\nbasura\n10200 x\n")
        assertEquals(AppMemory(10180, 1500 * 1024L, 2), r[10180])
        assertEquals(1, r.size)
    }

    @Test fun `detecta las apps sin compilar por la apk base`() {
        val dump = """
            Dexopt state:
              [com.miui.home]
              [com.lenta.app]
                path: /data/app/x/base.apk
                  arm64: [status=verify] [reason=install] [primary-abi]
                    [location is /data/app/x/oat/arm64/base.vdex]
              [com.rapida.app]
                path: /data/app/y/base.apk
                  arm64: [status=speed-profile] [reason=bg-dexopt] [primary-abi]
                path: /data/app/y/split.apk
                  arm64: [status=verify] [reason=install] [primary-abi]
        """.trimIndent()
        assertEquals(setOf("com.lenta.app"), DexoptParser.notOptimized(dump))
    }
}
