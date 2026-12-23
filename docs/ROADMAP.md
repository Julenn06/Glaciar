# Próximos pasos

1. Validar en el Xiaomi 17 Ultra (empezar por el informe de Ajustes → Compatibilidad): sensores térmicos, claves de HyperOS (`miui_refresh_rate`, sugerencias, diagnósticos),
   instalación y fluidez a 120 Hz.
2. Pruebas instrumentadas del módulo `app` (hoy solo tiene pruebas el dominio).
3. Medir en el móvil real si un perfil de arranque propio aporta algo. En el emulador, alternando versiones, no: 1106 ms
   sin él y 1114 ms con él (medianas de 10 arranques). Por eso no se incluye.

Descartado a propósito: «acelerar la RAM», antivirus, porcentajes de «salud» y vaciar cachés a diario. No tienen un
efecto real medible o empeoran el móvil.
