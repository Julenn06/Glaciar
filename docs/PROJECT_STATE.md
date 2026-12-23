# Estado del proyecto

**Fase:** versión pública 0.1.1. Funciona de principio a fin en emulador; falta validarla en el móvil real.

## Verificado (emulador Android 17, Shizuku 13.6.0, versión firmada con R8)
- 27 pruebas de dominio y lint sin avisos.
- Puesta a punto, cachés, memoria, archivos y duplicados: contrastados con `pm`, `appops`, `settings` y `ls`.
- Actualizador: de la 0.1.0 publicada a la 0.1.1 desde la propia app, también tras descartar el aviso de Android.
- Un clon limpio del repositorio compila, pasa las pruebas y lint.
- Modo frío: 60 Hz y ahorro de batería, y restauración exacta (incluso `120.00001`) al apagarlo, al reabrir la app y con
  el proceso muerto mediante la tarea de rescate. Baldosa rápida con y sin Shizuku.
- Mantenimiento automático ejecutado por el sistema, con notificación e historial.

## Sin verificar
- Todo lo específico del Xiaomi 17 Ultra: sensores reales, claves de HyperOS y fluidez a 120 Hz.
- VPN permanente, pago por contacto y gestor de contraseñas como papeles activos (autorrelleno sí está probado).

## Decisiones
- Nada se preselecciona para borrar salvo instaladores de apps que ya están instaladas.
- El automático solo vacía cachés por encima de 1 GB: hacerlo a diario es contraproducente.
- Repositorio público: el actualizador consulta las releases sin token.

## Siguiente
Ver [ROADMAP.md](ROADMAP.md).
