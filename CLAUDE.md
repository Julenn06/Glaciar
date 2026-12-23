# Glaciar

Limpiador/optimizador Android para Xiaomi 17 Ultra (HyperOS). Regla del producto: **nada sin función útil y ninguna
cifra que no se haya medido**. Si algo no se puede hacer, la interfaz lo dice.

## Comandos
- Todo: `./gradlew :core:domain:test :app:lintDebug :app:assembleDebug`
- Release: cargar `~/.android/glaciar-signing/signing.env` en el entorno y `:app:assembleRelease`.
- Probar: emulador con Shizuku 13.6.0 (la 13.5.4 no arranca con páginas de 16 KB).

## Stack
Kotlin 2.5, AGP 9.5, Compose 1.13, Material 3 1.5, Navigation 3, Room, DataStore, WorkManager, OkHttp, Shizuku 13.1.5,
`io.github.kyant0:backdrop` para el cristal. minSdk 33, targetSdk 37.

## Dónde está cada cosa
- `core/domain`: reglas puras con pruebas (parsers, protección, catálogo de ajustes, versiones).
- `app/.../core/shizuku`: servicio privilegiado con operaciones tipadas. Nunca añadir «ejecutar comando».
- `app/.../core/system`: limpieza, apps, ajustes, modo frío, mantenimiento.
- `app/.../core/update`: actualizador desde GitHub Releases.
- `app/.../ui/glass`: fondo de hielo y vidrio. `ui/component`: piezas. `feature`: pantallas.

## Convenciones
- Identificadores en inglés, comentarios en español que expliquen el porqué.
- Todo texto visible en `values/strings.xml` (inglés) y `values-es/strings.xml` (español).
- Toda operación privilegiada se comprueba con otra fuente antes de decir que ha funcionado.
- Vidrio con desenfoque en vivo solo en barra, gota y botones principales; las listas usan `Panel`.
- Release: `vX.Y.Z`, sin prerelease (el actualizador la ignoraría), APK `Glaciar-X.Y.Z.apk` y notas en líneas `- `.
