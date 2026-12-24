# Comprobaciones sobre Android 17

- `pm clear --cache-only` desde `shell` no termina nunca: falta `INTERNAL_DELETE_CACHE_FILES`. Por eso no hay limpieza
  de caché por app.
- `pm trim-caches` borra `cache` y `code_cache` internos y también `Android/data/*/cache` (comprobado con un archivo).
- Parte de lo que Android cuenta como caché no se puede vaciar: el botón de Ajustes muestra «0 byte», pero al reabrir la
  ficha vuelve la cifra anterior (Gboard y Google Play Services, emulador).
- `dumpsys thermalservice` incluye temperaturas en caché muy antiguas. Solo valen las de «Current temperatures from HAL».
- `cmd package compile -m speed-profile` no cambia nada si la app aún no tiene perfil de uso.
- Sumar `VmSwap` a la memoria «recuperada» la infla: esa memoria ya está comprimida. Se cuenta solo `RssAnon`.
- `shell` no puede desinstalar apps del sistema para un usuario en HyperOS con Android 17; `disable-user` sí funciona.
- `peak_refresh_rate` puede valer `120.00001` o `Infinity`: hay que poder restaurarlos tal cual.
- Los trabajos de WorkManager viven en el espacio `androidx.work.systemjobscheduler`. Para forzarlos:
  `cmd jobscheduler run -f -n androidx.work.systemjobscheduler <paquete> <id>`. Un trabajo periódico no se adelanta.
- `am crash` no equivale a que el sistema mate la app: para simularlo, `am stop-app`.
- `cmd statusbar click-tile` no llega a la baldosa si el panel no la ha cargado: hay que pulsarla de verdad.
- HyperOS cancela `adb install` si nadie acepta su aviso en pantalla (`INSTALL_FAILED_USER_RESTRICTED`).
- Shizuku 13.5.4 falla en emuladores con páginas de 16 KB; la 13.6.0 funciona.
- Los trabajos con retraso de apps cerradas se agrupan: uno de 1 minuto seguía sin salir a los 2 min 40 s. Un trabajo que ya
  corría cuando murió el proceso se relanza en segundos.
- Los permisos y `restrict-background-blacklist` van por uid: afectan a todas las apps que lo comparten.
- `cmd game set` solo admite apps con `appCategory="game"` y activa el modo `custom`; `reset` lo devuelve a `standard`.
- Con «DNS privado» fijo y el puerto 853 bloqueado, Android no resuelve ningún nombre: no hay vuelta automática al normal.
- `pm uninstall --user 0` de una app de fábrica exige root en Android 17 («only root can delete system app for a particular
  user»). La comprobación está en `PackageManagerShellCommand` de `android17-release`, no en la 16. `pm disable-user` sí va.
- `cmd package compile -m speed-profile` responde «Success» aunque la app no tenga perfil y se quede en `verify`: hay que
  releer `dumpsys package dexopt`. Con `-m speed` sí compila siempre (Signal: 14,7 s y 184 MB de código compilado).
- Si muere el servidor de Shizuku, el proceso del servicio de usuario sigue vivo y su binder responde. Si muere la app,
  Shizuku llama a `destroy()`; si mueren los dos, solo se entera quien haya hecho `linkToDeath` sobre la app.
- Android 17 guarda la papelera en `/storage/emulated/0/.trash-storage/<carpeta>/.trashed-<caducidad>-<nombre>`; antes se
  quedaba en la misma carpeta. `find` desde `adb` no la enseña; con acceso a todos los archivos sí se ve.
- Media3 Transformer con respaldo baja la resolución sin avisar si el codificador no admite la pedida: hay que preguntar
  antes a `MediaCodecList` y comprobar después el tamaño del resultado.
- `ServiceCompat.startForeground` descarta en silencio el tipo `mediaProcessing` y Android responde «Starting FGS with type
  none»: hay que llamar a `Service.startForeground`. Su límite se prueba con `device_config put activity_manager
  media_processing_fgs_timeout_duration 6000`; solo cuenta con la app en segundo plano.
- `continue` o `return@key` dentro de un bucle con `key` en Compose genera código que D8 no puede leer («Could not parse code»).
- Android lee el lugar de un vídeo del átomo `©xyz`, no de `loci` (el que escribe ffmpeg en MP4), y lo borra al leer si no se
  tiene `ACCESS_MEDIA_LOCATION` y se pide el archivo con `MediaStore.setRequireOriginal`.

## Internet, notificaciones y apertura (0.8.0, verificado en Android 17)
- `cmd connectivity set-chain3-enabled` y `set-package-networking-enabled` funcionan desde shell y alcanzan a la app en todos los
  usuarios (uid 10162 y 1010162). `getPackagesForUid` con un uid de otro usuario lanza `SecurityException`. Con `true`
  sobre una app que no estaba cortada dan error: manda lo que diga `dumpsys connectivity trafficcontroller`.
- La regla va por uid, sobrevive a desinstalar la app y se pierde al reiniciar. Una app reinstalada recibe otro uid.
- Shizuku 13.6.0 no despierta a una app cerrada al arrancar: hay que reponer los cortes desde un trabajo de WorkManager.
- `UsageEvents` tipo 12 (`NOTIFICATION_INTERRUPTION`, sin publicar en el SDK) llega a cualquier app con acceso a datos de uso.
- `am start-activity -S -W` a veces responde `LaunchState: WARM`: esa lectura no vale como apertura desde cero.
- `reboot` desde adb pierde el registro de uso reciente: tras él, apps usadas salen como «sin uso registrado».

