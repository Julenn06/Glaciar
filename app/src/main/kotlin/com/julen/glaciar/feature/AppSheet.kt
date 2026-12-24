package com.julen.glaciar.feature

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.core.system.AppFacts
import com.julen.glaciar.core.system.BackgroundAccess
import com.julen.glaciar.domain.ActiveRoles
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.RemovalPolicy
import com.julen.glaciar.ui.component.AppIcon
import com.julen.glaciar.ui.component.Confirm
import com.julen.glaciar.ui.component.GlassSheet
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.component.Toggle
import com.julen.glaciar.ui.component.bytes
import com.julen.glaciar.ui.component.lastUse
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppAction { UNINSTALL, ARCHIVE, DISABLE, ENABLE, STOP, COMPILE, EXPORT, RESTRICT, ALLOW, DOZE_OFF, DOZE_ON, AUTOSTART_OFF, AUTOSTART_ON, DATA_OFF, DATA_ON, NET_OFF, NET_ON, MUTE, UNMUTE }

/** Acción terminada, con lo que el sistema ha confirmado. */
data class AppOutcome(val label: String, val action: AppAction, val result: OpResult)

/** De una app de fábrica no se borra el programa: se quita para este usuario y se puede recuperar. */
@StringRes
internal fun AppAction.verb(system: Boolean): Int = when (this) {
    AppAction.ARCHIVE -> R.string.action_archive
    AppAction.DISABLE -> R.string.action_disable
    else -> if (system) R.string.action_remove else R.string.action_uninstall
}

@StringRes
internal fun AppAction.warning(system: Boolean): Int = when (this) {
    AppAction.ARCHIVE -> R.string.confirm_archive
    AppAction.DISABLE -> R.string.confirm_disable
    else -> if (system) R.string.confirm_remove else R.string.confirm_uninstall
}

/** Ficha de una app, igual desde cualquier lista. Con [app] null no enseña nada. */
@Composable
fun AppSheetHost(container: AppContainer, app: AppInfo?, onClose: () -> Unit, onDone: (AppOutcome) -> Unit) {
    var confirm by remember { mutableStateOf<Pair<AppInfo, AppAction>?>(null) }

    // En el ámbito del contenedor: cerrar la ficha no puede dejar un cambio sin comprobar.
    fun run(target: AppInfo, action: AppAction, after: () -> Unit = {}) {
        container.scope.launch {
            try {
                onDone(AppOutcome(target.label, action, container.perform(target, action)))
            } finally {
                after()
            }
        }
    }

    if (app != null) GlassSheet(onClose) { close ->
        AppSheet(
            app, container,
            onAction = { action -> close { if (action == AppAction.UNINSTALL || action == AppAction.DISABLE || action == AppAction.ARCHIVE) confirm = app to action else run(app, action) } },
            onToggle = { action, after -> run(app, action, after) },
        )
    }
    confirm?.let { (target, action) ->
        Confirm(
            target.label, stringResource(action.warning(target.isSystem)), stringResource(action.verb(target.isSystem)),
            onConfirm = { run(target, action) }, onDismiss = { confirm = null }, danger = action == AppAction.UNINSTALL && !target.isSystem,
        )
    }
}

internal suspend fun AppContainer.perform(app: AppInfo, action: AppAction): OpResult = when (action) {
    AppAction.UNINSTALL -> apps.uninstall(app)
    AppAction.ARCHIVE -> apps.archive(app)
    AppAction.DISABLE -> apps.disable(app)
    AppAction.ENABLE -> apps.enable(app)
    AppAction.STOP -> OpResult(apps.forceStop(app.packageName), "")
    AppAction.COMPILE -> cleaner.compile(app)
    AppAction.EXPORT -> apps.export(app).let { OpResult(it != null, it.orEmpty()) }
    AppAction.RESTRICT -> apps.restrict(app)
    AppAction.ALLOW -> apps.allowBackground(app)
    AppAction.DOZE_OFF -> background.setExempt(app.packageName, app.label, false)
    AppAction.DOZE_ON -> background.setExempt(app.packageName, app.label, true)
    AppAction.AUTOSTART_OFF -> background.setAutostart(app.packageName, app.label, false)
    AppAction.AUTOSTART_ON -> background.setAutostart(app.packageName, app.label, true)
    AppAction.DATA_OFF -> network.setRestricted(app, true)
    AppAction.DATA_ON -> network.setRestricted(app, false)
    AppAction.NET_OFF -> firewall.setCut(app, true)
    AppAction.NET_ON -> firewall.setCut(app, false)
    AppAction.MUTE -> notices.setAllowed(app, false)
    AppAction.UNMUTE -> notices.setAllowed(app, true)
}

