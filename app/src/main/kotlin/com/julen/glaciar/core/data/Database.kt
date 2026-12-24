package com.julen.glaciar.core.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

/** Qué se hizo. El nombre se guarda en la base de datos: no renombrar. */
enum class HistoryKind { CACHE, MEMORY, FILES, TWEAKS, COMPILE, COOLING, UNINSTALL, DISABLE, ENABLE, RESTRICT, SKIPPED, DOZE, AUTOSTART, PHOTOS, LEFTOVERS, DATA, PERMISSION, STRESS, GAME, ARCHIVE, BROUGHT_BACK, VIDEOS, CUT, UNCUT, MUTED, UNMUTED, CHARGER, DISPLAY }

/** [bytes] y [count] son cantidades medidas después de actuar, nunca estimaciones. */
@Entity(tableName = "history")
data class HistoryEntry(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val at: Long,
    val kind: String,
    val bytes: Long = 0,
    val count: Int = 0,
    val label: String? = null,
    val automatic: Boolean = false,
)

/**
 * Valor que tenía un ajuste antes de que Glaciar lo cambiara. [value] null = la clave no existía. [position] fija el
 * orden: al deshacer se recorre al revés (el modo de DNS privado antes que su servidor).
 */
@Entity(tableName = "saved_setting", primaryKeys = ["scope", "keyTable", "name"])
data class SavedSetting(
    val scope: String, val keyTable: String, val name: String, val value: String?, val position: Int,
    /** Valores que ha puesto Glaciar encima, uno por línea. Ninguno permitido lleva saltos de línea. */
    @ColumnInfo(defaultValue = "") val written: String = "",
)

@Dao
interface GlaciarDao {
    @Insert suspend fun addHistory(entry: HistoryEntry)
    /** Los cargadores tienen su propia lista: son medidas para comparar, no algo que se le haya hecho al móvil. */
    @Query("SELECT * FROM history WHERE kind != 'CHARGER' ORDER BY at DESC LIMIT 300") fun history(): Flow<List<HistoryEntry>>
    @Query("SELECT COALESCE(SUM(bytes), 0) FROM history WHERE kind IN ('CACHE', 'FILES', 'UNINSTALL', 'LEFTOVERS', 'ARCHIVE')") fun freedStorage(): Flow<Long>
    @Query("SELECT * FROM history WHERE kind = 'STRESS' ORDER BY at DESC LIMIT 6") fun stressTests(): Flow<List<HistoryEntry>>
    @Query("SELECT * FROM history WHERE kind = 'CHARGER' ORDER BY bytes DESC LIMIT 50") fun chargers(): Flow<List<HistoryEntry>>
    @Query("DELETE FROM history WHERE id = :id") suspend fun deleteHistory(id: Long)
    @Query("DELETE FROM history WHERE kind != 'CHARGER'") suspend fun clearHistory()

    /** REPLACE: quien guarda ya ha comprobado si el valor de ahora es de Glaciar, y entonces conserva el original. */
    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun saveOriginal(setting: SavedSetting)
    @Query("SELECT * FROM saved_setting WHERE scope = :scope ORDER BY position") suspend fun saved(scope: String): List<SavedSetting>
    @Query("SELECT DISTINCT scope FROM saved_setting") fun savedScopes(): Flow<List<String>>
    @Query("DELETE FROM saved_setting WHERE scope = :scope") suspend fun forget(scope: String)
    @Query("DELETE FROM saved_setting WHERE scope = :scope AND keyTable = :table AND name = :name") suspend fun forget(scope: String, table: String, name: String)
}

@Database(entities = [HistoryEntry::class, SavedSetting::class], version = 2, exportSchema = true, autoMigrations = [AutoMigration(from = 1, to = 2)])
abstract class GlaciarDatabase : RoomDatabase() {
    abstract fun dao(): GlaciarDao

    companion object {
        fun open(context: Context): GlaciarDatabase =
            Room.databaseBuilder(context, GlaciarDatabase::class.java, "glaciar.db").build()
    }
}
