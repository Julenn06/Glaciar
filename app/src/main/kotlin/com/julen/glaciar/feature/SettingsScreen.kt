package com.julen.glaciar.feature

import android.Manifest
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.julen.glaciar.AppContainer
import com.julen.glaciar.BuildConfig
import com.julen.glaciar.R
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.Prefs
import com.julen.glaciar.core.data.ThemeMode
import com.julen.glaciar.core.shizuku.ShizukuState
import com.julen.glaciar.core.system.MaintenanceWorker
import com.julen.glaciar.core.update.UpdateFailure
import com.julen.glaciar.core.update.UpdateState
import com.julen.glaciar.core.update.Updater
import com.julen.glaciar.domain.Release
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.GlassIconButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.LevelTube
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.Toggle
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.launch

@Composable
internal fun BackTitle(title: String, onBack: () -> Unit, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        GlassIconButton(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back), onBack)
        Text(title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.headlineMedium)
        trailing()
    }
}

@Composable
fun SettingsScreen(container: AppContainer, prefs: Prefs, onBack: () -> Unit, openHistory: () -> Unit, openCompatibility: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val update by container.updater.state.collectAsStateWithLifecycle()
    val shizuku by container.shizuku.state.collectAsStateWithLifecycle()
    fun setAuto(on: Boolean) { container.scope.launch { container.preferences.setAutoMaintenance(on); MaintenanceWorker.schedule(context, on) } }
    val askNotifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { setAuto(true) }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item("title") { BackTitle(stringResource(R.string.settings), onBack) }
        item("update") { UpdateCard(update, prefs.lastUpdateCheck, container.updater) }
        item("auto") {
            Panel {
                Toggle(stringResource(R.string.auto_title), stringResource(R.string.auto_text), prefs.autoMaintenance) { on ->
                    if (on) askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS) else setAuto(false)
                }
            }
        }
        item("look") {
            Panel {
                Text(stringResource(R.string.theme_title), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(10.dp))
                Segments(listOf(stringResource(R.string.theme_system), stringResource(R.string.theme_light), stringResource(R.string.theme_dark)), prefs.theme.ordinal, { scope.launch { container.preferences.setTheme(ThemeMode.entries[it]) } })
                Spacer(Modifier.height(10.dp))
                Toggle(stringResource(R.string.living_title), stringResource(R.string.living_text), prefs.livingBackground) { scope.launch { container.preferences.setLivingBackground(it) } }
            }
        }
        item("history") { Panel(onClick = openHistory) { Text(stringResource(R.string.history), style = MaterialTheme.typography.titleSmall); Hint(stringResource(R.string.history_text)) } }
        item("compat") { Panel(onClick = openCompatibility) { Text(stringResource(R.string.compat_title), style = MaterialTheme.typography.titleSmall); Hint(stringResource(R.string.compat_hint)) } }
        item("about") {
            Panel {
                val state = shizuku
                Text(stringResource(R.string.about_title), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Hint(stringResource(if (state is ShizukuState.Ready) (if (state.isRoot) R.string.shizuku_root else R.string.shizuku_shell) else R.string.shizuku_off))
                Hint(stringResource(R.string.about_text))
                Spacer(Modifier.height(12.dp))
                SoftButton(stringResource(R.string.about_code), { context.open(Intent(Intent.ACTION_VIEW, Updater.PROJECT_URL.toUri())) })
            }
        }
    }
}

@Composable
private fun UpdateCard(state: UpdateState, lastCheck: Long, updater: Updater) = Panel {
    Text(stringResource(R.string.update_title), style = MaterialTheme.typography.titleLarge)
    Spacer(Modifier.height(4.dp))
    Hint(stringResource(R.string.update_installed, BuildConfig.VERSION_NAME))
    when (state) {
        UpdateState.Idle, UpdateState.Checking -> if (lastCheck > 0) Hint(stringResource(R.string.update_last, ago(lastCheck)))
        is UpdateState.UpToDate -> Hint(stringResource(R.string.update_none))
        is UpdateState.Available -> ReleaseNotes(state.release)
        is UpdateState.Downloading -> { Hint(stringResource(R.string.update_downloading, state.release.version.toString())); Spacer(Modifier.height(12.dp)); LevelTube(state.progress) }
        is UpdateState.Installing -> Hint(stringResource(R.string.update_installing))
        is UpdateState.NeedsConfirmation -> Hint(stringResource(R.string.update_confirm_text))
        is UpdateState.Failed -> Text(
            stringResource(
                when (state.reason) {
                    UpdateFailure.NETWORK -> R.string.update_error_network
                    UpdateFailure.NO_RELEASE -> R.string.update_error_none
                    UpdateFailure.RATE_LIMIT -> R.string.update_error_limit
                    UpdateFailure.BAD_DOWNLOAD -> R.string.update_error_hash
                    UpdateFailure.WRONG_SIGNATURE -> R.string.update_error_signature
                    UpdateFailure.INSTALL_REJECTED -> R.string.update_error_install
                },
            ),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error,
        )
    }
    Spacer(Modifier.height(16.dp))
    val release = (state as? UpdateState.Available)?.release ?: (state as? UpdateState.Failed)?.release
    val context = LocalContext.current
    when {
        state is UpdateState.NeedsConfirmation -> GlassButton(stringResource(R.string.update_confirm), { context.open(state.dialog) }, Modifier.fillMaxWidth())
        release?.apk != null -> GlassButton(stringResource(R.string.update_install, release.version.toString()), { updater.install(release) }, Modifier.fillMaxWidth())
        release != null -> GlassButton(stringResource(R.string.update_page), { context.open(Intent(Intent.ACTION_VIEW, release.pageUrl.toUri())) }, Modifier.fillMaxWidth())
        else -> GlassButton(
            stringResource(R.string.update_check), updater::check, Modifier.fillMaxWidth(),
            busy = state is UpdateState.Checking || state is UpdateState.Downloading || state is UpdateState.Installing,
        )
    }
}

