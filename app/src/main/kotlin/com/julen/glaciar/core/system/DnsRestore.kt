package com.julen.glaciar.core.system

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import com.julen.glaciar.GlaciarApp
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.domain.DnsMark
import com.julen.glaciar.domain.DnsMemory
import java.util.concurrent.TimeUnit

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
        return if (container.tweaks.recover()) Result.success() else Result.retry()
    }

    companion object {
        private const val NAME = "dns-restore"

        /** Vuelve cuando la tarea ya está guardada: antes de eso no se puede tocar el DNS. */
        suspend fun schedule(context: Context) {
            val request = OneTimeWorkRequestBuilder<DnsRestoreWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 15, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request).await()
        }

        fun cancel(context: Context) { WorkManager.getInstance(context).cancelUniqueWork(NAME) }
    }
}
