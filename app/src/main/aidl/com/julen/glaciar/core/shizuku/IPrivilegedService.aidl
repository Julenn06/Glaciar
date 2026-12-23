package com.julen.glaciar.core.shizuku;

import android.os.Bundle;

/**
 * Operaciones tipadas que se ejecutan con la identidad de Shizuku (shell o root). A propósito no existe un método
 * "ejecuta este comando": cada operación se valida dentro del servicio antes de lanzar nada.
 */
interface IPrivilegedService {
    /** Shizuku invoca esta transacción (16777114 en AIDL) para detener el servicio. */
    void destroy() = 16777114;
    int getUid() = 1;
    Bundle packageOperation(int operation, String packageName, int userId) = 2;
    Bundle systemOperation(int operation) = 3;
    /** Volcado de solo lectura, ya reducido a lo que usa la app. Null si no se pudo leer. */
    String read(int source) = 4;
    /** Valores de las claves permitidas ("tabla/clave"). Una clave ausente en el móvil no aparece en el Bundle. */
    Bundle readSettings(in String[] keys) = 5;
    /** value null = borrar la clave (valor de fábrica). */
    Bundle writeSetting(String table, String name, String value) = 6;
}
