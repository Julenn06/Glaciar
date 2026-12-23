package com.julen.glaciar.core.system

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.julen.glaciar.GlaciarApp
import com.julen.glaciar.R
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.shizuku.ShizukuState
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Mantenimiento diario mientras el móvil carga. Si Shizuku no está activo lo anota: no finge haberlo hecho. */
class MaintenanceWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val container = (applicationContext as GlaciarApp).container
        val ready = withTimeoutOrNull(10_000) { container.shizuku.state.first { it is ShizukuState.Ready } } != null
        val plan = if (ready) container.optimizer.plan() else null
        if (plan == null) {
            container.dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.SKIPPED.name, automatic = true))
            return Result.success()
        }
        val steps = buildSet {
            if (plan.cacheBytes >= TuneUpPlan.MIN_AUTOMATIC_CACHE) add(TuneUpStep.CACHE)
            add(TuneUpStep.MEMORY)
        }
        val result = container.optimizer.run(plan, steps, automatic = true)
        notify(result.cache?.freedBytes ?: 0, result.memory)
        return Result.success()
    }

    private fun notify(freed: Long, memory: CleanResult?) {
        val closed = memory?.count ?: 0
        if (freed == 0L && closed == 0) return
        if (applicationContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        fun size(bytes: Long) = Formatter.formatShortFileSize(applicationContext, bytes)
        val text = listOfNotNull(
            if (freed > 0) applicationContext.getString(R.string.result_cache, size(freed)) else null,
            if (memory != null && closed > 0) applicationContext.resources.getQuantityString(R.plurals.result_memory, closed, closed, size(memory.freedBytes)) else null,
        ).joinToString("\n")
        NotificationManagerCompat.from(applicationContext).notify(
            8,
            NotificationCompat.Builder(applicationContext, GlaciarApp.CHANNEL_MAINTENANCE)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(applicationContext.getString(R.string.maintenance_done))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        private const val NAME = "maintenance"

        fun schedule(context: Context, enabled: Boolean) {
            val manager = WorkManager.getInstance(context)
            if (!enabled) { manager.cancelUniqueWork(NAME); return }
            val request = PeriodicWorkRequestBuilder<MaintenanceWorker>(24, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresCharging(true).build())
                .setInitialDelay(6, TimeUnit.HOURS)
                .build()
            manager.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
