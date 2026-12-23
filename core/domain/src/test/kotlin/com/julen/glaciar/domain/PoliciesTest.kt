package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PoliciesTest {
    private val now = 1_000 * UnusedApps.DAY
    private val noRoles = ActiveRoles(emptySet())
    private fun app(
        name: String, used: Long? = now, installed: Long = 0, system: Boolean = false, uid: Int = 10_001, bytes: Long = 100,
    ) = AppInfo(name, name, uid, system, true, installed, used, bytes, 0, 0, false)

    @Test fun `solo son abandonadas las apps de usuario con uso conocido y antiguo`() {
        val old = now - 60 * UnusedApps.DAY
        val apps = listOf(
            app("com.vieja.app", old), app("com.activa.app"), app("com.nueva.app", 0, installed = now - UnusedApps.DAY),
            app("com.sinDatos.app", null), app("com.sistema.app", old, system = true), app("com.teclado.app", old),
            app("com.google.android.gms", old),
        )
        assertEquals(listOf("com.vieja.app"), UnusedApps.find(apps, now, 30, ActiveRoles(setOf("com.teclado.app")), historySince = 0).map { it.packageName })
    }

    @Test fun `sin historial suficiente, no haberla visto no es no haberla usado`() {
        val apps = listOf(app("com.sinRegistro.app", 0), app("com.antigua.app", now - 60 * UnusedApps.DAY))
        val short = now - 10 * UnusedApps.DAY
        assertEquals(listOf("com.antigua.app"), UnusedApps.find(apps, now, 30, noRoles, short).map { it.packageName })
        assertEquals(2, UnusedApps.find(apps, now, 30, noRoles, now - 90 * UnusedApps.DAY).size)
    }

    @Test fun `del sistema solo se quita lo revisado`() {
        assertTrue(RemovalPolicy.canRemove("com.spotify.music", isSystem = false))
        assertTrue(RemovalPolicy.canRemove("com.miui.msa.global", isSystem = true))
        assertFalse(RemovalPolicy.canRemove("com.xiaomi.desconocida", isSystem = true))
        assertFalse(RemovalPolicy.canRemove("com.google.android.gms", isSystem = false))
        // Todo lo del catálogo se tiene que poder quitar: si no, se ofrecería algo que luego se rechaza.
        FactoryExtras.catalog.keys.forEach { assertTrue(RemovalPolicy.canRemove(it, isSystem = true), it) }
    }

    @Test fun `las funciones activas se leen pero nunca se escriben`() = SettingsAllowList.roleKeys.forEach {
        assertTrue(SettingsAllowList.canRead(it)); assertFalse(SettingsAllowList.canWrite(it, "com.a.b/.C")); assertFalse(SettingsAllowList.canWrite(it, null))
    }

    @Test fun `no propone cerrar apps recientes, pequeñas, de sistema ni con un papel activo`() {
        val hour = now - 3_600_000
        val apps = listOf(
            app("com.grande.app", hour, uid = 1), app("com.reciente.app", now - 1000, uid = 2), app("com.chica.app", hour, uid = 3),
            app("com.sistema.app", hour, system = true, uid = 4), app("com.rol.app", hour, uid = 5), app("com.sinDatos.app", null, uid = 6),
        )
        val mem = (1..6).associateWith { AppMemory(it, if (it == 3) 1024 else 200L * 1024 * 1024, 1) }
        assertEquals(listOf("com.grande.app"), BackgroundPolicy.closable(apps, mem, now, ActiveRoles(setOf("com.rol.app"))).map { it.first.packageName })
    }

    @Test fun `los paquetes criticos y la propia app estan protegidos`() {
        listOf("android", "com.android.systemui", "com.miui.home", "com.julen.glaciar.debug", "com.android.providers.media", "com.android.permissioncontroller", "com.android.networkstack.tethering", "com.miui.packageinstaller", "moe.shizuku.privileged.api")
            .forEach { assertTrue(ProtectedPackages.isProtected(it), it) }
        assertFalse(ProtectedPackages.isProtected("com.spotify.music"))
        // Un extra desactivable nunca puede ser a la vez un paquete protegido.
        assertTrue(FactoryExtras.catalog.keys.none(ProtectedPackages::isProtected))
    }

    @Test fun `nombres de paquete invalidos se rechazan`() {
        listOf("com.a;rm -rf", "../etc", "sinpunto", "", "com.a b", "-a.b", "com..a").forEach { assertFalse(PackageNames.isValid(it), it) }
        assertTrue(PackageNames.isValid("com.miui.home"))
    }

    @Test fun `apk sobrante solo si lo instalado es igual o mas nuevo`() {
        val f = FileEntry("/sdcard/Download/a.APK", 10, 0)
        assertTrue(JunkRules.isApk(f))
        assertTrue(JunkRules.classifyApk(f, ApkFacts("a.b", 5, 5)).preselected)
        assertFalse(JunkRules.classifyApk(f, ApkFacts("a.b", 6, 5)).preselected)
        assertFalse(JunkRules.classifyApk(f, ApkFacts("a.b", 6, null)).preselected)
        assertFalse(JunkRules.classifyApk(f, null).preselected)
    }

    @Test fun `un temporal reciente no es basura`() {
        assertFalse(JunkRules.isTemporary(FileEntry("/x/a.tmp", 1, now), now))
        assertTrue(JunkRules.isTemporary(FileEntry("/x/a.tmp", 1, now - 3 * UnusedApps.DAY), now))
        assertFalse(JunkRules.isTemporary(FileEntry("/x/foto.jpg", 1, 0), now))
    }

    @Test fun `de los duplicados se conserva el mas antiguo y nada va marcado`() {
        val a = FileEntry("/s/a.jpg", 5, 100); val b = FileEntry("/s/b.jpg", 5, 50); val c = FileEntry("/s/c.jpg", 5, 200)
        val r = JunkRules.duplicates(listOf(a, b, c))
        assertEquals(listOf(a, c), r.map { it.file })
        assertTrue(r.none { it.preselected })
        assertTrue(r.all { it.keeper == b })
    }

    @Test fun `nunca se pueden borrar todas las copias de un duplicado enorme`() {
        val a = FileEntry("/s/a.mp4", 500L * 1024 * 1024, 50); val b = a.copy(path = "/s/b.mp4", modifiedAt = 100)
        val copies = JunkRules.duplicates(listOf(a, b))
        assertTrue(JunkRules.large(listOf(a, b), copies).isEmpty(), "la copia conservada no puede ofrecerse como archivo grande")
        val batch = copies + JunkFile(a, JunkKind.LARGE, preselected = false)
        assertEquals(listOf(a), JunkRules.deletable(batch) { true }.map { it.file })
        assertTrue(JunkRules.deletable(copies) { false }.isEmpty(), "sin el original, la copia ya no sobra")
        assertEquals(listOf(b), JunkRules.deletable(copies) { true }.map { it.file })
    }

    @Test fun `lo de la papelera recupera su nombre y su fecha`() {
        assertEquals("a-b.mp4" to 1_800_652_470_000, JunkRules.trashLabel(".trashed-1800652470-a-b.mp4"))
        assertNull(JunkRules.trashLabel("a.mp4")); assertNull(JunkRules.trashLabel(".trashed-x-a.mp4")); assertNull(JunkRules.trashLabel(".trashed-99999999999999999999-a.mp4"))
    }

    @Test fun `descargas viejas solo las sueltas y nunca la copia que se conserva`() {
        val now = 400 * UnusedApps.DAY
        fun file(path: String, day: Long) = FileEntry(path, 100, day * UnusedApps.DAY)
        val old = file("/r/Download/factura.pdf", 10); val kept = file("/r/Download/foto.jpg", 10)
        val files = listOf(old, kept, file("/r/Download/nueva.pdf", 390), file("/r/Download/curso/tema1.pdf", 10), file("/r/Download/.nomedia", 10), file("/r/Documents/x.pdf", 10))
        val found = listOf(JunkFile(file("/r/DCIM/foto.jpg", 20), JunkKind.DUPLICATE, preselected = false, keeper = kept))
        assertEquals(listOf(old), JunkRules.oldDownloads(files, found, "/r/Download", now).map { it.file })
    }

    @Test fun `quien ya tiene las animaciones apagadas no necesita el ajuste`() {
        val anim = Tweaks.all.first { it.id == TweakId.FAST_ANIMATIONS }
        val keys = anim.targets.map { it.key }
        assertEquals(TweakState.APPLIED, Tweaks.state(anim, keys.associateWith { "0" }))
        assertEquals(listOf(keys[0]), Tweaks.pendingTargets(anim, mapOf(keys[0] to "1", keys[1] to "0.0", keys[2] to "0.5")).map { it.key })
    }

    @Test fun `estado de los ajustes, con claves ausentes y de HyperOS`() {
        val anim = Tweaks.all.first { it.id == TweakId.FAST_ANIMATIONS }
        val keys = anim.targets.map { it.key }
        assertEquals(TweakState.NOT_APPLIED, Tweaks.state(anim, mapOf(keys[0] to "1.0", keys[1] to "0.5", keys[2] to "0.5")))
        assertEquals(TweakState.APPLIED, Tweaks.state(anim, keys.associateWith { "0.50" }))
        assertEquals(TweakState.NOT_APPLIED, Tweaks.state(anim, emptyMap()))
        val hyper = Tweaks.all.first { it.id == TweakId.NO_DIAGNOSTICS }
        assertEquals(TweakState.UNAVAILABLE, Tweaks.state(hyper, emptyMap()))
        assertEquals(TweakState.APPLIED, Tweaks.state(hyper, mapOf(hyper.targets[0].key to "0")))
    }

    @Test fun `el proceso privilegiado solo escribe claves y valores previstos`() {
        val dns = SettingKey(SettingsTable.GLOBAL, "private_dns_specifier")
        assertTrue(SettingsAllowList.canWrite(dns, "dns.adguard-dns.com"))
        assertFalse(SettingsAllowList.canWrite(dns, "a b; reboot"))
        assertFalse(SettingsAllowList.canWrite(SettingKey(SettingsTable.GLOBAL, "adb_enabled"), "1"))
        assertFalse(SettingsAllowList.canWrite(SettingKey(SettingsTable.SYSTEM, "private_dns_specifier"), "dns.google"))
        assertTrue(SettingsAllowList.canWrite(dns, null))
        // Todo lo que el catálogo quiere escribir tiene que estar permitido.
        Tweaks.all.flatMap { it.targets }.forEach { assertTrue(SettingsAllowList.canWrite(it.key, it.value), it.key.name) }
    }
}
