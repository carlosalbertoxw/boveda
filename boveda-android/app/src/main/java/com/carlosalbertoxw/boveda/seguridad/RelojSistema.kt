package com.carlosalbertoxw.boveda.seguridad

import android.os.SystemClock

/**
 * Los dos relojes de Android para el freno y el cierre automatico.
 *
 *  - El monotonico es `elapsedRealtime`: no se mueve aunque el usuario cambie
 *    la fecha del telefono, cuenta tambien el tiempo en reposo profundo y **se
 *    reinicia a cero al apagar el equipo**. Un vencimiento guardado con el
 *    telefono encendido tres dias se convierte, tras reiniciar, en tres dias de
 *    espera; [Freno.segundosDeEspera] lo detecta y lo corrige.
 *  - El de pared (`currentTimeMillis`) sobrevive al reinicio, pero atrasar la
 *    fecha a mano lo mueve.
 *
 * La interfaz vive en el nucleo ([Reloj]); esto es solo la conexion con el
 * sistema.
 */
object RelojSistema : Reloj {
    override fun monotonico(): Long = SystemClock.elapsedRealtime()
    override fun pared(): Long = System.currentTimeMillis()
}
