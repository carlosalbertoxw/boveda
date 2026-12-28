package com.carlosalbertoxw.boveda

import com.carlosalbertoxw.boveda.datos.AlmacenBoveda
import com.carlosalbertoxw.boveda.datos.BaseBoveda
import com.carlosalbertoxw.boveda.datos.Credencial
import com.carlosalbertoxw.boveda.datos.CredencialDao
import com.carlosalbertoxw.boveda.datos.Respaldo
import com.carlosalbertoxw.boveda.escritorio.ServidorHttps
import com.carlosalbertoxw.boveda.seguridad.Sobre
import com.carlosalbertoxw.boveda.sincronizacion.Cambio
import com.carlosalbertoxw.boveda.sincronizacion.Canal
import com.carlosalbertoxw.boveda.sincronizacion.CodigoDeVinculo
import com.carlosalbertoxw.boveda.sincronizacion.Enlace
import com.carlosalbertoxw.boveda.sincronizacion.FalloDeSincronizacion
import com.carlosalbertoxw.boveda.sincronizacion.Modo
import com.carlosalbertoxw.boveda.sincronizacion.Motivo
import com.carlosalbertoxw.boveda.sincronizacion.SinConexion
import com.carlosalbertoxw.boveda.sincronizacion.Sincronizacion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

/**
 * Dos bovedas de verdad, con su archivo cifrado cada una, hablando por HTTPS en
 * esta misma computadora. Lo unico fingido es el cable, que se corta cuando la
 * prueba quiere.
 */
class SincronizacionTest {

    @get:Rule
    val carpeta = TemporaryFolder()

    private val casa: InetAddress = InetAddress.getLoopbackAddress()
    private val abiertos = mutableListOf<Equipo>()

    enum class Corte {
        /** No hay red: ni se intenta. */
        TOTAL,

        /** Se manda, y no llega. Quien lo mando no lo sabe. */
        DE_IDA,

        /** Llega y se hace, y la respuesta se pierde. */
        DE_VUELTA,

        /** No es la red: algo se rompe en este equipo. */
        POR_DENTRO
    }

    private class Cable {
        @Volatile
        var corte: Corte? = null

        /** Solo se corta lo que va a esta ruta, o todo si es null. */
        @Volatile
        var ruta: String? = null

        /** Lo que se quedo por el camino, por si la prueba lo entrega tarde. */
        @Volatile
        var perdido: (suspend () -> ByteArray)? = null

        fun envuelve(canal: Canal) = object : Canal {
            override suspend fun pide(ruta: String, cuerpo: ByteArray, esperaMillis: Int): ByteArray {
                val toca = this@Cable.ruta.let { it == null || it == ruta }
                return when (corte.takeIf { toca }) {
                    null -> canal.pide(ruta, cuerpo, esperaMillis)
                    Corte.TOTAL -> throw SinConexion(pudoLlegar = false)
                    Corte.POR_DENTRO -> error("roto")
                    Corte.DE_IDA -> {
                        perdido = { canal.pide(ruta, cuerpo, esperaMillis) }
                        throw SinConexion(pudoLlegar = true)
                    }
                    Corte.DE_VUELTA -> {
                        canal.pide(ruta, cuerpo, esperaMillis)
                        throw SinConexion(pudoLlegar = true)
                    }
                }
            }
        }
    }