## Ajustes ocultos y pantalla (0.9.0, verificado en Android 17)
- `device_config put` desde shell tiene lista de permitidos: los tiempos de Doze ya no se pueden cambiar así. Desde la 0.10.0 se
  cambian con `settings put global device_idle_constants` (ver «Interruptores de Android»).
- `setprop` desde shell solo funciona con `debug.*` y se pierde al reiniciar. El tope de 60 fotogramas de los juegos es
  `debug.graphics.game_default_frame_rate.disabled`, pero hay que cambiarlo por `IGameManagerService.toggleGameDefaultFrameRate`.
- «No guardar actividades» no se apaga del todo escribiendo la clave: hace falta `IActivityManager.setAlwaysFinish`.
- `min_refresh_rate` manda sobre `peak_refresh_rate`: con el mínimo en 120, bajar solo el máximo deja la pantalla a 120.
- `wm size` y `wm density` sobreviven al reinicio. El proceso que vigila la prueba, no.
- `Settings$RunningServicesActivity` lleva en Android 17 a la lista de todas las apps. Los servicios en ejecución solo se
  alcanzan desde Opciones de desarrollador (fila `running_apps`).
- El emulador con `-vsync-rate 120` ofrece un modo de 120 Hz y permite probar las frecuencias.

## HyperOS 4 en un Xiaomi 17 Ultra (0.9.2, verificado en el móvil el 24-12-2026)
- **Autoarranque:** son dos operaciones de `appops`, 10008 y 10053. El interruptor de HyperOS cambia las dos y su pantalla solo
  mira la 10053: cambiar solo la 10008 no tiene ningún efecto visible.
- **Hercios:** los decide HyperOS con `secure/miui_refresh_rate` y `user_refresh_rate`. No hace caso a `min_refresh_rate`: en
  reposo baja a 60 y al mover la pantalla sube a 120 con cualquier mínimo. Por eso ahí no se ofrece.
- `Display.mode.refreshRate` sigue en 120 aunque dibuje a 60. El dato real es `Display.refreshRate`.
- **Opciones de desarrollador:** los extras `:settings:fragment_args_key` solo bajan hasta la fila si la tarea empieza de cero
  (`FLAG_ACTIVITY_CLEAR_TASK`). No existen `running_apps`, `inactive_apps` ni `background_check`; las que hay se leen de
  `res/xml/development_settings.xml` de Ajustes.
- `ScreenResolutionDialogActivity` y `WIFI_CALLING_SETTINGS` cierran Ajustes con un error; `AntiFlickerActivity` y
  `SpecialPermissionInterceptActivity` se cierran solas. La acción de «todas las apps» la recoge el gestor de HyperOS.
- El ahorro de batería no se puede activar mientras carga (igual que en Android puro).
- La cadena de cortafuegos «OEM_DENY_3» está libre y funciona.

## Interruptores de HyperOS (0.10.0, leídos en el código de Ajustes y Seguridad de OS4.0.4.0; efecto sin comprobar en el móvil)
Qué escribe cada interruptor de Xiaomi al tocarlo. Glaciar escribe lo mismo:
- **Texturas avanzadas:** `secure/background_blur_enable` 1 o 0 y, a la vez, `secure/material_style` (-1 al quitarlas). El propio
  HyperOS avisa al activarlas de que pueden gastar más y calentar el móvil.
- **Modo rendimiento:** `system/speed_mode`. Es una fila de las opciones de desarrollador que solo sale si
  `secure/speed_mode_enable` vale 1, y en el 17 Ultra vale 0. El servicio de energía lo lee y lo pone a 0 por su cuenta.
- **Encender al levantar:** `system/pick_up_gesture_wakeup_mode`. **Barra de gestos:** `global/hide_gesture_line`. **Velocidad de red:**
  `system/status_bar_show_network_speed`. **Asistente de wifi:** `system/wifi_assistant`, sin nada más que la clave.
- **Pantalla atenta** (`secure/adaptive_sleep`) y **Rodear para buscar** (`secure/search_all_entrypoints_enabled`): las de Android.
- **Actualizaciones:** `secure/auto_download` y, en las opciones de desarrollador, `global/ota_disable_automatic_update`.
- No se ofrecen por no saber qué significa su valor o porque Xiaomi hace algo más que escribir la clave: `personalized_ad_enabled`,
  `linkturbo_is_enable`, `screen_true_tone`, `wakeup_for_keyguard_notification` y `multi_cb` (uso y diagnóstico de Google: su
  pantalla no aparece sin una cuenta).

## Interruptores de Android (0.10.0, comprobados en Android 17)
- `cmd netpolicy get|set restrict-background` lee y cambia el ahorro de datos.
- `global/settings_enable_monitor_phantom_procs` en `false` es la opción «Inhabilitar restricciones de procesos secundarios».
- `service call SurfaceFlinger 1034` (mostrar los hercios) está prohibido para el usuario `shell`.
- `global/device_idle_constants` sí llega al sistema: `dumpsys deviceidle` pasa a enseñar `inactive_to=+5m0s0ms`, la siguiente espera
  usa ese valor y al borrar la clave vuelven los de fábrica. `sensing_to` y `locating_to` a 0 no cambian nada medible (10,2 s de
  comprobación de movimiento con y sin ellos), así que no se tocan. **Sin comprobar:** el ciclo completo. El emulador no tiene
  sensor de movimiento y Android no programa la alarma sin él. En el móvil se vería en el historial de `dumpsys deviceidle`.
- Una clave que falta no es una desconocida: `settings list` no la enseña y Android usa su valor de fábrica.