@Composable
fun outcomeText(outcome: AppOutcome?): String? {
    val (label, action, result) = outcome ?: return null
    if (!result.ok) return stringResource(
        when (result.detail) { "protected" -> R.string.app_protected; "role" -> R.string.app_has_role; "roles" -> R.string.app_roles_unknown; "compiled" -> R.string.app_compiled_already; "no_profile" -> R.string.app_no_profile; else -> if (action == AppAction.EXPORT) R.string.app_export_failed else R.string.app_failed }, label,
    )
    if (action == AppAction.EXPORT) return stringResource(R.string.app_exported, result.detail)
    return stringResource(
        when (action) {
            AppAction.UNINSTALL -> R.string.app_uninstalled
            AppAction.ARCHIVE -> R.string.app_archived
            AppAction.DISABLE -> R.string.app_disabled
            AppAction.ENABLE -> R.string.app_enabled
            AppAction.STOP -> R.string.app_stopped
            AppAction.COMPILE -> R.string.app_compiled
            AppAction.EXPORT -> R.string.app_exported
            AppAction.RESTRICT -> R.string.app_restricted
            AppAction.ALLOW -> R.string.app_allowed
            AppAction.DOZE_OFF -> R.string.doze_off_done
            AppAction.DOZE_ON -> R.string.doze_on_done
            AppAction.AUTOSTART_OFF -> R.string.autostart_off_done
            AppAction.AUTOSTART_ON -> R.string.autostart_on_done
            AppAction.DATA_OFF -> R.string.data_off_done
            AppAction.DATA_ON -> R.string.data_on_done
            AppAction.NET_OFF -> R.string.net_off_done
            AppAction.NET_ON -> R.string.net_on_done
            AppAction.MUTE -> R.string.mute_done
            AppAction.UNMUTE -> R.string.unmute_done
        }, label,
    )
}