    private inner class Equipo(val nombre: String) {
        val cable = Cable()
        val frase: ByteArray = Sobre.aleatorio(32)
        val directorio = carpeta.newFolder(nombre).toPath()
        val adelanto = AtomicLong()
        val anotados = CopyOnWriteArrayList<Pair<String, Throwable>>()
        private val servidor = ServidorHttps(casa)
        lateinit var base: BaseBoveda
        lateinit var sincronizacion: Sincronizacion
        val dao: CredencialDao get() = base.credencialDao()

        init {
            abre()
            abiertos += this
        }

        fun abre() {
            val abreOCrea = if (BaseBoveda.existe(directorio)) BaseBoveda::abre else BaseBoveda::crea
            base = abreOCrea(directorio, frase.copyOf())
            sincronizacion = Sincronizacion(
                almacen = AlmacenBoveda(base),
                nombreDelEquipo = nombre,
                servidor = servidor,
                reloj = { System.currentTimeMillis() + adelanto.get() },
                envuelve = cable::envuelve,
                anota = { operacion, error -> anotados += operacion to error }
            ).also { it.arranca() }
        }

        /** Lo que hace el candado. */
        fun bloquea() {
            sincronizacion.cierra()
            base.cierra()
        }

        suspend fun agrega(titulo: String, contrasena: String = "melon-42"): Long = sincronizacion.enTransaccion {
            dao.inserta(Credencial(titulo = titulo, usuario = "carlos", contrasena = contrasena))
        }

        suspend fun cambia(id: Long, contrasena: String) = sincronizacion.enTransaccion {
            dao.actualiza(dao.una(id)!!.copy(contrasena = contrasena, actualizadoEn = sincronizacion.ahora()))
        }

        suspend fun edita(id: Long, cambio: Credencial.() -> Credencial) = sincronizacion.enTransaccion {
            dao.actualiza(dao.una(id)!!.cambio().copy(actualizadoEn = sincronizacion.ahora()))
        }

        suspend fun apapelera(id: Long) =
            sincronizacion.enTransaccion { dao.mandaAPapelera(id, sincronizacion.ahora()) }

        suspend fun borra(id: Long) = sincronizacion.enTransaccion { dao.borraDeVerdad(id) }

        suspend fun claves(id: Long) = dao.historialDe(id).first().map { it.contrasena }.toSet()

        fun separa() {
            cable.ruta = null
            cable.corte = Corte.TOTAL
        }

        /** Vuelve la red, y no sigue hasta haber mandado y traido todo. */
        suspend fun reune() {
            cable.corte = null
            alDia()
        }

        /** Hasta que la principal tenga todo lo de aqui. Se mira la base, que no va con retraso. */
        suspend fun alDia() = withTimeout(ESPERA) {
            base.contenido.first { "pendientes" !in it.estado && "operacion_en_vuelo" !in it.estado }
            sincronizacion.estado.first { it.enlace == Enlace.AL_DIA && it.pendientes == 0 }
        }

        suspend fun titulos() = dao.listaConPapelera().map { it.titulo }

        /** Todo lo que se comparte, ids incluidos, sin importar el orden en que se guardo. */
        suspend fun entradas(): Map<Long, Respaldo.Entrada> {
            val historial = dao.historialCompleto().groupBy { it.credencialId }
            return dao.listaConPapelera().associate { c ->
                c.id to Respaldo.Entrada(c, historial[c.id].orEmpty().sortedBy { it.id })
            }
        }

        suspend fun espera(enlace: Enlace) =
            withTimeout(ESPERA) { sincronizacion.estado.first { it.enlace == enlace } }
    }

    /** Recien abierta tarda un instante en saber su puerto, y el codigo para vincularse lo lleva. */
    private suspend fun Equipo.esperaAAtender() =
        withTimeout(ESPERA) { sincronizacion.estado.first { it.puerto != null } }

    private suspend fun principal(): Equipo = Equipo("principal").also { it.sincronizacion.activaPrincipal() }

    private suspend fun Equipo.conectaCon(principal: Equipo) =
        sincronizacion.conecta(principal.sincronizacion.nuevoVinculo().texto)

    private suspend fun mismoContenido(vararg equipos: Equipo) = withTimeout(ESPERA) {
        val primera = equipos.first()
        equipos.drop(1).forEach { otro ->
            otro.base.contenido.first { otro.entradas() == primera.entradas() }
        }
    }

    private suspend fun falla(motivo: Motivo, bloque: suspend () -> Unit) {
        try {
            bloque()
        } catch (fallo: FalloDeSincronizacion) {
            assertEquals(motivo, fallo.motivo)
            return
        }
        fail("Debio fallar con $motivo")
    }

    private fun prueba(bloque: suspend () -> Unit) = runBlocking {
        withContext(Dispatchers.Default) { withTimeout(60_000) { bloque() } }
    }

    @After
    fun termina() = abiertos.forEach { it.bloquea() }

    // --- Ida y vuelta -----------------------------------------------------

    @Test
    fun `un equipo se conecta, copia todo y los cambios van y vienen`() = prueba {
        val pc = principal()
        val banco = pc.agrega("Banco")
        pc.cambia(banco, "sandia-77")
        pc.sincronizacion.enTransaccion { pc.dao.mandaAPapelera(pc.agregaDentro("Vieja"), 5L) }
        val telefono = Equipo("telefono")

        telefono.conectaCon(pc)
        assertEquals(pc.entradas(), telefono.entradas())
        assertEquals("principal", telefono.sincronizacion.estado.value.principal)

        // De alla para aca, sin que nadie pida nada.
        pc.cambia(banco, "papaya-13")
        mismoContenido(pc, telefono)

        // Y de aca para alla, sin pedirlo tampoco.
        val correo = telefono.agrega("Correo")
        mismoContenido(telefono, pc)
        telefono.cambia(correo, "guayaba-8")
        telefono.cambia(banco, "limon-21")
        mismoContenido(telefono, pc)
        assertEquals(4, pc.dao.historialDe(banco).first().size)
    }

    private suspend fun Equipo.agregaDentro(titulo: String) =
        dao.inserta(Credencial(titulo = titulo, usuario = "", contrasena = "x"))

