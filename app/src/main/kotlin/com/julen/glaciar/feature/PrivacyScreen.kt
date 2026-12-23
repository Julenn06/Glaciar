package com.julen.glaciar.feature

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.Contacts
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Sms
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.system.PermissionAudit
import com.julen.glaciar.core.system.SpecialAccess
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.Sensitive
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Failed
import com.julen.glaciar.ui.component.GlassList
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.Segments
import com.julen.glaciar.ui.component.Selection
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.component.flip
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Resultado de quitar un permiso a varias apps; se enseña solo en la lista de ese permiso. */
data class RevokeBatch(val kind: Sensitive, val done: Int, val total: Int)

data class PrivacyState(
    val audit: Map<Sensitive, PermissionAudit>? = null,
    val special: Map<SpecialAccess, List<AppInfo>>? = null,
    /** Apps esenciales, o que comparten identidad con una: se ven, pero no se les quita nada desde aquí. */
    val fixed: Set<String> = emptySet(),
    val open: Sensitive? = null,
    val selected: Set<String> = emptySet(),
    val busy: Boolean = false,
    val batch: RevokeBatch? = null,
    val failed: Boolean = false,
)

class PrivacyViewModel(private val container: AppContainer) : ViewModel() {
    val state = MutableStateFlow(PrivacyState())

    fun refresh() { read({ state.update { it.copy(failed = it.audit == null) } }) { reload() } }

    private suspend fun reload() {
        val audit = container.privacy.audit()
        val special = container.privacy.special()
        val essential = container.apps.activeRoles().essential
        val fixed = audit.values.flatMap { it.holders }.filter { h -> (h.sharedWith.keys + h.app.packageName).any { it in essential || ProtectedPackages.isProtected(it) } }
            .mapTo(HashSet()) { it.app.packageName }
        state.update { it.copy(audit = audit, fixed = fixed, special = special, failed = false) }
    }

    fun toggle(pkg: String) = state.update { it.copy(selected = it.selected.flip(pkg), batch = null) }
    fun select(packages: Set<String>) = state.update { it.copy(selected = packages, batch = null) }
    fun open(kind: Sensitive?) = state.update { it.copy(open = kind, selected = emptySet(), batch = null) }

    fun revoke(kind: Sensitive) {
        val s = state.value
        val targets = s.audit?.get(kind)?.holders.orEmpty().map { it.app }.filter { it.packageName in s.selected && it.packageName !in s.fixed }
        if (s.busy || targets.isEmpty()) return
        state.update { it.copy(busy = true, batch = null) }
        container.scope.launch {
            try {
                val done = targets.count { container.privacy.revoke(it, kind).ok }
                // Mientras tanto se ha podido abrir otro permiso: su selección no se toca.
                state.update { it.copy(batch = RevokeBatch(kind, done, targets.size), selected = if (it.open == kind) emptySet() else it.selected) }
                reload()
            } finally {
                state.update { it.copy(busy = false) }
            }
        }
    }
}

