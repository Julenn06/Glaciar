package com.julen.glaciar

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.widget.Toast
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.julen.glaciar.core.data.GlaciarDatabase
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.core.data.Prefs
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.core.shizuku.ShizukuManager
import com.julen.glaciar.core.shizuku.ShizukuState
import com.julen.glaciar.core.system.AppsRepository
import com.julen.glaciar.core.system.BackgroundRepository
import com.julen.glaciar.core.system.BatteryRepository
import com.julen.glaciar.core.system.Cleaner
import com.julen.glaciar.core.system.CoolingController
import com.julen.glaciar.core.system.DeviceMonitor
import com.julen.glaciar.core.system.DisplayRepository
import com.julen.glaciar.core.system.FilesRepository
import com.julen.glaciar.core.system.FirewallRepository
import com.julen.glaciar.core.system.GamesRepository
import com.julen.glaciar.core.system.NetworkRepository
import com.julen.glaciar.core.system.NoticesRepository
import com.julen.glaciar.core.system.Optimizer
import com.julen.glaciar.core.system.PersistentDnsMemory
import com.julen.glaciar.core.system.PhotosRepository
import com.julen.glaciar.core.system.PrivacyRepository
import com.julen.glaciar.core.system.ScreensRepository
import com.julen.glaciar.core.system.SettingsWriter
import com.julen.glaciar.core.system.StorageRepository
import com.julen.glaciar.core.system.StressTest
import com.julen.glaciar.core.system.TweaksRepository
import com.julen.glaciar.core.system.VideoCompressor
import com.julen.glaciar.core.system.VideosRepository
import com.julen.glaciar.core.system.bootCount
import com.julen.glaciar.core.update.Updater
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Grafo de dependencias, a mano: es pequeño y así el arranque no paga un framework. */
class AppContainer(val context: Context) {
    /** Un fallo inesperado se registra y se cuenta; no cierra la app ni se hace pasar por un éxito. */
    val onError = CoroutineExceptionHandler { _, error ->
        Log.e("Glaciar", "Operación interrumpida", error)
        Handler(Looper.getMainLooper()).post { Toast.makeText(context, R.string.unexpected_error, Toast.LENGTH_LONG).show() }
    }
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + onError)
    private val io = Dispatchers.IO
    val dao by lazy { GlaciarDatabase.open(context).dao() }
    val preferences = Preferences(context)
    /** Null hasta la primera lectura: la pantalla de arranque espera, para no enseñar un instante el tema equivocado. */
    val prefs: StateFlow<Prefs?> = preferences.flow.stateIn(scope, SharingStarted.Eagerly, null)
    val shizuku = ShizukuManager(context, io)
    val privileged = Privileged(shizuku)
    val monitor = DeviceMonitor(context, privileged, io, scope)
    val apps by lazy { AppsRepository(context, privileged, dao, io) }
    val cleaner by lazy { Cleaner(context, privileged, dao, io) }
    val battery by lazy { BatteryRepository(context, privileged, preferences, io) }
    val background by lazy { BackgroundRepository(privileged, apps, dao) }
    val files by lazy { FilesRepository(context, dao, io) }
    val photos by lazy { PhotosRepository(context, dao, io) }
    val videos by lazy { VideosRepository(context, dao, preferences, io) }
    val compressor by lazy { VideoCompressor(context, videos, monitor) }
    val storage by lazy { StorageRepository(context, privileged, dao, io) }
    val network by lazy { NetworkRepository(context, privileged, apps, dao, io) }
    val firewall by lazy { FirewallRepository(context, privileged, apps, preferences, dao, io) }
    val notices by lazy { NoticesRepository(context, privileged, apps, dao, preferences, io) }
    val privacy by lazy { PrivacyRepository(context, privileged, apps, dao, io) }
    val games by lazy { GamesRepository(context, privileged, apps, dao, preferences, io) }
    val stress by lazy { StressTest(monitor, dao, preferences, context::bootCount) }
    /** Lo más que da la pantalla, no a lo que va ahora. */
    val maxHz: Int by lazy {
        context.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)?.supportedModes?.maxOfOrNull { it.refreshRate }?.roundToInt() ?: 60
    }
    private val writer by lazy { SettingsWriter(privileged, dao) }
    val tweaks by lazy { TweaksRepository(privileged, writer, dao, preferences, PersistentDnsMemory(context, preferences), maxHz, { cooling.isHoldingScreen() }) { network.works(it) } }
    val display by lazy { DisplayRepository(privileged, preferences, dao, scope) }
    val screens by lazy { ScreensRepository(context, preferences, io) }
    val cooling by lazy { CoolingController(context, privileged, writer, apps, monitor, dao) }
    val optimizer by lazy { Optimizer(privileged, apps, cleaner, tweaks) }
    val updater by lazy { Updater(context, preferences, io, scope) }
}

class GlaciarApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        getSystemService(NotificationManager::class.java).createNotificationChannels(
            listOf(
                NotificationChannel(CHANNEL_COOLING, getString(R.string.channel_cooling), NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CHANNEL_VIDEOS, getString(R.string.tool_videos), NotificationManager.IMPORTANCE_LOW),
                NotificationChannel(CHANNEL_MAINTENANCE, getString(R.string.channel_maintenance), NotificationManager.IMPORTANCE_LOW),
            ),
        )
        // Un vídeo a medio comprimir de un proceso que murió puede ocupar gigas; al arrancar nadie lo está usando.
        container.scope.launch { container.videos.clearWorkshop() }
        container.shizuku.onGivenBack = { container.scope.launch { container.cooling.onGivenBack() } }
        container.shizuku.start()
        container.scope.launch {
            container.shizuku.state.map { it is ShizukuState.Ready }.distinctUntilChanged().filter { it }
                .collect {
                    // Por separado: que falle uno no puede dejar el otro sin intentar, ni que no se reintente al reconectar.
                    attempt("modo frío") { container.cooling.recover() }
                    attempt("DNS") { container.tweaks.recover() }
                    attempt("mínimo de pantalla") { container.tweaks.dropIgnored() }
                    attempt("cortafuegos") { container.firewall.restore() }
                    attempt("juegos") { container.games.restoreCap() }
                    attempt("pantalla") { container.display.recover() }
                }
        }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                // Revocar el permiso dentro de Shizuku no avisa: se vuelve a mirar cada vez que se abre la app.
                container.shizuku.refresh()
                container.updater.checkIfDue()
            }
        })
    }

    private suspend fun attempt(what: String, block: suspend () -> Unit) {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.e("Glaciar", "No se pudo recuperar: $what", e) }
    }

    companion object {
        const val CHANNEL_COOLING = "cooling"
        const val CHANNEL_VIDEOS = "videos"
        const val CHANNEL_MAINTENANCE = "maintenance"
    }
}
