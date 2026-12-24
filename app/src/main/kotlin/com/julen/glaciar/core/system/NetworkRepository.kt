package com.julen.glaciar.core.system

import android.app.usage.NetworkStats
import android.app.usage.NetworkStatsManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.DnsResolver
import android.provider.Settings
import com.julen.glaciar.core.data.GlaciarDao
import com.julen.glaciar.core.data.HistoryEntry
import com.julen.glaciar.core.data.HistoryKind
import com.julen.glaciar.core.shizuku.Op
import com.julen.glaciar.core.shizuku.OpResult
import com.julen.glaciar.core.shizuku.Privileged
import com.julen.glaciar.domain.AppInfo
import com.julen.glaciar.domain.DotProbe
import com.julen.glaciar.domain.UidPolicyParser
import com.julen.glaciar.domain.median
import java.io.IOException
import java.util.concurrent.Executor
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** @param host null = el DNS de la propia red. */
/** @param strict si Android tiene puesto un servidor fijo. Null = no lo deja leer. */
data class DnsNow(val online: Boolean, val host: String?, val strict: Boolean?)

data class DataUse(val mobile: Long = 0, val wifi: Long = 0) {
    val total: Long get() = mobile + wifi
}

/** Servidores con DNS cifrado (DoT), que es lo que admite el «DNS privado» de Android. */
enum class DnsServer(val host: String) {
    CLOUDFLARE("one.one.one.one"), GOOGLE("dns.google"), QUAD9("dns.quad9.net"), ADGUARD("dns.adguard-dns.com"),
}

class NetworkRepository(private val context: Context, private val privileged: Privileged, private val apps: AppsRepository, private val dao: GlaciarDao, private val io: CoroutineDispatcher) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)

    /** Bytes por uid desde [since]. Android guarda este recuento por sí solo; solo hace falta el acceso a datos de uso. Null = no se ha podido leer. */
    suspend fun usage(since: Long): Map<Int, DataUse>? = withContext(io) {
        val stats = context.getSystemService(NetworkStatsManager::class.java)
        val result = HashMap<Int, DataUse>()
        fun collect(type: Int, add: (DataUse, Long) -> DataUse): Boolean {
            val summary = runCatching { stats.querySummary(type, null, since, System.currentTimeMillis()) }.getOrNull() ?: return false
            summary.use {
                val bucket = NetworkStats.Bucket()
                while (it.hasNextBucket()) {
                    it.getNextBucket(bucket)
                    result[bucket.uid] = add(result[bucket.uid] ?: DataUse(), bucket.rxBytes + bucket.txBytes)
                }
            }
            return true
        }
        @Suppress("DEPRECATION") // Es el identificador que sigue pidiendo NetworkStatsManager.
        val mobile = collect(ConnectivityManager.TYPE_MOBILE) { use, bytes -> use.copy(mobile = use.mobile + bytes) }
        @Suppress("DEPRECATION")
        val wifi = collect(ConnectivityManager.TYPE_WIFI) { use, bytes -> use.copy(wifi = use.wifi + bytes) }
        result.takeIf { mobile && wifi }
    }

    /** Apps sin datos móviles en segundo plano. Null = no se pudo leer. */
    suspend fun restricted(): Set<Int>? = privileged.read(Op.READ_DATA_RESTRICTED)?.let(UidPolicyParser::restricted)

    suspend fun setRestricted(app: AppInfo, on: Boolean): OpResult = withContext(NonCancellable) {
        if (on) (apps.sharing(app).keys + app.packageName).firstNotNullOfOrNull { apps.blocker(it) }?.let { return@withContext OpResult(false, it) }
        val result = privileged.onPackage(if (on) Op.DATA_RESTRICT else Op.DATA_ALLOW, app.packageName)
        val ok = result.ok && restricted()?.contains(app.uid) == on
        if (ok && on) dao.addHistory(HistoryEntry(at = System.currentTimeMillis(), kind = HistoryKind.DATA.name, label = app.label, count = 1))
        OpResult(ok, result.detail)
    }

    /** Null = no responde desde esta red, o no demuestra ser quien dice. */
    suspend fun measure(server: DnsServer): Double? = withTimeoutOrNull(12_000) {
        try {
            runInterruptible(io) { DotProbe(SSLSocketFactory.getDefault() as SSLSocketFactory).measure(server.host, NAMES) }
        } catch (e: IOException) {
            null
        } catch (e: IllegalStateException) {
            // La cancelación también es una IllegalStateException y tiene que seguir su camino.
            if (e is CancellationException) throw e
            null
        }
    }

    /** Lo mismo con el DNS que usa ahora el móvil, saltándose su memoria para no medir respuestas guardadas. */
    suspend fun measureCurrent(): Double? = withTimeoutOrNull(12_000) {
        val times = (listOf(NAMES.first()) + NAMES).map { name ->
            val start = System.nanoTime()
            if (!resolves(name)) return@withTimeoutOrNull null
            (System.nanoTime() - start) / 1e6
        }
        median(times.drop(1))
    }

    private suspend fun resolves(name: String): Boolean = suspendCancellableCoroutine { next ->
        DnsResolver.getInstance().rawQuery(
            null, name, DnsResolver.CLASS_IN, DnsResolver.TYPE_A, DnsResolver.FLAG_NO_CACHE_LOOKUP, Executor(Runnable::run), null,
            object : DnsResolver.Callback<ByteArray> {
                override fun onAnswer(answer: ByteArray, rcode: Int) { if (next.isActive) next.resume(rcode == 0) }
                override fun onError(error: DnsResolver.DnsException) { if (next.isActive) next.resume(false) }
            },
        )
    }

    fun dnsNow(): DnsNow = connectivity.activeNetwork.let { DnsNow(it != null, connectivity.getLinkProperties(it)?.privateDnsServerName, isDnsStrict()) }

    private fun isDnsStrict(): Boolean? = try { Settings.Global.getString(context.contentResolver, "private_dns_mode") == "hostname" } catch (_: SecurityException) { null }

    /** Tras cambiar el DNS: ¿la red lo usa ya y resuelve nombres? */
    suspend fun works(host: String): Boolean = withTimeoutOrNull(10_000) {
        while (dnsNow().host != host || !resolves(NAMES.first())) delay(500)
        true
    } ?: false

    private companion object {
        val NAMES = listOf("wikipedia.org", "google.com", "youtube.com", "amazon.com", "github.com", "bbc.com", "openstreetmap.org", "mozilla.org", "apple.com")
    }
}
