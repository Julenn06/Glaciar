package com.julen.glaciar.feature

import android.content.ClipData
import android.content.Context
import android.os.Build
import android.text.format.Formatter
import android.util.Log
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.julen.glaciar.AppContainer
import com.julen.glaciar.BuildConfig
import com.julen.glaciar.R
import com.julen.glaciar.core.shizuku.ShizukuState
import com.julen.glaciar.core.system.HiddenPage
import com.julen.glaciar.domain.KnobId
import com.julen.glaciar.domain.SettingsAllowList
import com.julen.glaciar.domain.TweakState
import com.julen.glaciar.domain.Tweaks
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.component.ListRow
import com.julen.glaciar.ui.component.Loading
import com.julen.glaciar.ui.component.LocalScreenPadding
import com.julen.glaciar.ui.component.ResultLine
import com.julen.glaciar.ui.component.SectionTitle
import com.julen.glaciar.ui.component.SoftButton
import com.julen.glaciar.ui.glass.Panel
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Una comprobación hecha ahora mismo en este móvil. [detail] es lo leído, no lo que se espera. */
private data class Check(@StringRes val section: Int, val label: String, val detail: String, val works: Boolean)

/** Solo lee. No incluye apps instaladas, cuentas ni identificadores, para que el informe se pueda compartir. */
private suspend fun inspect(container: AppContainer, context: Context): List<Check> {
    val none = context.getString(R.string.compat_none)
    val shizuku = container.shizuku.state.value as? ShizukuState.Ready
    // Sin Shizuku no se puede leer: es distinto de que el móvil no lo tenga.
    val unread = if (shizuku == null) context.getString(R.string.compat_unread) else none
    // Con Shizuku en marcha y sin respuesta: ha fallado la lectura, no es que el móvil no lo tenga.
    val unreadNow = context.getString(if (shizuku == null) R.string.compat_unread else R.string.compat_no_answer)
    val thermal = container.monitor.readThermal()
    fun sensor(@StringRes label: Int, value: Float?) =
        Check(R.string.compat_sensors, context.getString(label), value?.let { context.getString(R.string.degrees, it) } ?: unread, value != null)

    val rates = context.display.supportedModes.map { it.refreshRate.roundToInt() }.distinct().sorted().joinToString(" · ")
    val keys = container.privileged.takeIf { shizuku != null }?.readSettings(SettingsAllowList.refreshKeys)
    val states = container.tweaks.takeIf { shizuku != null }?.snapshot()
    val pages = container.screens.available()
    val display = if (shizuku != null) container.display.now() else null
    val cap = if (shizuku != null) container.games.cap() else null
    val cache = container.cleaner.totalCache()
    val live = container.battery.live()
    val usage = if (shizuku != null) container.battery.usage() else null
    val games = shizuku != null && container.games.isSupported()
    val background = if (shizuku != null) container.background.load() else null
    val firewall = if (shizuku != null) container.firewall.now() else null
    val usageAccess = container.apps.checkUsageAccess()
    val notices = if (usageAccess) container.notices.load() else null
    return buildList {
        add(Check(R.string.compat_base, "Shizuku", shizuku?.let { "API ${it.apiVersion}" } ?: context.getString(R.string.shizuku_off), shizuku != null))
        add(Check(R.string.compat_base, context.getString(R.string.compat_cache), cache?.let { Formatter.formatShortFileSize(context, it) } ?: none, cache != null))
        add(Check(R.string.compat_base, context.getString(R.string.compat_rates), "$rates Hz", true))
        add(sensor(R.string.sensor_battery, thermal.battery))
        add(sensor(R.string.sensor_skin, thermal.skin))
        add(sensor(R.string.sensor_cpu, thermal.cpuMax))
        add(sensor(R.string.sensor_gpu, thermal.gpuMax))
        add(Check(R.string.tool_battery, context.getString(R.string.compat_power), live.watts?.let { context.getString(R.string.watts, it) } ?: none, live.watts != null))
        add(Check(R.string.tool_battery, context.getString(R.string.compat_capacity), live.capacityMah?.let { "$it / ${usage?.designMah ?: "?"} mAh" } ?: none, live.capacityMah != null))
        add(Check(R.string.tool_battery, context.getString(R.string.battery_cycles), live.cycles?.toString() ?: none, live.cycles != null))
        add(Check(R.string.tool_battery, context.getString(R.string.compat_usage), usage?.let { context.getString(R.string.compat_apps, it.byUid.size) } ?: unread, usage != null))
        if (background != null) {
            add(Check(R.string.tool_background, context.getString(R.string.background_doze), context.getString(R.string.compat_apps, background.exempt.size), true))
            add(Check(R.string.tool_background, context.getString(R.string.background_autostart), if (background.autostart != null) context.getString(R.string.compat_readable) else none, background.autostart != null))
        }
        add(Check(R.string.tool_games, context.getString(R.string.compat_games), if (games) context.getString(R.string.compat_yes) else if (shizuku == null) unread else none, games))
        add(Check(R.string.group_control, context.getString(R.string.tool_firewall), if (firewall != null) context.getString(R.string.compat_readable) else unread, firewall != null))
        add(Check(R.string.group_control, context.getString(R.string.tool_notices), notices?.let { context.resources.getQuantityString(R.plurals.notices_period, it.days, it.days) } ?: if (usageAccess) none else context.getString(R.string.compat_no_usage), notices != null))
        if (keys != null) SettingsAllowList.refreshKeys.forEach { add(Check(R.string.compat_refresh, it.name, keys[it] ?: none, keys[it] != null)) }
        if (states != null) Tweaks.all.forEach { tweak ->
            val state = states.tweaks[tweak.id]
            val text = when (state) {
                TweakState.APPLIED -> R.string.tweak_applied
                TweakState.NOT_APPLIED -> R.string.compat_available
                else -> R.string.compat_none
            }
            add(Check(R.string.compat_tweaks, context.getString(tweak.id.title), context.getString(text), state != null && state != TweakState.UNAVAILABLE))
        }
        if (states != null) container.tweaks.knobs.forEach { knob ->
            val now = states.knobs[knob.id]
            add(Check(R.string.tool_hidden, context.getString(knob.id.title), now?.let { knob.id.label(context, it) } ?: when {
                knob.id != KnobId.STEADY_REFRESH -> none
                states.vendorRefresh -> context.getString(R.string.compat_vendor)
                states.cooling -> context.getString(R.string.compat_cooling)
                else -> none
            }, now != null))
        }
        add(Check(R.string.tool_hidden, context.getString(R.string.cap_short), when { cap == null -> unreadNow; cap.lifted -> context.getString(R.string.cap_off); cap.limit == null -> none; else -> context.getString(R.string.cap_on, cap.limit) }, cap?.limit != null))
        add(Check(R.string.tool_hidden, context.getString(R.string.tool_display), display?.let { "${it.size.width} × ${it.size.height} · ${it.dpi} dpi" } ?: unreadNow, display != null && container.display.canChange(display)))
        HiddenPage.entries.forEach { add(Check(R.string.tool_screens, context.getString(it.title), context.getString(if (it in pages) R.string.compat_opens else R.string.compat_none), it in pages)) }
    }
}

