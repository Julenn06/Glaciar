# Estado del proyecto

**Fase:** versión pública 0.9.0. Funciona de principio a fin en emulador. En el Xiaomi 17 Ultra está comprobada la
lectura de datos de la 0.5.0, no los cambios que hace la app.

## Verificado (emulador Android 17, Shizuku 13.6.0, versión firmada con R8)
- 136 pruebas de dominio sin fallos y lint sin avisos.
- 0.6.0, 0.7.0, 0.8.0 y 0.9.0 revisadas por un agente independiente: 15, 18, 23 y 18 hallazgos (los de la 0.9.0, en dos
  vueltas; los cambios de la segunda no se han vuelto a revisar, pero tienen prueba). Corregidos todos menos uno, aceptado: si Android no guarda el silencio como decisión del usuario, la app queda silenciada igual y puede volver a pedirlo.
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
- Tamaño y resolución: vuelve sola a los 20 s; también con la app muerta, con el proceso privilegiado muerto y tras reiniciar a
  mitad de la prueba (14 s después de arrancar Shizuku, sin abrir Glaciar).
- Modo frío con el mínimo de pantalla en 120: baja a 60 y vuelve en los cuatro casos (normal, app, Shizuku y ambos muertos).
- Actualización de la 0.8.0 publicada a la 0.9.0 firmada: la base de datos migra y se deshace lo aplicado con la 0.8.0.
- Prueba de esfuerzo completa, cortada, con batería a 45,5 °C y con calor grave simulados. Al salir no quedan hilos.

## Verificado en el Xiaomi 17 Ultra (informe de Compatibilidad de la 0.5.0, Android 17, OS4.0.4.0)
- Instalación, Shizuku y lectura de cachés.
- Los cuatro sensores: batería, carcasa, procesador y gráfica.
- Las tres claves de refresco (`peak_`, `miui_` y `user_refresh_rate`) y todos los ajustes, incluidos los de HyperOS.
- Batería: potencia, ciclos, consumo por app y capacidad (dos lecturas separadas difieren un 1,6 %).
- Segundo plano: listas de apps sin ahorro y con autoarranque (operación 10008 de HyperOS).
- `cmd game` responde. No prueba que HyperOS respete los perfiles.

## Sin verificar
- En el Xiaomi: que el modo frío baje de verdad a 60 Hz y restaure 120, la fluidez a 120 Hz, que quitar el
  autoarranque surta efecto, que los juegos respeten su perfil y la prueba de esfuerzo con calor real.
- Lo nuevo de la 0.9.0 en el Xiaomi: qué pantallas de HyperOS existen y si abren en su sitio, animaciones del inicio, mínimo de
  pantalla a 120, tope de los juegos y si el lector de huella sigue en su lugar al cambiar la resolución.
- Vídeos: 1080p y 4K en HEVC, y HDR. El codificador del emulador solo admite 512×512 en HEVC; la reducción se probó
  con H.264 en una compilación de prueba.
- Cargadores con carga real, y si HyperOS usa la cadena «OEM_DENY_3» para algo suyo.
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
