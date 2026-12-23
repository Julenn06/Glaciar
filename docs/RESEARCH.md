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
