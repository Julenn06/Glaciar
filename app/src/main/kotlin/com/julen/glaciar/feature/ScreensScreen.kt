package com.julen.glaciar.feature

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.drawable.Icon as SystemIcon
import android.provider.Settings
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.HiddenPage
import com.julen.glaciar.core.system.PageGroup
import com.julen.glaciar.core.system.ScreenEntry
import com.julen.glaciar.core.system.ScreensRepository
import com.julen.glaciar.core.system.SystemScreens
import com.julen.glaciar.domain.searchKey
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.SearchField
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ScreensState(
    val pages: Map<HiddenPage, Intent>? = null,
    val developerOn: Boolean = true,
    val apps: List<SystemScreens>? = null,
    val failed: Boolean = false,
    val expanded: String? = null,
    val titles: List<ScreenEntry>? = null,
    /** Favoritos del explorador que siguen existiendo, con su nombre. */
    val pinnedEntries: List<ScreenEntry> = emptyList(),
    val message: Int? = null,
)

class ScreensViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(ScreensState())
    val pinned = container.screens.pinned.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    fun refresh() { read({ state.update { it.copy(failed = it.pages == null) } }) {
        val pages = container.screens.available()
        state.update { it.copy(pages = pages, developerOn = container.screens.isDeveloperOn(), failed = false) }
        loadPinned(container.screens.pinnedNow())
    } }

    private suspend fun loadPinned(ids: Set<String>) { val entries = container.screens.entries(ids); state.update { it.copy(pinnedEntries = entries) } }

    fun explore() {
        if (state.value.apps != null) return
        read({ state.update { it.copy(failed = true) } }) { val apps = container.screens.explore(); state.update { it.copy(apps = apps, failed = false) } }
    }

    fun toggle(app: SystemScreens) {
        if (state.value.expanded == app.packageName) { state.update { it.copy(expanded = null, titles = null) }; return }
        state.update { it.copy(expanded = app.packageName, titles = null) }
        read({ state.update { it.copy(expanded = null) } }) {
            val titles = container.screens.titles(app)
            state.update { if (it.expanded == app.packageName) it.copy(titles = titles) else it }
        }
    }

    fun intent(entry: ScreenEntry): Intent? = container.screens.intent(entry.packageName, entry.activity)
    fun pin(id: String, on: Boolean) { container.scope.launch { container.screens.setPinned(id, on); loadPinned(container.screens.pinnedNow()) } }

    fun open(context: Context, intent: Intent?) { val ok = intent != null && context.tryOpen(Intent(intent)); state.update { it.copy(message = if (ok) null else R.string.screen_failed) } }

    fun addToHome(context: Context, id: String, label: String, packageName: String, intent: Intent?) {
        container.scope.launch {
            val icon = container.apps.icon(packageName)?.asAndroidBitmap()
            val ok = intent != null && context.pinShortcut(id, label, icon, intent)
            state.update { it.copy(message = if (ok) R.string.screen_added else R.string.screen_not_added) }
        }
    }
}

/** Android enseña su propia confirmación. @return si el lanzador admite accesos directos y ha recibido la petición. */
private fun Context.pinShortcut(id: String, label: String, icon: Bitmap?, intent: Intent): Boolean {
    val manager = getSystemService(ShortcutManager::class.java) ?: return false
    if (!manager.isRequestPinShortcutSupported) return false
    val image = icon?.let(SystemIcon::createWithBitmap) ?: SystemIcon.createWithResource(this, R.mipmap.ic_launcher)
    return try {
        manager.requestPinShortcut(ShortcutInfo.Builder(this, id).setShortLabel(label).setIcon(image).setIntent(Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)).build(), null)
    } catch (_: IllegalStateException) { false } catch (_: IllegalArgumentException) { false }
}

private const val CURATED = 0

