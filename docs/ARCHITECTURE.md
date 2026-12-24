# Arquitectura

`Pantalla (Compose) → ViewModel → repositorio (core/system) → Privileged → ShizukuManager → PrivilegedService (uid 2000)`

- **`:core:domain`** es Kotlin puro: interpreta salidas del sistema y decide qué es seguro proponer. Se prueba sin móvil.
- **`:app`** usa inyección manual (`AppContainer`). Las operaciones que no pueden quedar a medias se lanzan en el ámbito
  del contenedor, no en el del ViewModel.
- **Ajustes reversibles**: `ReversibleSettings` (dominio, con pruebas) guarda el valor original *antes* de escribir, no
  toca nada que luego no pudiera devolver, vuelve atrás si falla a medias y restaura en orden inverso. `SettingsWriter`
  lo conecta con Shizuku y Room. Lo comparten Mejoras y el modo frío.
- **Interruptores**: `Tweaks` (dominio) es el catálogo, con el valor de encendido y el de apagado de cada clave.
  `ReversibleSettings.flip` cambia de lado: si el original ya era lo que se pide, vuelve a él; si no, escribe y lo guarda. Con
  el original se sabe después si Glaciar lo encendió o lo apagó, sin apuntar nada más. La tabla `POLICY` no es de Android: son
  estados con su propia orden (el ahorro de datos) que así comparten guardado, avisos y modos con los demás.
- **Modos de uso**: `Knobs` y `Profiles` (dominio, con pruebas) dicen qué opciones hay y qué cambiaría cada modo.
  `TweaksRepository.snapshot` lo lee todo de una vez; `Drift` detecta lo que otro ha cambiado después.
- **Pantalla**: `DisplayRules` (dominio) calcula tamaños seguros; `DisplayRepository` apunta lo de antes, prueba y confirma.
- **Solo desde el sistema**: `ScreensRepository` enseña de una lista corta las pantallas que existen en el móvil.
- **Modo frío**: servicio en primer plano. Antes del primer cambio, el proceso privilegiado queda encargado de devolverlo
  todo si muere la app (`guard`/`giveBack`). Detrás hay una alarma y `CoolingRestoreWorker`, y se comprueba otra vez al
  abrir la app y al actualizarla. Si ninguna medida se aplica, no hay sesión.
- **Errores**: las tareas de larga duración apagan su indicador en `finally` y lo inesperado llega a `onError`, que avisa
  en pantalla. Nunca se muestra como éxito.
- **Fondo**: sombreador AGSL a un cuarto de resolución y 25 fps, solo en Inicio y Frío. Se detiene con ahorro de
  batería, con aviso térmico, con animaciones reducidas o si el usuario lo apaga.
- **Actualizador**: consulta diaria silenciosa y botón manual. Verifica SHA-256 publicado por GitHub, paquete, versión y
  firma antes de pasar la APK a `PackageInstaller`.
- **DNS**: `DnsSwitch` (dominio, con pruebas) anota el cambio antes de escribir, lo prueba con la red y vuelve si falla.
  `DnsRestoreWorker` empieza a la vez y espera su turno: si el proceso muere, Android lo relanza en segundos.
- **Comprimir vídeos**: `VideoCompressor` (sesión en el contenedor, sobrevive a la pantalla) → `VideoService` en primer plano →
  `VideosRepository` (Media3 Transformer). La copia se crea fuera de la galería, se comprueba y solo entonces se publica.
- **Repaso de fotos**: `ReviewDeck` (dominio, con pruebas) guarda las decisiones; `Preferences` solo recuerda hasta qué foto
  se vio cada mes.
- **Cortar internet**: el estado de verdad es el del núcleo; `Preferences` guarda solo lo elegido (`CutRecord`).
  `FirewallRepository.restore` iguala los dos al conectar Shizuku, al abrir la pantalla y, tras reiniciar, desde `FirewallWorker`.
- **Prueba de esfuerzo**: un hilo por núcleo dentro de un `Flow`. Dejar de escucharlo los para, sin servicio en segundo plano.
