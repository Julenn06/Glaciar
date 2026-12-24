# Glaciar

Limpiador y optimizador para Android pensado para el **Xiaomi 17 Ultra** (HyperOS, Android 17). Sin anuncios, sin
cuentas, sin telemetría y sin cifras inventadas: cada número que enseña lo ha medido antes y después.

![Inicio, modo frío y limpieza, en los temas Noche y Nieve](docs/img/pantallas.jpg)

El fondo es hielo líquido y su color sigue la temperatura real de la batería: azul si está fresco, turquesa si es
normal y resplandor alpino si se calienta.

## Qué hace

| Sección | Función | Cómo lo hace de verdad |
|---|---|---|
| Inicio | Puesta a punto en un toque | Enseña qué va a hacer, deja quitar pasos y mide el resultado |
| Limpiar | Cachés de todas las apps | El mecanismo del propio Android (`trim-caches`) |
| | Memoria | Cierra apps en segundo plano y cuenta solo la RAM física que ocupaban |
| | Archivos | Instaladores sobrantes, duplicados byte a byte, descargas viejas, temporales, archivos enormes y papelera |
| Apps | Todas, sin usar, de fábrica y quitadas | Desinstala, archiva, desactiva o limita, de una en una o varias a la vez, y comprueba el estado después |
| | Ficha de cada app | Versión, quién la instaló, tamaño, permisos de segundo plano, guardar su APK y compilarla |
| Frío | Sensores en vivo y modo frío | 60 Hz, ahorro de batería y cierre de lo que gasta CPU; lo restaura todo al terminar |
| Mejoras | Más de 40 interruptores | Un toque lo pone y otro lo quita: uso y diagnóstico, texturas avanzadas, búsquedas de redes, vibración, avisos… Cada cambio se comprueba, y al quitarlo vuelve lo que tenías. Solo salen los que existen en tu móvil |
| | Acelerar la apertura de apps | Compila las apps que usas según su perfil (`speed-profile`) |
| | Solo desde el sistema | Diez accesos a lo que Android no deja cambiar a una app, como el límite de carga |
| Herramientas | Modos de uso | Máxima fluidez, equilibrado o más batería. Enseña la lista antes y todo se puede deshacer |
| | Tamaño y resolución | Menos píxeles para la gráfica o más cosas en pantalla. Se prueba 20 segundos y vuelve sola si no la confirmas |
| | Batería | Salud estimada, ciclos, vatios en directo, consumo por app y cuánto descansa el móvil |
| | Mapa de archivos | Qué ocupa el espacio por tipo y carpeta a carpeta, con buscador |
| | Fotos repetidas | Tomas casi iguales y capturas viejas, a la papelera y recuperables durante 30 días |
| | Repaso de fotos | Mes a mes, foto a foto: derecha se queda, izquierda sobra. Se confirma al final y se puede seguir otro día |
| | Comprimir vídeos | Los pasa a HEVC conservando fecha, lugar y audio. Comprueba cada copia y el original solo se quita si lo pides |
| | WhatsApp | Vídeos, fotos, audios y estados por antigüedad; nunca mensajes ni copias de seguridad |
| | Restos de apps | Carpetas de apps ya desinstaladas y carpetas vacías |
| | Cargadores | Mide un minuto los vatios que entran de verdad en la batería y guarda cada cargador para compararlos |
| | Notificaciones | Cuántas manda cada app en 7 días y permiso para silenciarlas |
| | Cortar internet | Deja sin wifi ni datos a las apps que elijas con el cortafuegos de Android, sin VPN |
| | Privacidad | Qué apps tienen cámara, micrófono, ubicación, SMS… y cuándo los usaron; accesos especiales |
| | Datos y DNS | Datos gastados por app, límite en segundo plano y prueba de velocidad de DNS |
| | Velocidad de apertura | Abre una app desde cero varias veces, la optimiza y dice si tarda menos |
| | Prueba de esfuerzo | Todos los núcleos al máximo 3 minutos: cuánto rendimiento conserva al calentarse |
| | Juegos | Resolución y fotogramas de cada juego con el gestor de juegos de Android, y quitar su tope de 60 fotogramas |
| | Segundo plano | Apps que se saltan el ahorro de batería, autoarranque de HyperOS y apps limitadas |
| Ajustes | Compatibilidad | Comprueba qué funciona de verdad en tu móvil y permite copiar un informe sin datos personales |
| | Buscar actualizaciones | Consulta las releases de este repositorio, verifica el hash y la firma, e instala |

## Lo que no promete

- **Ninguna app puede enfriar un móvil.** Solo puede hacer que genere menos calor. El modo frío hace eso.
- **Vaciar cachés no acelera el móvil.** Recupera espacio, y las apps las vuelven a crear.
- **Tener la RAM llena no es malo.** Android la aprovecha a propósito; cierra solo lo que no vayas a usar.
- **Las apps de fábrica no se pueden quitar del todo en Android 17** sin root. Glaciar las desactiva: dejan de gastar y de
  verse, y se reactivan cuando quieras.
- Android no permite que otra app vacíe la caché de *una* app concreta. Glaciar abre su ficha para que lo hagas tú.
- **Hay opciones que Glaciar solo puede abrir, no cambiar.** Android no deja tocarlas desde fuera: están al final de Mejoras,
  en «Solo desde el sistema».
- **Cortar internet a una app dura hasta que se reinicia el móvil.** Glaciar lo repone cuando Shizuku vuelve a estar en marcha
  y, mientras tanto, avisa.

## Instalación

1. Descarga la APK de la [última versión](https://github.com/Julenn06/Glaciar/releases/latest) e instálala.
2. Instala e inicia [Shizuku](https://shizuku.rikka.app/), que presta permisos de ADB sin root.
3. Abre Glaciar y sigue las tarjetas de permisos.

Requiere Android 13 o posterior. Las funciones propias de HyperOS solo aparecen si el móvil las tiene.

## Compilar

```
./gradlew :core:domain:test :app:lintDebug :app:assembleDebug
```

Hace falta JDK 21 y el SDK de Android 37. Más detalles en [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) y
[docs/SECURITY.md](docs/SECURITY.md).

## Licencias de terceros

Google Sans Flex (SIL OFL 1.1, texto en `licencias/`), Shizuku API (MIT), Backdrop y Shapes de Kyant, OkHttp,
AndroidX (incluida Media3) y Kotlin (Apache 2.0).

Proyecto personal e independiente, sin relación con Xiaomi.
