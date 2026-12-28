package com.carlosalbertoxw.boveda.escritorio

import java.net.InetAddress
import java.net.UnknownHostException

/** Como se llama esta computadora, para que en los demas equipos se sepa cual es. */
object NombreDelEquipo {

    fun obten(): String {
        // Windows lo da sin preguntar a la red; en macOS y Linux hay que pedirlo, y
        // un equipo sin red bien configurada puede no saberselo.
        val deWindows = System.getenv("COMPUTERNAME")
        if (!deWindows.isNullOrBlank()) return deWindows
        return try {
            InetAddress.getLocalHost().hostName.substringBefore('.').ifBlank { SIN_NOMBRE }
        } catch (_: UnknownHostException) {
            SIN_NOMBRE
        }
    }

    private const val SIN_NOMBRE = "Computadora"
}
