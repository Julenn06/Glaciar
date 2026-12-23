# Arquitectura

`Pantalla (Compose) → ViewModel → repositorio (core/system) → Privileged → ShizukuManager → PrivilegedService (uid 2000)`

- **`:core:domain`** es Kotlin puro: interpreta salidas del sistema y decide qué es seguro proponer. Se prueba sin móvil.
- **`:app`** usa inyección manual (`AppContainer`). Las operaciones que no pueden quedar a medias se lanzan en el ámbito
  del contenedor, no en el del ViewModel.
- **Ajustes reversibles**: `SettingsWriter` guarda en Room el valor original *antes* de escribir y restaura en orden
  inverso. Lo comparten Mejoras y el modo frío.
- **Modo frío**: servicio en primer plano. Si el proceso muere, al abrir la app se restauran los ajustes pendientes.
- **Fondo**: sombreador AGSL a un cuarto de resolución y 25 fps, solo en Inicio y Frío. Se detiene con ahorro de
  batería, con aviso térmico, con animaciones reducidas o si el usuario lo apaga.
- **Actualizador**: consulta diaria silenciosa y botón manual. Verifica SHA-256 publicado por GitHub, paquete, versión y
  firma antes de pasar la APK a `PackageInstaller`.
