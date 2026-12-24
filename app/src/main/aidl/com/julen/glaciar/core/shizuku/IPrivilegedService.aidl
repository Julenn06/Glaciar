package com.julen.glaciar.core.shizuku;

import android.os.Bundle;

/**
 * Operaciones tipadas que se ejecutan con la identidad de Shizuku (shell o root). A propósito no existe un método
 * "ejecuta este comando": cada operación se valida dentro del servicio antes de lanzar nada.
 */
interface IPrivilegedService {
    /** Shizuku invoca esta transacción (16777114 en AIDL) para detener el servicio. */
    void destroy() = 16777114;
    Bundle packageOperation(int operation, String packageName, int userId) = 2;
    Bundle systemOperation(int operation) = 3;
    /** Volcado de solo lectura, ya reducido a lo que usa la app. Null si no se pudo leer. */
    String read(int source) = 4;
    /** Valores de las claves permitidas ("tabla/clave"). Una clave ausente en el móvil no aparece en el Bundle. */
    Bundle readSettings(in String[] keys) = 5;
    /** value null = borrar la clave (valor de fábrica). */
    Bundle writeSetting(String table, String name, String value) = 6;
    /**
     * Lo que hay que devolver si la app muere con el modo frío en marcha: frecuencias originales ("tabla/clave") y, si
     * [saver], quitar el ahorro de batería. rates null = ya no hay nada que vigilar. [owner] vive lo que viva la app:
     * así este proceso se entera de que ha muerto aunque Shizuku haya muerto a la vez.
     */
    void guard(in Bundle rates, boolean saver, long session, IBinder owner) = 7;

    /** Devuelve ya lo que vigilaba [guard]. false = no vigilaba nada o algo no ha vuelto a su sitio. */
    boolean giveBack() = 8;

    /** La última sesión que este proceso devolvió por su cuenta. 0 = ninguna. */
    long givenBack() = 9;

    /** Resolución y densidad. Cero = lo de fábrica. Con [trial] vuelve sola a lo anterior si no se confirma a tiempo. */
    Bundle setDisplay(int width, int height, int dpi, boolean trial) = 10;

    /** Termina la prueba: quedarse con ella o volver. false = no había ninguna en marcha o no se ha podido volver. */
    boolean endTrial(boolean keep) = 11;
}
