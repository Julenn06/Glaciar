package com.julen.glaciar.core.shizuku

import android.annotation.SuppressLint
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import android.os.RemoteException
import com.julen.glaciar.BuildConfig
import com.julen.glaciar.domain.AccessTimes
import com.julen.glaciar.domain.AutostartParser
import com.julen.glaciar.domain.BatteryStatsParser
import com.julen.glaciar.domain.CoolingPolicy
import com.julen.glaciar.domain.DebugMarks
import com.julen.glaciar.domain.DexoptParser
import com.julen.glaciar.domain.DisplayNow
import com.julen.glaciar.domain.DisplayOverride
import com.julen.glaciar.domain.DisplayRules
import com.julen.glaciar.domain.DisplaySize
import com.julen.glaciar.domain.FirewallParser
import com.julen.glaciar.domain.GameCap
import com.julen.glaciar.domain.GameProfile
import com.julen.glaciar.domain.PackageNames
import com.julen.glaciar.domain.ProtectedPackages
import com.julen.glaciar.domain.RemovalPolicy
import com.julen.glaciar.domain.ResidueRules
import com.julen.glaciar.domain.Sensitive
import com.julen.glaciar.domain.SettingKey
import com.julen.glaciar.domain.SettingsAllowList
import com.julen.glaciar.domain.SettingsTable
import com.julen.glaciar.domain.StartupRules
import com.julen.glaciar.domain.Tweaks
import com.julen.glaciar.domain.UidPolicyParser
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.system.exitProcess

/** Códigos compartidos entre la app y el proceso privilegiado. */
object Op {
    const val CLOSE_BACKGROUND = 1
    const val FORCE_STOP = 2
    const val DISABLE = 3
    const val ENABLE = 4
    const val UNINSTALL = 5
    const val RESTRICT_BACKGROUND = 6
    const val ALLOW_BACKGROUND = 7
    const val COMPILE = 8
    const val GRANT_USAGE_ACCESS = 9
    const val GRANT_ALL_FILES = 10

    /** Quitar o devolver el permiso de saltarse el ahorro de batería. */
    const val DOZE_OPTIMIZE = 11
    const val DOZE_EXEMPT = 12
    const val AUTOSTART_OFF = 13
    const val AUTOSTART_ON = 14

    /** Borrar lo que dejó en Android/ una app que ya no está instalada. */
    const val DELETE_DATA_LEFTOVER = 15
    const val DELETE_OBB_LEFTOVER = 16
    const val DELETE_MEDIA_LEFTOVER = 17

    /** Datos móviles en segundo plano, como el interruptor de los ajustes de Android. */
    const val DATA_RESTRICT = 18
    const val DATA_ALLOW = 19
    const val GAME_RESET = 20
    const val READ_GAME = 21

    /** Archivar borra el programa y conserva icono y datos. [INSTALL_EXISTING] recupera una app de fábrica quitada. */
    const val ARCHIVE = 22
    const val UNARCHIVE = 23
    const val INSTALL_EXISTING = 24

    /** Internet de una app: el cortafuegos del núcleo de Android. Hace falta además [FIREWALL_ON]. */
    const val NET_BLOCK = 25
    const val NET_ALLOW = 26

    /** Permiso para mandar notificaciones. */
    const val MUTE = 27
    const val UNMUTE = 28

    /** Cierra la app y la abre desde cero, midiendo lo que tarda. */
    const val OPEN_COLD = 29
    /** Cómo tiene una app el autoarranque de HyperOS. Solo lee. */
    const val AUTOSTART_STATE = 30

    const val TRIM_CACHES = 100
    const val POWER_SAVE_ON = 101
    const val POWER_SAVE_OFF = 102
    const val FIREWALL_ON = 103
    const val FIREWALL_OFF = 104

    /** Devuelve Glaciar a la pantalla tras haber abierto otra app para medirla. */
    const val COME_BACK = 105

    /** Tope de 60 fps que Android pone a los juegos que no piden más. Vuelve al reiniciar. */
    const val GAME_CAP_OFF = 106
    const val GAME_CAP_ON = 107
    const val CLEAR_DEBUG = 108

    const val READ_THERMAL = 200
    const val READ_CPU = 201
    const val READ_PROCESS_MEMORY = 202
    const val READ_NOT_OPTIMIZED = 203
    const val READ_BATTERY = 204
    const val READ_DOZE_EXEMPT = 205
    const val READ_AUTOSTART = 206
    const val READ_LEFTOVERS = 207
    const val READ_DATA_RESTRICTED = 208
    const val READ_FIREWALL = 209
    const val READ_DISPLAY = 210
    const val READ_GAME_CAP = 211
    const val READ_DEBUG = 212

