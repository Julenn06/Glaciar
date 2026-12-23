package com.julen.glaciar.domain

/** Versión publicada (`v1.4.0`, `1.4`). Las builds de desarrollo (`1.4.0-debug`) no se comparan: [parse] da null. */
data class Version(val major: Int, val minor: Int, val patch: Int) : Comparable<Version> {
    override fun compareTo(other: Version): Int = compareValuesBy(this, other, Version::major, Version::minor, Version::patch)
    override fun toString(): String = "$major.$minor.$patch"

    companion object {
        private val FORMAT = Regex("^v?(\\d{1,4})\\.(\\d{1,4})(?:\\.(\\d{1,4}))?$")

        fun parse(text: String?): Version? {
            val m = FORMAT.matchEntire(text?.trim().orEmpty()) ?: return null
            return Version(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].ifEmpty { "0" }.toInt())
        }
    }
}
