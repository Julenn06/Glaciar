package com.julen.glaciar.domain

/** Datos de una app leídos del sistema. Los nulos significan "sin permiso para saberlo", no cero. */
data class AppInfo(
    val packageName: String,
    val label: String,
    val uid: Int,
    val isSystem: Boolean,
    val isEnabled: Boolean,
    val installedAt: Long,
    val lastUsed: Long?,
    val appBytes: Long?,
    val dataBytes: Long?,
    val cacheBytes: Long?,
    val backgroundRestricted: Boolean,
    /** La desactivó el usuario (o Glaciar); el sistema trae otras desactivadas de serie y esas no se ofrecen. */
    val disabledByUser: Boolean = false,
    /** Tiene icono: se puede abrir. Las del sistema sin icono son piezas de Android, no apps que alguien use. */
    val launchable: Boolean = true,
) {
    val totalBytes: Long? get() = if (appBytes == null || dataBytes == null) null else appBytes + dataBytes
}

object UnusedApps {
    const val DAY = 86_400_000L

    /**
     * Apps de usuario sin abrir en [days] días. Una app recién instalada no cuenta como abandonada, y si no hay dato
     * de uso se usa la fecha de instalación solo cuando el historial de uso cubre ese plazo.
     * @param historySince desde cuándo guarda Android el uso: en un móvil recién estrenado no llega al plazo pedido.
     */
    fun find(apps: List<AppInfo>, now: Long, days: Int, roles: ActiveRoles, historySince: Long): List<AppInfo> {
        val limit = now - days * DAY
        return apps.filter { app ->
            !app.isSystem && app.isEnabled && app.lastUsed != null &&
                maxOf(app.lastUsed, app.installedAt) < limit && (app.lastUsed > 0 || historySince <= limit) &&
                app.packageName !in roles.packages && !ProtectedPackages.isProtected(app.packageName)
        }.sortedByDescending { it.totalBytes ?: 0 }
    }
}

object BackgroundPolicy {
    const val MIN_BYTES = 30L * 1024 * 1024
    const val RECENT_MS = 10 * 60_000L

    /**
     * Apps que compensa cerrar: ocupan memoria privada apreciable y no se han usado hace un momento. El sistema decide
     * al final: `am kill` ignora las que están en primer plano, reproduciendo o con un servicio activo.
     */
    fun closable(apps: List<AppInfo>, memory: Map<Int, AppMemory>, now: Long, roles: ActiveRoles): List<Pair<AppInfo, AppMemory>> =
        apps.mapNotNull { app ->
            val mem = memory[app.uid] ?: return@mapNotNull null
            // Sin dato de uso no se sabe si acaba de usarse: no se ofrece.
            val recent = app.lastUsed == null || now - app.lastUsed < RECENT_MS
            if (app.isSystem || recent || mem.privateBytes < MIN_BYTES || app.packageName in roles.packages ||
                ProtectedPackages.isProtected(app.packageName)
            ) null else app to mem
        }.sortedByDescending { it.second.privateBytes }
}

/** Extras de fábrica que se pueden desactivar o quitar sin romper el sistema, con lo que hacen. Las dos cosas son reversibles. */
enum class ExtraKind { ADS, TELEMETRY, STORE, CONTENT, PARTNER, GOOGLE, TOOL }

object FactoryExtras {
    val catalog: Map<String, ExtraKind> = mapOf(
        "com.miui.msa.global" to ExtraKind.ADS,
        "com.miui.msa" to ExtraKind.ADS,
        "com.miui.analytics" to ExtraKind.TELEMETRY,
        "com.miui.analytics.go" to ExtraKind.TELEMETRY,
        "com.miui.bugreport" to ExtraKind.TELEMETRY,
        "com.miui.miservice" to ExtraKind.TOOL,
        "com.xiaomi.mipicks" to ExtraKind.STORE,
        "com.xiaomi.glgm" to ExtraKind.STORE,
        "com.mi.global.shop" to ExtraKind.STORE,
        "com.mi.globalminusscreen" to ExtraKind.CONTENT,
        "com.miui.android.fashiongallery" to ExtraKind.CONTENT,
        "com.miui.yellowpage" to ExtraKind.CONTENT,
        "com.mi.globalbrowser" to ExtraKind.CONTENT,
        "com.miui.videoplayer" to ExtraKind.CONTENT,
        "com.miui.player" to ExtraKind.CONTENT,
        "com.miui.phrase" to ExtraKind.TOOL,
        "com.miui.hybrid" to ExtraKind.TOOL,
        "com.miui.hybrid.accessory" to ExtraKind.TOOL,
        "com.facebook.appmanager" to ExtraKind.PARTNER,
        "com.facebook.services" to ExtraKind.PARTNER,
        "com.facebook.system" to ExtraKind.PARTNER,
        "com.netflix.partner.activation" to ExtraKind.PARTNER,
        "com.amazon.appmanager" to ExtraKind.PARTNER,
        "com.mi.global.bbs" to ExtraKind.CONTENT,
        // Apps de Google que funcionan por su cuenta: nada del sistema depende de ellas.
        "com.google.android.youtube" to ExtraKind.GOOGLE,
        "com.google.android.apps.youtube.music" to ExtraKind.GOOGLE,
        "com.google.android.videos" to ExtraKind.GOOGLE,
        "com.google.android.apps.tachyon" to ExtraKind.GOOGLE,
        "com.google.android.apps.subscriptions.red" to ExtraKind.GOOGLE,
        "com.google.android.apps.books" to ExtraKind.GOOGLE,
        "com.google.android.apps.docs" to ExtraKind.GOOGLE,
        "com.google.android.gm" to ExtraKind.GOOGLE,
        "com.google.android.feedback" to ExtraKind.TELEMETRY,
        "com.google.android.printservice.recommendation" to ExtraKind.TOOL,
    )
}