private fun deviceLine() = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} · ${Build.VERSION.INCREMENTAL}"

private fun report(context: Context, checks: List<Check>): String = buildString {
    appendLine("Glaciar ${BuildConfig.VERSION_NAME}")
    appendLine(deviceLine())
    checks.groupBy { it.section }.forEach { (section, list) ->
        appendLine().appendLine(context.getString(section))
        list.forEach { appendLine("${if (it.works) "✓" else "–"} ${it.label}: ${it.detail}") }
    }
}

@Composable
fun CompatibilityScreen(container: AppContainer, onBack: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val access = rememberAccess(container)
    var checks by remember { mutableStateOf<List<Check>?>(null) }
    var copied by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // También sin permisos: justo entonces interesa ver qué falta.
    LifecycleResumeEffect(access) {
        failed = false
        val job = scope.launch {
            try { checks = inspect(container, context) } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("Glaciar", "No se pudo comprobar", e); failed = checks == null }
        }
        onPauseOrDispose { job.cancel() }
    }

    LazyColumn(contentPadding = LocalScreenPadding.current, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item("title") { BackTitle(stringResource(R.string.compat_title), onBack) }
        item("access") { AccessCard(container, access) }
        item("summary") {
            Panel {
                Text(deviceLine(), style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Hint(stringResource(R.string.compat_text))
                Spacer(Modifier.height(14.dp))
                SoftButton(
                    stringResource(R.string.compat_copy),
                    {
                        val text = report(context, checks.orEmpty())
                        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Glaciar", text))); copied = true }
                    },
                    Modifier.fillMaxWidth(), enabled = checks != null,
                )
                ResultLine(if (copied) stringResource(R.string.compat_copied) else null)
            }
        }
        if (checks == null) item("loading") { if (failed) Hint(stringResource(R.string.compat_failed)) else Loading(stringResource(R.string.measuring), rows = 6) }
        checks?.groupBy { it.section }?.forEach { (section, list) ->
            item("s$section", contentType = "section") { SectionTitle(stringResource(section)) }
            list.forEach { check ->
                item("$section:${check.label}", contentType = "check") {
                    ListRow(
                        check.label, check.detail,
                        leading = {
                            Icon(
                                if (check.works) Icons.Rounded.CheckCircle else Icons.Rounded.RemoveCircleOutline,
                                stringResource(if (check.works) R.string.compat_yes else R.string.compat_no),
                                tint = if (check.works) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                    )
                }
            }
        }
    }
}
