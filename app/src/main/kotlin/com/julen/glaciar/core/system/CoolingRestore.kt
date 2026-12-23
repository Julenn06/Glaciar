package com.julen.glaciar.core.system

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.julen.glaciar.GlaciarApp
import com.julen.glaciar.domain.CoolingPolicy
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.launch

/**
 * Garantiza que el modo frío no deje el móvil a 60 Hz: si el proceso muere («Detener» en las apps activas de Android),
 * restaura al vencer el plazo, y si Shizuku no está activo lo reintenta hasta conseguirlo.
 */
class CoolingRestoreWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as GlaciarApp).container
        container.privileged.awaitReady(10_000)
        return if (container.cooling.recover()) Result.success() else Result.retry()
    }

    companion object {
        private const val NAME = "cooling-restore"

        fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<CoolingRestoreWorker>()
                .setInitialDelay(CoolingPolicy.MAX_MINUTES + 1L, TimeUnit.MINUTES)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }

        fun cancel(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(NAME) }
    }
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
