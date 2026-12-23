package com.julen.glaciar.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdateTest {
    private val parser = ReleaseParser("Julenn06", "Glaciar")
    private val hash = "a".repeat(64)

    private fun release(
        tag: String = "v1.2.0",
        url: String = "https://github.com/Julenn06/Glaciar/releases/download/v1.2.0/Glaciar-1.2.0.apk",
        digest: String? = "sha256:$hash",
        size: Long = 5_000_000,
        name: String = "Glaciar-1.2.0.apk",
        extra: String = "",
    ) = """{"tag_name":"$tag","html_url":"https://github.com/Julenn06/Glaciar/releases/tag/$tag",$extra
        "body":"## Novedades\n- **Más** rápido\n* `Nuevo` panel\ntexto","assets":[{"name":"$name","browser_download_url":"$url","size":$size,
        "digest":${digest?.let { "\"$it\"" }}}]}"""

    @Test fun `ordena versiones por numero y no por texto`() {
        assertTrue(Version.parse("v1.10.0")!! > Version.parse("1.9.9")!!)
        assertEquals(Version(2, 0, 0), Version.parse("2.0"))
    }

    @Test fun `una build de desarrollo no se compara`() {
        assertNull(Version.parse("1.0.0-debug"))
        assertNull(Version.parse("latest"))
        assertNull(Version.parse(null))
    }

    @Test fun `lee version, notas y apk`() {
        val r = assertNotNull(parser.parse(release()))
        assertEquals(Version(1, 2, 0), r.version)
        assertEquals(listOf("Más rápido", "Nuevo panel"), r.notes)
        assertEquals(hash, r.apk?.sha256)
    }

    @Test fun `no ofrece instalar una apk sin hash, de otro repositorio, enorme o de depuracion`() {
        assertNull(parser.parse(release(digest = null))!!.apk)
        assertNull(parser.parse(release(digest = "sha256:xyz"))!!.apk)
        assertNull(parser.parse(release(url = "https://github.com/otro/Glaciar/releases/download/v1/a.apk"))!!.apk)
        assertNull(parser.parse(release(size = ReleaseParser.MAX_APK_BYTES + 1))!!.apk)
        assertNull(parser.parse(release(name = "Glaciar-debug.apk"))!!.apk)
    }

    @Test fun `ignora borradores, preversiones y respuestas raras`() {
        assertNull(parser.parse(release(extra = "\"prerelease\":true,")))
        assertNull(parser.parse(release(extra = "\"draft\":true,")))
        assertNull(parser.parse(release(tag = "nightly")))
        assertNull(parser.parse("<html>error</html>"))
        assertNull(parser.parse("{\"message\":\"rate limit\"}"))
    }
}