    /** Estos dos se suman a la posición del permiso en [Sensitive]: la lista es cerrada, nunca viaja un nombre. */
    const val READ_ACCESS = 300
    const val REVOKE = 400

    /** Se suma a la posición en [GameProfile]. */
    const val GAME_SET = 500

    const val KEY_EXIT = "exit"
    const val KEY_OUT = "out"
    const val EXIT_REJECTED = -1
    const val EXIT_TIMEOUT = -2
}

/**
 * Corre en el proceso que arranca Shizuku, con uid 2000 (shell) o 0 (root) y sin Context. Cada petición se traduce a
 * una lista fija de argumentos ejecutada sin intérprete, así que ningún dato puede leerse como un comando.
 */
class PrivilegedService : IPrivilegedService.Stub() {

    private class Guarded(val rates: Map<SettingKey, String?>, val saver: Boolean, val session: Long)
    private var guarded: Guarded? = null
    private var owner: IBinder? = null
    private val ownerDied = IBinder.DeathRecipient { destroy() }

    /** Shizuku lo llama también, en el acto, cuando muere la app: es el momento de devolver lo que dejó cambiado. */
    override fun destroy() {
        var tries = 0
        // Una orden puede fallar justo ahora: nadie más va a volver a intentarlo.
        while (isTrying() && !runCatching { endTrial(keep = false) }.getOrDefault(false) && ++tries < GIVE_BACK_TRIES) Thread.sleep(SETTLE_MS)
        tries = 0
        while (isGuarding() && !runCatching { giveBack() }.getOrDefault(false) && ++tries < GIVE_BACK_TRIES) Thread.sleep(SETTLE_MS)
        exitProcess(0)
    }

    @Synchronized private fun isGuarding() = guarded != null

    @Synchronized
    override fun guard(rates: Bundle?, saver: Boolean, session: Long, owner: IBinder?) {
        guarded = rates?.let { bundle ->
            val keys = bundle.keySet().mapNotNull(::parseKey).filter { it in SettingsAllowList.refreshKeys || it == SettingsAllowList.minRefreshKey }
            Guarded(keys.associateWith { bundle.getString("${it.table.id}/${it.name}") }.filter { (key, value) -> SettingsAllowList.canWrite(key, value) }, saver, session)
        }
        watch(owner.takeIf { guarded != null })
    }

    private fun watch(next: IBinder?) {
        if (next == owner) return
        owner?.let { runCatching { it.unlinkToDeath(ownerDied, 0) } }
        owner = next
        // Si ya ha muerto no habrá aviso: se recoge ahora, fuera de esta llamada.
        try { next?.linkToDeath(ownerDied, 0) } catch (_: RemoteException) { thread(name = "recoger") { destroy() } }
    }

    /** Solo toca lo que siga como lo dejó el modo frío: otro valor lo ha puesto alguien después. */
    @Synchronized
    override fun giveBack(): Boolean {
        val what = guarded ?: return false
        // Null = no se ha podido leer, que no es lo mismo que «ya está en su sitio».
        fun isSlow(key: SettingKey) = output(listOf(SETTINGS, "get", key.table.id, key.name))?.let { Tweaks.sameValue(it, CoolingPolicy.SLOW_RATE) }
        fun putBack() = what.rates.forEach { (key, value) -> if (isSlow(key) == true) writeSetting(key.table.id, key.name, value) }
        val saver = !what.saver || systemOperation(Op.POWER_SAVE_OFF).getInt(Op.KEY_EXIT) == 0
        putBack()
        // HyperOS puede reponer la frecuencia al quitar el ahorro: se espera y se vuelve a mirar antes de darlo por hecho.
        if (what.saver) { Thread.sleep(SETTLE_MS); putBack() }
        val awake = !what.saver || output(listOf(SETTINGS, "get", "global", "low_power")).let { it != null && it != "1" }
        val done = saver && awake && what.rates.keys.all { isSlow(it) == false }
        if (done) {
            guarded = null
            watch(null)
            // La app muerta no se entera: sin esta nota, al volver desharía lo que el usuario haya elegido entretanto.
            runCatching { File(GIVEN_BACK).writeText(what.session.toString()) }
        }
        return done
    }

    override fun givenBack(): Long = runCatching { File(GIVEN_BACK).readText().trim().toLong() }.getOrDefault(0)

