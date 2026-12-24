package com.julen.glaciar.core.system

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.julen.glaciar.GlaciarApp
import com.julen.glaciar.MainActivity
import com.julen.glaciar.R
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Tras reiniciar, Android olvida los cortes y Shizuku puede tardar en volver o no hacerlo. Se intenta unas cuantas
 * veces, cada vez más separadas, y mientras tanto se avisa: creer que una app no tiene internet y que sí lo tenga es
 * justo lo que esta función promete evitar.
 */
class FirewallWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as GlaciarApp).container
        val lost = if (container.privileged.awaitReady(CONNECT_MS)) container.firewall.restore() else container.firewall.pending()
        if (lost == 0) { NotificationManagerCompat.from(applicationContext).cancel(ID); return Result.success() }
        notify(lost)
        return if (runAttemptCount + 1 < ATTEMPTS) Result.retry() else Result.failure()
    }

    private fun notify(lost: Int) {
        val context = applicationContext
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val text = context.getString(R.string.net_reboot_text)
        NotificationManagerCompat.from(context).notify(
            ID,
            NotificationCompat.Builder(context, GlaciarApp.CHANNEL_MAINTENANCE)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.resources.getQuantityString(R.plurals.net_reboot, lost, lost))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        private const val NAME = "firewall"
        const val ID = 13
        private const val CONNECT_MS = 15_000L
        /** Con la espera doblándose desde un minuto, el último intento llega unas dos horas después. */
        private const val ATTEMPTS = 8

        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<FirewallWorker>().setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES).build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}

/** Móvil recién encendido. Solo trabaja si hay algún corte que reponer. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val container = (context.applicationContext as GlaciarApp).container
        val pending = goAsync()
        container.scope.launch {
            try {
                if (container.preferences.cuts().isNotEmpty()) FirewallWorker.schedule(context.applicationContext)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("Glaciar", "No se pudo preparar el cortafuegos tras reiniciar", e)
            } finally {
                pending.finish()
            }
        }
    }
}
