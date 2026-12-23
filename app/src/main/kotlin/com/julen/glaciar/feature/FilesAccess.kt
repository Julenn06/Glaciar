package com.julen.glaciar.feature

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.julen.glaciar.AppContainer
import com.julen.glaciar.R
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.ShizukuState
import com.julen.glaciar.ui.component.GlassButton
import com.julen.glaciar.ui.component.Hint
import com.julen.glaciar.ui.glass.Panel
import kotlinx.coroutines.launch

/** Permiso para ver todos los archivos. Se vuelve a mirar al regresar de los ajustes de Android. */
@Composable
fun rememberFilesAccess(container: AppContainer): MutableState<Boolean> {
    val access = remember { mutableStateOf(container.files.hasAccess) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { access.value = container.files.hasAccess }
    return access
}

@Composable
fun FilesAccessCard(container: AppContainer, access: MutableState<Boolean>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val shizuku by container.shizuku.state.collectAsStateWithLifecycle()
    Panel {
        Text(stringResource(R.string.files_access_title), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        Hint(stringResource(R.string.files_access_text))
        Spacer(Modifier.height(16.dp))
        GlassButton(stringResource(if (shizuku is ShizukuState.Ready) R.string.access_usage_action else R.string.open_settings), {
            scope.launch {
                if (container.privileged.isReady) container.privileged.onPackage(Op.GRANT_ALL_FILES, context.packageName)
                access.value = container.files.hasAccess
                if (!access.value) context.open(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.fromParts("package", context.packageName, null)))
            }
        })
    }
}
