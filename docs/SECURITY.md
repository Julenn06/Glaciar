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
