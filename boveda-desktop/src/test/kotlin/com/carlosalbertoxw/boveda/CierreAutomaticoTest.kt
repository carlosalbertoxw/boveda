package com.carlosalbertoxw.boveda

import com.carlosalbertoxw.boveda.seguridad.Reloj
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * El cierre automatico de escritorio, con un reloj falso.
 *
 * El caso que motivo estas pruebas es la suspension: en macOS y Linux el reloj
 * monotonico de la JVM no avanza mientras el equipo duerme, y un portatil que
 * se cerraba con la boveda abierta la seguia teniendo abierta al despertar.
 */
class CierreAutomaticoTest {

    /** Un reloj que se mueve cuando la prueba lo dice. */
    private class RelojFalso(var monotonico: Long = 1_000_000L, var pared: Long = 1_700_000_000_000L) : Reloj {
        override fun monotonico() = monotonico
        override fun pared() = pared

        fun avanza(milisegundos: Long) {
            monotonico += milisegundos
            pared += milisegundos
        }

        /** Dormir el equipo: el de pared sigue, el monotonico se queda quieto. */
        fun suspende(milisegundos: Long) {
            pared += milisegundos
        }
    }

    @get:Rule
    val carpeta = TemporaryFolder()

    private val reloj = RelojFalso()
    private lateinit var aplicacion: AplicacionBoveda

    @Before
    fun arranca() = runBlocking {
        aplicacion = AplicacionBoveda(carpeta.root.toPath(), reloj)
        aplicacion.gestor.crea("correcto caballo bateria grapa".toCharArray())
        aplicacion.gestor.prefs.minutosAutobloqueo = 5
        aplicacion.registraToque()
    }

    @After
    fun termina() {
        runCatching { aplicacion.gestor.bloquea() }
    }

    @Test
    fun `sin tocar nada durante el plazo toca cerrar`() {
        reloj.avanza(4 * 60_000L)
        assertFalse(aplicacion.caducoPorInactividad())

        reloj.avanza(60_000L)
        assertTrue(aplicacion.caducoPorInactividad())
    }

    @Test
    fun `el tiempo suspendido cuenta para el cierre por inactividad`() {
        reloj.suspende(8L * 60 * 60_000L)

        assertTrue(aplicacion.caducoPorInactividad())
    }

    @Test
    fun `volver tras una suspension larga fuera de la app cierra la boveda`() {
        aplicacion.alPerderFoco()
        reloj.suspende(8L * 60 * 60_000L)

        aplicacion.alRecuperarFoco()

        assertFalse(aplicacion.gestor.abierta)
    }

    @Test
    fun `volver antes del plazo no cierra nada`() {
        aplicacion.alPerderFoco()
        reloj.avanza(60_000L)

        aplicacion.alRecuperarFoco()

        assertTrue(aplicacion.gestor.abierta)
    }

    @Test
    fun `atrasar la fecha no alarga el plazo`() {
        // El monotonico sigue corriendo y basta con que uno de los dos diga
        // que ya toca.
        reloj.avanza(5 * 60_000L)
        reloj.pared -= 24L * 60 * 60_000L

        assertTrue(aplicacion.caducoPorInactividad())
    }

    @Test
    fun `suspender o bloquear la sesion cierra la boveda al momento`() {
        aplicacion.alSuspenderOBloquearSesion()

        assertFalse(aplicacion.gestor.abierta)
    }
}