    /** Lo que había antes de la prueba de pantalla en marcha. */
    private var beforeTrial: DisplayOverride? = null
    private var trials = 0

    @Synchronized private fun isTrying() = beforeTrial != null

    @Synchronized
    override fun setDisplay(width: Int, height: Int, dpi: Int, trial: Boolean): Bundle {
        val now = displayNow() ?: return rejected("no se pudo leer la pantalla")
        val wanted = DisplayOverride(DisplaySize(width, height).takeIf { width > 0 && height > 0 }, dpi.takeIf { it > 0 })
        if (!DisplayRules.isSafe(now, wanted.size ?: now.physical, wanted.dpi ?: now.physicalDpi)) return rejected("tamaño no permitido")
        // Encadenar pruebas no puede hacer pasar una sin confirmar por lo que había antes.
        val before = beforeTrial ?: now.override
        beforeTrial = before
        val done = writeDisplay(wanted)
        val id = ++trials
        if (if (done) !trial else writeDisplay(before)) beforeTrial = null
        // Aquí y no en la app: con la pantalla mal puesta, la app podría no llegar a dibujar el botón de volver. También
        // si no se ha podido poner ni volver: algo ha quedado a medias.
        else thread(name = "prueba") {
            Thread.sleep(if (done) DisplayRules.TRIAL_SECONDS * 1_000L else SETTLE_MS)
            repeat(GIVE_BACK_TRIES) { if (synchronized(this) { trials != id || endTrial(keep = false) }) return@thread; Thread.sleep(SETTLE_MS) }
        }
        return if (done) result(0, "") else rejected("Android no lo ha aceptado")
    }

    @Synchronized
    override fun endTrial(keep: Boolean): Boolean {
        val before = beforeTrial ?: return false
        if (!keep && !writeDisplay(before)) return false
        beforeTrial = null
        trials++
        return true
    }

    private fun displayNow(): DisplayNow? = read(Op.READ_DISPLAY)?.let { DisplayRules.parse(it, it) }

    /** Escribe y comprueba leyendo de nuevo. */
    private fun writeDisplay(wanted: DisplayOverride): Boolean {
        run(listOf(WM, "size", wanted.size?.let { "${it.width}x${it.height}" } ?: "reset"))
        run(listOf(WM, "density", wanted.dpi?.toString() ?: "reset"))
        return displayNow()?.override == wanted
    }

