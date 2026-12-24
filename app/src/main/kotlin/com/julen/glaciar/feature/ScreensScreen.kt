package com.julen.glaciar.feature

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.HiddenPage
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

data class ScreensState(val pages: Map<HiddenPage, Intent>? = null, val failed: Boolean = false)

class ScreensViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(ScreensState())

    fun refresh() { read({ state.update { it.copy(failed = it.pages == null) } }) { val pages = container.screens.available(); state.update { ScreensState(pages) } } }
}

/** Lo poco que solo puede cambiar el propio sistema: se abre la pantalla exacta. */
@Composable
fun ScreensScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ScreensViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var blocked by remember { mutableStateOf(false) }
    WhenVisible(Access.READY) { vm.refresh() }

    val message = if (blocked) stringResource(R.string.screen_failed) else null
    GlassList(result = message) {
        item("title") { BackTitle(stringResource(R.string.tool_screens), onBack) }
        item("hero") {
            Panel {
                Text(stringResource(R.string.screens_title), style = MaterialTheme.typography.titleLarge)
                Hint(stringResource(R.string.screens_text), Modifier.padding(top = 6.dp))
                ResultLine(message)
            }
        }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.screens_failed), vm::refresh) }; return@GlassList }
        val pages = state.pages ?: run { item("loading") { Loading(stringResource(R.string.screens_loading)) }; return@GlassList }
        pages.forEach { (page, intent) ->
            item(page.name, contentType = "page") {
                val packageName = remember(intent) { intent.component?.packageName ?: intent.resolveActivity(context.packageManager)?.packageName ?: context.packageName }
                ListRow(stringResource(page.title), stringResource(page.text), leading = { AppIcon(packageName, container.apps) }, onClick = { blocked = !context.tryOpen(Intent(intent)) })
            }
        }
        if (pages.isEmpty()) item("none") { Hint(stringResource(R.string.screens_none), Modifier.padding(8.dp)) }
    }
}

internal val HiddenPage.title get() = when (this) {
    HiddenPage.BATTERY_CARE -> R.string.page_battery_care
    HiddenPage.CHARGING -> R.string.page_charging
    HiddenPage.MEMORY_EXTENSION -> R.string.page_memory_extension
    HiddenPage.IMAGE_ENGINE -> R.string.page_image_engine
    HiddenPage.REFRESH_BY_APP -> R.string.page_refresh_by_app
    HiddenPage.GAME_TURBO -> R.string.page_game_turbo
    HiddenPage.VENDOR_ADS -> R.string.page_vendor_ads
    HiddenPage.ADS_ID -> R.string.page_ads_id
    HiddenPage.NOTICE_HISTORY -> R.string.page_notice_history
    HiddenPage.HARDWARE_TEST -> R.string.page_hardware_test
}

private val HiddenPage.text get() = when (this) {
    HiddenPage.BATTERY_CARE -> R.string.page_battery_care_text
    HiddenPage.CHARGING -> R.string.page_charging_text
    HiddenPage.MEMORY_EXTENSION -> R.string.page_memory_extension_text
    HiddenPage.IMAGE_ENGINE -> R.string.page_image_engine_text
    HiddenPage.REFRESH_BY_APP -> R.string.page_refresh_by_app_text
    HiddenPage.GAME_TURBO -> R.string.page_game_turbo_text
    HiddenPage.VENDOR_ADS -> R.string.page_vendor_ads_text
    HiddenPage.ADS_ID -> R.string.page_ads_id_text
    HiddenPage.NOTICE_HISTORY -> R.string.page_notice_history_text
    HiddenPage.HARDWARE_TEST -> R.string.page_hardware_test_text
}
