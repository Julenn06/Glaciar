package com.julen.glaciar.domain

import java.text.Normalizer

private val MARKS = Regex("\\p{Mn}+")

/** Texto para buscar y ordenar sin que importen tildes ni mayúsculas: «Música» se encuentra con «musica». */
fun String.searchKey(): String = Normalizer.normalize(this, Normalizer.Form.NFD).replace(MARKS, "").lowercase()