    @Test
    fun `borrar para siempre llega a todos, tambien a quien no estaba`() = prueba {
        val pc = principal()
        val ids = (1..5).map { pc.agrega("Cuenta $it") }
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        val tableta = Equipo("tableta").also { it.conectaCon(pc) }
        tableta.bloquea()

        telefono.sincronizacion.enTransaccion { telefono.dao.borraDeVerdad(ids[1]) }
        pc.sincronizacion.enTransaccion {
            pc.dao.mandaAPapelera(ids[2], 1L)
            pc.dao.purga(2L)
        }
        tableta.abre()

        mismoContenido(pc, telefono, tableta)
        assertEquals(listOf("Cuenta 1", "Cuenta 4", "Cuenta 5"), tableta.titulos())
    }

    @Test
    fun `una fila del historial puede cambiar de entrada sin atorar a nadie`() = prueba {
        val pc = principal()
        val uno = pc.agrega("Uno", "a")
        pc.cambia(uno, "b")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        val ultima = pc.dao.historialCompleto().maxOf { it.id }

        // El mismo id del historial, primero libre y luego en otra entrada.
        val almacen = AlmacenBoveda(pc.base)
        pc.sincronizacion.enTransaccion {
            val lote = almacen.exporta(listOf(uno))
            val entrada = lote.single().entrada!!
            val vieja = entrada.historial.first { !it.actual }
            val actual = entrada.historial.first { it.actual }
            almacen.importa(
                listOf(
                    lote.single().copy(entrada = entrada.copy(historial = listOf(actual.copy(id = ultima + 1)))),
                    Cambio(
                        uno + 1,
                        Respaldo.Entrada(
                            entrada.credencial.copy(id = uno + 1, titulo = "Dos"),
                            listOf(vieja.copy(credencialId = uno + 1, contrasena = "b", actual = true))
                        )
                    )
                )
            )
        }

        mismoContenido(pc, telefono)
    }

    @Test
    fun `importar un respaldo entero desde un equipo conectado`() = prueba {
        val pc = principal()
        pc.agrega("Se va")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        val muchas = (1..2_500).map {
            Respaldo.normaliza(Credencial(titulo = "Cuenta $it", usuario = "u", contrasena = "c$it"), emptyList())
        }

        telefono.sincronizacion.enTransaccion { telefono.dao.reemplazaTodo(muchas) }

        telefono.alDia()
        assertEquals(2_500, pc.dao.listaCompleta().size)
        // Mas de una pagina: la primera copia tambien las trae todas.
        val tableta = Equipo("tableta").also { it.conectaCon(pc) }
        assertEquals(pc.entradas(), tableta.entradas())
    }

    // --- Quien manda ------------------------------------------------------

    @Test
    fun `tres equipos guardando a la vez no pierden ni repiten nada`() = prueba {
        val pc = principal()
        val compartida = pc.agrega("Compartida", "c0")
        val telefonos = (1..2).map { Equipo("telefono$it").also { t -> t.conectaCon(pc) } }
        val todos = telefonos + pc

        withContext(Dispatchers.IO) {
            todos.mapIndexed { i, equipo ->
                async {
                    repeat(6) { n ->
                        equipo.agrega("De $i, $n")
                        equipo.cambia(compartida, "c-$i-$n")
                    }
                }
            }.awaitAll()
        }

        mismoContenido(pc, *telefonos.toTypedArray())
        assertEquals(1 + 18, pc.titulos().toSet().size)
        assertEquals(1 + 18, pc.titulos().size)
        // Ninguna contrasena se piso: cada una quedo en el historial.
        val historial = pc.dao.historialDe(compartida).first()
        assertEquals(1 + 18, historial.map { it.contrasena }.toSet().size)
        assertEquals(1, historial.count { it.actual })
    }

    @Test
    fun `los equipos se fechan con el reloj de la principal`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono")
        telefono.adelanto.set(90L * 24 * 60 * 60 * 1_000)
        telefono.conectaCon(pc)
        telefono.espera(Enlace.AL_DIA)

        val desvio = telefono.sincronizacion.ahora() - System.currentTimeMillis()

