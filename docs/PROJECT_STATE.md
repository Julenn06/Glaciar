# Estado del proyecto

**Fase:** versión pública 0.10.0. Funciona de principio a fin en emulador. Lo que ya estaba en la 0.9.x está casi todo comprobado
también en el Xiaomi 17 Ultra; los interruptores nuevos de la 0.10.0, no. Falta aclarar qué pasó allí con la prueba de esfuerzo.

## Verificado (emulador Android 17, Shizuku 13.6.0, versión firmada con R8)
- 157 pruebas de dominio sin fallos y lint sin avisos.
- 0.6.0, 0.7.0, 0.8.0 y 0.9.0 revisadas por un agente independiente: 15, 18, 23 y 18 hallazgos (los de la 0.9.0, en dos
  vueltas; los cambios de la segunda no se han vuelto a revisar, pero tienen prueba). Corregidos todos menos uno, aceptado: si Android no guarda el silencio como decisión del usuario, la app queda silenciada igual y puede volver a pedirlo.
- 0.9.2 revisada por un agente independiente: 9 hallazgos y 4 sospechas. Corregidos todos salvo una sospecha, aceptada: el mínimo
  de pantalla se oculta en cualquier MIUI o HyperOS y solo está comprobado en el 17 Ultra. Los arreglos no se han vuelto a revisar.
- 0.10.0 revisada por un agente independiente: 9 hallazgos y 4 sospechas. Corregidos los 9, con pruebas nuevas; los arreglos no se
  han vuelto a revisar.
- Puesta a punto, cachés, memoria, archivos y duplicados: contrastados con `pm`, `appops`, `settings` y `ls`.
- Actualizador: de la 0.1.0 publicada a la 0.1.1 desde la propia app, también tras descartar el aviso de Android.
- Modo frío: 60 Hz y ahorro de batería, y restauración exacta (incluso `120.00001`) al apagarlo, al reabrir la app y con
  el proceso muerto mediante la tarea de rescate. Baldosa rápida con y sin Shizuku. Desde la 0.6.0 también al matar la
  app, al matar Shizuku y al matar los dos a la vez (menos de 5 s); y si después el usuario pone 60 Hz o el ahorro a
  mano, Glaciar no se lo quita al abrirse.
- Apps: desactivar y reactivar varias a la vez, archivar, guardar la APK (idéntica byte a byte) y compilar.
- Mantenimiento automático ejecutado por el sistema, con notificación e historial.
- Segundo plano, permisos, datos por app y perfiles de juego: el cambio coincide con `appops`, `dumpsys package`,
  `cmd netpolicy` y `cmd game`.
- Fotos a la papelera y de vuelta, WhatsApp sin tocar copias, restos de apps con reinstalación a mitad.
- DNS: vuelta atrás en una red que lo bloquea; con la app muerta a mitad (18 s sin abrirla); con la app y Shizuku muertos
  (avisa, y respeta un DNS puesto a mano).
- Comprimir vídeos: fecha, lugar, giro y audio conservados; reducción a 720p; parar, matar la app, batería baja y límite de
  tiempo de Android; vídeos con dos idiomas o subtítulos excluidos; con la copia en la papelera, su original no se envía.
- Repaso de fotos: deslizar, deshacer, seguir otro día, envío a la papelera y foto antigua que llega a un mes ya repasado.
- Cortar internet: Chrome pasa de cargar una web a `ERR_NAME_NOT_RESOLVED` y vuelve al devolvérselo. Tras un reinicio real
  avisa y, al arrancar Shizuku sin abrir Glaciar, lo repone y quita el aviso. Al devolver la última app, la cadena se apaga.
- Notificaciones: recuento contrastado con `dumpsys usagestats`; silenciar Firefox retira su aviso y su permiso.
- Cargadores: medida completa, desenchufado a mitad, guardar y borrar, con la carga simulada del emulador.
- Velocidad de apertura: Firefox, de 1,86 s a 0,93 s tras optimizarlo (medianas de 3 aperturas desde cero).
- Ajustes ocultos: los tres modos, cada cambio contrastado con `settings get`, y «Devolver todo» con los valores exactos de
  antes. Con «Máxima fluidez» la pantalla pasa de 60 a 120 Hz reales. Cambios hechos desde fuera: avisa, repone y, al deshacer,
  vuelve al valor de la persona. Lo mismo con Shizuku caído en medio.
- Interruptores (0.10.0): tocados uno a uno comparando todas las tablas de ajustes antes y después. Cambian la clave prevista en
  torno a un segundo y al repetir el toque vuelve el valor exacto. También varios toques seguidos, un cambio hecho por fuera, Shizuku
  caído, el DNS en una red que lo bloquea y «Devolver todo» con lo aplicado desde la 0.9.2 publicada. Las claves de HyperOS se
  crearon a mano en el emulador: eso prueba que se escriben y se devuelven, no que hagan efecto.
- Tamaño y resolución: vuelve sola a los 20 s; también con la app muerta, con el proceso privilegiado muerto y tras reiniciar a
  mitad de la prueba (14 s después de arrancar Shizuku, sin abrir Glaciar).