@Composable
fun ScreensScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { ScreensViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val pinned by vm.pinned.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var section by rememberSaveable { mutableIntStateOf(CURATED) }
    var query by rememberSaveable { mutableStateOf("") }
    val key = query.trim().searchKey()
    WhenVisible(Access.READY, section) { vm.refresh(); if (section != CURATED) vm.explore() }

    val message = state.message?.let { stringResource(it) }
    // Buscar por nombre de app o de pantalla: si coincide la app se enseñan todas las suyas.
    val shown = remember(state.apps, key) {
        if (key.isEmpty()) state.apps else state.apps?.filter { app -> app.label.searchKey().contains(key) || app.packageName.contains(key) || app.activities.any { ScreensRepository.shortName(it).lowercase().contains(key) } }
    }
    GlassList(result = message) {
        item("title") { BackTitle(stringResource(R.string.tool_screens), onBack) }
        item("hero") {
            Panel {
                Text(stringResource(R.string.screens_title), style = MaterialTheme.typography.titleLarge)
                Hint(stringResource(if (section == CURATED) R.string.screens_text else R.string.explore_text), Modifier.padding(top = 6.dp))
                ResultLine(message)
            }
        }
        item("tabs") { Segments(listOf(stringResource(R.string.screens_curated), stringResource(R.string.screens_explore)), section, { section = it }) }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.screens_failed), { vm.refresh(); if (section != CURATED) vm.explore() }) }; return@GlassList }

        if (section == CURATED) {
            val pages = state.pages ?: run { item("loading") { Loading(stringResource(R.string.screens_loading)) }; return@GlassList }
            if (!state.developerOn) item("developer") {
                Panel {
                    Text(stringResource(R.string.developer_off), style = MaterialTheme.typography.titleMedium)
                    Hint(stringResource(R.string.developer_off_text), Modifier.padding(top = 6.dp, bottom = 14.dp))
                    SoftButton(stringResource(R.string.developer_about), { vm.open(context, Intent(Settings.ACTION_DEVICE_INFO_SETTINGS)) })
                }
            }
            val top = pages.keys.filter { it.name in pinned }
            if (top.isNotEmpty() || state.pinnedEntries.isNotEmpty()) item("pinned") { SectionTitle(stringResource(R.string.screens_pinned)) }
            top.forEach { page -> item("top-$page", contentType = "page") { PageRow(page, pages.getValue(page), true, container, vm) } }
            state.pinnedEntries.forEach { entry -> item("top-${entry.id}", contentType = "page") { EntryRow(entry, true, container, vm) } }
            PageGroup.entries.forEach { group ->
                val here = pages.filterKeys { it.group == group && it.name !in pinned }
                if (here.isEmpty()) return@forEach
                item("group-$group", contentType = "section") { SectionTitle(stringResource(group.title)) }
                here.forEach { (page, intent) -> item(page.name, contentType = "page") { PageRow(page, intent, false, container, vm) } }
            }
            val missing = HiddenPage.entries.size - pages.size
            if (missing > 0) item("missing") { Hint(pluralStringResource(R.plurals.screens_missing, missing, missing), Modifier.padding(8.dp)) }
        } else {
            val apps = shown ?: run { item("exploring") { Loading(stringResource(R.string.explore_loading), rows = 6) }; return@GlassList }
            item("search") { SearchField(query, { query = it }, stringResource(R.string.explore_search)) }
            if (apps.isEmpty()) item("none") { Hint(stringResource(R.string.explore_none), Modifier.padding(8.dp)) }
            apps.forEach { app ->
                item(app.packageName, contentType = "app") {
                    ListRow(
                        app.label, app.packageName, leading = { AppIcon(app.packageName, container.apps) }, value = app.activities.size.toString(), onClick = { vm.toggle(app) },
                    )
                }
                if (state.expanded != app.packageName) return@forEach
                val titles = state.titles ?: run { item("loading-${app.packageName}") { Loading(stringResource(R.string.explore_names), rows = 2) }; return@forEach }
                val matches = titles.filter { key.isEmpty() || it.title.searchKey().contains(key) || ScreensRepository.shortName(it.activity).lowercase().contains(key) }.ifEmpty { titles }
                matches.forEach { entry -> item(entry.id, contentType = "page") { EntryRow(entry, entry.id in pinned, container, vm, Modifier.padding(start = 20.dp)) } }
            }
        }
    }
}

@Composable
private fun PageRow(page: HiddenPage, intent: Intent, pinned: Boolean, container: AppContainer, vm: ScreensViewModel) {
    val context = LocalContext.current
    val title = stringResource(page.title)
    val packageName = remember(intent) { intent.component?.packageName ?: intent.resolveActivity(context.packageManager)?.packageName ?: context.packageName }
    ListRow(
        title, stringResource(page.text), leading = { AppIcon(packageName, container.apps) },
        trailing = { RowMenu(title, pinned, { vm.pin(page.name, !pinned) }, { vm.addToHome(context, page.name, title, packageName, intent) }) },
        onClick = { vm.open(context, intent) },
    )
}