        assertTrue("Se desvia $desvio ms", desvio in -5_000..5_000)
    }

    // --- Cada uno por su lado ---------------------------------------------

    @Test
    fun `sin la principal se guarda igual, y al volver se junta todo`() = prueba {
        val pc = principal()
        val banco = pc.agrega("Banco", "sandia")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.espera(Enlace.AL_DIA)
        telefono.separa()

        val correo = telefono.agrega("Correo", "k1")
        telefono.cambia(correo, "k2")
        telefono.edita(banco) { copy(notas = "nip en la caja") }
        pc.cambia(banco, "papaya")
        pc.agrega("Luz")
        telefono.espera(Enlace.SIN_CONEXION)
        withTimeout(ESPERA) { telefono.sincronizacion.estado.first { it.pendientes == 2 } }
        assertFalse(telefono.sincronizacion.estado.value.necesitaAyuda)
        assertEquals(listOf("Banco", "Correo"), telefono.titulos())

        telefono.reune()

        mismoContenido(pc, telefono)
        assertEquals(listOf("Banco", "Correo", "Luz"), pc.titulos())
        // La nota de uno y la contrasena del otro: ninguna tapo a la otra.
        assertEquals("papaya", pc.dao.una(banco)!!.contrasena)
        assertEquals("nip en la caja", pc.dao.una(banco)!!.notas)
        assertEquals(setOf("k1", "k2"), pc.claves(correo))
    }

    @Test
    fun `lo guardado sin conexion sobrevive a cerrar la boveda`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.separa()
        telefono.bloquea()
        telefono.abre()
        // Nada mas abrir, antes de que le de tiempo a nada.
        telefono.agrega("Correo")
        telefono.bloquea()
        telefono.abre()

        telefono.reune()

        assertEquals(listOf("Correo"), pc.titulos())
        mismoContenido(pc, telefono)
    }

    @Test
    fun `la misma contrasena cambiada en los dos lados deja la ultima y guarda la otra`() = prueba {
        val pc = principal()
        val banco = pc.agrega("Banco", "sandia")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.espera(Enlace.AL_DIA)
        telefono.separa()

        pc.cambia(banco, "papaya")
        delay(5)
        telefono.cambia(banco, "limon")
        telefono.reune()

        assertEquals("limon", pc.dao.una(banco)!!.contrasena)
        assertEquals(setOf("sandia", "papaya", "limon"), pc.claves(banco))
        mismoContenido(pc, telefono)
    }

    @Test
    fun `borrar en un lado y editar en el otro`() = prueba {
        val pc = principal()
        val a = pc.agrega("A")
        val b = pc.agrega("B")
        val c = pc.agrega("C")
        val d = pc.agrega("D")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.espera(Enlace.AL_DIA)
        telefono.separa()

        pc.borra(a)
        telefono.cambia(a, "nueva-a")
        telefono.borra(b)
        pc.cambia(b, "nueva-b")
        pc.apapelera(c)
        delay(5)
        telefono.cambia(c, "nueva-c")
        telefono.borra(d)
        pc.apapelera(d)
        telefono.reune()

        mismoContenido(pc, telefono)
        assertEquals("nueva-a", pc.dao.una(a)!!.contrasena)
        assertEquals("nueva-b", pc.dao.una(b)!!.contrasena)
        assertNull(pc.dao.una(c)!!.eliminadoEn)
        assertNull(pc.dao.una(d))
    }

    @Test
    fun `dos equipos separados crean entradas sin estorbarse`() = prueba {
        val pc = principal()
        val telefonos = (1..2).map { Equipo("telefono$it").also { t -> t.conectaCon(pc) } }
        telefonos.forEach { it.separa() }

        telefonos.forEach { t -> repeat(5) { t.agrega("${t.nombre} $it") } }
        repeat(5) { pc.agrega("pc $it") }
        telefonos.forEach { it.reune() }

        mismoContenido(pc, *telefonos.toTypedArray())
        assertEquals(15, pc.titulos().toSet().size)
    }

    @Test
    fun `deshacer un cambio antes de mandarlo no manda nada`() = prueba {
        val pc = principal()
        val banco = pc.agrega("Banco")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.alDia()
        telefono.separa()

        telefono.sincronizacion.enTransaccion { telefono.dao.mandaAPapelera(banco, 5L) }
        telefono.borra(telefono.agrega("Efimera"))
        withTimeout(ESPERA) { telefono.sincronizacion.estado.first { it.pendientes == 1 } }
        telefono.sincronizacion.enTransaccion { telefono.dao.restaura(banco) }

        withTimeout(ESPERA) { telefono.sincronizacion.estado.first { it.pendientes == 0 } }
    }

    @Test
    fun `lo guardado lejos se fecha con el ultimo reloj que se supo`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono")
        telefono.adelanto.set(90L * 24 * 60 * 60 * 1_000)
        telefono.conectaCon(pc)
        telefono.espera(Enlace.AL_DIA)
        telefono.separa()
        telefono.bloquea()
        telefono.abre()
        telefono.espera(Enlace.SIN_CONEXION)

        val desvio = telefono.sincronizacion.ahora() - System.currentTimeMillis()

        assertTrue("Se desvia $desvio ms", desvio in -5_000..5_000)
    }

    private suspend fun Equipo.hazAlgo(azar: Random, clave: String, puestas: Map<Long, MutableSet<String>>) {
        val fija = puestas.keys.random(azar)
        val otra = dao.listaConPapelera().filter { it.id !in puestas }.randomOrNull(azar)
        when (azar.nextInt(7)) {
            0, 1 -> agrega("Nueva $clave")
            2, 3 -> {
                cambia(fija, clave)
                puestas.getValue(fija) += clave
            }
            4 -> edita(fija) { copy(notas = clave) }
            5 -> otra?.let { apapelera(it.id) }
            else -> otra?.let { borra(it.id) }
        }
    }

    private fun Cable.cambiaDeSuerte(azar: Random) {
        ruta = if (azar.nextBoolean()) "/opera" else null
        corte = (Corte.entries + null).random(azar)
    }

    /**
     * Tres equipos haciendo de todo al azar, con la red yendo y viniendo. Al final los
     * tres tienen que tener lo mismo, y ninguna contrasena puede haberse perdido
     * mientras alguien no borrara su entrada.
     */
    @Test
    fun `haga lo que haga cada uno, al final todos tienen lo mismo`() = prueba {
        for (semilla in 1..6) {
            val azar = Random(semilla)
            val pc = Equipo("pc-$semilla").also { it.sincronizacion.activaPrincipal() }
            val fijas = (1..4).map { pc.agrega("Fija $it", "f$it") }
            val moviles = (1..2).map { Equipo("movil-$semilla-$it").also { m -> m.conectaCon(pc) } }
            val puestas = fijas.associateWith { mutableSetOf<String>() }

            repeat(60) { paso ->
                val quien = (moviles + pc).random(azar)
                if (azar.nextInt(10) < 7) {
                    quien.hazAlgo(azar, "c$paso", puestas)
                } else {
                    moviles.random(azar).cable.cambiaDeSuerte(azar)
                }
                if (azar.nextInt(4) == 0) delay(azar.nextLong(30))
            }
            moviles.forEach { it.reune() }

            mismoContenido(pc, *moviles.toTypedArray())
            puestas.forEach { (id, claves) ->
                assertTrue("Semilla $semilla: falta alguna", pc.claves(id).containsAll(claves))
                val actual = pc.dao.historialDe(id).first().single { it.actual }
                assertEquals(pc.dao.una(id)!!.contrasena, actual.contrasena)
            }
            // Los puertos son diez: se le deja el suyo a la siguiente.
            (moviles + pc).forEach { it.bloquea() }
        }
    }

    // --- Cortes a medio mandar --------------------------------------------

    @Test
    fun `si se pierde la respuesta no se guarda dos veces, ni aunque se siga cambiando`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.alDia()
        telefono.cable.ruta = "/opera"
        telefono.cable.corte = Corte.DE_VUELTA

        val banco = telefono.agrega("Banco")
        withTimeout(ESPERA) { pc.base.contenido.first { it.credenciales.isNotEmpty() } }
        telefono.espera(Enlace.SIN_CONEXION)
        // Lo deja como estaba antes de cambiarlo otra vez: manda lo ultimo de aqui.
        telefono.edita(banco) { copy(titulo = "Banco 2") }
        telefono.reune()

        assertEquals(listOf("Banco 2"), pc.titulos())
        mismoContenido(pc, telefono)
        assertEquals(1, pc.dao.historialDe(banco).first().size)
    }

    @Test
    fun `volver atras un cambio que ya habia llegado sin saberlo tambien llega`() = prueba {
        val pc = principal()
        val banco = pc.agrega("Banco")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.alDia()
        telefono.cable.ruta = "/opera"
        telefono.cable.corte = Corte.DE_VUELTA

        telefono.edita(banco) { copy(titulo = "Otro") }
        withTimeout(ESPERA) { pc.base.contenido.first { c -> c.credenciales.single().titulo == "Otro" } }
        telefono.espera(Enlace.SIN_CONEXION)
        telefono.edita(banco) { copy(titulo = "Banco") }
        telefono.reune()

        assertEquals(listOf("Banco"), pc.titulos())
    }

    @Test
    fun `lo que llega tarde ya no entra`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.alDia()
        telefono.cable.ruta = "/opera"
        telefono.cable.corte = Corte.DE_IDA

        val banco = telefono.agrega("Banco")
        telefono.espera(Enlace.SIN_CONEXION)
        val perdido = telefono.cable.perdido!!
        telefono.reune()
        telefono.borra(banco)
        telefono.alDia()
        perdido()

        assertEquals(emptyList<String>(), pc.titulos())
    }

    @Test
    fun `si la app se cierra con algo en el aire, al abrir se aclara`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.alDia()
        telefono.cable.ruta = "/opera"
        telefono.cable.corte = Corte.DE_VUELTA
        telefono.agrega("Banco")
        telefono.espera(Enlace.SIN_CONEXION)
        telefono.bloquea()
        telefono.cable.corte = null

        telefono.abre()

        telefono.alDia()
        assertEquals(listOf("Banco"), pc.titulos())
        mismoContenido(pc, telefono)
    }

    // --- El candado -------------------------------------------------------

    @Test
    fun `una principal bloqueada no atiende, y al abrirla vuelve sola`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.espera(Enlace.AL_DIA)

        pc.bloquea()
        telefono.espera(Enlace.SIN_CONEXION)
        telefono.agrega("Banco")

        pc.abre()
        telefono.alDia()
        assertEquals(listOf("Banco"), pc.titulos())
    }

    @Test
    fun `si la principal cambia de puerto, se la encuentra sin volver a vincular`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.espera(Enlace.AL_DIA)
        val antes = pc.sincronizacion.estado.value.puerto!!
        pc.sincronizacion.desactivaPrincipal()

        ServerSocket(antes, 1, casa).use {
            pc.sincronizacion.activaPrincipal()
            assertNotEquals(antes, pc.sincronizacion.estado.value.puerto)
            telefono.agrega("Banco")
            telefono.espera(Enlace.AL_DIA)
            telefono.alDia()
        }

        assertEquals(listOf("Banco"), pc.titulos())
    }

    // --- Entrar y salir ---------------------------------------------------

    @Test
    fun `un codigo sirve una sola vez, y otro lo sustituye`() = prueba {
        val pc = principal()
        val viejo = pc.sincronizacion.nuevoVinculo().texto
        val codigo = pc.sincronizacion.nuevoVinculo().texto
        val telefono = Equipo("telefono")
        telefono.agrega("Mia")

        falla(Motivo.CODIGO_VENCIDO) { telefono.sincronizacion.conecta(viejo) }
        assertEquals(listOf("Mia"), telefono.titulos())
        telefono.sincronizacion.conecta(codigo)

        falla(Motivo.CODIGO_VENCIDO) { Equipo("intruso").sincronizacion.conecta(codigo) }
        assertEquals(listOf("telefono"), pc.sincronizacion.equipos.first().map { it.nombre })
    }

    @Test
    fun `un codigo caduca, y se quema tras cinco fallos`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono")
        val codigo = pc.sincronizacion.nuevoVinculo()
        pc.adelanto.set(5 * 60 * 1_000L + 1)
        falla(Motivo.CODIGO_VENCIDO) { telefono.sincronizacion.conecta(codigo.texto) }

        val otro = pc.sincronizacion.nuevoVinculo()
        repeat(5) { falla(Motivo.CODIGO_VENCIDO) { telefono.sincronizacion.conecta(otro.copy(codigo = "x$it").texto) } }
        falla(Motivo.CODIGO_VENCIDO) { telefono.sincronizacion.conecta(otro.texto) }
    }

    @Test
    fun `quien se hace pasar por la principal no recibe nada`() = prueba {
        val pc = principal()
        val impostora = Equipo("impostora").also { it.sincronizacion.activaPrincipal() }
        val deVerdad = pc.sincronizacion.nuevoVinculo()
        val suyo = impostora.sincronizacion.nuevoVinculo()
        // Contesta en la direccion de la principal, pero con otro certificado.
        val trampa = CodigoDeVinculo(suyo.direcciones, suyo.puerto, deVerdad.huella, deVerdad.codigo)
        pc.agrega("Banco")

        // Con la de verdad en la red, se la busca y es con ella con quien se conecta.
        val telefono = Equipo("telefono").also { it.sincronizacion.conecta(trampa.texto) }
        assertEquals(listOf("Banco"), telefono.titulos())
        assertEquals(1, pc.sincronizacion.equipos.first().size)

        // Sin ella, no hay con quien.
        val otro = Equipo("otro").also { it.agrega("Mia") }
        pc.sincronizacion.desactivaPrincipal()
        falla(Motivo.NO_ENCONTRADA) { otro.sincronizacion.conecta(trampa.texto) }
        assertEquals(Modo.SOLO, otro.sincronizacion.estado.value.modo)
        assertEquals(listOf("Mia"), otro.titulos())

        assertEquals(0, impostora.sincronizacion.equipos.first().size)
        assertEquals(emptyList<String>(), impostora.titulos())
    }

    @Test
    fun `si la primera copia se corta, el equipo sigue como estaba`() = prueba {
        val pc = principal()
        pc.agrega("Banco")
        val telefono = Equipo("telefono").also { it.agrega("Mia") }
        telefono.cable.ruta = "/cambios"
        telefono.cable.corte = Corte.TOTAL

        falla(Motivo.NO_ENCONTRADA) { telefono.conectaCon(pc) }

        assertEquals(listOf("Mia"), telefono.titulos())
        assertEquals(Modo.SOLO, telefono.sincronizacion.estado.value.modo)
        telefono.agrega("Otra mia")
    }

    @Test
    fun `dos bovedas que no se conocian se juntan como al importar un respaldo`() = prueba {
        val pc = principal()
        pc.agrega("Luz", "luz-pc")
        pc.agrega("Banco", "banco-pc")
        delay(5)
        val telefono = Equipo("telefono")
        telefono.agrega("banco ", "banco-tel")
        telefono.agrega("Correo", "correo-tel")

        telefono.conectaCon(pc)
        telefono.alDia()

        mismoContenido(pc, telefono)
        assertEquals(3, pc.titulos().size)
        val banco = pc.dao.listaCompleta().single { it.titulo.trim().equals("banco", ignoreCase = true) }
        assertEquals("banco-tel", banco.contrasena)
        assertEquals(setOf("banco-pc", "banco-tel"), pc.claves(banco.id))
    }

    @Test
    fun `un equipo desvinculado sigue guardando, y al volver a conectarse se juntan`() = prueba {
        val pc = principal()
        val banco = pc.agrega("Banco")
        val borrada = pc.agrega("Borrada")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.alDia()

        pc.sincronizacion.desvincula(pc.sincronizacion.equipos.first().single().id)
        telefono.agrega("Correo")
        telefono.edita(banco) { copy(titulo = "Banco nuevo") }
        pc.agrega("Nueva")
        pc.borra(borrada)
        telefono.espera(Enlace.DESVINCULADO)
        assertTrue(telefono.sincronizacion.estado.value.necesitaAyuda)
        assertEquals(listOf("Banco", "Nueva"), pc.titulos())

        telefono.conectaCon(pc)
        telefono.alDia()
        // Ni la borrada vuelve, ni el cambio de titulo la duplica.
        assertEquals(listOf("Banco nuevo", "Correo", "Nueva"), pc.titulos())
        mismoContenido(pc, telefono)
    }

    @Test
    fun `mudarse a otra principal lleva lo que se tenia`() = prueba {
        val pc = principal()
        pc.agrega("Banco")
        val otra = Equipo("otra").also { it.sincronizacion.activaPrincipal() }
        otra.agrega("Luz")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.separa()
        telefono.agrega("Correo")
        telefono.cable.corte = null

        telefono.conectaCon(otra)
        telefono.alDia()

        assertEquals(listOf("Banco", "Correo", "Luz"), otra.titulos())
        mismoContenido(otra, telefono)
    }

    @Test
    fun `al desconectarse se queda con su copia y sigue por su cuenta`() = prueba {
        val pc = principal()
        pc.agrega("Banco")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }

        telefono.sincronizacion.deja()
        telefono.agrega("Solo mia")

        assertEquals(listOf("Banco", "Solo mia"), telefono.titulos())
        assertEquals(listOf("Banco"), pc.titulos())
        assertEquals(emptyList<Any>(), pc.sincronizacion.equipos.first())
        telefono.bloquea()
        telefono.abre()
        assertFalse(telefono.sincronizacion.dependeDeOtra())
    }

    @Test
    fun `no se puede ser las dos cosas a la vez`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        val otra = Equipo("otra").also { it.sincronizacion.activaPrincipal() }

        falla(Motivo.YA_CONECTADO) { telefono.sincronizacion.activaPrincipal() }
        falla(Motivo.ES_PRINCIPAL) { otra.conectaCon(pc) }
        falla(Motivo.CODIGO_AJENO) { telefono.sincronizacion.conecta("https://example.com") }
    }

    @Test
    fun `al dejar de ser principal ya no contesta, y al volver los equipos siguen vinculados`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }

        pc.sincronizacion.desactivaPrincipal()
        telefono.agrega("Banco")
        pc.agrega("Mientras tanto")
        telefono.espera(Enlace.SIN_CONEXION)
        assertEquals(listOf("Mientras tanto"), pc.titulos())

        pc.sincronizacion.activaPrincipal()
        telefono.alDia()
        mismoContenido(pc, telefono)
    }

    // --- Fallos que no son de la red -------------------------------------

    @Test
    fun `un fallo de dentro no se cuenta como falta de conexion, y queda anotado`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.espera(Enlace.AL_DIA)

        telefono.cable.corte = Corte.POR_DENTRO
        telefono.agrega("Correo")
        telefono.espera(Enlace.FALLO)

        assertTrue(telefono.sincronizacion.estado.value.necesitaAyuda)
        val (operacion, error) = telefono.anotados.first()
        assertEquals("sincronizar", operacion)
        assertTrue(error is IllegalStateException)
        // Lo guardado sigue ahi, y al arreglarse se manda como siempre.
        telefono.reune()
        mismoContenido(pc, telefono)
    }

    @Test
    fun `quedarse sin red no se anota`() = prueba {
        val pc = principal()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.espera(Enlace.AL_DIA)

        telefono.separa()
        telefono.agrega("Correo")
        telefono.espera(Enlace.SIN_CONEXION)

        assertTrue(telefono.anotados.isEmpty())
    }

    // --- La principal vuelve a una copia vieja ----------------------------

    /** Guarda como esta ahora el archivo. Lo que devuelve lo pone otra vez, con la boveda cerrada. */
    private fun Equipo.copia(): () -> Unit {
        bloquea()
        val archivo = directorio.resolve(BaseBoveda.NOMBRE).toFile()
        val vieja = archivo.readBytes()
        abre()
        return {
            bloquea()
            archivo.writeBytes(vieja)
            abre()
        }
    }

    @Test
    fun `si la principal vuelve a una copia vieja recupera lo que tenian los demas`() = prueba {
        val pc = principal()
        val banco = pc.agrega("Banco")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        val restaura = pc.copia()
        telefono.espera(Enlace.AL_DIA)
        telefono.agrega("Correo")
        telefono.cambia(banco, "papaya-13")
        telefono.alDia()

        restaura()

        mismoContenido(pc, telefono)
        assertEquals(setOf("Banco", "Correo"), pc.titulos().toSet())
        assertEquals("papaya-13", pc.dao.una(banco)!!.contrasena)
        assertEquals(setOf("melon-42", "papaya-13"), pc.claves(banco))
    }

    @Test
    fun `se nota aunque la principal haya vuelto a llegar al mismo numero`() = prueba {
        val pc = principal()
        pc.agrega("Banco")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        val restaura = pc.copia()
        telefono.espera(Enlace.AL_DIA)
        telefono.agrega("Correo")
        telefono.agrega("Otra")
        telefono.alDia()
        telefono.bloquea()

        restaura()
        // Uno a uno, para pasar por debajo, por el mismo numero y por encima.
        listOf("A", "B", "C", "D").forEach { pc.agrega(it) }
        telefono.abre()

        mismoContenido(pc, telefono)
        assertEquals(setOf("Banco", "Correo", "Otra", "A", "B", "C", "D"), pc.titulos().toSet())
    }

    @Test
    fun `lo pendiente se junta con una principal que volvio atras`() = prueba {
        val pc = principal()
        val banco = pc.agrega("Banco", "uno")
        val sobra = pc.agrega("Sobra")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        val restaura = pc.copia()
        telefono.espera(Enlace.AL_DIA)
        telefono.cambia(banco, "dos")
        telefono.alDia()
        telefono.separa()
        // La base de este cambio es "dos", que la principal va a olvidar.
        telefono.edita(banco) { copy(notas = "nueva") }
        telefono.borra(sobra)

        restaura()
        pc.agrega("De la pc")
        telefono.reune()

        mismoContenido(pc, telefono)
        assertEquals(setOf("Banco", "De la pc"), pc.titulos().toSet())
        assertEquals("dos", pc.dao.una(banco)!!.contrasena)
        assertEquals("nueva", pc.dao.una(banco)!!.notas)
        assertEquals(setOf("uno", "dos"), pc.claves(banco))
    }

    @Test
    fun `volver a vincularse con una principal que volvio atras tampoco pierde nada`() = prueba {
        val pc = principal()
        pc.agrega("Banco")
        val restaura = pc.copia()
        pc.esperaAAtender()
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.agrega("Correo")
        telefono.alDia()

        restaura()
        // En esa copia el telefono aun no estaba vinculado.
        telefono.espera(Enlace.DESVINCULADO)
        pc.esperaAAtender()
        telefono.conectaCon(pc)

        mismoContenido(pc, telefono)
        assertEquals(setOf("Banco", "Correo"), pc.titulos().toSet())
    }

    @Test
    fun `abrir y cerrar la principal no se confunde con volver atras`() = prueba {
        val pc = principal()
        val banco = pc.agrega("Banco")
        val telefono = Equipo("telefono").also { it.conectaCon(pc) }
        telefono.bloquea()
        repeat(3) {
            pc.bloquea()
            pc.abre()
            pc.agrega("Cuenta $it")
        }
        pc.borra(banco)

        telefono.abre()

        // Si lo tomara por una copia vieja, el banco borrado volveria.
        mismoContenido(pc, telefono)
        assertEquals(setOf("Cuenta 0", "Cuenta 1", "Cuenta 2"), telefono.titulos().toSet())
    }

    private companion object {
        const val ESPERA = 20_000L
    }
}
