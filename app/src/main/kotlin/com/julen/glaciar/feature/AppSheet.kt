package com.julen.glaciar.feature

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.core.system.BackgroundAccess
import com.julen.glaciar.domain.ActiveRoles
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.Toggle
import com.julen.glaciar.ui.component.ago
import com.julen.glaciar.ui.component.bytes
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppAction { UNINSTALL, DISABLE, ENABLE, STOP, RESTRICT, ALLOW, DOZE_OFF, DOZE_ON, AUTOSTART_OFF, AUTOSTART_ON, DATA_OFF, DATA_ON }

/** Acción terminada, con lo que el sistema ha confirmado. */
data class AppOutcome(val label: String, val action: AppAction, val result: OpResult)

/** Ficha de una app, igual desde cualquier lista. Con [app] null no enseña nada. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppSheetHost(container: AppContainer, app: AppInfo?, onClose: () -> Unit, onDone: (AppOutcome) -> Unit) {
    var confirm by remember { mutableStateOf<Pair<AppInfo, AppAction>?>(null) }

    // En el ámbito del contenedor: cerrar la ficha no puede dejar un cambio sin comprobar.
    fun run(target: AppInfo, action: AppAction, after: () -> Unit = {}) {
        container.scope.launch {
            try {
                onDone(AppOutcome(target.label, action, perform(container, target, action)))
            } finally {
                after()
            }
        }
    }

    if (app != null) {
        ModalBottomSheet(onClose, shape = RoundedRectangle(36.dp), containerColor = MaterialTheme.colorScheme.surfaceContainerHigh) {
            AppSheet(
                app, container,
                onAction = { action ->
                    onClose()
                    if (action == AppAction.UNINSTALL || action == AppAction.DISABLE) confirm = app to action else run(app, action)
                },
                onToggle = { action, after -> run(app, action, after) },
            )
        }
    }
    confirm?.let { (target, action) ->
        val disable = action == AppAction.DISABLE
        Confirm(
            target.label, stringResource(if (disable) R.string.confirm_disable else R.string.confirm_uninstall),
            stringResource(if (disable) R.string.action_disable else R.string.action_uninstall),
            onConfirm = { run(target, action) }, onDismiss = { confirm = null }, danger = !disable,
        )
    }
}

private suspend fun perform(container: AppContainer, app: AppInfo, action: AppAction): OpResult = when (action) {
    AppAction.UNINSTALL -> container.apps.uninstall(app)
    AppAction.DISABLE -> container.apps.disable(app)
    AppAction.ENABLE -> container.apps.enable(app)
    AppAction.STOP -> OpResult(container.cleaner.forceStop(app.packageName), "")
    AppAction.RESTRICT -> container.apps.restrict(app)
    AppAction.ALLOW -> container.apps.allowBackground(app)
    AppAction.DOZE_OFF -> container.background.setExempt(app.packageName, app.label, false)
    AppAction.DOZE_ON -> container.background.setExempt(app.packageName, app.label, true)
    AppAction.AUTOSTART_OFF -> container.background.setAutostart(app.packageName, app.label, false)
    AppAction.AUTOSTART_ON -> container.background.setAutostart(app.packageName, app.label, true)
    AppAction.DATA_OFF -> container.network.setRestricted(app, true)
    AppAction.DATA_ON -> container.network.setRestricted(app, false)
}

@Composable
fun outcomeText(outcome: AppOutcome?): String? {
    val (label, action, result) = outcome ?: return null
    if (!result.ok) return stringResource(if (result.detail == "protected") R.string.app_protected else R.string.app_failed, label)
    return stringResource(
        when (action) {
            AppAction.UNINSTALL -> R.string.app_uninstalled
            AppAction.DISABLE -> R.string.app_disabled
            AppAction.ENABLE -> R.string.app_enabled
            AppAction.STOP -> R.string.app_stopped
            AppAction.RESTRICT -> R.string.app_restricted
            AppAction.ALLOW -> R.string.app_allowed
            AppAction.DOZE_OFF -> R.string.doze_off_done
            AppAction.DOZE_ON -> R.string.doze_on_done
            AppAction.AUTOSTART_OFF -> R.string.autostart_off_done
            AppAction.AUTOSTART_ON -> R.string.autostart_on_done
            AppAction.DATA_OFF -> R.string.data_off_done
            AppAction.DATA_ON -> R.string.data_on_done
        }, label,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppSheet(app: AppInfo, container: AppContainer, onAction: (AppAction) -> Unit, onToggle: (AppAction, () -> Unit) -> Unit) {
    val context = LocalContext.current
    var roles by remember { mutableStateOf<ActiveRoles?>(null) }
    var access by remember { mutableStateOf<BackgroundAccess?>(null) }
    var restricted by remember { mutableStateOf(app.backgroundRestricted) }
    var shared by remember { mutableStateOf<Map<String, String>?>(null) }
    var noData by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(version) {
        roles = container.apps.activeRoles()
        access = container.background.load()
        shared = withContext(Dispatchers.IO) { container.apps.sharing(app) }
        noData = container.network.restricted()?.contains(app.uid)
        restricted = container.apps.isBackgroundRestricted(app.packageName)
        busy = false
    }
    fun toggle(action: AppAction) { busy = true; onToggle(action) { version++ } }

    Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            AppIcon(app.packageName, container.apps, 56.dp)
            Column {
                Text(app.label, style = MaterialTheme.typography.titleLarge)
                Hint(app.packageName)
            }
        }
        val size = app.appBytes; val data = app.dataBytes; val cache = app.cacheBytes
        if (size != null && data != null && cache != null) Hint(stringResource(R.string.app_sizes, bytes(size), bytes((data - cache).coerceAtLeast(0)), bytes(cache)))
        app.lastUsed?.let { Hint(if (it > 0) stringResource(R.string.used_ago, ago(it)) else stringResource(R.string.never_opened)) }
        val hasRole = roles?.packages?.contains(app.packageName) == true
        if (hasRole) Hint(stringResource(R.string.app_role))
        // Hasta saber si cumple un papel no se ofrece nada que pueda romperlo.
        val free = roles != null && !hasRole && !ProtectedPackages.isProtected(app.packageName)

        if (app.isEnabled && (free || restricted)) {
            Toggle(stringResource(R.string.toggle_background), stringResource(R.string.toggle_background_text), !restricted, !busy) { on -> toggle(if (on) AppAction.ALLOW else AppAction.RESTRICT) }
            access?.let { a ->
                val exempt = app.packageName in a.exempt
                if (exempt || !restricted) Toggle(stringResource(R.string.toggle_doze), stringResource(R.string.toggle_doze_text), exempt, !busy) { on -> toggle(if (on) AppAction.DOZE_ON else AppAction.DOZE_OFF) }
                a.autostart?.let { list -> Toggle(stringResource(R.string.toggle_autostart), stringResource(R.string.toggle_autostart_text), app.packageName in list, !busy) { on -> toggle(if (on) AppAction.AUTOSTART_ON else AppAction.AUTOSTART_OFF) } }
            }
        }
        val off = noData
        val others = shared.orEmpty()
        // El límite de datos va por identidad: si la comparte con una app que hace falta, no se ofrece.
        val dataFree = free && shared != null && others.keys.none { it in roles?.packages.orEmpty() || ProtectedPackages.isProtected(it) }
        val dataText = stringResource(R.string.toggle_data_text) + if (others.isEmpty()) "" else "\n" + stringResource(R.string.shared_uid, others.values.joinToString(", "))
        if (off != null && app.isEnabled && (dataFree || off)) Toggle(stringResource(R.string.toggle_data), dataText, !off, !busy) { on -> toggle(if (on) AppAction.DATA_ON else AppAction.DATA_OFF) }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            context.packageManager.getLaunchIntentForPackage(app.packageName)?.let { launch: Intent -> SoftButton(stringResource(R.string.action_open), { context.open(launch) }) }
            if (free && app.isEnabled) SoftButton(stringResource(R.string.action_stop), { onAction(AppAction.STOP) })
            if (!app.isEnabled) SoftButton(stringResource(R.string.action_enable), { onAction(AppAction.ENABLE) })
            else if (free) SoftButton(stringResource(R.string.action_disable), { onAction(AppAction.DISABLE) })
            if (free && !app.isSystem) SoftButton(stringResource(R.string.action_uninstall), { onAction(AppAction.UNINSTALL) }, danger = true)
            SoftButton(stringResource(R.string.action_info), { context.openAppInfo(app.packageName) })
        }
    }
}
