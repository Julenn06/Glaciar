package com.julen.glaciar.core.system

import android.os.SystemClock
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.DisplayNow
import com.julen.glaciar.domain.DisplayOverride
import com.julen.glaciar.domain.DisplayRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Cómo ha acabado una prueba. [UNKNOWN] = no se ha podido comprobar y se va a seguir intentando volver. */
enum class TrialEnd { KEPT, WENT_BACK, UNKNOWN }

/**
 * Resolución y tamaño de la pantalla. Todo cambio empieza como una prueba que se deshace sola: quien la vigila es el
 * proceso privilegiado, así que vuelve aunque la app no se vea o haya muerto.
 */
class DisplayRepository(private val privileged: Privileged, private val preferences: Preferences, private val dao: GlaciarDao, private val scope: CoroutineScope) {
    private val mutex = Mutex()
    private var expiry: Job? = null
    private var tried: DisplayOverride? = null
    private val _trialEnds = MutableStateFlow<Long?>(null)

    /** Cuándo vuelve sola la prueba en marcha, en [SystemClock.elapsedRealtime]. Null = no hay ninguna. */
    val trialEnds: StateFlow<Long?> = _trialEnds

    private suspend fun <T> exclusive(block: suspend () -> T): T = withContext(NonCancellable) { mutex.withLock { block() } }

    /** Null = no se ha podido leer. */
    suspend fun now(): DisplayNow? = privileged.read(Op.READ_DISPLAY)?.let { DisplayRules.parse(it, it) }

    /** False = pantalla que no es de móvil, o resolución puesta por otra app. */
    fun canChange(now: DisplayNow) = DisplayRules.scaleOf(now) != null && DisplayRules.isSafe(now, now.size, now.dpi)

    suspend fun isChangedByUs(): Boolean = preferences.displayBefore() != null

    /** @return si la prueba ha empezado. Hay que confirmarla con [keep] antes de que se acabe el tiempo. */
    suspend fun tryOut(scale: Int, zoom: Int): Boolean = exclusive {
        // Una prueba anterior sin resolver no puede pasar por la pantalla del usuario.
        if (_trialEnds.value == null && !settle()) return@exclusive false
        val now = now() ?: return@exclusive false
        // Si lo de ahora no se sabría devolver, no se empieza.
        if (!canChange(now)) return@exclusive false
        // Se apunta antes de tocar nada: si el móvil se reiniciara a mitad, es lo único que quedaría para volver.
        if (_trialEnds.value == null) preferences.setDisplayTrial(now.override)
        val target = DisplayRules.target(now, scale, zoom)
        expiry?.cancel()
        if (!privileged.setDisplay(target, trial = true).ok) { goBack(); return@exclusive false }
        // Desde ahora y no desde antes de pedirlo: así la app nunca da por acabada una prueba que el servicio mantiene.
        val ends = SystemClock.elapsedRealtime() + DisplayRules.TRIAL_SECONDS * 1_000L
        tried = target
        _trialEnds.value = ends
        expiry = scope.launch { delay(ends - SystemClock.elapsedRealtime() + MARGIN_MS); exclusive { if (_trialEnds.value == ends) goBack() } }
        true
    }

    suspend fun keep(): TrialEnd = exclusive {
        val before = preferences.displayTrial()
        val answer = privileged.endTrial(keep = true)
        // El servicio pudo reiniciarse y no recordar la prueba: si la pantalla sigue siendo la elegida, ya se ha dicho que sí.
        val kept = answer == true || (answer == false && now()?.override == tried)
        if (!kept || before == null) return@exclusive goBack()
        // El original es lo que tenía el usuario antes del primer cambio, no lo que dejó el anterior.
        val original = preferences.displayBefore() ?: before
        preferences.setDisplayBefore(original.takeIf { now()?.override != it })
        preferences.setDisplayTrial(null)
        dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.DISPLAY.name, count = 1))
        expiry?.cancel()
        _trialEnds.value = null
        TrialEnd.KEPT
    }

    suspend fun cancel(): TrialEnd = exclusive { privileged.endTrial(keep = false); goBack() }

    /** Vuelve a la pantalla que tenía el usuario antes de tocar nada con Glaciar. */
    suspend fun undo(): Boolean = exclusive {
        // Sin cambio confirmado aún puede quedar una prueba que no ha querido volver.
        val original = preferences.displayBefore() ?: return@exclusive _trialEnds.value != null || settle()
        privileged.setDisplay(original, trial = false).ok.also {
            if (it) { preferences.setDisplayBefore(null); preferences.setDisplayTrial(null); expiry?.cancel(); _trialEnds.value = null }
        }
    }

    /** Una prueba sin confirmar que sobrevivió a un reinicio: la resolución se guarda, pero ya nadie la vigila. */
    suspend fun recover(): Boolean = exclusive { _trialEnds.value != null || settle() }

    /** Termina la prueba volviendo a lo de antes. Si ahora no se puede, sigue apuntado y se insiste. */
    private suspend fun goBack(): TrialEnd {
        expiry?.cancel()
        _trialEnds.value = null
        if (settle()) return TrialEnd.WENT_BACK
        expiry = scope.launch { repeat(RETRIES) { delay(RETRY_MS); if (recover()) return@launch } }
        return TrialEnd.UNKNOWN
    }

    /** @return false si no se sabe cómo está la pantalla o no ha querido volver. El apunte solo se borra al comprobarlo. */
    private suspend fun settle(): Boolean {
        val before = preferences.displayTrial() ?: return true
        if (now()?.override != before && !privileged.setDisplay(before, trial = false).ok) return false
        preferences.setDisplayTrial(null)
        return true
    }

    private companion object {
        const val MARGIN_MS = 1_500L
        const val RETRY_MS = 5_000L
        const val RETRIES = 12
    }
}
