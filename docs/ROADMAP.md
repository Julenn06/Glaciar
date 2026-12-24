# Próximos pasos

1. Aclarar en el Xiaomi 17 Ultra qué pasó con la prueba de esfuerzo (motivo del último arranque) antes de repetirla. Comprobar
   también el lector de huella tras cambiar la resolución, los cortes de internet tras reiniciar y un cargador rápido.
2. Comprobar en el móvil los interruptores de HyperOS de la 0.10.0 y si el reposo profundo empieza antes de verdad.
3. Pruebas instrumentadas del módulo `app` (hoy solo tiene pruebas el dominio).
4. Medir en el móvil real si un perfil de arranque propio aporta algo. En el emulador, alternando versiones, no: 1106 ms
   sin él y 1114 ms con él (medianas de 10 arranques). Por eso no se incluye.

Descartado por decisión del usuario: widget de inicio y aviso por temperatura.

Descartado a propósito: «acelerar la RAM», antivirus, porcentajes de «salud» y vaciar cachés a diario. No tienen un
efecto real medible o empeoran el móvil.
