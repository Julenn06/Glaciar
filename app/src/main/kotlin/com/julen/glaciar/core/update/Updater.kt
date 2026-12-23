package com.julen.glaciar.core.update

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import com.julen.glaciar.BuildConfig
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.domain.Release
import com.julen.glaciar.domain.ReleaseApk
import com.julen.glaciar.domain.ReleaseParser
import com.julen.glaciar.domain.Version
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

sealed interface UpdateState {
    data object Idle : UpdateState
    data object Checking : UpdateState
    data class UpToDate(val at: Long) : UpdateState
    data class Available(val release: Release) : UpdateState
    data class Downloading(val release: Release, val progress: Float) : UpdateState
    data class Installing(val release: Release) : UpdateState
    /** Android pide confirmarlo y puede haber bloqueado su diálogo si la app no estaba delante. */
    data class NeedsConfirmation(val release: Release, val dialog: Intent) : UpdateState
    data class Failed(val reason: UpdateFailure, val release: Release?) : UpdateState
}

enum class UpdateFailure { NETWORK, NO_RELEASE, RATE_LIMIT, BAD_DOWNLOAD, WRONG_SIGNATURE, INSTALL_REJECTED }

/**
 * Busca versiones nuevas en las releases públicas de GitHub y las instala. Antes de instalar exige que coincidan el
 * SHA-256 que publica GitHub, el nombre del paquete, un número de versión mayor y la misma firma que la app instalada.
 */
