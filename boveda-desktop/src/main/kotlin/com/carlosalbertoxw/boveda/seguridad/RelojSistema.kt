package com.carlosalbertoxw.boveda.seguridad

/**
 * Los dos relojes de la JVM para el freno y el cierre automatico.
 *
 *  - El monotonico (`System.nanoTime`) no se mueve aunque el usuario cambie la
 *    fecha del equipo, pero **se reinicia al apagarlo**. En Windows, macOS y
 *    Linux la JVM lo toma del contador de arranque del sistema; la
 *    especificacion ni siquiera promete eso, solo que sea monotonico dentro de
 *    un mismo proceso, y el cruce de relojes del [Freno] lo absorbe igual.
 *    Ademas, en macOS y Linux **no avanza mientras el equipo esta suspendido**:
 *    por eso el cierre automatico mira tambien el reloj de pared (ver
 *    `AplicacionBoveda`).
 *  - El de pared (`currentTimeMillis`) sobrevive al reinicio y a la
 *    suspension, pero atrasar la fecha a mano lo mueve.
 *
 * La interfaz vive en el nucleo ([Reloj]); esto es solo la conexion con el
 * sistema.
 */
object RelojSistema : Reloj {
    override fun monotonico(): Long = System.nanoTime() / 1_000_000L
    override fun pared(): Long = System.currentTimeMillis()
}
