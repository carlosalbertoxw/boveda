package com.carlosalbertoxw.boveda

import com.carlosalbertoxw.boveda.datos.Buscador
import com.carlosalbertoxw.boveda.datos.Credencial
import org.junit.Assert.assertEquals
import org.junit.Test

class BuscadorTest {

    private val buscador = Buscador(
        listOf(
            Credencial(titulo = "Corréo", usuario = "ana", contrasena = "melon-42"),
            Credencial(titulo = "Banco", usuario = "carlos", contrasena = "x", sitio = "banco.mx", notas = "NIP")
        )
    )

    private fun busca(texto: String) = buscador.busca(texto).map { it.titulo }

    @Test
    fun `sin nada escrito salen todas`() = assertEquals(listOf("Corréo", "Banco"), busca("  "))

    @Test
    fun `no distingue acentos ni mayusculas`() {
        assertEquals(listOf("Corréo"), busca("CORREO"))
        assertEquals(listOf("Banco"), busca("bánco"))
    }

    @Test
    fun `busca en titulo, usuario y sitio, y no en lo secreto`() {
        assertEquals(listOf("Corréo"), busca("ana"))
        assertEquals(listOf("Banco"), busca(".mx"))
        assertEquals(emptyList<String>(), busca("melon"))
        assertEquals(emptyList<String>(), busca("nip"))
    }
}