    override fun packageOperation(operation: Int, packageName: String?, userId: Int): Bundle {
        if (!PackageNames.isValid(packageName) || userId !in 0..MAX_USER) return rejected("paquete o usuario no válido")
        val pkg = packageName!!
        val self = pkg == SELF || pkg == "$SELF.debug"
        // Defensa en profundidad: la app ya lo comprueba, pero este proceso no se fía de ella.
        val revoked = Sensitive.entries.getOrNull(operation - Op.REVOKE)
        val profile = GameProfile.entries.getOrNull(operation - Op.GAME_SET)
        if (revoked != null && ProtectedPackages.isProtected(pkg)) return rejected("paquete protegido")
        if (operation == Op.DISABLE || operation == Op.UNINSTALL || operation == Op.ARCHIVE) {
            val system = isSystem(pkg, userId) ?: return rejected("no se pudo leer la lista de apps")
            if (!RemovalPolicy.canRemove(pkg, system)) return rejected("app del sistema sin revisar")
        }
        when (operation) {
            Op.GRANT_USAGE_ACCESS, Op.GRANT_ALL_FILES -> if (!self) return rejected("solo para la propia app")
            Op.CLOSE_BACKGROUND, Op.FORCE_STOP, Op.DISABLE, Op.UNINSTALL, Op.RESTRICT_BACKGROUND, Op.DOZE_OPTIMIZE, Op.AUTOSTART_OFF, Op.DATA_RESTRICT, Op.NET_BLOCK, Op.MUTE, Op.OPEN_COLD,
            Op.DELETE_DATA_LEFTOVER, Op.DELETE_OBB_LEFTOVER, Op.DELETE_MEDIA_LEFTOVER ->
                if (ProtectedPackages.isProtected(pkg)) return rejected("paquete protegido")
        }
        val user = userId.toString()
        return when (operation) {
            Op.CLOSE_BACKGROUND -> run(listOf(AM, "kill", "--user", user, pkg))
            Op.FORCE_STOP -> run(listOf(AM, "force-stop", "--user", user, pkg))
            Op.DISABLE -> run(listOf(PM, "disable-user", "--user", user, pkg))
            Op.ENABLE -> run(listOf(PM, "enable", "--user", user, pkg))
            Op.UNINSTALL -> run(listOf(PM, "uninstall", "--user", user, pkg))
            Op.ARCHIVE -> run(listOf(PM, "archive", "--user", user, pkg), COMPILE_TIMEOUT)
            Op.UNARCHIVE -> run(listOf(PM, "request-unarchive", "--user", user, pkg))
            Op.INSTALL_EXISTING -> run(listOf(PM, "install-existing", "--user", user, pkg))
            Op.RESTRICT_BACKGROUND -> appOp(user, pkg, "RUN_ANY_IN_BACKGROUND", "ignore")
            Op.ALLOW_BACKGROUND -> appOp(user, pkg, "RUN_ANY_IN_BACKGROUND", "allow")
            Op.DOZE_OPTIMIZE -> run(listOf(CMD, "deviceidle", "whitelist", "-$pkg"))
            Op.DOZE_EXEMPT -> run(listOf(CMD, "deviceidle", "whitelist", "+$pkg"))
            Op.AUTOSTART_OFF -> autostart(user, pkg, "ignore")
            Op.AUTOSTART_ON -> autostart(user, pkg, "allow")
            Op.AUTOSTART_STATE -> bothOps { listOf(CMD, "appops", "get", "--user", user, pkg, it) }?.let { result(0, it) } ?: rejected("no se pudo leer")
            Op.DELETE_DATA_LEFTOVER -> deleteLeftover("data", pkg, userId)
            Op.DELETE_OBB_LEFTOVER -> deleteLeftover("obb", pkg, userId)
            Op.DELETE_MEDIA_LEFTOVER -> deleteLeftover("media", pkg, userId)
            Op.COMPILE -> run(listOf(CMD, "package", "compile", "-m", "speed-profile", "--full", pkg), COMPILE_TIMEOUT)
            Op.GRANT_USAGE_ACCESS -> appOp(user, pkg, "GET_USAGE_STATS", "allow")
            Op.GRANT_ALL_FILES -> appOp(user, pkg, "MANAGE_EXTERNAL_STORAGE", "allow")
            Op.DATA_RESTRICT -> dataPolicy("add", user, pkg)
            Op.DATA_ALLOW -> dataPolicy("remove", user, pkg)
            Op.OPEN_COLD -> openCold(user, pkg)
            Op.NET_BLOCK -> networking(user, pkg, allowed = false)
            Op.NET_ALLOW -> networking(user, pkg, allowed = true)
            Op.MUTE -> mute(user, pkg)
            Op.UNMUTE -> {
                run(listOf(PM, "clear-permission-flags", "--user", user, pkg, NOTIFICATIONS, "user-fixed"))
                run(listOf(PM, "grant", "--user", user, pkg, NOTIFICATIONS))
            }
            // Las dos respuestas juntas: un perfil guardado solo cuenta si su modo es el activo.
            Op.READ_GAME -> run(listOf(CMD, "game", "list-modes", pkg)).let { modes ->
                val configs = run(listOf(CMD, "game", "list-configs", pkg))
                result(maxOf(modes.getInt(Op.KEY_EXIT), configs.getInt(Op.KEY_EXIT)), modes.getString(Op.KEY_OUT) + "\n" + configs.getString(Op.KEY_OUT))
            }
            Op.GAME_RESET -> run(listOf(CMD, "game", "reset", pkg))
            else -> if (profile != null) run(listOf(CMD, "game", "set", "--downscale", profile.scale, "--fps", profile.fps.toString(), pkg)) else if (revoked != null) revoke(user, pkg, revoked) else rejected("operación desconocida")
        }
    }

    private fun isSystem(pkg: String, userId: Int): Boolean? =
        output(listOf(PM, "list", "packages", "-s", "--user", userId.toString()), MAX_DUMP)?.lineSequence()?.map { it.trim() }?.toSet()
            ?.takeIf { "package:android" in it }?.let { "package:$pkg" in it }

    /** Quita todos los del grupo. Uno que la app no pide da error y no importa: quien lo pide comprueba lo que queda. */
    private fun revoke(user: String, pkg: String, kind: Sensitive): Bundle {
        if (sharingUid(user, pkg) == null) return rejected("comparte identidad con una app protegida")
        val results = kind.names.map { run(listOf(PM, "revoke", "--user", user, pkg, it)) }
        return results.firstOrNull { it.getInt(Op.KEY_EXIT) == 0 } ?: results.last()
    }

