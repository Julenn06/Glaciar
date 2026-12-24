package com.julen.glaciar.feature

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.ShizukuManager
import com.julen.glaciar.core.shizuku.ShizukuState
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Abre una pantalla del sistema; alguna ROM puede no tenerla y eso no debe cerrar la app. @return si se ha podido. */
fun Context.tryOpen(intent: Intent): Boolean =
    try { startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true } catch (_: ActivityNotFoundException) { false } catch (_: SecurityException) { false }

fun Context.open(intent: Intent) { tryOpen(intent) }

fun Context.openAppInfo(packageName: String) = open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))

enum class Access { READY, SHIZUKU, USAGE }

/** Qué falta para que las funciones reales funcionen. Se reevalúa al volver a la app. */
@Composable
fun rememberAccess(container: AppContainer): Access {
    val shizuku by container.shizuku.state.collectAsStateWithLifecycle()
    val usage by container.apps.usageAccess.collectAsStateWithLifecycle()
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { container.apps.checkUsageAccess() }
    return when {
        shizuku !is ShizukuState.Ready && shizuku !is ShizukuState.Checking -> Access.SHIZUKU
        !usage -> Access.USAGE
        else -> Access.READY
    }
}

/** Una lectura para la pantalla. Si falla se avisa, para que nunca se quede «cargando» ni parezca que no hay nada. */
internal fun ViewModel.read(onFail: () -> Unit, block: suspend () -> Unit): Job = viewModelScope.launch {
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w("Glaciar", "No se pudo leer", e)
        onFail()
    }
}

/** Repite la medición cada vez que se vuelve a la pantalla: lo que se ve nunca es de una visita anterior. */
@Composable
fun WhenVisible(access: Access, key: Any? = null, refresh: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(access, key, lifecycle) {
        if (access == Access.READY) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { refresh() }
    }
}

/** Tarjeta que explica qué permiso falta, para qué sirve y lo resuelve con un toque. */
@Composable
fun AccessCard(container: AppContainer, access: Access) {
    if (access == Access.READY) return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by container.shizuku.state.collectAsStateWithLifecycle()
    val title: Int
    val text: Int
    val action: Int
    val onClick: () -> Unit
    if (access == Access.USAGE) {
        title = R.string.access_usage_title; text = R.string.access_usage_text; action = R.string.access_usage_action
        onClick = {
            if (state is ShizukuState.Ready) scope.launch {
                container.privileged.onPackage(Op.GRANT_USAGE_ACCESS, context.packageName)
                if (!container.apps.checkUsageAccess()) context.open(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
            } else context.open(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
        }
    } else {
        title = R.string.access_shizuku_title
        val s = state
        when {
            s is ShizukuState.NotInstalled || s is ShizukuState.Unsupported -> {
                text = R.string.access_shizuku_missing; action = R.string.access_shizuku_install
                onClick = { context.open(Intent(Intent.ACTION_VIEW, ShizukuManager.SHIZUKU_WEBSITE.toUri())) }
            }
            s is ShizukuState.PermissionRequired && !s.permanentlyDenied -> {
                text = R.string.access_shizuku_permission; action = R.string.access_shizuku_grant
                onClick = { container.shizuku.requestPermission() }
            }
            else -> {
                text = if (s is ShizukuState.PermissionRequired) R.string.access_shizuku_denied else R.string.access_shizuku_stopped
                action = R.string.access_shizuku_open
                onClick = { context.packageManager.getLaunchIntentForPackage(ShizukuManager.SHIZUKU_PACKAGE)?.let(context::open) }
            }
        }
    }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(Icons.Rounded.Key, null, tint = MaterialTheme.colorScheme.tertiary)
            Text(stringResource(title), style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(8.dp))
        Hint(stringResource(text))
        Spacer(Modifier.height(16.dp))
        GlassButton(stringResource(action), onClick)
    }
}
