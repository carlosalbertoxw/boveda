package com.carlosalbertoxw.boveda

import com.carlosalbertoxw.boveda.datos.Credencial
import com.carlosalbertoxw.boveda.datos.HistorialContrasena
import com.carlosalbertoxw.boveda.datos.Mezcla
import com.carlosalbertoxw.boveda.datos.Respaldo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MezclaTest {

    private val base = entrada(1 to "vieja", 2 to "sandia")

    /** Una entrada con ese historial; la ultima es la que vale. */
    private fun entrada(vararg historial: Pair<Int, String>) = Respaldo.Entrada(
        Credencial(
            id = 7,
            titulo = "Banco",
            usuario = "carlos",
            contrasena = historial.last().second,
            sitio = "banco.mx",
            notas = "nip en la caja",
            creadoEn = 10,
            actualizadoEn = 100
        ),
        historial.map { (id, clave) ->
            HistorialContrasena(id.toLong(), 7, clave, 10, actual = id == historial.last().first)
        }
    )

    private fun Respaldo.Entrada.con(en: Long, cambio: Credencial.() -> Credencial) =
        copy(credencial = credencial.cambio().copy(actualizadoEn = en))

    private fun Respaldo.Entrada.conContrasena(id: Long, clave: String, en: Long) = Respaldo.Entrada(
        credencial.copy(contrasena = clave, actualizadoEn = en),
        historial.map { it.copy(actual = false) } + HistorialContrasena(id, 7, clave, en, actual = true)
    )

    private fun Respaldo.Entrada.borrada(en: Long?) = copy(credencial = credencial.copy(eliminadoEn = en))

    /** En los dos sentidos: da igual quien sea "aqui" mientras no haya empate. */
    private fun mezcla(uno: Respaldo.Entrada?, otro: Respaldo.Entrada?): Respaldo.Entrada? {
        val m = Mezcla.de(base, uno, otro)
        assertEquals(m, Mezcla.de(base, otro, uno))
        m?.let { e ->
            assertEquals(e.credencial.contrasena, e.historial.single { it.actual }.contrasena)
            assertTrue(e.historial.all { it.id > 0 && it.credencialId == 7L })
            assertEquals(e.historial.size, e.historial.distinctBy { it.id }.size)
        }
        return m
    }

    private fun Respaldo.Entrada?.claves() = this!!.historial.map { it.contrasena }.toSet()

    @Test
    fun `lo que cambio un solo lado se queda`() {
        val editada = base.con(200) { copy(notas = "otra") }

        assertEquals(editada, mezcla(editada, base))
        assertNull(mezcla(null, base))
        assertEquals(base, mezcla(base, base))
    }

    @Test
    fun `corregir una nota despues no devuelve la contrasena vieja`() {
        val enLaPc = base.conContrasena(3, "papaya", en = 200)
        val enElTelefono = base.con(300) { copy(notas = "otra nota") }

        val m = mezcla(enElTelefono, enLaPc)!!

        assertEquals("papaya", m.credencial.contrasena)
        assertEquals("otra nota", m.credencial.notas)
        assertEquals(300L, m.credencial.actualizadoEn)
        assertEquals(setOf("vieja", "sandia", "papaya"), m.claves())
    }

    @Test
    fun `si los dos cambian la nota se quedan las dos, la ultima primero`() {
        val m = mezcla(base.con(200) { copy(notas = "una") }, base.con(300) { copy(notas = "otra") })!!

        assertEquals("otra\n\nuna", m.credencial.notas)
    }

    @Test
    fun `una nota que ya incluye a la otra no se repite`() {
        val larga = "nip en la caja\n\nabre a las 9"

        val m = Mezcla.de(
            null,
            base.con(200) { copy(notas = larga) },
            base.con(300) { copy(notas = "abre a las 9") }
        )!!

        assertEquals(larga, m.credencial.notas)
    }

    @Test
    fun `borrar la nota gana si el otro lado no la toco`() {
        val sinNota = base.con(200) { copy(notas = "") }

        assertEquals("", mezcla(sinNota, base.con(300) { copy(sitio = "nuevo.mx") })!!.credencial.notas)
    }

    @Test
    fun `si los dos cambian la contrasena gana la ultima y la otra queda en el historial`() {
        val m = mezcla(base.conContrasena(3, "papaya", 200), base.conContrasena(4, "limon", 300))!!

        assertEquals("limon", m.credencial.contrasena)
        assertEquals(setOf("vieja", "sandia", "papaya", "limon"), m.claves())
    }

    @Test
    fun `la misma contrasena puesta en los dos lados se anota una vez`() {
        val m = Mezcla.de(base, base.conContrasena(3, "papaya", 200), base.conContrasena(4, "papaya", 300))!!

        assertEquals(1, m.historial.count { it.contrasena == "papaya" })
        assertEquals("papaya", m.historial.single { it.actual }.contrasena)
    }

    @Test
    fun `lo que se borro del historial no vuelve`() {
        val sinVieja = base.copy(historial = base.historial.drop(1))

        assertEquals(setOf("sandia", "papaya"), mezcla(sinVieja, base.conContrasena(3, "papaya", 200)).claves())
    }

    @Test
    fun `una contrasena borrada del historial vuelve si el otro lado la puso como actual`() {
        val sinVieja = base.copy(historial = base.historial.drop(1))
        val deVuelta = Respaldo.Entrada(
            base.credencial.copy(contrasena = "vieja", actualizadoEn = 200),
            base.historial.map { it.copy(actual = it.id == 1L) }
        )

        val m = Mezcla.de(base, sinVieja, deVuelta)!!

        assertEquals("vieja", m.credencial.contrasena)
        assertEquals("vieja", m.historial.single { it.actual }.contrasena)
        assertTrue(m.historial.all { it.id > 0 })
    }

    @Test
    fun `papelera contra edicion gana lo ultimo que se hizo`() {
        val editada = base.con(300) { copy(sitio = "nuevo.mx") }

        assertNull(mezcla(editada, base.borrada(200))!!.credencial.eliminadoEn)
        val despues = mezcla(editada, base.borrada(400))!!
        assertEquals(400L, despues.credencial.eliminadoEn)
        assertEquals("nuevo.mx", despues.credencial.sitio)
    }

    @Test
    fun `sacarla de la papelera gana a cualquier otra cosa`() {
        val enPapelera = base.borrada(150)
        val sacada = base
        val conMenos = enPapelera.copy(historial = base.historial.drop(1))

        assertNull(Mezcla.de(enPapelera, sacada, conMenos)!!.credencial.eliminadoEn)
        assertEquals(sacada, Mezcla.de(enPapelera, sacada, null))
        assertEquals(sacada, Mezcla.de(enPapelera, null, sacada))
    }

    @Test
    fun `borrar para siempre no se lleva lo que el otro edito`() {
        val editada = base.con(300) { copy(usuario = "otro") }

        assertEquals(editada, mezcla(editada, null))
        // Mandarla a la papelera, o podar su historial, no es quererla de vuelta.
        assertNull(mezcla(base.borrada(300), null))
        assertNull(mezcla(base.copy(historial = base.historial.drop(1)), null))
        assertNull(mezcla(null, null))
    }

    @Test
    fun `una entrada nueva no necesita base`() {
        val nueva = entrada(9 to "x")

        assertEquals(nueva, Mezcla.de(null, nueva, null))
        assertEquals(nueva, Mezcla.de(null, null, nueva))
        assertNotNull(Mezcla.de(null, nueva, nueva.con(500) { copy(titulo = "Otra") }))
    }
}
