package com.carlosalbertoxw.boveda

import com.carlosalbertoxw.boveda.seguridad.Ausencia
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cuanto aguanta abierta la boveda con la app fuera de la vista. */
class AusenciaTest {

    private var ahora = 1_000L
    private var plazo = 60_000L
    private var cierres = 0

    private fun CoroutineScope.ausencia() = Ausencia(this, { ahora }, { plazo }) { cierres++ }

    @Test
    fun `se cierra sola al cumplirse el plazo, sin que nadie vuelva`() = runBlocking {
        plazo = 50
        ausencia().empieza()
        assertEquals(0, cierres)

        delay(300)
        assertEquals(1, cierres)
    }

    @Test
    fun `volver a tiempo la deja abierta y apaga el temporizador`() = runBlocking {
        plazo = 100
        val ausencia = ausencia()
        ausencia.empieza()
        ahora += 50
        ausencia.termina()

        delay(300)
        assertEquals(0, cierres)
    }

    @Test
    fun `si el temporizador no corrio, se cierra al volver`() = runBlocking {
        val ausencia = ausencia()
        ausencia.empieza()
        ahora += plazo
        ausencia.termina()

        assertEquals(1, cierres)
    }

    @Test
    fun `con plazo cero se cierra en cuanto se sale`() = runBlocking {
        plazo = 0
        ausencia().empieza()

        assertEquals(1, cierres)
    }

    @Test
    fun `una salida permitida no cuenta hasta que se acaba el permiso`() = runBlocking {
        plazo = 0
        val ausencia = ausencia()
        ausencia.permite(180_000)
        assertTrue(ausencia.permitida)
        ausencia.empieza()
        ahora += 179_000
        ausencia.termina()
        assertEquals(0, cierres)
        assertFalse(ausencia.permitida)

        // Y quien no vuelve a tiempo se la encuentra cerrada.
        ausencia.permite(180_000)
        ausencia.empieza()
        ahora += 181_000
        ausencia.termina()
        assertEquals(1, cierres)
    }
}