@Composable
fun PrivacyScreen(container: AppContainer, onBack: () -> Unit) {
    val vm = viewModel { PrivacyViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = rememberAccess(container)
    val context = LocalContext.current
    var section by rememberSaveable { mutableIntStateOf(0) }
    val chosenKind = state.open
    WhenVisible(access) { vm.refresh() }
    BackHandler(chosenKind != null) { vm.open(null) }

    var confirm by remember { mutableStateOf(false) }
    val holders = chosenKind?.let { state.audit?.get(it) }?.holders.orEmpty().map { it.app.packageName }.filter { it !in state.fixed }
    val chosen = holders.count { it in state.selected }
    val result = state.batch?.takeIf { it.kind == chosenKind }?.let { (_, done, all) -> stringResource(R.string.background_result, done, all) }
    val selection = if (access != Access.READY || chosen == 0) null else Selection(
        summary = pluralStringResource(R.plurals.apps_selected, chosen, chosen), action = stringResource(R.string.background_remove_action),
        onAction = { confirm = true }, onClear = { vm.select(emptySet()) }, all = { vm.select(holders.toSet()) }.takeIf { chosen < holders.size }, busy = state.busy,
    )
    // Cada permiso recuerda su sitio en la lista.
    val places = rememberSaveableStateHolder()
    places.SaveableStateProvider(chosenKind?.name ?: "$section") { GlassList(selection = selection, result = result) {
        item("title") { BackTitle(stringResource(chosenKind?.title ?: R.string.tool_privacy), { if (chosenKind != null) vm.open(null) else onBack() }) }
        if (access != Access.READY) { item("access") { AccessCard(container, access) }; return@GlassList }
        if (state.failed) { item("failed") { Failed(stringResource(R.string.privacy_unreadable), vm::refresh) }; return@GlassList }
        val audit = state.audit ?: run { item("loading") { Loading(stringResource(R.string.apps_loading)) }; return@GlassList }
        if (chosenKind != null) {
            holders(chosenKind, audit.getValue(chosenKind), state, vm, container, result, context::openAppInfo)
            return@GlassList
        }
        item("segments") { Segments(listOf(stringResource(R.string.privacy_permissions), stringResource(R.string.privacy_special)), section, { section = it }) }
        if (section == 0) {
            item("intro") { Hint(stringResource(R.string.privacy_text), Modifier.padding(horizontal = 4.dp)) }
            items(Sensitive.entries, key = { it.name }, contentType = { "kind" }) { entry ->
                val found = audit.getValue(entry); val list = found.holders
                val last = list.mapNotNull { h -> h.lastUsedMs?.let { h to it } }.minByOrNull { it.second }
                ListRow(
                    stringResource(entry.title), last?.let { (h, age) -> stringResource(R.string.privacy_last, h.app.label, ago(System.currentTimeMillis() - age)) } ?: noUse(found, list.isEmpty()),
                    leading = { Icon(entry.icon, null, tint = MaterialTheme.colorScheme.primary) }, value = pluralStringResource(R.plurals.apps_count, list.size, list.size), onClick = { vm.open(entry) },
                )
            }
        } else {
            item("introSpecial") { Hint(stringResource(R.string.privacy_special_text), Modifier.padding(horizontal = 4.dp)) }
            items(SpecialAccess.entries, key = { "s:${it.name}" }, contentType = { "special" }) { entry ->
                val list = state.special?.get(entry).orEmpty()
                Panel {
                    Text(stringResource(entry.title), style = MaterialTheme.typography.titleMedium)
                    Hint(stringResource(entry.text))
                    Spacer(Modifier.height(8.dp))
                    Text(if (list.isEmpty()) stringResource(R.string.special_none) else list.joinToString(" · ") { it.label }, style = MaterialTheme.typography.bodyMedium)
                    if (list.isNotEmpty()) { Spacer(Modifier.height(12.dp)); SoftButton(stringResource(R.string.special_review), { context.open(Intent(entry.settings)) }) }
                }
            }
        }
    } }
    if (confirm && chosenKind != null) Confirm(
        stringResource(chosenKind.title) + " · " + pluralStringResource(R.plurals.apps_count, chosen, chosen), stringResource(R.string.privacy_confirm), stringResource(R.string.background_remove_action),
        onConfirm = { vm.revoke(chosenKind) }, onDismiss = { confirm = false },
    )
}

/** «No recuerda ningún uso» solo si de verdad se ha podido leer. */
@Composable
private fun noUse(audit: PermissionAudit, empty: Boolean = false) = if (empty) null else stringResource(if (audit.usesRead) R.string.privacy_no_use else R.string.privacy_use_unread)

private fun LazyListScope.holders(kind: Sensitive, audit: PermissionAudit, state: PrivacyState, vm: PrivacyViewModel, container: AppContainer, result: String?, openInfo: (String) -> Unit) {
    val list = audit.holders
    item("hero") {
        Panel {
            Text(pluralStringResource(R.plurals.apps_count, list.size, list.size), style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(6.dp))
            Hint(stringResource(if (kind == Sensitive.LOCATION_ALWAYS) R.string.privacy_always_text else R.string.privacy_revoke_text))
            ResultLine(result)
        }
    }
    items(list, key = { it.app.packageName }, contentType = { "app" }) { holder ->
        val pkg = holder.app.packageName
        val fixed = pkg in state.fixed
        val used = holder.lastUsedMs?.let { stringResource(R.string.used_ago, ago(System.currentTimeMillis() - it)) } ?: noUse(audit)
        val notes = listOfNotNull(
            used, stringResource(R.string.privacy_fixed).takeIf { fixed },
            holder.sharedWith.values.takeIf { it.isNotEmpty() && !fixed }?.let { stringResource(R.string.shared_uid, it.joinToString(", ")) },
        )
        ListRow(
            holder.app.label, notes.joinToString("\n"), leading = { AppIcon(pkg, container.apps) },
            checked = if (fixed) null else pkg in state.selected, onClick = { if (fixed) openInfo(pkg) else vm.toggle(pkg) },
        )
    }
}

private val Sensitive.title get() = when (this) {
    Sensitive.LOCATION_ALWAYS -> R.string.permission_location_always
    Sensitive.LOCATION -> R.string.permission_location
    Sensitive.CAMERA -> R.string.permission_camera
    Sensitive.MICROPHONE -> R.string.permission_microphone
    Sensitive.CONTACTS -> R.string.permission_contacts
    Sensitive.SMS -> R.string.permission_sms
    Sensitive.CALLS -> R.string.permission_calls
    Sensitive.PHOTOS -> R.string.permission_photos
}

private val Sensitive.icon get() = when (this) {
    Sensitive.LOCATION_ALWAYS -> Icons.Rounded.MyLocation
    Sensitive.LOCATION -> Icons.Rounded.LocationOn
    Sensitive.CAMERA -> Icons.Rounded.PhotoCamera
    Sensitive.MICROPHONE -> Icons.Rounded.Mic
    Sensitive.CONTACTS -> Icons.Rounded.Contacts
    Sensitive.SMS -> Icons.Rounded.Sms
    Sensitive.CALLS -> Icons.Rounded.Call
    Sensitive.PHOTOS -> Icons.Rounded.PhotoLibrary
}
