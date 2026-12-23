package com.julen.glaciar.feature

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.julen.glaciar.R
import com.julen.glaciar.core.system.CleanResult
import com.julen.glaciar.ui.component.bytes

/** Un mismo resultado se cuenta igual en todas las pantallas. Lo que no se ha podido medir nunca aparece como cero. */
@Composable
fun cacheText(result: CleanResult): String {
    val freed = result.freedBytes
    return when {
        !result.ok -> stringResource(R.string.result_cache_failed)
        freed == null -> stringResource(R.string.result_cache_unmeasured)
        freed == 0L -> stringResource(R.string.result_cache_none)
        else -> stringResource(R.string.result_cache, bytes(freed))
    }
}

@Composable
fun memoryText(result: CleanResult): String = when {
    !result.ok -> stringResource(R.string.result_memory_failed)
    result.count == 0 -> stringResource(R.string.result_memory_none)
    else -> pluralStringResource(R.plurals.result_memory, result.count, result.count, bytes(result.freedBytes ?: 0))
}

@Composable
fun filesText(result: CleanResult): String = when {
    result.count == 0 && result.asked > 0 -> stringResource(R.string.result_files_none)
    else -> pluralStringResource(R.plurals.result_files, result.count, result.count, bytes(result.freedBytes ?: 0)) + partial(result)
}

/** Si no han salido todos se dice, no solo los que sí. */
@Composable
private fun partial(result: CleanResult): String =
    if (result.count < result.asked) "\n" + pluralStringResource(R.plurals.result_missing, result.asked - result.count, result.asked - result.count) else ""