@Composable
private fun EntryRow(entry: ScreenEntry, pinned: Boolean, container: AppContainer, vm: ScreensViewModel, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    ListRow(
        entry.title, ScreensRepository.shortName(entry.activity), modifier, leading = { AppIcon(entry.packageName, container.apps, 32.dp) },
        trailing = { RowMenu(entry.title, pinned, { vm.pin(entry.id, !pinned) }, { vm.addToHome(context, entry.id, entry.title, entry.packageName, vm.intent(entry)) }) },
        onClick = { vm.open(context, vm.intent(entry)) },
    )
}

@Composable
private fun RowMenu(name: String, pinned: Boolean, onPin: () -> Unit, onHome: () -> Unit) = Box {
    var open by remember { mutableStateOf(false) }
    IconButton({ open = true }) {
        Icon(if (pinned) Icons.Rounded.PushPin else Icons.Rounded.MoreVert, stringResource(R.string.options_for, name), tint = if (pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
    }
    DropdownMenu(open, { open = false }, containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
        DropdownMenuItem({ Text(stringResource(if (pinned) R.string.screen_unpin else R.string.screen_pin)) }, { open = false; onPin() })
        DropdownMenuItem({ Text(stringResource(R.string.screen_home)) }, { open = false; onHome() })
    }
}

private val PageGroup.title get() = when (this) {
    PageGroup.SCREEN -> R.string.pages_screen
    PageGroup.SPEED -> R.string.pages_speed
    PageGroup.POWER -> R.string.group_battery
    PageGroup.DEVELOPER -> R.string.pages_developer
    PageGroup.INSIDE -> R.string.pages_inside
    PageGroup.PRIVACY -> R.string.group_privacy
}

internal val HiddenPage.title get() = when (this) {
    HiddenPage.REFRESH_RATE -> R.string.page_refresh_rate
    HiddenPage.REFRESH_BY_APP -> R.string.page_refresh_by_app
    HiddenPage.COLOUR -> R.string.page_colour
    HiddenPage.MEMORY_BY_APP -> R.string.page_memory_by_app
    HiddenPage.BATTERY_CARE -> R.string.page_battery_care
    HiddenPage.POWER_SCHEDULE -> R.string.page_power_schedule
    HiddenPage.EXACT_ALARMS -> R.string.page_exact_alarms
    HiddenPage.WAKE_SCREEN -> R.string.page_wake_screen
    HiddenPage.VENDOR_FIREWALL -> R.string.page_vendor_firewall
    HiddenPage.LINK_TURBO -> R.string.page_link_turbo
    HiddenPage.VENDOR_ADS -> R.string.page_vendor_ads
    HiddenPage.DIAGNOSTICS -> R.string.page_diagnostics
    HiddenPage.IMAGE_ENGINE -> R.string.page_image_engine
    HiddenPage.EXTRA_DIM -> R.string.page_extra_dim
    HiddenPage.GAME_TURBO -> R.string.page_game_turbo
    HiddenPage.GAME_PERFORMANCE -> R.string.page_game_performance
    HiddenPage.MEMORY_EXTENSION -> R.string.page_memory_extension
    HiddenPage.RUNNING_SERVICES -> R.string.page_running_services
    HiddenPage.ALL_APPS -> R.string.page_all_apps
    HiddenPage.APP_SAVER -> R.string.page_app_saver
    HiddenPage.AUTOSTART -> R.string.page_autostart
    HiddenPage.POWER_MODES -> R.string.page_power_modes
    HiddenPage.CHARGING -> R.string.page_charging
    HiddenPage.DOZE_LIST -> R.string.page_doze_list
    HiddenPage.DEVELOPER -> R.string.page_developer
    HiddenPage.DEV_STANDBY -> R.string.page_dev_standby
    HiddenPage.DEV_BACKGROUND -> R.string.page_dev_background
    HiddenPage.DEV_WIFI_SCAN -> R.string.page_dev_wifi_scan
    HiddenPage.DEV_LOG_SIZE -> R.string.page_dev_log_size
    HiddenPage.DEV_GPU_DRIVER -> R.string.page_dev_gpu_driver
    HiddenPage.DEV_CHILD_PROCESSES -> R.string.page_dev_child_processes
    HiddenPage.DEV_SHOW_RATE -> R.string.page_dev_show_rate
    HiddenPage.HARDWARE_TEST -> R.string.page_hardware_test
    HiddenPage.RADIO_INFO -> R.string.page_radio_info
    HiddenPage.BATTERY_INFO -> R.string.page_battery_info
    HiddenPage.NOTICE_HISTORY -> R.string.page_notice_history
    HiddenPage.ADS_ID -> R.string.page_ads_id
    HiddenPage.OVERLAYS -> R.string.page_overlays
    HiddenPage.WRITE_SETTINGS -> R.string.page_write_settings
    HiddenPage.NOTICE_ACCESS -> R.string.page_notice_access
}

private val HiddenPage.text get() = when (this) {
    HiddenPage.REFRESH_RATE -> R.string.page_refresh_rate_text
    HiddenPage.REFRESH_BY_APP -> R.string.page_refresh_by_app_text
    HiddenPage.COLOUR -> R.string.page_colour_text
    HiddenPage.MEMORY_BY_APP -> R.string.page_memory_by_app_text
    HiddenPage.BATTERY_CARE -> R.string.page_battery_care_text
    HiddenPage.POWER_SCHEDULE -> R.string.page_power_schedule_text
    HiddenPage.EXACT_ALARMS -> R.string.page_exact_alarms_text
    HiddenPage.WAKE_SCREEN -> R.string.page_wake_screen_text
    HiddenPage.VENDOR_FIREWALL -> R.string.page_vendor_firewall_text
    HiddenPage.LINK_TURBO -> R.string.page_link_turbo_text
    HiddenPage.VENDOR_ADS -> R.string.page_vendor_ads_text
    HiddenPage.DIAGNOSTICS -> R.string.page_diagnostics_text
    HiddenPage.IMAGE_ENGINE -> R.string.page_image_engine_text
    HiddenPage.EXTRA_DIM -> R.string.page_extra_dim_text
    HiddenPage.GAME_TURBO -> R.string.page_game_turbo_text
    HiddenPage.GAME_PERFORMANCE -> R.string.page_game_performance_text
    HiddenPage.MEMORY_EXTENSION -> R.string.page_memory_extension_text
    HiddenPage.RUNNING_SERVICES -> R.string.page_running_services_text
    HiddenPage.ALL_APPS -> R.string.page_all_apps_text
    HiddenPage.APP_SAVER -> R.string.page_app_saver_text
    HiddenPage.AUTOSTART -> R.string.page_autostart_text
    HiddenPage.POWER_MODES -> R.string.page_power_modes_text
    HiddenPage.CHARGING -> R.string.page_charging_text
    HiddenPage.DOZE_LIST -> R.string.page_doze_list_text
    HiddenPage.DEVELOPER -> R.string.page_developer_text
    HiddenPage.DEV_STANDBY -> R.string.page_dev_standby_text
    HiddenPage.DEV_BACKGROUND -> R.string.page_dev_background_text
    HiddenPage.DEV_WIFI_SCAN -> R.string.page_dev_wifi_scan_text
    HiddenPage.DEV_LOG_SIZE -> R.string.page_dev_log_size_text
    HiddenPage.DEV_GPU_DRIVER -> R.string.page_dev_gpu_driver_text
    HiddenPage.DEV_CHILD_PROCESSES -> R.string.page_dev_child_processes_text
    HiddenPage.DEV_SHOW_RATE -> R.string.page_dev_show_rate_text
    HiddenPage.HARDWARE_TEST -> R.string.page_hardware_test_text
    HiddenPage.RADIO_INFO -> R.string.page_radio_info_text
    HiddenPage.BATTERY_INFO -> R.string.page_battery_info_text
    HiddenPage.NOTICE_HISTORY -> R.string.page_notice_history_text
    HiddenPage.ADS_ID -> R.string.page_ads_id_text
    HiddenPage.OVERLAYS -> R.string.page_overlays_text
    HiddenPage.WRITE_SETTINGS -> R.string.page_write_settings_text
    HiddenPage.NOTICE_ACCESS -> R.string.page_notice_access_text
}