- Modo frío con el mínimo de pantalla en 120: baja a 60 y vuelve en los cuatro casos (normal, app, Shizuku y ambos muertos).
- Actualización de la 0.8.0 publicada a la 0.9.0 firmada: la base de datos migra y se deshace lo aplicado con la 0.8.0.
- Prueba de esfuerzo completa, cortada, con batería a 45,5 °C y con calor grave simulados. Al salir no quedan hilos.
- Prueba de esfuerzo de la 0.9.2: no empieza enchufado, para con la batería a 46 °C y si se pierde Shizuku, y avisa tras un
  reinicio real a mitad (no si solo se cerró la app). La parada por carcasa a 45 °C solo tiene prueba automática: el
  emulador no deja falsear el sensor que lee Glaciar.
- Actualización desde la 0.9.0 firmada con el mínimo de 120 Hz puesto: se devuelve solo si están las claves de HyperOS.

## Verificado en el Xiaomi 17 Ultra (24-12-2026, con el móvil conectado, Android 17, OS4.0.4.0)
Con la 0.9.0 y una compilación previa a la 0.9.2, dejando cada cosa como estaba:
- Lectura: los cuatro sensores, batería (salud a dos puntos de la que da Xiaomi), consumo, notificaciones, privacidad, datos, archivos,
  fotos, WhatsApp y restos de apps.
- Modo frío: la pantalla pasa de 120 a 60 Hz en movimiento y las tres claves vuelven a 120 exactas.
- Resolución al 90 %: caduca sola, se confirma y se deshace a 1200 × 2608 a 480 ppp.
- Cortar internet: la app elegida se queda sin conexión y la recupera. HyperOS no usa la cadena «OEM_DENY_3».
- Autoarranque: dar y quitar el permiso coincide con la pantalla de HyperOS (la 0.9.0 y anteriores no lo conseguían).
- Perfil de juego: puesto y devuelto según `cmd game`. No prueba que el juego lo respete.
- Vídeos: 4K en HEVC (76 → 38 MB) y HDR (47 → 17 MB) con resolución, HLG, sonido y duración intactos.
- Velocidad de apertura: 0,10 s la Calculadora; `am start -W` da entre 0,11 y 0,15.
- Cargadores: medida completa de un minuto con un puerto USB de ordenador.
- Pantallas escondidas: abiertas una a una. Quitadas las cuatro que fallaban en HyperOS.
- Fluidez a 120 Hz: 1 fotograma tardío de 1.794 al desplazarse por Apps e Inicio, y ninguno de 540 al cambiar de pestaña.

## Sin verificar
- **Interruptores de HyperOS de la 0.10.0:** qué clave escribir sale del código de Xiaomi; su efecto en el móvil está sin ver.
- **Reposo profundo antes:** Android carga los tiempos, pero el emulador no tiene sensor de movimiento y no entra solo en reposo.
- **Prueba de esfuerzo en el Xiaomi:** se perdió la conexión durante la prueba y el móvil dejó de
  verse como siempre por USB. Falta leer `getprop sys.boot.reason` y `dumpsys dropbox` para saber si se reinició y por qué.
  Desde la 0.9.2 no arranca enchufado, para a 45 °C de carcasa y recuerda si hubo un reinicio después de cortarse.
- **Autoarranque en el Xiaomi, comprobación final:** la orden que lo cambia está probada allí; la lectura app por app que confirma el
  cambio se añadió después y solo está contrastada con capturas del móvil. Si no entendiera la respuesta, diría que ha fallado.
- En el Xiaomi: si el lector de huella sigue en su lugar al cambiar la resolución, los cortes de internet tras reiniciar, el tope
  de los juegos dentro de un juego y el ahorro de batería del modo frío (Android no lo permite cargando).
- Cargadores rápidos: solo se ha medido un puerto USB.
- Autoarranque de la propia Glaciar en HyperOS y corte de una app archivada: el emulador no tiene ninguno de los dos.
- Silenciar y recuperar una app del sistema sin icono, y que Shizuku caiga justo entre cortar y comprobar: solo por lectura.
- Cargador que no cubre el consumo: la regla está probada, pero el emulador no mueve el contador de carga.
- Recuperar una app archivada: el emulador no tiene cuenta de tienda. Se comprueba que la petición sale.
- DNS cifrado contra servidores públicos: la red de pruebas bloquea el puerto 853. El cliente sí está probado contra un
  servidor TLS local, también con un certificado ajeno.
- VPN permanente, pago por contacto y gestor de contraseñas como papeles activos (autorrelleno sí está probado).

## Decisiones
- No se ofrecen «Forzar GPU», «MSAA 4x», «Límite de procesos» ni «No mantener actividades»: no ayudan o empeoran, y se dice.
- Nada se preselecciona para borrar salvo instaladores de apps que ya están instaladas.
- El automático solo vacía cachés por encima de 1 GB: hacerlo a diario es contraproducente.
- Accesibilidad, notificaciones y administración no protegen a una app de que se le quiten permisos.
- Repositorio público: el actualizador consulta las releases sin token.

## Siguiente
Ver [ROADMAP.md](ROADMAP.md).
