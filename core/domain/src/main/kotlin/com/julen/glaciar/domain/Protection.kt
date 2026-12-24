package com.julen.glaciar.domain

object PackageNames {
    private val VALID = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")
    fun isValid(name: String?): Boolean = name != null && name.length <= 255 && VALID.matches(name)
}

/**
 * Paquetes que Glaciar nunca detiene, desactiva ni desinstala. Se comprueba en la app y otra vez dentro del proceso
 * privilegiado. Es un invariante del código, no un ajuste.
 */
object ProtectedPackages {
    private val EXACT = setOf(
        "android", "com.android.shell", "com.android.systemui", "com.android.settings", "com.android.phone",
        "com.android.server.telecom", "com.android.bluetooth", "com.android.nfc", "com.android.se",
        "com.android.vending", "com.android.keychain", "com.android.certinstaller", "com.android.externalstorage",
        "com.android.mtp", "com.android.updater", "com.android.incallui", "com.android.camera",
        "com.google.android.gms", "com.google.android.gsf", "com.google.android.webview", "com.google.android.ext.services",
        "com.google.android.packageinstaller", "com.google.android.permissioncontroller", "com.google.android.documentsui",
        "com.google.android.modulemetadata", "com.google.android.configupdater",
        "com.miui.home", "com.miui.core", "com.miui.rom", "com.miui.system", "com.miui.securitycenter",
        "com.miui.securitycore", "com.miui.securityadd", "com.miui.guardprovider", "com.miui.powerkeeper",
        "com.miui.notification", "com.miui.aod", "com.miui.cloudservice", "com.lbe.security.miui",
        "com.xiaomi.finddevice", "com.xiaomi.account", "com.xiaomi.xmsf", "com.xiaomi.misettings",
        "com.xiaomi.touchservice", "com.xiaomi.bluetooth", "com.xiaomi.trustservice", "miui.systemui.plugin",
        "moe.shizuku.privileged.api",
        // Los mismos papeles con el nombre que tienen sin los servicios de Google o en HyperOS.
        "com.android.permissioncontroller", "com.android.packageinstaller", "com.miui.packageinstaller", "com.android.carrierconfig",
        "com.android.emergency", "com.google.android.apps.safetyhub", "com.android.cellbroadcastreceiver", "com.google.android.cellbroadcastreceiver", "com.android.webview",
        "com.android.documentsui", "com.android.vpndialogs", "com.android.location.fused", "com.android.inputdevices",
    )
    private val PREFIXES = listOf(
        "com.android.providers.", "com.google.android.providers.", "com.android.internal.", "com.google.android.networkstack", "com.android.networkstack", "com.android.cellbroadcast",
        "com.qualcomm.", "com.qti.", "vendor.", "com.julen.glaciar",
    )

    fun isProtected(name: String): Boolean = name in EXACT || PREFIXES.any(name::startsWith)
}

/** Desactivar o quitar una app dura hasta que alguien lo deshace: de las del sistema, solo las que están revisadas una a una. */
object RemovalPolicy {
    fun canRemove(name: String, isSystem: Boolean): Boolean = !ProtectedPackages.isProtected(name) && (!isSystem || name in FactoryExtras.catalog)
}

/** Paquetes que cumplen ahora mismo una función (teclado, launcher, SMS, accesibilidad…): dinámicos. */
data class ActiveRoles(
    val packages: Set<String>,
    /** Sin contar accesibilidad, notificaciones y administración: esos accesos también los busca una app maliciosa. */
    val essential: Set<String> = packages,
    /** Falso si alguna función no se pudo leer: entonces no se sabe si una app la cumple, y no se toca ninguna. */
    val complete: Boolean = true,
)
