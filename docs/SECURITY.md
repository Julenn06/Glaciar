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
- Sin telemetría. El único tráfico es a `api.github.com` y a la descarga de la release.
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
