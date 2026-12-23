package com.julen.glaciar.core.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import android.text.format.Formatter
import android.util.Log
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.ExportException
import com.julen.glaciar.GlaciarApp
import com.julen.glaciar.MainActivity
import com.julen.glaciar.R
import com.julen.glaciar.domain.StressRules
import com.julen.glaciar.domain.VideoRules
import com.julen.glaciar.domain.VideoSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class VideoStop(@StringRes val message: Int) {
    HOT(R.string.videos_stop_hot), LOW_BATTERY(R.string.videos_stop_battery), NO_SPACE(R.string.videos_stop_space), TIME(R.string.videos_stop_time), USER(R.string.videos_stop_user),
}

/** Un vídeo que se queda como estaba y por qué. */
data class KeptVideo(val video: Video, @StringRes val reason: Int)

/** @param replaced originales que Android confirma que están en la papelera; null = aún no se ha pedido. */
data class VideoSession(
    val total: Int,
    val size: VideoSize,
    val running: Boolean = true,
    val position: Int = 0,
    val name: String = "",
    val percent: Int = 0,
    val done: List<LightVideo> = emptyList(),
    val kept: List<KeptVideo> = emptyList(),
    val stop: VideoStop? = null,
    val replaced: List<LightVideo>? = null,
) {
    val savedBytes: Long get() = done.sumOf { it.original.facts.bytes - it.copyBytes }
}

/** Comprime una lista de vídeos, uno detrás de otro, y se detiene solo antes de que el móvil sufra. */
@OptIn(UnstableApi::class)
class VideoCompressor(private val context: Context, private val videos: VideosRepository, private val monitor: DeviceMonitor) {
    private val _session = MutableStateFlow<VideoSession?>(null)
    val session: StateFlow<VideoSession?> = _session.asStateFlow()
    private var queue: List<Video> = emptyList()
    private var work: Job? = null

    fun start(list: List<Video>, size: VideoSize) {
        if (_session.value?.running == true || list.isEmpty()) return
        queue = list
        _session.value = VideoSession(list.size, size)
        try {
            VideoService.start(context)
        } catch (e: IllegalStateException) {
            // Android no deja empezar si la app ha dejado de estar a la vista: sin esto la pantalla esperaría para siempre.
            _session.value = null
            throw e
        }
    }

    /** No se ha llegado a empezar. */
    fun abort(reason: VideoStop) = _session.update { it?.copy(running = false, stop = reason) }

    fun markReplaced(videos: List<LightVideo>) = _session.update { it?.copy(replaced = videos) }

    fun stop(reason: VideoStop = VideoStop.USER) {
        _session.update { if (it?.running == true && it.stop == null) it.copy(stop = reason) else it }
        work?.cancel()
    }

    /** El resultado ya se ha visto: la pantalla vuelve a la lista. */
    fun forget() = _session.update { it?.takeIf(VideoSession::running) }

    /** La ejecuta [VideoService], que mantiene vivo el proceso con la pantalla apagada. */
    suspend fun run() {
        val size = _session.value?.takeIf { it.running }?.size ?: return
        val awake = context.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "glaciar:video").apply { setReferenceCounted(false) }
        awake.acquire(AWAKE_MS)
        try {
            videos.clearWorkshop()
            coroutineScope {
                val job = launch { queue.forEachIndexed { i, video -> if (_session.value?.stop == null) compress(i, video, size) } }
                work = job
                // Se renueva mientras haya trabajo: con un plazo largo fijo, un vídeo de horas se quedaría a medias al vencer.
                val guard = launch { while (true) { awake.acquire(AWAKE_MS); strain()?.let(::stop); delay(GUARD_MS) } }
                job.join()
                guard.cancel()
            }
        } finally {
            work = null
            if (awake.isHeld) awake.release()
            _session.update { it?.copy(running = false) }
            monitor.spaceChanged()
        }
    }

    private suspend fun compress(index: Int, video: Video, size: VideoSize) {
        _session.update { it?.copy(position = index + 1, name = video.name, percent = 0) }
        // La copia existe dos veces un momento: en el taller y ya en la galería.
        if (videos.freeSpace() < VideoRules.estimatedBytes(video.facts, size) * 3 + RESERVE) { stop(VideoStop.NO_SPACE); return }
        try {
            videos.compress(video, size, { percent -> _session.update { it?.copy(percent = percent) } }) { light -> _session.update { it?.copy(done = it.done + light) } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: VideoKept) {
            keep(video, e.problem.reason)
        } catch (e: ExportException) {
            Log.w("Glaciar", "Vídeo sin convertir", e)
            keep(video, if (e.errorCode in ExportException.ERROR_CODE_IO_UNSPECIFIED until ExportException.ERROR_CODE_DECODER_INIT_FAILED) R.string.videos_kept_read else R.string.videos_kept_error)
        } catch (e: Exception) {
            Log.w("Glaciar", "Copia sin guardar", e)
            keep(video, R.string.videos_kept_save)
        }
    }

    private fun keep(video: Video, @StringRes reason: Int) = _session.update { it?.copy(kept = it.kept + KeptVideo(video, reason)) }

    private val VideoRules.Problem.reason get() = when (this) {
        VideoRules.Problem.NO_GAIN -> R.string.videos_kept_gain
        VideoRules.Problem.COLOR -> R.string.videos_kept_color
        else -> R.string.videos_kept_broken
    }

    private suspend fun strain(): VideoStop? {
        val stats = monitor.readStats()
        // Sin sensor de batería queda el aviso térmico de Android: comprimir calienta mucho menos que una prueba de esfuerzo.
        return when (StressRules.mustStop(stats.batteryTemperature ?: 0f, stats.thermalStatus, stats.batteryLevel, stats.charging)) {
            StressRules.Stop.BATTERY_HOT, StressRules.Stop.THERMAL -> VideoStop.HOT
            StressRules.Stop.BATTERY_LOW -> VideoStop.LOW_BATTERY
            else -> null
        }
    }

    private companion object {
        const val GUARD_MS = 5_000L
        const val AWAKE_MS = 60_000L
        const val RESERVE = 500L * 1024 * 1024
    }
}

