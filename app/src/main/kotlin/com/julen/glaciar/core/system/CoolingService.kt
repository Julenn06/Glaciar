package com.julen.glaciar.core.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.julen.glaciar.GlaciarApp
import com.julen.glaciar.MainActivity
import com.julen.glaciar.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Mantiene vivo el modo frío con la app cerrada; sin él, los ajustes podrían quedarse sin restaurar. */
class CoolingService : LifecycleService() {
    private var work: Job? = null

    @SuppressLint("InlinedApi") // ServiceCompat descarta el tipo en Android 13, que aún no lo conoce.
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        if (intent?.action == ACTION_STOP) {
            work?.cancel() ?: stopSelf()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, ID, notification(null), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        if (work?.isActive != true) {
            val controller = (application as GlaciarApp).container.cooling
            val stop = intent?.getStringArrayExtra(EXTRA_STOP)?.toList().orEmpty()
            work = lifecycleScope.launch {
                val updates = launch {
                    controller.session.collect { s ->
                        val now = s?.samples?.lastOrNull() ?: return@collect
                        // Sin el permiso el modo frío sigue igual; solo falta la notificación.
                        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
                            NotificationManagerCompat.from(this@CoolingService).notify(ID, notification(getString(R.string.cooling_notification, s.startTemperature ?: now, now)))
                        }
                    }
                }
                try {
                    controller.run(stop)
                } finally {
                    updates.cancel()
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun notification(text: String?): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, CoolingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, GlaciarApp.CHANNEL_COOLING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.cooling_active))
            .setContentText(text)
            .setContentIntent(open)
            .addAction(0, getString(R.string.cooling_stop), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
    }

    companion object {
        private const val ID = 7
        private const val ACTION_STOP = "com.julen.glaciar.STOP_COOLING"
        private const val EXTRA_STOP = "stop"

        fun start(context: Context, stopPackages: List<String>) = ContextCompat.startForegroundService(
            context, Intent(context, CoolingService::class.java).putExtra(EXTRA_STOP, stopPackages.toTypedArray()),
        )

        fun stop(context: Context) {
            runCatching { context.startService(Intent(context, CoolingService::class.java).setAction(ACTION_STOP)) }
        }
    }
}

/** Botón de los ajustes rápidos para encender o apagar el modo frío sin abrir la app. */
class CoolingTile : TileService() {
    private var scope: CoroutineScope? = null
    private val controller get() = (application as GlaciarApp).container.cooling

    override fun onStartListening() {
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { s ->
            s.launch {
                controller.session.collect { session ->
                    qsTile?.apply {
                        state = if (session != null) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
                        icon = Icon.createWithResource(this@CoolingTile, R.drawable.ic_notification)
                        subtitle = session?.samples?.lastOrNull()?.let { getString(R.string.degrees, it) }
                        updateTile()
                    }
                }
            }
        }
    }

    override fun onStopListening() {
        scope?.cancel()
        scope = null
    }

    override fun onClick() {
        if (controller.session.value != null) { controller.stop(); return }
        val container = (application as GlaciarApp).container
        // Sin Shizuku no hay nada que activar: se abre la app, que explica cómo conectarlo.
        container.scope.launch(Dispatchers.Main) { if (container.privileged.awaitReady(3_000)) controller.start() else openApp() }
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun openApp() {
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 2, intent, PendingIntent.FLAG_IMMUTABLE))
        } else {
            @Suppress("DEPRECATION") startActivityAndCollapse(intent)
        }
    }
}
