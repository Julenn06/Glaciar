package com.julen.glaciar.core.shizuku

import android.os.Binder
import android.os.Bundle
import android.os.Process
import com.julen.glaciar.domain.DisplayOverride
import com.julen.glaciar.domain.SettingKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Resultado de una orden privilegiada. Que termine bien no prueba el efecto: quien la pide lo mide después. */
data class OpResult(val ok: Boolean, val detail: String)

/** Fachada tipada sobre [ShizukuManager]: ningún repositorio maneja códigos ni Bundles. */
class Privileged(private val shizuku: ShizukuManager) {
    val state get() = shizuku.state
    val isReady: Boolean get() = shizuku.state.value is ShizukuState.Ready
    /** En un proceso recién creado (botón rápido, tarea programada) Shizuku tarda un momento en conectar. */
    suspend fun awaitReady(timeoutMs: Long): Boolean = withTimeoutOrNull(timeoutMs) { shizuku.state.first { it is ShizukuState.Ready } } != null

    private val user = Process.myUid() / 100_000

    val isRoot: Boolean get() = (shizuku.state.value as? ShizukuState.Ready)?.isRoot == true

    suspend fun onPackage(op: Int, packageName: String): OpResult = shizuku.withService { it.packageOperation(op, packageName, user) }.toOp()

    suspend fun onSystem(op: Int): OpResult = shizuku.withService { it.systemOperation(op) }.toOp()

    suspend fun read(source: Int): String? = (shizuku.withService { it.read(source) } as? PrivilegedResult.Success)?.value

    /** Null si no se pudieron leer: distinto de "la clave no existe", que da un valor null dentro del mapa. */
    suspend fun readSettings(keys: Collection<SettingKey>): Map<SettingKey, String?>? {
        val ids = keys.map { it.id }.toTypedArray()
        val bundle = (shizuku.withService { it.readSettings(ids) } as? PrivilegedResult.Success)?.value ?: return null
        if (!bundle.getBoolean(PrivilegedService.KEY_COMPLETE)) return null
        return keys.associateWith { bundle.getString(it.id) }
    }

    suspend fun writeSetting(key: SettingKey, value: String?): OpResult =
        shizuku.withService { it.writeSetting(key.table.id, key.name, value) }.toOp()

    /** Muere con la app: es la señal que vigila el proceso privilegiado. */
    private val alive = Binder()

    /**
     * Encarga al proceso privilegiado devolver el modo frío si esta app muere. [rates] null = ya se ha devuelto todo.
     * @return false si no ha podido quedar avisado.
     */
    suspend fun guard(rates: Map<SettingKey, String?>?, saver: Boolean, session: Long = 0): Boolean {
        val bundle = rates?.let { map -> Bundle().apply { map.forEach { (key, value) -> putString(key.id, value) } } }
        return shizuku.withService { it.guard(bundle, saver, session, alive) } is PrivilegedResult.Success
    }

    /** Sesión del modo frío que el proceso privilegiado devolvió al morir la app. Null = no se ha podido preguntar. */
    suspend fun givenBack(): Long? = (shizuku.withService { it.givenBack() } as? PrivilegedResult.Success)?.value

    suspend fun setDisplay(wanted: DisplayOverride, trial: Boolean): OpResult =
        shizuku.withService { it.setDisplay(wanted.size?.width ?: 0, wanted.size?.height ?: 0, wanted.dpi ?: 0, trial) }.toOp()

    /** Null = no se ha podido preguntar. */
    suspend fun endTrial(keep: Boolean): Boolean? = (shizuku.withService { it.endTrial(keep) } as? PrivilegedResult.Success)?.value

    private val SettingKey.id get() = "${table.id}/$name"

    private fun PrivilegedResult<Bundle>.toOp(): OpResult = when (this) {
        is PrivilegedResult.Failure -> OpResult(false, detail ?: reason.name)
        is PrivilegedResult.Success -> OpResult(value.getInt(Op.KEY_EXIT, Op.EXIT_REJECTED) == 0, value.getString(Op.KEY_OUT).orEmpty())
    }
}
