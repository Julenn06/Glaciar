# Próximos pasos

1. Validar en el Xiaomi 17 Ultra lo que cambia cosas: modo frío, quitar autoarranque, perfiles de juego, prueba de
   esfuerzo, comprimir un vídeo 4K y otro HDR, cortar internet, medir un cargador rápido, los
   ajustes ocultos de HyperOS y el lector de huella tras cambiar la resolución. También la fluidez a 120 Hz. La lectura de datos ya está confirmada con la 0.5.0.
2. Pruebas instrumentadas del módulo `app` (hoy solo tiene pruebas el dominio).
3. Medir en el móvil real si un perfil de arranque propio aporta algo. En el emulador, alternando versiones, no: 1106 ms
   sin él y 1114 ms con él (medianas de 10 arranques). Por eso no se incluye.

Descartado por imposible sin root en Android 17: ajustar los tiempos de Doze.

Descartado por decisión del usuario: widget de inicio y aviso por temperatura.

Descartado a propósito: «acelerar la RAM», antivirus, porcentajes de «salud» y vaciar cachés a diario. No tienen un
efecto real medible o empeoran el móvil.
