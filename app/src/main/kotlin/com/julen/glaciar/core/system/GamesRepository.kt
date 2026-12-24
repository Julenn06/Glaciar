package com.julen.glaciar.core.system

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.provider.Settings
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.data.Preferences
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.GameCap
import com.julen.glaciar.domain.GameParser
import com.julen.glaciar.domain.GameProfile
import com.julen.glaciar.domain.GameReading
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** @param reading null = no se ha podido leer. */
data class Game(val app: AppInfo, val reading: GameReading?)

/** Resolución y fotogramas por juego con el gestor de juegos de Android. */
/** @param limit fotogramas a los que deja Android los juegos que no piden más. Null = este móvil no pone tope. */
data class CapReading(val limit: Int?, val lifted: Boolean)

class GamesRepository(private val context: Context, private val privileged: Privileged, private val apps: AppsRepository, private val dao: GlaciarDao, private val preferences: Preferences, private val io: CoroutineDispatcher) {
    /** Solo las apps que se declaran como juego: Android rechaza las demás. */
    suspend fun load(): List<Game> = withContext(io) {
        val games = context.packageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
            .filter { it.category == ApplicationInfo.CATEGORY_GAME }.mapTo(HashSet()) { it.packageName }
        apps.load().filter { it.packageName in games && it.isEnabled }.sortedByDescending { it.lastUsed ?: 0 }.map { Game(it, read(it.packageName)) }
    }

    /** ¿Tiene este móvil gestor de juegos? Se pregunta por la propia Glaciar, que no es un juego. */
    suspend fun isSupported(): Boolean = GameParser.isSupported(privileged.onPackage(Op.READ_GAME, context.packageName).detail)

    private suspend fun read(pkg: String): GameReading? = privileged.onPackage(Op.READ_GAME, pkg).takeIf { it.ok }?.let { GameParser.read(it.detail) }

    /** Null = no se ha podido leer. */
    suspend fun cap(): CapReading? = privileged.read(Op.READ_GAME_CAP)?.let { CapReading(GameCap.limit(it), GameCap.isLifted(it)) }

    /** Quita o pone el tope. Solo cuenta si Android lo confirma al releerlo. */
    suspend fun setCapLifted(lifted: Boolean): Boolean = withContext(NonCancellable) {
        privileged.onSystem(if (lifted) Op.GAME_CAP_OFF else Op.GAME_CAP_ON)
        val ok = cap()?.lifted == lifted
        if (ok) preferences.setGamesFree(bootCount().takeIf { lifted })
        ok
    }

    /** Android olvida esto al reiniciar. @return false si hay que volver a intentarlo. */
    suspend fun restoreCap(): Boolean {
        val since = preferences.gamesFreeSince() ?: return true
        val now = cap() ?: return false
        if (since != bootCount()) return if (now.lifted) { preferences.setGamesFree(bootCount()); true } else setCapLifted(true)
        // En el mismo arranque no se pierde solo: lo ha vuelto a poner la persona desde Opciones de desarrollador.
        if (!now.lifted) preferences.setGamesFree(null)
        return true
    }

    private fun bootCount(): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    /** Null devuelve el juego a como venía. Solo cuenta si al releerlo Android dice lo mismo. */
    suspend fun set(app: AppInfo, profile: GameProfile?): Boolean = withContext(NonCancellable) {
        privileged.onPackage(if (profile == null) Op.GAME_RESET else Op.GAME_SET + profile.ordinal, app.packageName)
        val ok = read(app.packageName) == GameReading(custom = profile != null, profile = profile)
        if (ok) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.GAME.name, label = app.label, count = 1))
        ok
    }
}
