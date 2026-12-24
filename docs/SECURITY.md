# Seguridad

- El servicio privilegiado solo acepta **códigos de operación** con un nombre de paquete validado; argumentos fijos, sin
  shell, con tiempo límite y salida acotada.
- Ajustes del sistema: lista cerrada de claves que se pueden leer y escribir (`SettingsAllowList`).
- `ProtectedPackages` impide desinstalar, desactivar o cerrar componentes esenciales. Se comprueba en la app y otra vez
  en el servicio.
- Tampoco se toca una app con un papel activo: teclado, accesibilidad, lector de notificaciones, lanzador, teléfono,
  SMS, administrador del dispositivo, fondo de pantalla, autorrelleno, contraseñas, asistente, pago por contacto o VPN
  permanente.
- Un duplicado solo se borra si su original sigue intacto y no está en el mismo lote: nunca se pierden todas las copias.
- Desinstalar y borrar archivos exige confirmación. Solo se preseleccionan instaladores de apps ya instaladas.
- Las actualizaciones solo se instalan si coinciden el hash publicado y la firma de la app instalada.
- Sin telemetría. El tráfico es a `api.github.com`, a la descarga de la release y, solo al pulsar «Medir ahora», a los
  cuatro servidores DNS que se comparan (nombres de webs conocidas, nunca los que visitas).
- La clave de firma vive fuera del repositorio. SHA-256 del certificado:
  `83668f394d4e6ef54cffdcfcbf47eeefafc361f2fd0a953f4ccf3bd1cf199773`

## Borrado de archivos (0.3.0)
- **Fotos:** nunca se borran, van a la papelera de Android. Justo antes de enviar se relee la galería: si la foto que se iba a conservar ya no existe, las demás de su grupo no se envían (`SimilarPhotos.sendable`).
- **Fotos parecidas:** cada una se compara con la que se conserva, no con su vecina; una cadena de parecidos no junta fotos distintas. Las imágenes casi lisas no tienen huella.
- **Duplicados:** lo que ya está en una papelera no cuenta como copia. El original se comprueba antes de cada borrado.
- **Copias de seguridad de chats:** `Databases` y `Backups` de WhatsApp no se ofrecen ni se pueden borrar por ninguna vía, tampoco como resto de una app desinstalada.
- **Restos de apps:** el proceso privilegiado comprueba otra vez que la app no está instalada, para ningún usuario y sin distinguir mayúsculas. Si no puede leer la lista de apps, no borra. No sigue enlaces.
- **Cifras:** solo cuenta como borrado lo que el sistema confirma que ya no está; un error de lectura no equivale a «vacío».
- **FileProvider:** no exportado; abre un único archivo en otra app, con permiso de solo lectura.

## Permisos y red (0.4.0)
- **Permisos:** al proceso privilegiado solo viaja la posición en una lista cerrada (`Sensitive`), nunca el nombre de un permiso. Se quita el grupo entero: si quedara uno, Android podría devolver los demás sin preguntar. Se da por quitado cuando PackageManager lo confirma.
- **Identidad compartida:** permisos y límite de datos van por uid. El proceso privilegiado saca todos los paquetes del uid y rechaza el cambio si alguno está protegido.
- **Papeles:** solo teclado, pantalla de inicio, SMS, teléfono, asistente, autorrelleno y VPN impiden quitar permisos. Accesibilidad, notificaciones y administración no: son los accesos que busca una app maliciosa.
- **DNS** (`DnsSwitch`): todo cambio se anota antes de escribir y se prueba resolviendo nombres de verdad. Si en 10 segundos no funciona, vuelve el valor original. Si la app muere a mitad, lo resuelve en segundos una tarea que arranca a la vez que el cambio, o la siguiente vez que Shizuku esté activo. Un DNS puesto a mano después nunca se pisa.
- **Cliente DoT:** comprueba que el certificado es del servidor pedido; hay prueba con uno ajeno.

## Prueba de esfuerzo y juegos (0.5.0)
- **La prueba para sola** a 45 °C de batería o de carcasa, con calor grave según Android, si se enchufa, al salir de la pantalla o al pasar a segundo plano. No empieza enchufado ni sin poder leer la temperatura. Primero se paran los hilos y después se hace lo demás.
- **Si el móvil se reinicia a mitad**, lo sabe por una marca escrita antes de empezar con el número de arranque, y recomienda no repetirla.
- **Resultado:** solo con los 3 minutos completos. Si el móvil rinde más a mitad que al empezar, se dice que no vale en vez de dar una cifra.
- **Juegos:** al proceso privilegiado viaja la posición en `GameProfile`, nunca números sueltos. Se da por puesto cuando Android dice que ese modo es el activo.

## Modo frío y apps de fábrica (0.6.0)
- **Vuelta atrás garantizada** (`IPrivilegedService.guard` / `giveBack`): el proceso privilegiado guarda los valores originales y los devuelve él si muere la app; vigila directamente su binder, así que se entera aunque Shizuku muera a la vez. Si solo muere Shizuku, la app se lo pide por el binder que sigue vivo y después lo cierra, para que no quede un proceso con permisos de ADB suelto. No da nada por devuelto si no ha podido leerlo.
- **Nota de sesión:** al devolverlo escribe un número en `/data/local/tmp/glaciar-cooling`. Sin ella, la app desharía al abrirse lo que el usuario hubiera elegido después.
- **Se ejecuta lo que se confirma:** los diálogos guardan la lista exacta que enseñan. Si entre medias desaparece la foto que se iba a conservar, las demás de su grupo dejan de estar marcadas y se avisa.
- **Apps de fábrica:** Android 17 solo deja quitarlas a root (`only root can delete system app for a particular user`). Glaciar no busca atajos: ofrece desactivarlas. Solo ofrece quitarlas en Android 16 o anterior, o con Shizuku en modo root.
- **Acciones en grupo:** se comprueba cada app por separado justo antes de actuar; una que falla o está protegida no detiene a las demás y se cuenta como no hecha.
- **Guardar APK:** copia solo los archivos de instalación que Android deja leer a cualquier app, en Descargas/Glaciar. No incluye datos.

