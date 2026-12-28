package com.carlosalbertoxw.boveda

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.carlosalbertoxw.boveda.datos.AlmacenRoom
import com.carlosalbertoxw.boveda.datos.BovedaDatabase
import com.carlosalbertoxw.boveda.datos.Credencial
import com.carlosalbertoxw.boveda.datos.CredencialDao
import com.carlosalbertoxw.boveda.datos.Respaldo
import com.carlosalbertoxw.boveda.sincronizacion.Canal
import com.carlosalbertoxw.boveda.sincronizacion.Identidad
import com.carlosalbertoxw.boveda.sincronizacion.NoAutorizado
import com.carlosalbertoxw.boveda.sincronizacion.Peticion
import com.carlosalbertoxw.boveda.sincronizacion.Puerta
import com.carlosalbertoxw.boveda.sincronizacion.Respuesta
import com.carlosalbertoxw.boveda.sincronizacion.Servidor
import com.carlosalbertoxw.boveda.sincronizacion.SinConexion
import com.carlosalbertoxw.boveda.sincronizacion.Sincronizacion
import com.carlosalbertoxw.boveda.sincronizacion.VERSION_PROTOCOLO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * La base de Android debajo de la sincronizacion: la bitacora que llenan los
 * disparadores, la importacion y un telefono conectado de principio a fin.
 *
 * El SQLite es el de Robolectric, sin cifrar, porque SQLCipher no carga en la JVM;
 * las tablas, los disparadores y las transacciones son los de verdad. El dialogo
 * por la red, con sus cortes, se prueba en escritorio.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlmacenRoomTest {

    private val abiertas = mutableListOf<() -> Unit>()

    private fun base(): BovedaDatabase {
        val contexto = ApplicationProvider.getApplicationContext<Context>()
        return Room.inMemoryDatabaseBuilder(contexto, BovedaDatabase::class.java)
            .addCallback(BovedaDatabase.BITACORA)
            .build()
            .also { db -> abiertas += { db.close() } }
    }

    @After
    fun termina() = abiertas.asReversed().forEach { it() }

    private fun prueba(bloque: suspend CoroutineScope.() -> Unit) = runBlocking {
        withContext(Dispatchers.Default) { withTimeout(30_000, bloque) }
    }

    private fun credencial(titulo: String, contrasena: String = "melon-42") =
        Credencial(titulo = titulo, usuario = "carlos", contrasena = contrasena)

    private suspend fun CredencialDao.entradas(): Map<Long, Respaldo.Entrada> {
        val historial = historialCompleto().groupBy { it.credencialId }
        return listaConPapelera().associate { c ->
            c.id to Respaldo.Entrada(c, historial[c.id].orEmpty().sortedBy { it.id })
        }
    }

    // --- La bitacora ------------------------------------------------------

    @Test
    fun `cualquier cambio en una entrada o en su historial queda apuntado una vez`() = prueba {
        val db = base()
        val dao = db.credencialDao()
        val almacen = AlmacenRoom(db)
        val uno = dao.inserta(credencial("Uno"))
        val dos = dao.inserta(credencial("Dos"))

        suspend fun quienCambia(accion: suspend () -> Unit): List<Long> {
            val antes = almacen.ultimoCambio()
            accion()
            return almacen.cambiosDesde(antes, 100).map { it.credencialId }
        }

        assertEquals(listOf(uno), quienCambia { dao.actualiza(dao.una(uno)!!.copy(contrasena = "sandia-7")) })
        val vieja = dao.historialDe(uno).first().single { !it.actual }
        assertEquals(listOf(uno), quienCambia { assertTrue(dao.usaDelHistorial(vieja, 9L)) })
        val sobrante = dao.historialDe(uno).first().single { !it.actual }
        assertEquals(listOf(uno), quienCambia { assertEquals(1, dao.borraDelHistorial(sobrante.id)) })
        assertEquals(listOf(dos), quienCambia { dao.mandaAPapelera(dos, 5L) })
        assertEquals(listOf(dos), quienCambia { dao.restaura(dos) })
        assertEquals(emptyList<Long>(), quienCambia { dao.purga(100L) })
        assertEquals(listOf(dos), quienCambia { dao.borraDeVerdad(dos) })
        assertEquals(listOf(uno), quienCambia { dao.vacia() })

        // Lo borrado sigue constando, sin datos: es como se enteran los demas.
        assertEquals(setOf(uno, dos), almacen.cambiosDesde(0, 100).map { it.credencialId }.toSet())
        assertTrue(almacen.exporta(listOf(uno, dos)).all { it.entrada == null })
    }

    // --- Importar ---------------------------------------------------------

    @Test
    fun `lo que exporta una base lo reproduce otra, ids incluidos`() = prueba {
        val origen = base()
        val ids = (1..1_200).map { origen.credencialDao().inserta(credencial("Cuenta $it")) }
        val almacen = AlmacenRoom(origen)
        val destino = base()
        // Lo que ya estaba con esos ids se reemplaza, y lo borrado se borra.
        AlmacenRoom(destino).importa(almacen.exporta(ids.take(3)))
        origen.credencialDao().borraDeVerdad(ids[0])
        origen.credencialDao().mandaAPapelera(ids[1], 5L)

        AlmacenRoom(destino).importa(almacen.exporta(ids))

        assertEquals(origen.credencialDao().entradas(), destino.credencialDao().entradas())
        assertNull(destino.credencialDao().una(ids[0]))
    }

    @Test
    fun `un id del historial que ya es de otra entrada no entra, y no cambia nada`() = prueba {
        val db = base()
        val almacen = AlmacenRoom(db)
        val uno = db.credencialDao().inserta(credencial("Uno"))
        val dos = db.credencialDao().inserta(credencial("Dos"))
        val antes = db.credencialDao().entradas()
        val lote = almacen.exporta(listOf(uno)).map { cambio ->
            val entrada = cambio.entrada!!
            val ajeno = antes.getValue(dos).historial.single().id
            cambio.copy(entrada = entrada.copy(historial = entrada.historial.map { it.copy(id = ajeno) }))
        }

        try {
            almacen.importa(lote)
            fail("Debio rechazarlo")
        } catch (_: IllegalArgumentException) {
            // Lo que tenia que pasar.
        }

        assertEquals(antes, db.credencialDao().entradas())
    }

    // --- Un telefono conectado --------------------------------------------

    /** La principal, contestando en este mismo proceso. */
    private class EnEstaMismaApp : Servidor {
        lateinit var atiende: suspend (Peticion) -> Respuesta

        @Volatile
        var hayRed = true

        override fun abre(identidad: Identidad, atiende: suspend (Peticion) -> Respuesta): Puerta {
            this.atiende = atiende
            return object : Puerta {
                override val puerto = 1
                override fun direcciones() = listOf("127.0.0.1")
                override fun cierra() = Unit
            }
        }

        /** El canal del telefono. La llave la aprende al vincularse, como el de verdad. */
        inner class Cable : Canal {
            private var llave: String? = null

            override suspend fun pide(ruta: String, cuerpo: ByteArray, esperaMillis: Int): ByteArray {
                if (!hayRed) throw SinConexion(pudoLlegar = false)
                val r = atiende(Peticion(ruta, llave, VERSION_PROTOCOLO) { cuerpo })
                if (r.codigo == Respuesta.NO_AUTORIZADO) throw NoAutorizado()
                if (r.codigo != Respuesta.BIEN) throw SinConexion(pudoLlegar = true)
                if (ruta == "/vincula") llave = JSONObject(String(r.cuerpo)).getString("llave")
                return r.cuerpo
            }
        }
    }

    @Test
    fun `un telefono se conecta, manda, recibe y guarda sin conexion`() = prueba {
        val red = EnEstaMismaApp()
        val pc = base()
        val principal = Sincronizacion(AlmacenRoom(pc), "pc", red).also { abiertas += it::cierra }
        principal.activaPrincipal()
        val banco = principal.enTransaccion { pc.credencialDao().inserta(credencial("Banco")) }

        val telefono = base()
        val cable = red.Cable()
        val conectado = Sincronizacion(AlmacenRoom(telefono), "telefono", null, envuelve = { cable })
            .also { abiertas += it::cierra }
        telefono.credencialDao().inserta(credencial("Propia"))
        conectado.conecta(principal.nuevoVinculo().texto)
        // Lo de los dos queda en los dos.
        juntos(pc, telefono)
        assertEquals(2, pc.credencialDao().entradas().size)

        // De aqui para alla.
        conectado.enTransaccion {
            val dao = telefono.credencialDao()
            dao.actualiza(dao.una(banco)!!.copy(contrasena = "papaya-13", actualizadoEn = conectado.ahora()))
            dao.inserta(credencial("Correo"))
        }
        juntos(pc, telefono)
        assertEquals(2, pc.credencialDao().historialDe(banco).first().size)

        // De alla para aca, sin pedirlo.
        principal.enTransaccion { pc.credencialDao().borraDeVerdad(banco) }
        while (telefono.credencialDao().una(banco) != null) delay(20)

        // Y sin red se guarda igual, y al volver cada uno recibe lo del otro.
        red.hayRed = false
        conectado.enTransaccion { telefono.credencialDao().inserta(credencial("Sin red")) }
        principal.enTransaccion { pc.credencialDao().inserta(credencial("Mientras tanto")) }
        assertEquals(3, telefono.credencialDao().entradas().size)
        red.hayRed = true
        juntos(pc, telefono)
        assertEquals(4, pc.credencialDao().entradas().size)
    }

    private suspend fun juntos(una: BovedaDatabase, otra: BovedaDatabase) {
        while (una.credencialDao().entradas() != otra.credencialDao().entradas()) delay(20)
    }
}