class VideoService : LifecycleService() {
    private var work: Job? = null
    private val compressor get() = (application as GlaciarApp).container.compressor

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            compressor.stop()
            if (work == null) stopSelf()
            return START_NOT_STICKY
        }
        try {
            // Directamente al sistema: ServiceCompat descarta en silencio el tipo mediaProcessing.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) startForeground(ID, progress(compressor.session.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING)
            else foregroundForNow()
        } catch (e: IllegalStateException) {
            Log.w("Glaciar", "Sin primer plano para vídeo", e)
            // Se han gastado las horas que Android da para procesar vídeo. Hay que ponerse en primer plano igualmente antes
            // de parar, o Android cierra la app.
            foregroundForNow()
            if (work == null) { compressor.abort(VideoStop.TIME); stopSelf() }
            return START_NOT_STICKY
        }
        if (work?.isActive != true) work = lifecycleScope.launch {
            val updates = launch { compressor.session.filterNotNull().distinctUntilChangedBy { it.position to it.percent }.collect { if (it.running) show(ID, progress(it)) } }
            try {
                compressor.run()
            } finally {
                updates.cancel()
                if (!ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) compressor.session.value?.let { show(DONE, finished(it)) }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android concede unas horas a este tipo de trabajo y, pasado el plazo, cierra la app si sigue. Se deja de comprimir ya;
     * el otro tipo solo cubre lo que tarde en guardarse una copia que estuviera terminando.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        foregroundForNow()
        compressor.stop(VideoStop.TIME)
    }

    @SuppressLint("InlinedApi") // En Android 13 no existe este tipo y ServiceCompat lo quita: allí no hace falta ninguno.
    private fun foregroundForNow() = ServiceCompat.startForeground(this, ID, progress(compressor.session.value), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)

    @SuppressLint("MissingPermission")
    private fun show(id: Int, notification: Notification) {
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) NotificationManagerCompat.from(this).notify(id, notification)
    }

    private fun base() = NotificationCompat.Builder(this, GlaciarApp.CHANNEL_VIDEOS).setSmallIcon(R.drawable.ic_notification).setSilent(true)
        .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))

    private fun progress(s: VideoSession?): Notification = base()
        .setContentTitle(getString(R.string.videos_working, s?.position?.coerceAtLeast(1) ?: 1, s?.total ?: 1)).setContentText(s?.name)
        .setProgress(100, s?.percent ?: 0, (s?.percent ?: 0) == 0).setOngoing(true).setOnlyAlertOnce(true)
        .addAction(0, getString(R.string.videos_stop), PendingIntent.getService(this, 4, Intent(this, VideoService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE))
        .build()

    private fun finished(s: VideoSession): Notification = base().setAutoCancel(true).setContentTitle(getString(if (s.done.isEmpty()) R.string.videos_nothing else R.string.videos_finished))
        .setContentText(
            listOfNotNull(
                s.stop?.let { getString(it.message) },
                if (s.done.isEmpty()) null else resources.getQuantityString(R.plurals.videos_result, s.done.size, s.done.size, Formatter.formatShortFileSize(this, s.savedBytes)),
            ).joinToString(" "),
        ).build()

    companion object {
        private const val ID = 11
        private const val DONE = 12
        private const val ACTION_STOP = "com.julen.glaciar.STOP_VIDEOS"
        fun start(context: Context) = ContextCompat.startForegroundService(context, Intent(context, VideoService::class.java))
    }
}
