package com.julen.glaciar.core.system

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.GameParser
import com.julen.glaciar.domain.GameProfile
import com.julen.glaciar.domain.GameReading
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/** @param reading null = no se ha podido leer. */
data class Game(val app: AppInfo, val reading: GameReading?)

/** Resolución y fotogramas por juego con el gestor de juegos de Android. */
class GamesRepository(private val context: Context, private val privileged: Privileged, private val apps: AppsRepository, private val dao: GlaciarDao, private val io: CoroutineDispatcher) {
    /** Solo las apps que se declaran como juego: Android rechaza las demás. */
    suspend fun load(): List<Game> = withContext(io) {
        val games = context.packageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(0))
            .filter { it.category == ApplicationInfo.CATEGORY_GAME }.mapTo(HashSet()) { it.packageName }
        apps.load().filter { it.packageName in games && it.isEnabled }.sortedByDescending { it.lastUsed ?: 0 }.map { Game(it, read(it.packageName)) }
    }

    /** ¿Tiene este móvil gestor de juegos? Se pregunta por la propia Glaciar, que no es un juego. */
    suspend fun isSupported(): Boolean = GameParser.isSupported(privileged.onPackage(Op.READ_GAME, context.packageName).detail)

    private suspend fun read(pkg: String): GameReading? = privileged.onPackage(Op.READ_GAME, pkg).takeIf { it.ok }?.let { GameParser.read(it.detail) }

    /** Null devuelve el juego a como venía. Solo cuenta si al releerlo Android dice lo mismo. */
    suspend fun set(app: AppInfo, profile: GameProfile?): Boolean = withContext(NonCancellable) {
        privileged.onPackage(if (profile == null) Op.GAME_RESET else Op.GAME_SET + profile.ordinal, app.packageName)
        val ok = read(app.packageName) == GameReading(custom = profile != null, profile = profile)
        if (ok) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.GAME.name, label = app.label, count = 1))
        ok
    }
}