    private fun openCold(user: String, pkg: String): Bundle {
        val found = output(listOf(CMD, "package", "resolve-activity", "--brief", "--user", user) + LAUNCHER + pkg) ?: return rejected("no se pudo leer su pantalla de inicio")
        val screen = StartupRules.component(found, pkg) ?: return rejected("no tiene pantalla de inicio")
        return run(listOf(AM, "start-activity", "-S", "-W", "--user", user) + LAUNCHER + listOf("-n", screen))
    }

    /** La orden de Android no admite elegir usuario: alcanza a la app en todos, también a su copia de «apps duales». */
    private fun networking(user: String, pkg: String, allowed: Boolean): Bundle {
        if (user != "0") return rejected("solo para el usuario principal")
        if (!allowed && sharingUid(user, pkg) == null) return rejected("comparte identidad con una app protegida")
        return run(listOf(CMD, "connectivity", "set-package-networking-enabled", allowed.toString(), pkg))
    }

    /**
     * Lo mismo que hace el interruptor de Android: además de quitarlo, la app no puede volver a pedirlo. Si esto segundo
     * falla queda silenciada igual; como mucho, le saldrá a la vista el aviso de Android pidiendo permiso.
     */
    private fun mute(user: String, pkg: String): Bundle {
        if (sharingUid(user, pkg) == null) return rejected("comparte identidad con una app protegida")
        val result = run(listOf(PM, "revoke", "--user", user, pkg, NOTIFICATIONS))
        if (result.getInt(Op.KEY_EXIT) == 0) run(listOf(PM, "set-permission-flags", "--user", user, pkg, NOTIFICATIONS, "user-set", "user-fixed"))
        return result
    }

    /** Quitar un límite siempre se puede; ponerlo no, si alcanza a una app protegida. */
    private fun dataPolicy(action: String, user: String, pkg: String): Bundle {
        val uid = sharingUid(user, pkg, allowProtected = action == "remove") ?: return rejected("comparte identidad con una app protegida")
        return run(listOf(CMD, "netpolicy", action, "restrict-background-blacklist", uid.toString()))
    }

    /** Permisos y datos van por uid, no por app. Null si no se pudo leer o si alguna de las que lo comparten está protegida. */
    private fun sharingUid(user: String, pkg: String, allowProtected: Boolean = false): Int? {
        val list = output(listOf(PM, "list", "packages", "-U", "--user", user), MAX_DUMP) ?: return null
        val (uid, packages) = UidPolicyParser.sharing(pkg, list) ?: return null
        return uid.takeIf { allowProtected || packages.none(ProtectedPackages::isProtected) }
    }

    private fun appOp(user: String, pkg: String, op: String, mode: String) =
        run(listOf(CMD, "appops", "set", "--user", user, pkg, op, mode))

    /** La segunda no existe en los MIUI antiguos: si falla aquí de verdad, se ve al releer las dos. */
    private fun autostart(user: String, pkg: String, mode: String): Bundle =
        appOp(user, pkg, AutostartParser.ops.first(), mode).also { if (it.getInt(Op.KEY_EXIT) == 0) appOp(user, pkg, AutostartParser.ops.last(), mode) }

    /** Las dos lecturas seguidas. Null si alguna no llegó a terminar: no es lo mismo que un móvil que no la tiene. */
    private fun bothOps(command: (String) -> List<String>): String? {
        val done = AutostartParser.ops.map { run(command(it)) }
        if (done.any { it.getInt(Op.KEY_EXIT) < 0 }) return null
        return done.joinToString("\n${AutostartParser.SEPARATOR}\n") { it.getString(Op.KEY_OUT).orEmpty().trim() }
    }

    override fun systemOperation(operation: Int): Bundle = when (operation) {
        // Pide más espacio libre del que cabe en el móvil: el sistema vacía todas las cachés que puede y para.
        Op.TRIM_CACHES -> run(listOf(PM, "trim-caches", "999999999999"), TRIM_TIMEOUT)
        Op.POWER_SAVE_ON -> run(listOf(CMD, "power", "set-mode", "1"))
        Op.POWER_SAVE_OFF -> run(listOf(CMD, "power", "set-mode", "0"))
        Op.COME_BACK -> run(listOf(AM, "start-activity", "--user", "current") + LAUNCHER + listOf("-n", "${BuildConfig.APPLICATION_ID}/$SELF.MainActivity"))
        Op.FIREWALL_ON -> run(listOf(CMD, "connectivity", "set-chain3-enabled", "true"))
        Op.FIREWALL_OFF -> run(listOf(CMD, "connectivity", "set-chain3-enabled", "false"))
        // El interruptor que Android esconde en desarrollador: no hay orden de consola que lo haga.
        Op.GAME_CAP_OFF -> switch("game", "android.app.IGameManagerService", "toggleGameDefaultFrameRate", false)
        Op.CLEAR_DEBUG -> { read(Op.READ_DEBUG)?.let(DebugMarks::active)?.forEach { run(listOf(SETPROP, it, "false")) }; result(0, "") }
        Op.GAME_CAP_ON -> switch("game", "android.app.IGameManagerService", "toggleGameDefaultFrameRate", true)
        else -> rejected("operación desconocida")
    }

