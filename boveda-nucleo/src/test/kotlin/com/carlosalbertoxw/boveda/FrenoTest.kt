package com.carlosalbertoxw.boveda

import com.carlosalbertoxw.boveda.seguridad.EstadoFreno
import com.carlosalbertoxw.boveda.seguridad.Freno
import com.carlosalbertoxw.boveda.seguridad.Reautenticacion
import com.carlosalbertoxw.boveda.seguridad.Reloj
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El freno a la fuerza bruta, sin ninguna app alrededor: un estado en memoria y
 * un reloj que se mueve cuando la prueba lo dice.
 *
 * Las dos apps repiten estas propiedades en su CandadoTest, contra sus
 * preferencias de verdad. Aqui se prueban una sola vez donde vive la logica.
 */
class FrenoTest {

    private class EstadoEnMemoria(override var borrarTrasFallos: Int = 0) : EstadoFreno {
        override var fallosSeguidos = 0
        override var esperaMonotonicaHasta = 0L
        override var esperaParedHasta = 0L
        override fun limpiaEspera() {
            esperaMonotonicaHasta = 0L
            esperaParedHasta = 0L
        }
    }

    private class RelojFalso(var monotonico: Long = 1_000_000L, var pared: Long = 1_700_000_000_000L) : Reloj {
        override fun monotonico() = monotonico
        override fun pared() = pared

        fun avanza(milisegundos: Long) {
            monotonico += milisegundos
            pared += milisegundos
        }

        /** Apagar y encender: el monotonico vuelve casi a cero, el de pared sigue. */
        fun reinicia() {
            monotonico = 3_000L
            pared += 60_000L
        }
    }

    private val estado = EstadoEnMemoria()
    private val reloj = RelojFalso()
    private val freno = Freno(estado, reloj)

    private fun fallaVeces(veces: Int): Freno.Fallo {
        var ultimo: Freno.Fallo? = null
        repeat(veces) { ultimo = freno.registraFallo() }
        return ultimo!!
    }

    @Test
    fun `el castigo crece desde el cuarto fallo hasta el maximo`() {
        assertEquals(listOf(0, 0, 0, 15, 30, 60, 120, 240, 300, 300), (1..10).map { Freno.castigo(it) })
    }

    @Test
    fun `los tres primeros fallos no arman espera y el cuarto si`() {
        assertEquals(Freno.Fallo.Castigo(3, 0), fallaVeces(3))
        assertEquals(0, freno.segundosDeEspera())

        assertEquals(Freno.Fallo.Castigo(4, 15), freno.registraFallo())
        assertEquals(15, freno.segundosDeEspera())

        reloj.avanza(15_000)
        assertEquals(0, freno.segundosDeEspera())
    }

    @Test
    fun `adelantar la fecha no saltea la espera`() {
        fallaVeces(4)
        reloj.pared += 10L * 60 * 1000
        assertTrue(freno.segundosDeEspera() > 0)
    }

    @Test
    fun `atrasar la fecha no alarga la espera mas alla del maximo`() {
        fallaVeces(4)
        reloj.pared -= 30L * 24 * 60 * 60 * 1000
        assertTrue(freno.segundosDeEspera() <= Freno.CASTIGO_MAXIMO)
    }

    @Test
    fun `reiniciar a mitad de la espera la vuelve a empezar entera`() {
        reloj.monotonico = 3L * 24 * 60 * 60 * 1000
        fallaVeces(4)

        reloj.reinicia()
        // Tambien si ademas se toca la fecha: tras un reinicio no cuenta.
        reloj.pared += 24L * 60 * 60 * 1000

        assertEquals(15, freno.segundosDeEspera())
        reloj.avanza(15_000)
        assertEquals(0, freno.segundosDeEspera())
    }

    @Test
    fun `una espera ya cumplida no revive al reiniciar`() {
        reloj.monotonico = 3L * 24 * 60 * 60 * 1000
        fallaVeces(4)
        reloj.avanza(16_000)
        assertEquals(0, freno.segundosDeEspera())

        reloj.reinicia()
        assertEquals(0, freno.segundosDeEspera())
    }

    @Test
    fun `al llegar al limite configurado toca borrar`() {
        estado.borrarTrasFallos = 5
        assertTrue(fallaVeces(4) is Freno.Fallo.Castigo)
        assertEquals(Freno.Fallo.Borrar, freno.registraFallo())
    }

    @Test
    fun `un acierto deja el contador y la espera a cero`() {
        fallaVeces(5)
        freno.registraAcierto()

        assertEquals(0, estado.fallosSeguidos)
        assertEquals(0, freno.segundosDeEspera())
    }

    @Test
    fun `tres fallos seguidos al reautenticar piden cerrar la boveda`() {
        val reautenticacion = Reautenticacion()

        assertFalse(reautenticacion.anota(correcta = false))
        assertFalse(reautenticacion.anota(correcta = false))
        assertTrue(reautenticacion.anota(correcta = false))
        // Tras pedir el cierre vuelve a empezar: la siguiente sesion parte de cero.
        assertFalse(reautenticacion.anota(correcta = false))
    }

    @Test
    fun `un acierto al reautenticar reinicia la cuenta`() {
        val reautenticacion = Reautenticacion()

        reautenticacion.anota(correcta = false)
        reautenticacion.anota(correcta = false)
        assertFalse(reautenticacion.anota(correcta = true))

        assertFalse(reautenticacion.anota(correcta = false))
        assertFalse(reautenticacion.anota(correcta = false))
        assertTrue(reautenticacion.anota(correcta = false))
    }
}