@Composable
private fun ReleaseNotes(release: Release) {
    Spacer(Modifier.height(10.dp))
    Text(stringResource(R.string.update_available, release.version.toString()), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    release.notes.forEach { Hint("· $it", Modifier.padding(top = 4.dp)) }
}

@Composable
fun HistoryScreen(container: AppContainer, onBack: () -> Unit) {
    val entries by remember { container.dao.history() }.collectAsStateWithLifecycle(null)
    val scope = rememberCoroutineScope()
    var confirm by remember { mutableStateOf(false) }
    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item("title") {
            BackTitle(stringResource(R.string.history), onBack) {
                if (!entries.isNullOrEmpty()) GlassIconButton(Icons.Rounded.DeleteSweep, stringResource(R.string.history_clear), { confirm = true })
            }
        }
        val list = entries ?: run { item("loading") { Loading(stringResource(R.string.history_loading)) }; return@LazyColumn }
        if (list.isEmpty()) item("empty") { SectionTitle(stringResource(R.string.history_empty)) }
        items(list, key = { it.id }, contentType = { "entry" }) { e -> ListRow(entryText(e), ago(e.at) + if (e.automatic) " · " + stringResource(R.string.history_auto) else "") }
    }
    if (confirm) Confirm(stringResource(R.string.history_clear), stringResource(R.string.history_clear_text), stringResource(R.string.delete), { scope.launch { container.dao.clearHistory() } }, { confirm = false }, danger = true)
}

@Composable
private fun entryText(e: HistoryEntry): String {
    val label = e.label.orEmpty()
    return when (HistoryKind.entries.firstOrNull { it.name == e.kind }) {
        HistoryKind.CACHE -> if (e.bytes > 0) stringResource(R.string.result_cache, bytes(e.bytes)) else stringResource(R.string.history_cache)
        HistoryKind.MEMORY -> pluralStringResource(R.plurals.result_memory, e.count, e.count, bytes(e.bytes))
        HistoryKind.FILES -> pluralStringResource(R.plurals.result_files, e.count, e.count, bytes(e.bytes))
        HistoryKind.TWEAKS -> pluralStringResource(R.plurals.result_tweaks, e.count, e.count)
        HistoryKind.COMPILE -> pluralStringResource(R.plurals.result_compile, e.count, e.count)
        HistoryKind.COOLING -> stringResource(R.string.history_cooling, e.bytes / 10f, e.count / 10f)
        HistoryKind.UNINSTALL -> stringResource(R.string.app_uninstalled, label)
        HistoryKind.ARCHIVE -> stringResource(R.string.app_archived, label)
        HistoryKind.BROUGHT_BACK -> stringResource(R.string.back_done, label)
        HistoryKind.DISABLE -> stringResource(R.string.app_disabled, label)
        HistoryKind.ENABLE -> stringResource(R.string.app_enabled, label)
        HistoryKind.RESTRICT -> stringResource(R.string.app_restricted, label)
        HistoryKind.PHOTOS -> pluralStringResource(R.plurals.history_photos, e.count, e.count, bytes(e.bytes))
        HistoryKind.VIDEOS -> pluralStringResource(R.plurals.history_videos, e.count, e.count, bytes(e.bytes))
        HistoryKind.LEFTOVERS -> pluralStringResource(R.plurals.leftovers_result, e.count, e.count, bytes(e.bytes))
        HistoryKind.DATA -> stringResource(R.string.data_off_done, label)
        HistoryKind.CUT -> stringResource(R.string.net_off_done, label)
        HistoryKind.UNCUT -> stringResource(R.string.net_on_done, label)
        HistoryKind.MUTED -> stringResource(R.string.mute_done, label)
        HistoryKind.UNMUTED -> stringResource(R.string.unmute_done, label)
        HistoryKind.PERMISSION -> stringResource(R.string.permission_removed, label)
        HistoryKind.STRESS -> stringResource(R.string.stress_history, e.count)
        HistoryKind.GAME -> stringResource(R.string.game_history, label)
        HistoryKind.DOZE -> stringResource(R.string.doze_off_done, label)
        HistoryKind.AUTOSTART -> stringResource(R.string.autostart_off_done, label)
        HistoryKind.SKIPPED -> stringResource(if (e.count > 0) R.string.history_skipped_unread else R.string.history_skipped)
        HistoryKind.DISPLAY -> stringResource(R.string.display_done)
        HistoryKind.CHARGER, null -> label
    }
}
