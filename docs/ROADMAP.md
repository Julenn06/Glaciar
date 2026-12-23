# Próximos pasos

1. Validar en el Xiaomi 17 Ultra lo que cambia cosas: modo frío, quitar autoarranque, perfiles de juego y prueba de
   esfuerzo. También la fluidez a 120 Hz. La lectura de datos ya está confirmada con la 0.5.0.
2. 0.7.0, fotos y vídeos: comprimir vídeos comprobando el resultado antes de tocar el original, y repaso rápido de fotos.
3. 0.8.0, control: cortafuegos por app sin VPN, notificaciones por app, comparador de cargadores y tiempo de apertura.
4. Pruebas instrumentadas del módulo `app` (hoy solo tiene pruebas el dominio).
5. Medir en el móvil real si un perfil de arranque propio aporta algo. En el emulador, alternando versiones, no: 1106 ms
   sin él y 1114 ms con él (medianas de 10 arranques). Por eso no se incluye.

Descartado por decisión del usuario: widget de inicio y aviso por temperatura.

Descartado a propósito: «acelerar la RAM», antivirus, porcentajes de «salud» y vaciar cachés a diario. No tienen un
efecto real medible o empeoran el móvil.