    /** Interruptor de un servicio de Android sin orden de consola. Servicio y método son fijos: nunca llegan de fuera. */
    @SuppressLint("PrivateApi")
    private fun switch(service: String, type: String, method: String, on: Boolean): Bundle = try {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, service)
        val target = Class.forName("$type\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        Class.forName(type).getMethod(method, Boolean::class.javaPrimitiveType).invoke(target, on)
        result(0, "")
    } catch (e: Exception) {
        rejected("$method: ${e.cause ?: e}")
    }

    override fun read(source: Int): String? = when (source) {
        Op.READ_DEBUG -> DebugMarks.PROPERTIES.map { name -> "$name=" + (output(listOf(GETPROP, name)) ?: return null).trim() }.joinToString("\n")
        Op.READ_DISPLAY -> output(listOf(WM, "size"))?.let { size -> output(listOf(WM, "density"))?.let { "$size\n$it" } }
        Op.READ_GAME_CAP -> output(listOf(GETPROP, GameCap.DISABLED))?.let { off -> output(listOf(GETPROP, GameCap.RATE))?.let { "$off\n$it" } }
        Op.READ_THERMAL -> output(listOf(DUMPSYS, "thermalservice"))
        Op.READ_CPU -> output(listOf(DUMPSYS, "cpuinfo"))
        Op.READ_PROCESS_MEMORY -> processMemory()
        // El volcado completo ronda los 250 KB: se resume aquí para no cruzar el límite de una transacción.
        Op.READ_NOT_OPTIMIZED -> output(listOf(DUMPSYS, "package", "dexopt"), MAX_DUMP)
            ?.let { DexoptParser.notOptimized(it).joinToString("\n") }
        // Más de 1 MB por el historial: se filtra mientras se lee.
        Op.READ_BATTERY -> output(listOf(DUMPSYS, "batterystats", "-c", "--charged"), keep = BatteryStatsParser::isUseful)
        Op.READ_DOZE_EXEMPT -> output(listOf(CMD, "deviceidle", "whitelist"))
        // En Android puro la operación no existe: se devuelve el error tal cual para distinguirlo de una lista vacía.
        Op.READ_AUTOSTART -> bothOps { listOf(CMD, "appops", "query-op", it, "allow") }
        Op.READ_LEFTOVERS -> leftovers()
        Op.READ_FIREWALL -> output(listOf(DUMPSYS, "connectivity", "trafficcontroller"), keep = FirewallParser::isUseful)
        Op.READ_DATA_RESTRICTED -> output(listOf(CMD, "netpolicy", "list", "restrict-background-blacklist"))
        else -> Sensitive.entries.getOrNull(source - Op.READ_ACCESS)?.let { kind ->
            // Si falla una, falla todo: con lo demás parecería que hace más tiempo que no se usa. Se resume aquí porque
            // el volcado puede pasar del megabyte que admite una transacción.
            val latest = HashMap<String, Long>()
            for (op in kind.ops) AccessTimes.parse(output(listOf(DUMPSYS, "appops", "--op", op), MAX_DUMP, AccessTimes::isUseful) ?: return null, user = 0)
                .forEach { (pkg, age) -> latest.merge(pkg, age, ::minOf) }
            AccessTimes.format(latest)
        }
    }

    /** Todo paquete que Android conoce, en minúsculas y también los de otros usuarios y los archivados. Null si la lista no es fiable. */
    private fun knownPackages(): Set<String>? =
        output(listOf(PM, "list", "packages", "-u"), MAX_DUMP)?.lineSequence()?.map { it.trim().removePrefix("package:").lowercase() }?.toSet()?.takeIf { "android" in it }

