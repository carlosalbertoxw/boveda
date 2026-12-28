package com.carlosalbertoxw.boveda

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class FallosTest {

    @get:Rule
    val carpeta = TemporaryFolder()

    private lateinit var archivo: File
    private lateinit var fallos: Fallos
    private var ahora = 0L

    @Before
    fun prepara() {
        archivo = File(carpeta.root, Fallos.NOMBRE)
        fallos = Fallos(archivo) { ahora++ }
    }

    @Test
    fun `guarda la operacion y el tipo, y nunca el mensaje`() {
        fallos.anota("sincronizar", IllegalStateException("melon-42", IOException("carlos@ejemplo.mx")))

        assertEquals(listOf(Fallo(0, "sincronizar", "IllegalStateException < IOException")), fallos.lee())
        val texto = archivo.readText()
        assertFalse("melon-42" in texto)
        assertFalse("carlos@ejemplo.mx" in texto)
    }

    @Test
    fun `lo que se repite seguido ocupa un solo renglon`() {
        repeat(3) { fallos.anota("sincronizar", IllegalStateException()) }
        fallos.anota("exportar un respaldo", IOException())

        assertEquals(
            listOf(
                Fallo(2, "sincronizar", "IllegalStateException", veces = 3),
                Fallo(3, "exportar un respaldo", "IOException")
            ),
            fallos.lee()
        )
        assertTrue("exportar" in Fallos.texto(fallos.lee()).lines().first())
        assertTrue(Fallos.texto(fallos.lee()).lines().last().endsWith("(x3)"))
    }

    @Test
    fun `solo se quedan los ultimos`() {
        repeat(80) { fallos.anota("operacion $it", IOException()) }

        assertEquals(50, fallos.lee().size)
        assertEquals("operacion 79", fallos.lee().last().operacion)
    }

    @Test
    fun `borrar los quita, y un archivo estropeado no estorba`() {
        fallos.anota("sincronizar", IOException())
        fallos.borra()
        assertTrue(fallos.lee().isEmpty())

        archivo.writeText("cualquier cosa\n\n1\t2\n")
        assertTrue(fallos.lee().isEmpty())
        fallos.anota("sincronizar", IOException())
        assertEquals(1, fallos.lee().size)
    }

    @Test
    fun `no poder escribir no se convierte en otro fallo`() {
        Fallos(File(carpeta.root, "no existe/fallos.txt")).anota("sincronizar", IOException())
    }
}
