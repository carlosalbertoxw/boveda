package com.carlosalbertoxw.boveda

import com.carlosalbertoxw.boveda.datos.AlmacenBoveda
import com.carlosalbertoxw.boveda.datos.BaseBoveda
import com.carlosalbertoxw.boveda.datos.Credencial
import com.carlosalbertoxw.boveda.seguridad.Sobre
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Las bovedas que ya existen se tienen que abrir igual que antes. */
class MigracionTest {

    @get:Rule
    val carpeta = TemporaryFolder()

    private val frase = Sobre.aleatorio(32)

    private fun abre() = BaseBoveda.abre(carpeta.root.toPath(), frase.copyOf())

    /** Escrito a mano, tal y como lo dejaba la version anterior. */
    private fun escribeEsquema2() {
        val json = """
            {"esquema":2,"siguienteIdCredencial":9,"siguienteIdHistorial":12,
             "credenciales":[
               {"id":3,"titulo":"Banco","usuario":"carlos","contrasena":"b","sitio":"","notas":"n",
                "creadoEn":1,"actualizadoEn":2},
               {"id":5,"titulo":"Vieja","usuario":"","contrasena":"x","sitio":"","notas":"",
                "creadoEn":1,"actualizadoEn":1,"eliminadoEn":4}],
             "historial":[
               {"id":6,"credencialId":3,"contrasena":"a","creadoEn":1,"actual":false},
               {"id":7,"credencialId":3,"contrasena":"b","creadoEn":2,"actual":true},
               {"id":8,"credencialId":5,"contrasena":"x","creadoEn":1,"actual":true}]}
        """.trimIndent()
        val cerrado = Sobre.cierra(
            frase,
            json.toByteArray(Charsets.UTF_8),
            "boveda-base|1|AES-256-GCM".toByteArray(Charsets.UTF_8)
        )
        carpeta.root.resolve(BaseBoveda.NOMBRE).writeBytes("BVDB".toByteArray(Charsets.US_ASCII) + cerrado)
    }

    @Test
    fun `una boveda de la version 2 conserva todo y estrena bitacora`() = runBlocking {
        escribeEsquema2()
        val base = abre()
        val dao = base.credencialDao()

        assertEquals(
            listOf(
                Credencial(3, "Banco", "carlos", "b", "", "n", 1, 2),
                Credencial(5, "Vieja", "", "x", "", "", 1, 1, eliminadoEn = 4)
            ),
            dao.listaConPapelera()
        )
        assertEquals(3, dao.historialCompleto().size)
        // Las dos entradas constan como cambios: si no, un equipo que se
        // conectara no sabria que existen.
        assertEquals(listOf(3L, 5L), AlmacenBoveda(base).cambiosDesde(0, 100).map { it.credencialId })

        // Y al guardar y reabrir, ya en la version nueva, sigue todo.
        val nueva = dao.inserta(Credencial(titulo = "Nueva", usuario = "", contrasena = "z"))
        base.cierra()
        val otraVez = abre()
        assertEquals(3, otraVez.credencialDao().listaConPapelera().size)
        assertEquals(listOf(3L, 5L, nueva), AlmacenBoveda(otraVez).cambiosDesde(0, 100).map { it.credencialId })
        otraVez.cierra()
    }

    @Test
    fun `una transaccion que falla a la mitad no deja nada`() = runBlocking {
        val base = BaseBoveda.crea(carpeta.root.toPath(), frase.copyOf())
        val almacen = AlmacenBoveda(base)
        val dao = base.credencialDao()
        val id = dao.inserta(Credencial(titulo = "Banco", usuario = "", contrasena = "z"))
        val antes = base.contenido.value

        val fallo = runCatching {
            almacen.enTransaccion {
                dao.mandaAPapelera(id, 1)
                almacen.guardaEstado("clave", "valor")
                assertNotNull(dao.una(id)!!.eliminadoEn)
                // Nadie de fuera ve lo que todavia no se confirma.
                assertEquals(antes, base.contenido.value)
                error("a la mitad")
            }
        }

        assertEquals("a la mitad", fallo.exceptionOrNull()?.message)
        assertEquals(antes, base.contenido.value)
        base.cierra()
        val releida = abre()
        assertEquals(antes, releida.contenido.value)
        releida.cierra()
    }
}