    /** `área paquete bytes` de cada carpeta sin dueño. Si una zona existe y no se puede leer, null: no es lo mismo que vacía. */
    private fun leftovers(): String? {
        val known = knownPackages() ?: return null
        return buildString {
            for (area in ResidueRules.AREAS) {
                val dir = File("$SHARED/$area")
                if (isGone(dir)) continue
                for (pkg in dir.list() ?: return null) if (pkg.lowercase() !in known && ResidueRules.canDelete(area, pkg)) {
                    append(area).append(' ').append(pkg).append(' ').append(sizeOf(File(dir, pkg))).append('\n')
                }
            }
        }
    }

    /** A diferencia de `!exists()`, no confunde un error de lectura con que ya no esté. */
    private fun isGone(file: File): Boolean = Files.notExists(file.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun sizeOf(dir: File): Long {
        var total = 0L
        visit(dir) { path, attrs -> if (attrs != null) total += attrs.size() }
        return total
    }

    /** Vuelve a mirar si la app está instalada justo antes de borrar: puede haberse reinstalado desde que se hizo la lista. */
    private fun deleteLeftover(area: String, pkg: String, userId: Int): Bundle {
        if (userId != 0) return rejected("solo para el usuario principal")
        if (!ResidueRules.canDelete(area, pkg)) return rejected("carpeta protegida")
        val known = knownPackages() ?: return rejected("no se pudo leer la lista de apps")
        if (pkg.lowercase() in known) return rejected("la app está instalada")
        val dir = File("$SHARED/$area/$pkg")
        if (isGone(dir)) return rejected("la carpeta ya no existía")
        visit(dir) { path, _ -> runCatching { Files.delete(path) } }
        return result(if (isGone(dir)) 0 else 1, "")
    }

    /** Recorre de dentro afuera sin seguir enlaces, que podrían llevar a otra carpeta. Atributos null = carpeta. */
    private fun visit(dir: File, action: (Path, BasicFileAttributes?) -> Unit) {
        if (!dir.exists()) return
        Files.walkFileTree(dir.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes) = FileVisitResult.CONTINUE.also { action(file, attrs) }
            override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
            override fun postVisitDirectory(folder: Path, exc: IOException?) = FileVisitResult.CONTINUE.also { action(folder, null) }
        })
    }

    /** `uid rssAnon` de cada proceso de app: la RAM que solo le pertenece a él. */
    private fun processMemory(): String = buildString {
        File("/proc").list()?.forEach { pid ->
            if (!pid[0].isDigit()) return@forEach
            runCatching {
                var uid = -1; var anon = 0L
                File("/proc/$pid/status").forEachLine { line ->
                    when {
                        line.startsWith("Uid:") -> uid = number(line).toInt()
                        line.startsWith("RssAnon:") -> anon = number(line)
                    }
                }
                if (uid >= Process.FIRST_APPLICATION_UID) append(uid).append(' ').append(anon).append('\n')
            } // El proceso puede morir mientras se lee.
        }
    }

    private fun number(line: String): Long = line.substringAfter(':').trim().takeWhile(Char::isDigit).toLong()

    override fun readSettings(keys: Array<out String>?): Bundle {
        val result = Bundle()
        // Recortar la lista en silencio haría pasar por «no existe» lo que no se ha mirado.
        if (keys.orEmpty().size > MAX_KEYS) return Bundle.EMPTY
        val wanted = keys.orEmpty().mapNotNull(::parseKey).filter(SettingsAllowList::canRead)
        val (policies, settings) = wanted.partition { it.table == SettingsTable.POLICY }
        // Si no se puede leer, falta y no se ofrece: un móvil sin esta orden no debe quedarse sin los demás ajustes.
        if (Tweaks.dataSaverKey in policies) output(listOf(CMD, "netpolicy", "get", "restrict-background"))?.let(Tweaks::dataSaver)
            ?.let { result.putString("${SettingsTable.POLICY.id}/${Tweaks.dataSaverKey.name}", it) }
        settings.groupBy { it.table }.forEach { (table, inTable) ->
            val names = inTable.map { it.name }.toSet()
            output(listOf(SETTINGS, "list", table.id), MAX_DUMP)?.lineSequence()?.forEach { line ->
                val name = line.substringBefore('=')
                if (name in names) line.substringAfter('=').takeIf { it != "null" }?.let { result.putString("${table.id}/$name", it) }
            } ?: return Bundle.EMPTY
        }
        result.putBoolean(KEY_COMPLETE, true)
        return result
    }

    private fun parseKey(text: String): SettingKey? {
        val table = SettingsTable.entries.firstOrNull { it.id == text.substringBefore('/') } ?: return null
        return SettingKey(table, text.substringAfter('/'))
    }

    override fun writeSetting(table: String?, name: String?, value: String?): Bundle {
        val key = parseKey("$table/$name") ?: return rejected("tabla desconocida")
        if (!SettingsAllowList.canWrite(key, value)) return rejected("ajuste no permitido")
        if (key == Tweaks.dataSaverKey) return run(listOf(CMD, "netpolicy", "set", "restrict-background", value.toString()))
        val done = if (value == null) run(listOf(SETTINGS, "delete", key.table.id, key.name))
        else run(listOf(SETTINGS, "put", key.table.id, key.name, value))
        // Android solo lee este al arrancar; así se nota ya. Si no se pudiera, seguiría valiendo desde el próximo reinicio.
        if (key.name == ALWAYS_FINISH && done.getInt(Op.KEY_EXIT) == 0) switch("activity", "android.app.IActivityManager", "setAlwaysFinish", value == "1")
        return done
    }

    private fun output(argv: List<String>, limit: Int = MAX_OUTPUT, keep: ((String) -> Boolean)? = null): String? =
        run(argv, limit = limit, keep = keep).takeIf { it.getInt(Op.KEY_EXIT) == 0 }?.getString(Op.KEY_OUT)

    private fun run(argv: List<String>, timeoutSeconds: Long = TIMEOUT, limit: Int = MAX_OUTPUT, keep: ((String) -> Boolean)? = null): Bundle {
        val process = try {
            ProcessBuilder(argv).redirectErrorStream(true).start()
        } catch (e: Exception) {
            return rejected("no se pudo iniciar: ${e.message}")
        }
        val out = Drain(process.inputStream, limit, keep)
        if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            out.join(1_000)
            return result(Op.EXIT_TIMEOUT, out.text)
        }
        out.join(2_000)
        return result(process.exitValue(), out.text.trim())
    }

    /** Vacía la salida en su propio hilo para que una tubería llena no bloquee el proceso; guarda como mucho [limit]. */
    private class Drain(stream: InputStream, limit: Int, keep: ((String) -> Boolean)?) {
        @Volatile var text = ""
            private set
        private val worker = thread(name = "drain") {
            val kept = StringBuilder()
            // Al matar un proceso el flujo se cierra con IOException; sin capturarla caería todo el servicio.
            runCatching {
                val buffer = CharArray(8_192)
                stream.bufferedReader().use { reader ->
                    if (keep != null) {
                        reader.forEachLine { if (keep(it) && kept.length + it.length < limit) kept.append(it).append('\n') }
                    } else while (true) {
                        val n = reader.read(buffer)
                        if (n < 0) break
                        val room = limit - kept.length
                        if (room > 0) kept.append(buffer, 0, minOf(n, room))
                    }
                }
            }
            text = kept.toString()
        }

        fun join(millis: Long) = worker.join(millis)
    }

    private fun rejected(why: String) = result(Op.EXIT_REJECTED, why)
    private fun result(exit: Int, out: String) = Bundle().apply {
        putInt(Op.KEY_EXIT, exit)
        putString(Op.KEY_OUT, out)
    }

    companion object {
        const val KEY_COMPLETE = "complete"
        private const val SELF = "com.julen.glaciar"
        private const val AM = "/system/bin/am"
        private const val PM = "/system/bin/pm"
        private const val CMD = "/system/bin/cmd"
        private val LAUNCHER = listOf("-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER")
        private const val NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
        private const val SETTINGS = "/system/bin/settings"
        private const val DUMPSYS = "/system/bin/dumpsys"
        private const val WM = "/system/bin/wm"
        private const val GETPROP = "/system/bin/getprop"
        private const val SETPROP = "/system/bin/setprop"
        private const val ALWAYS_FINISH = "always_finish_activities"
        private const val SHARED = "/storage/emulated/0/Android"
        private const val TIMEOUT = 20L
        private const val TRIM_TIMEOUT = 90L
        private const val COMPILE_TIMEOUT = 120L
        private const val GIVE_BACK_TRIES = 4
        private const val SETTLE_MS = 700L
        /** Solo un número de sesión: es el único sitio que sobrevive a este proceso y al que llega sin ser root. */
        private const val GIVEN_BACK = "/data/local/tmp/glaciar-cooling"
        private const val MAX_USER = 10_000
        private const val MAX_KEYS = 160
        private const val MAX_OUTPUT = 64 * 1024
        private const val MAX_DUMP = 2 * 1024 * 1024
    }
}