@Composable
private fun AppSheet(app: AppInfo, container: AppContainer, onAction: (AppAction) -> Unit, onToggle: (AppAction, () -> Unit) -> Unit) {
    val context = LocalContext.current
    var roles by remember { mutableStateOf<ActiveRoles?>(null) }
    var access by remember { mutableStateOf<BackgroundAccess?>(null) }
    var facts by remember { mutableStateOf<AppFacts?>(null) }
    var restricted by remember { mutableStateOf(app.backgroundRestricted) }
    var shared by remember { mutableStateOf<Map<String, String>?>(null) }
    var noData by remember { mutableStateOf<Boolean?>(null) }
    /** Null = la app no usa internet, o este móvil no deja cortarlo. */
    var cut by remember { mutableStateOf<Boolean?>(null) }
    var loud by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf(false) }
    var version by remember { mutableIntStateOf(0) }
    LaunchedEffect(version) {
        if (facts == null) facts = container.apps.facts(app)
        roles = container.apps.activeRoles()
        access = container.background.load()
        shared = withContext(Dispatchers.IO) { container.apps.sharing(app) }
        noData = container.network.restricted()?.contains(app.uid)
        cut = if (app.packageName in container.firewall.online()) container.firewall.now()?.blocks(app.uid) else null
        loud = container.notices.allowed(app.packageName)
        restricted = container.apps.isBackgroundRestricted(app.packageName)
        busy = false
    }
    fun toggle(action: AppAction) { busy = true; onToggle(action) { version++ } }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        AppIcon(app.packageName, container.apps, 56.dp)
        Column {
            Text(app.label, style = MaterialTheme.typography.titleLarge)
            Hint(app.packageName)
            facts?.version?.let { Hint(stringResource(R.string.app_version, it)) }
        }
    }
    val size = app.appBytes; val data = app.dataBytes; val cache = app.cacheBytes
    if (size != null && data != null && cache != null) Hint(stringResource(R.string.app_sizes, bytes(size), bytes((data - cache).coerceAtLeast(0)), bytes(cache)))
    lastUse(app)?.let { Hint(it) }
    facts?.let { f ->
        val day = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
        if (!app.isSystem) Hint(stringResource(R.string.app_dates, day.format(Date(app.installedAt)), day.format(Date(f.updatedAt))))
        Hint(if (app.isSystem) stringResource(R.string.app_from_factory) else f.source?.let { stringResource(R.string.app_from, it) } ?: stringResource(R.string.app_from_unknown))
    }
    val hasRole = roles?.packages?.contains(app.packageName) == true
    if (hasRole) Hint(stringResource(R.string.app_role))
    // Hasta saber si cumple un papel no se ofrece nada que pueda romperlo.
    val free = roles?.complete == true && !hasRole && !ProtectedPackages.isProtected(app.packageName)
    val removable = free && RemovalPolicy.canRemove(app.packageName, app.isSystem)

    if (app.isEnabled && (free || restricted)) {
        Toggle(stringResource(R.string.toggle_background), stringResource(R.string.toggle_background_text), !restricted, !busy) { on -> toggle(if (on) AppAction.ALLOW else AppAction.RESTRICT) }
        access?.let { a ->
            val exempt = app.packageName in a.exempt
            if (exempt || !restricted) Toggle(stringResource(R.string.toggle_doze), stringResource(R.string.toggle_doze_text), exempt, !busy) { on -> toggle(if (on) AppAction.DOZE_ON else AppAction.DOZE_OFF) }
            a.autostart?.let { list -> Toggle(stringResource(R.string.toggle_autostart), stringResource(R.string.toggle_autostart_text), app.packageName in list, !busy) { on -> toggle(if (on) AppAction.AUTOSTART_ON else AppAction.AUTOSTART_OFF) } }
        }
    }
    val others = shared.orEmpty()
    val sharedText = if (others.isEmpty()) "" else "\n" + stringResource(R.string.shared_uid, others.values.joinToString(", "))
    loud?.let { on ->
        val essential = (shared?.keys.orEmpty() + app.packageName).any { it in roles?.essential.orEmpty() || ProtectedPackages.isProtected(it) }
        if (app.isEnabled && (!on || roles?.complete == true && shared != null && !essential)) Toggle(stringResource(R.string.toggle_notices), stringResource(R.string.toggle_notices_text) + sharedText, on, !busy) { toggle(if (it) AppAction.UNMUTE else AppAction.MUTE) }
    }
    val off = noData
    // El límite de datos va por identidad: si la comparte con una app que hace falta, no se ofrece.
    val dataFree = free && shared != null && others.keys.none { it in roles?.packages.orEmpty() || ProtectedPackages.isProtected(it) }
    val dataText = stringResource(R.string.toggle_data_text) + sharedText
    cut?.let { isCut -> if (isCut || app.isEnabled && dataFree) Toggle(stringResource(R.string.toggle_net), stringResource(R.string.toggle_net_text) + sharedText, !isCut, !busy) { on -> toggle(if (on) AppAction.NET_ON else AppAction.NET_OFF) } }
    // Sin internet, el límite de datos no cambia nada.
    if (off != null && cut != true && app.isEnabled && (dataFree || off)) Toggle(stringResource(R.string.toggle_data), dataText, !off, !busy) { on -> toggle(if (on) AppAction.DATA_ON else AppAction.DATA_OFF) }
    val launch = remember(app.packageName) { context.packageManager.getLaunchIntentForPackage(app.packageName) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (launch != null) SoftButton(stringResource(R.string.action_open), { context.open(launch) })
        // Parar una pieza de Android sin icono no ahorra nada: vuelve a arrancar sola y mientras tanto algo falla.
        if (free && app.isEnabled && (!app.isSystem || app.launchable)) SoftButton(stringResource(R.string.action_stop), { onAction(AppAction.STOP) })
        if (app.isEnabled && !app.isSystem) SoftButton(stringResource(R.string.action_compile), { onAction(AppAction.COMPILE) })
        if (!app.isSystem) SoftButton(stringResource(R.string.action_export), { onAction(AppAction.EXPORT) })
        SoftButton(stringResource(R.string.action_info), { context.openAppInfo(app.packageName) })
        if (!app.isEnabled) SoftButton(stringResource(R.string.action_enable), { onAction(AppAction.ENABLE) })
        else if (removable) SoftButton(stringResource(R.string.action_disable), { onAction(AppAction.DISABLE) })
        if (removable && facts?.archivable == true) SoftButton(stringResource(R.string.action_archive), { onAction(AppAction.ARCHIVE) })
        if (removable && (!app.isSystem || container.apps.canRemoveFactory)) SoftButton(stringResource(if (app.isSystem) R.string.action_remove else R.string.action_uninstall), { onAction(AppAction.UNINSTALL) }, danger = !app.isSystem)
    }
}