class Updater(
    private val context: Context,
    private val preferences: Preferences,
    private val io: CoroutineDispatcher,
    private val scope: CoroutineScope,
) {
    private val parser = ReleaseParser(OWNER, REPO)
    private val client = OkHttpClient.Builder().callTimeout(5, TimeUnit.MINUTES).followSslRedirects(false).build()
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Idle)
    val state: StateFlow<UpdateState> = _state.asStateFlow()

    private val busy get() = _state.value.let { it is UpdateState.Checking || it is UpdateState.Downloading || it is UpdateState.Installing }

    fun check() {
        if (!busy) scope.launch { checkNow(silent = false) }
    }

    /** Al abrir la app, como mucho una vez al día y sin molestar si falla. */
    fun checkIfDue() = scope.launch {
        val prefs = preferences.flow.first()
        val known = prefs.availableVersion?.let(Version::parse)
        val due = System.currentTimeMillis() - prefs.lastUpdateCheck !in 0 until TimeUnit.DAYS.toMillis(1)
        if (_state.value is UpdateState.Idle && (due || (known != null && known > installedVersion))) checkNow(silent = true)
    }

    private suspend fun checkNow(silent: Boolean) {
        _state.value = UpdateState.Checking
        val next = withContext(io) {
            try {
                client.newCall(request(API).header("Accept", "application/vnd.github+json").build()).execute().use { response ->
                    when {
                        response.code == 404 -> UpdateState.Failed(UpdateFailure.NO_RELEASE, null)
                        response.code == 403 || response.code == 429 -> UpdateState.Failed(UpdateFailure.RATE_LIMIT, null)
                        !response.isSuccessful -> UpdateState.Failed(UpdateFailure.NETWORK, null)
                        else -> {
                            val release = parser.parse(response.peekBody(MAX_JSON).string())
                            when {
                                release == null -> UpdateState.Failed(UpdateFailure.NO_RELEASE, null)
                                release.version > installedVersion -> UpdateState.Available(release)
                                else -> UpdateState.UpToDate(System.currentTimeMillis())
                            }
                        }
                    }
                }
            } catch (_: IOException) {
                UpdateState.Failed(UpdateFailure.NETWORK, null)
            }
        }
        if (next !is UpdateState.Failed) preferences.setUpdateCheck(System.currentTimeMillis(), (next as? UpdateState.Available)?.release?.version?.toString())
        _state.value = if (silent && next !is UpdateState.Available) UpdateState.Idle else next
    }

    fun install(release: Release) {
        val apk = release.apk ?: return
        if (busy) return
        _state.value = UpdateState.Downloading(release, 0f)
        scope.launch {
            val failure = withContext(io) {
                val file = File(context.cacheDir, "update.apk")
                try {
                    if (!download(apk, file) { _state.value = UpdateState.Downloading(release, it) }) return@withContext UpdateFailure.BAD_DOWNLOAD
                    if (!isTrusted(file)) return@withContext UpdateFailure.WRONG_SIGNATURE
                    _state.value = UpdateState.Installing(release)
                    commit(file)
                    null
                } catch (_: IOException) {
                    UpdateFailure.NETWORK
                } catch (_: SecurityException) {
                    UpdateFailure.INSTALL_REJECTED
                } catch (_: IllegalStateException) { // La sesión de instalación ha caducado o el sistema la ha cerrado.
                    UpdateFailure.INSTALL_REJECTED
                } finally {
                    file.delete()
                }
            }
            if (failure != null) _state.value = UpdateState.Failed(failure, release)
        }
    }

    private fun download(apk: ReleaseApk, file: File, onProgress: (Float) -> Unit): Boolean {
        client.newCall(request(apk.url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            file.outputStream().use { out ->
                val source = response.body.byteStream()
                val block = ByteArray(64 * 1024)
                while (true) {
                    val n = source.read(block)
                    if (n < 0) break
                    total += n
                    if (total > apk.size) return false
                    digest.update(block, 0, n)
                    out.write(block, 0, n)
                    onProgress(total.toFloat() / apk.size)
                }
            }
            return total == apk.size && digest.digest().toHexString() == apk.sha256
        }
    }

    private fun isTrusted(file: File): Boolean {
        val pm = context.packageManager
        val flags = PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong())
        val new = pm.getPackageArchiveInfo(file.path, flags) ?: return false
        val current = pm.getPackageInfo(context.packageName, flags)
        return new.packageName == current.packageName && new.longVersionCode > current.longVersionCode &&
            new.signers().isNotEmpty() && new.signers() == current.signers()
    }

    private fun PackageInfo.signers(): Set<String> = signingInfo?.apkContentsSigners.orEmpty().map { it.toCharsString() }.toSet()

    private fun commit(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(file.length())
            // Una app que se actualiza a sí misma puede hacerlo sin diálogo; si el sistema no quiere, lo pedirá.
            setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(id).use { session ->
                session.openWrite("glaciar.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(context, InstallResultReceiver::class.java)
                // Mutable: el sistema añade el resultado al Intent. Es explícito y el receptor no está exportado.
                session.commit(PendingIntent.getBroadcast(context, id, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE).intentSender)
                committed = true
            }
        } finally {
            if (!committed) runCatching { installer.abandonSession(id) }
        }
    }

    internal fun onConfirmationNeeded(dialog: Intent) {
        val release = (_state.value as? UpdateState.Installing)?.release ?: return
        _state.value = UpdateState.NeedsConfirmation(release, dialog)
    }

    internal fun onInstallResult(status: Int) {
        val release = when (val s = _state.value) { is UpdateState.Installing -> s.release; is UpdateState.NeedsConfirmation -> s.release; else -> null }
        if (status != PackageInstaller.STATUS_SUCCESS) _state.value = UpdateState.Failed(UpdateFailure.INSTALL_REJECTED, release)
    }

    private fun request(url: String) = Request.Builder().url(url).header("User-Agent", "glaciar-android")

    companion object {
        private const val OWNER = "Julenn06"
        private const val REPO = "Glaciar"
        private const val API = "https://api.github.com/repos/$OWNER/$REPO/releases/latest"
        const val PROJECT_URL = "https://github.com/$OWNER/$REPO"
        private const val MAX_JSON = 512L * 1024
        val installedVersion: Version = checkNotNull(Version.parse(BuildConfig.VERSION_NAME.removeSuffix("-debug")))
    }
}

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updater = (context.applicationContext as com.julen.glaciar.GlaciarApp).container.updater
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION ->
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)?.let { dialog ->
                    dialog.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    updater.onConfirmationNeeded(dialog)
                    context.startActivity(dialog)
                }
            else -> updater.onInstallResult(status)
        }
    }
}
