package com.julen.glaciar.domain

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** APK adjunta a una release. Sin [sha256] no se instala: es la prueba de que la descarga está intacta. */
data class ReleaseApk(val url: String, val size: Long, val sha256: String)

data class Release(val version: Version, val pageUrl: String, val notes: List<String>, val apk: ReleaseApk?)

/** Interpreta la respuesta de `releases/latest` de GitHub. Todo lo que llega de fuera se valida antes de usarse. */
class ReleaseParser(owner: String, repo: String) {
    private val releasesUrl = "https://github.com/$owner/$repo/releases/"
    private val json = Json { ignoreUnknownKeys = true }

    /** Null si la respuesta no es una release reconocible (formato distinto, etiqueta que no es una versión…). */
    fun parse(body: String): Release? {
        val dto = try {
            json.decodeFromString(ReleaseDto.serializer(), body)
        } catch (_: IllegalArgumentException) {
            return null
        }
        if (dto.draft || dto.prerelease) return null
        val version = Version.parse(dto.tagName) ?: return null
        val apk = dto.assets.firstNotNullOfOrNull { asset ->
            val hash = sha256(asset.digest)
            val trusted = asset.name.endsWith(".apk") && !asset.name.contains("debug") &&
                asset.url.startsWith(releasesUrl + "download/", ignoreCase = true) && asset.size in 1..MAX_APK_BYTES
            if (trusted && hash != null) ReleaseApk(asset.url, asset.size, hash) else null
        }
        val page = dto.htmlUrl.takeIf { it.startsWith(releasesUrl, ignoreCase = true) } ?: (releasesUrl + "latest")
        return Release(version, page, notes(dto.body), apk)
    }

    private fun notes(body: String?): List<String> = body.orEmpty().take(MAX_BODY).lineSequence()
        .map(String::trim)
        .filter { it.startsWith("- ") || it.startsWith("* ") }
        .map { it.drop(2).replace("**", "").replace("`", "").trim() }
        .filter(String::isNotEmpty)
        .take(MAX_NOTES)
        .toList()

    private fun sha256(digest: String?): String? = digest?.lowercase()
        ?.takeIf { it.startsWith("sha256:") }
        ?.substringAfter(':')
        ?.takeIf { h -> h.length == 64 && h.all { it in '0'..'9' || it in 'a'..'f' } }

    @Serializable
    private data class ReleaseDto(
        @SerialName("tag_name") val tagName: String,
        @SerialName("html_url") val htmlUrl: String = "",
        val body: String? = null,
        val draft: Boolean = false,
        val prerelease: Boolean = false,
        val assets: List<AssetDto> = emptyList(),
    )

    @Serializable
    private data class AssetDto(
        val name: String,
        @SerialName("browser_download_url") val url: String,
        val size: Long = 0,
        val digest: String? = null,
    )

    companion object {
        /** Techo absoluto de descarga, aunque la release declare otra cosa. */
        const val MAX_APK_BYTES = 100L * 1024 * 1024
        private const val MAX_BODY = 20_000
        private const val MAX_NOTES = 12
    }
}
