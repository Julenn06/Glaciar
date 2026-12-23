package com.julen.glaciar.core.system

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import com.julen.glaciar.GlaciarApp
import com.julen.glaciar.MainActivity
import com.julen.glaciar.R
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.domain.DnsMark
import com.julen.glaciar.domain.DnsMemory
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException

/** Mientras hay un cambio de DNS por comprobar hay también una tarea en marcha que lo resuelve si la app muere. */
class PersistentDnsMemory(private val context: Context, private val preferences: Preferences) : DnsMemory {
    override suspend fun get(): DnsMark = preferences.dnsMark()

    override suspend fun set(mark: DnsMark) {
        if (mark.unchecked) DnsRestoreWorker.schedule(context)
        preferences.setDnsMark(mark)
        if (!mark.unchecked) DnsRestoreWorker.cancel(context)
    }
}

/**
 * Empieza a la vez que el cambio y espera su turno detrás de él. Con la app viva no hace nada; si el proceso muere, Android
 * relanza en segundos una tarea cortada. Programarla para más tarde no sirve: las aplazadas se agrupan hasta media hora.
 */
class DnsRestoreWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as GlaciarApp).container
        container.privileged.awaitReady(10_000)
        val done = try { container.tweaks.recover() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("Glaciar", "DNS sin resolver", e); false }
        if (done) { NotificationManagerCompat.from(applicationContext).cancel(NOTIFICATION); return Result.success() }
        // Puede llevar un rato sin internet y sin saber por qué: se avisa al segundo intento y no en cada uno.
        if (runAttemptCount == 1) warn()
        // Pasado el tope lo termina la propia app en cuanto se abra con Shizuku activo.
        return if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    @SuppressLint("MissingPermission") // Sin permiso de avisos no se enseña; la pantalla de DNS también lo dice.
    private fun warn() {
        val text = applicationContext.getString(R.string.dns_stuck)
        val open = PendingIntent.getActivity(applicationContext, 0, Intent(applicationContext, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        NotificationManagerCompat.from(applicationContext).notify(
            NOTIFICATION,
            NotificationCompat.Builder(applicationContext, GlaciarApp.CHANNEL_MAINTENANCE)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(applicationContext.getString(R.string.dns_stuck_title))
                .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build(),
        )
    }

    companion object {
        private const val NAME = "dns-restore"
        private const val NOTIFICATION = 9
        private const val MAX_ATTEMPTS = 20

        /** Vuelve cuando la tarea ya está guardada: antes de eso no se puede tocar el DNS. */
        suspend fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<DnsRestoreWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request).await()
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
            // Resuelto desde la app: el aviso de «sin internet» ya no es verdad.
            NotificationManagerCompat.from(context).cancel(NOTIFICATION)
        }
    }
}