## Fotos y vídeos (0.7.0)
- **El original no se toca al comprimir.** La copia se compara con él (duración, tamaño de imagen, audio, HDR y la propia imagen en tres puntos) antes de llegar a la galería. Si algo no cuadra, se descarta y se dice.
- **Quitar originales** es una acción aparte, va a la papelera y solo incluye los que conservan su copia entera; se comprueba al preguntar y otra vez al enviar.
- **Parejas anotadas** (`CopyRecord`): al guardar una copia se apunta qué original es el suyo y cuánto ocupan los dos. Ni el nombre ni la duración lo prueban: WhatsApp numera igual los vídeos de dos cuentas. Si la copia está en la papelera, o cualquiera de los dos ha cambiado, el original no se ofrece.
- **Vídeos con varios idiomas o subtítulos** no se ofrecen: al convertirlos se perderían.
- **Lugar de grabación:** Android lo oculta sin `ACCESS_MEDIA_LOCATION`. Se pide solo al comprimir, se usa solo para copiarlo y, sin él, se avisa de que la copia no lo tendrá.
- **Repaso de fotos:** nada va a la papelera hasta el resumen final. Lo descartado y no enviado vuelve a salir la próxima vez, y también las fotos antiguas que lleguen después de repasar un mes.

## Internet, notificaciones y apertura (0.8.0)
- **Cortar internet** usa la cadena «OEM_DENY_3» del núcleo con `cmd connectivity`. Alcanza a la app en todos los usuarios,
  también a su copia de «apps duales», y la pantalla lo dice. Nunca se corta a una
  app protegida, a una que cumpla un papel ni a otra que comparta identidad con ellas. Se da por hecho cuando el núcleo
  (`dumpsys connectivity trafficcontroller`) lo confirma; si no, se deshace,
  y la nota solo se borra cuando el núcleo confirma que no ha quedado cortada.
- Lo elegido se apunta **antes** de cortar, con el uid. Al reponerlo tras un reinicio, una app reinstalada (otro uid) no se corta;
  una archivada conserva el suyo y su corte.
- Glaciar solo apaga la cadena si la encendió ella y no queda ninguna app instalada en la lista. Lo que haya cortado otra
  herramienta no se toca. Si se desinstala Glaciar, los cortes desaparecen al reiniciar.
- **Tras un reinicio** los cortes se pierden hasta que vuelve Shizuku. Una notificación lo dice y el sistema reintenta ocho veces
  en unas dos horas. Si a Glaciar le falta el permiso de notificaciones o el autoarranque de HyperOS, la pantalla lo avisa y
  ofrece darlo.
- **Silenciar** quita `POST_NOTIFICATIONS` y marca la decisión como del usuario, igual que el interruptor de Android. Los papeles
  imprescindibles (teléfono, mensajes, teclado, inicio) se ven pero no se silencian desde aquí. Lo que silencia Glaciar queda anotado para que siempre se pueda deshacer.
- **Medir la apertura** cierra la app, así que antes se pide confirmación y se excluyen las protegidas y las que cumplen un
  papel. El proceso privilegiado busca él mismo la pantalla de inicio y comprueba que sea de ese paquete.

## Ajustes ocultos y pantalla (0.9.0)
- **Lista cerrada:** cada ajuste nuevo está en `SettingsAllowList` con el formato exacto de sus valores. Los tiempos tienen un
  mínimo: una pulsación larga de 0 ms o una pantalla que se apaga al instante dejarían el móvil inservible.
- **El original se guarda una vez.** Junto a él se apuntan los valores que pone Glaciar, **antes** de escribirlos. Al pasar de una
  opción a otra, o si la app muere a mitad, un valor de Glaciar nunca pasa por ser el del usuario.
- **Deshacer se comprueba leyendo.** El original solo se olvida cuando el sistema confirma que ha vuelto.
- **Resolución y tamaño:** toda prueba se deshace sola a los 20 segundos. La vigila el proceso privilegiado; si muere él, lo hace
  la app; si se reinicia el móvil, se devuelve al volver Shizuku. El proceso privilegiado rechaza tamaños con los que no se
  podría usar el móvil. Si la resolución la ha puesto otra app, no se toca.
- **Ayudas de desarrollador:** solo se apagan siete propiedades `debug.*` de una lista fija.
- **Pantallas del sistema:** se abren con un `Intent` normal, sin privilegios, y solo si son públicas. Abrirlas no cambia nada.

## Interruptores (0.10.0)
- **Misma lista cerrada:** encender y apagar solo pueden escribir los valores del catálogo, el original guardado o borrar la clave.
  Una prueba recorre todos: los dos valores tienen que estar permitidos y ninguna clave puede estar en dos interruptores.
- **Los tiempos de reposo** (`device_idle_constants`) son texto libre en Android. Solo se acepta una lista de `nombre=valor`; si el
  móvil trae algo que luego no se podría devolver, el interruptor no lo toca.
- **Más claves de las que caben en una lectura es un error**, no una lista recortada: lo que faltase parecería que no existe.
- **Las reparaciones** (marcas en pantalla, «no guardar actividades», límite de descarga) no se pueden encender desde Glaciar:
  solo se arreglan y se deshacen.
