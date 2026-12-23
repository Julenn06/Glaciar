package com.julen.glaciar.core.system

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.julen.glaciar.GlaciarApp
import com.julen.glaciar.MainActivity
import com.julen.glaciar.R
import com.julen.glaciar.domain.CoolingPolicy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * Última red del modo frío, para cuando la app y Shizuku han muerto a la vez y nadie vuelve a abrir Glaciar. No puede ir
 * esperando en marcha: una tarea activa impide dormir al móvil, justo lo contrario de enfriarlo.
 */
class CoolingRestoreWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as GlaciarApp).container
        container.privileged.awaitReady(10_000)
        val done = try { container.cooling.recover() } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("Glaciar", "Modo frío sin restaurar", e); false }
        if (done) { NotificationManagerCompat.from(applicationContext).cancel(NOTIFICATION); return Result.success() }
        if (runAttemptCount == 1) warn()
        // Pasado el tope lo termina la app en cuanto se abra con Shizuku activo; la pantalla de Frío lo sigue avisando.
        return if (runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.failure()
    }

    @SuppressLint("MissingPermission") // Sin permiso de avisos no se enseña; la pantalla de Frío también lo dice.
    private fun warn() {
        val text = applicationContext.getString(R.string.cooling_stuck)
        val open = PendingIntent.getActivity(applicationContext, 0, Intent(applicationContext, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        NotificationManagerCompat.from(applicationContext).notify(
            NOTIFICATION,
            NotificationCompat.Builder(applicationContext, GlaciarApp.CHANNEL_COOLING)
                .setSmallIcon(R.drawable.ic_notification).setContentTitle(applicationContext.getString(R.string.cooling_stuck_title))
                .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setContentIntent(open).setAutoCancel(true).build(),
        )
    }

    companion object {
        private const val NAME = "cooling-restore"
        private const val NOTIFICATION = 10
        private const val MAX_ATTEMPTS = 30

        /** La tarea sobrevive a un reinicio pero el ahorro la retiene; la alarma es al revés. Se ponen las dos. */
        fun scheduleSafetyNet(context: Context) {
            enqueue(
                context, OneTimeWorkRequestBuilder<CoolingRestoreWorker>()
                    .setInitialDelay(CoolingPolicy.MAX_MINUTES + 1L, TimeUnit.MINUTES).setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES).build(),
            )
            val at = SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(CoolingPolicy.MAX_MINUTES + 1L)
            context.getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, at, alarm(context))
        }

        private fun alarm(context: Context) = PendingIntent.getBroadcast(context, 3, Intent(context, CoolingAlarm::class.java), PendingIntent.FLAG_IMMUTABLE)

        /** Urgente: así Android la deja correr aunque siga puesto el ahorro de batería, que retiene las demás. */
        fun retryNow(context: Context) = enqueue(
            context, OneTimeWorkRequestBuilder<CoolingRestoreWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS).build(),
        )

        private fun enqueue(context: Context, request: OneTimeWorkRequest) { WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request) }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(NAME)
            context.getSystemService(AlarmManager::class.java).cancel(alarm(context))
            NotificationManagerCompat.from(context).cancel(NOTIFICATION)
        }
    }
}

/** Llega aunque el ahorro de batería esté puesto, que es justo como lo deja el modo frío. */
class CoolingAlarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = CoolingRestoreWorker.retryNow(context)
}

/** Actualizar Glaciar mata el proceso: si el modo frío estaba en marcha, se restaura al arrancar la versión nueva. */
class UpdatedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val container = (context.applicationContext as GlaciarApp).container
        val pending = goAsync()
        container.scope.launch {
            try {
                container.privileged.awaitReady(7_000)
                container.cooling.recover()
            } finally {
                pending.finish()
            }
        }
    }
}
