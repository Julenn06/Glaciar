package com.julen.glaciar.core.system

import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.BackgroundPolicy
import com.julen.glaciar.domain.Tweak
import com.julen.glaciar.domain.TweakState
import com.julen.glaciar.domain.Tweaks

/** Lo que la puesta a punto haría ahora mismo, con cifras medidas. Null = no se ha podido mirar, que no es «está bien». */
data class TuneUpPlan(
    val cacheBytes: Long?,
    val closable: List<AppInfo>?,
    val closableBytes: Long,
    val tweaks: List<Tweak>?,
) {
    /** Pasos que hoy sirven de algo. */
    val steps: Set<TuneUpStep> = buildSet {
        if (cacheBytes != null && cacheBytes >= MIN_CACHE) add(TuneUpStep.CACHE)
        if (!closable.isNullOrEmpty()) add(TuneUpStep.MEMORY)
        if (!tweaks.isNullOrEmpty()) add(TuneUpStep.TWEAKS)
    }
    val unreadable: Set<TuneUpStep> = buildSet {
        if (cacheBytes == null) add(TuneUpStep.CACHE)
        if (closable == null) add(TuneUpStep.MEMORY)
        if (tweaks == null) add(TuneUpStep.TWEAKS)
    }

    companion object {
        /** Por debajo de esto, vaciar cachés solo hace que las apps tengan que volver a crearlas. */
        const val MIN_CACHE = 200L * 1024 * 1024
        /** Vaciar cachés a diario obliga a las apps a rehacerlas: en automático solo compensa cuando se acumulan. */
        const val MIN_AUTOMATIC_CACHE = 1000L * 1000 * 1000
    }
}

enum class TuneUpStep { CACHE, MEMORY, TWEAKS }

data class TuneUpResult(val cache: CleanResult?, val memory: CleanResult?, val tweaks: Int?)

class Optimizer(
    private val privileged: Privileged,
    private val apps: AppsRepository,
    private val cleaner: Cleaner,
    private val tweaks: TweaksRepository,
) {
    /** Null si Shizuku no está listo: sin él no hay nada real que planificar. */
    suspend fun plan(): TuneUpPlan? {
        if (!privileged.isReady) return null
        val inventory = apps.load()
        val roles = apps.activeRoles()
        val memory = cleaner.memoryByUid()
        val closable = if (memory == null || !roles.complete) null else BackgroundPolicy.closable(inventory, memory, System.currentTimeMillis(), roles)
        val states = tweaks.states()
        return TuneUpPlan(
            cacheBytes = cleaner.totalCache(),
            closable = closable?.map { it.first },
            closableBytes = closable.orEmpty().distinctBy { it.first.uid }.sumOf { it.second.privateBytes },
            tweaks = states?.let { now -> Tweaks.all.filter { it.recommended && now[it.id] == TweakState.NOT_APPLIED } },
        )
    }

    suspend fun run(plan: TuneUpPlan, steps: Set<TuneUpStep>, automatic: Boolean = false, onStep: (TuneUpStep) -> Unit = {}): TuneUpResult {
        val memory = if (TuneUpStep.MEMORY in steps && !plan.closable.isNullOrEmpty()) { onStep(TuneUpStep.MEMORY); cleaner.closeBackground(plan.closable, automatic) } else null
        val cache = if (TuneUpStep.CACHE in steps) { onStep(TuneUpStep.CACHE); cleaner.trimCaches(automatic) } else null
        val applied = if (TuneUpStep.TWEAKS in steps && !plan.tweaks.isNullOrEmpty()) { onStep(TuneUpStep.TWEAKS); tweaks.apply(plan.tweaks, automatic).count } else null
        return TuneUpResult(cache, memory, applied)
    }
}
