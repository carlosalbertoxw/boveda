package com.carlosalbertoxw.boveda.sincronizacion

import com.carlosalbertoxw.boveda.datos.Fusion
import com.carlosalbertoxw.boveda.datos.HistorialContrasena
import com.carlosalbertoxw.boveda.datos.Ids
import com.carlosalbertoxw.boveda.datos.Mezcla
import com.carlosalbertoxw.boveda.datos.Respaldo
import com.carlosalbertoxw.boveda.datos.conIds
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.util.UUID
import kotlin.random.Random

/** La principal leyo lo que se le mando y no lo quiso. Lo guardado aqui sigue aqui. */
internal class Rechazada : IOException("La principal no acepto los cambios")

/**
 * Lo que un equipo conectado habla con su principal.
 *
 * El equipo guarda siempre en su propia copia, este o no la principal; lo que ella
 * aun no tiene lo lleva [Pendientes]. Ponerse de acuerdo es una ronda:
 *
 *  1. Trae lo que cambio en la principal, y lo junta con lo pendiente de aqui.
 *  2. Manda lo pendiente. La principal lo acepta solo si nadie mas cambio nada
 *     desde el paso 1; si no, se vuelve a empezar.
 *
 * La red nunca se espera con la base ocupada: mientras tanto se puede seguir
 * guardando, y lo que se guarde entra en la siguiente vuelta.
 */
internal class Secundario(private val almacen: Almacen, private val canal: Canal) {

    /** Una ronda a la vez. */
    private val turno = Mutex()
    private val pendientes = Pendientes(almacen)

    /** Deja a los dos equipos iguales. Lanza [IOException] si no pudo; se reintenta y ya. */
    suspend fun sincroniza() = turno.withLock {
        repeat(INTENTOS) { intento ->
            aclara()
            ponteAlDia()
            when (manda()) {
                null -> return@withLock
                Veredicto.APLICADA -> Unit
                Veredicto.ATRASADA -> delay(Random.nextLong(10, 60) * (intento + 1))
                else -> throw Rechazada()
            }
        }
        // Hay tantos equipos guardando a la vez que no toco turno.
        throw SinConexion(pudoLlegar = false)
    }

    /** Manda lo pendiente. Devuelve que dijo la principal, o null si no habia nada. */
    private suspend fun manda(): Veredicto? {
        val operacion = almacen.enTransaccion {
            val id = UUID.randomUUID().toString()
            pendientes.prepara(id)?.let { Operacion(id, epoca(), cursor(), rama(), it) }
        } ?: return null
        val r = canal.pregunta(Rutas.OPERA, operacion.aBytes(), ESPERA_AL_MANDAR) { Resultado.lee(it) }
        almacen.enTransaccion {
            if (r.veredicto == Veredicto.APLICADA) {
                pendientes.llego()
                almacen.guardaEstado(Claves.CURSOR, r.cambio.toString())
                almacen.guardaEstado(Claves.RAMA, r.rama)
            } else {
                pendientes.olvidaEnvio()
            }
        }
        return r.veredicto
    }

    /**
     * Si la ultima vez se perdio la respuesta, pregunta en que quedo. Hay que saberlo
     * antes de traer nada: segun entrara o no, la base de lo pendiente es otra.
     */
    private suspend fun aclara() {
        val id = almacen.estado(Claves.EN_VUELO) ?: return
        val r = canal.pregunta(Rutas.OPERACION, Consulta(id).aBytes()) { Resultado.lee(it) }
        almacen.enTransaccion {
            if (r.veredicto == Veredicto.APLICADA) pendientes.llego() else pendientes.olvidaEnvio()
        }
    }

    private suspend fun epoca(): String = almacen.estado(Claves.EPOCA).orEmpty()

    private suspend fun cursor(): Long = almacen.estado(Claves.CURSOR)?.toLongOrNull() ?: 0L

    private suspend fun rama(): String = almacen.estado(Claves.RAMA).orEmpty()

    // --- Traer ------------------------------------------------------------

    private suspend fun ponteAlDia() {
        loNuevo()?.let { almacen.enTransaccion { recibe(it) } }
    }

    /**
     * Lo que se trajo de la principal. Con [sigue] es solo lo que cambio desde la ultima
     * vez; sin el, la principal ya no es la continuacion de lo que habia aqui, y es
     * todo lo que tiene.
     */
    private class Copia(val epoca: String, val hasta: Long, val rama: String, val sigue: Boolean, val lote: Lote)

    /** Lo que falta por traer, o null si no hay nada. */
    private suspend fun loNuevo(): Copia? {
        val cursor = cursor()
        val primera = cambios(cursor, rama())
        return when {
            primera.epoca != epoca() || !primera.sigue -> todasDesde(cambios(0L, ""), sigue = false)
            primera.lote.isEmpty() && primera.hasta == cursor -> null
            else -> todasDesde(primera, sigue = true)
        }
    }

    /**
     * [primera] y las que le sigan, juntas. Se piden todas antes de tocar nada: o
     * se guardan todas o ninguna, y la base no se queda ocupada esperando a la red.
     */
    private suspend fun todasDesde(primera: Pagina, sigue: Boolean): Copia {
        val juntas = LinkedHashMap<Long, Cambio>()
        var pagina = primera
        while (true) {
            // Si algo cambio entre dos paginas, vale lo ultimo que se supo.
            pagina.lote.forEach { juntas[it.credencialId] = it }
            if (pagina.hasta >= pagina.ultimo) break
            pagina = cambios(pagina.hasta, pagina.rama)
            if (pagina.epoca != primera.epoca || !pagina.sigue) throw SinConexion(pudoLlegar = false)
        }
        return Copia(primera.epoca, pagina.hasta, pagina.rama, sigue, juntas.values.toList())
    }

    /**
     * Pone aqui lo que llega, sin pisar lo pendiente: de eso se queda la mezcla, que
     * sigue pendiente mientras no sea igual a lo de la principal.
     *
     * Si la principal volvio a una copia vieja, no hay forma de saber si lo que ella no
     * tiene lo borro o lo perdio. Se junta todo, y lo que solo este aqui se le vuelve
     * a mandar: es mejor que reaparezca algo borrado que perder una contrasena.
     */
    private suspend fun recibe(copia: Copia) {
        val pendientesDeAntes = pendientes.ids()
        // Los de aqui que se juntan con lo de alla; del resto manda la principal.
        val ids = if (copia.sigue) pendientesDeAntes else pendientesDeAntes + almacen.todas().keys
        val vienen = copia.lote.mapTo(HashSet()) { it.credencialId }
        val llega = if (copia.sigue) copia.lote else copia.lote + (ids - vienen).map { Cambio(it, null) }
        val aqui = almacen.exporta(llega.map { it.credencialId }).associate { it.credencialId to it.entrada }

        val queda = llega.map { (id, alla) ->
            Cambio(id, if (id in ids) Mezcla.de(base(id, aqui[id], alla, copia.sigue), aqui[id], alla) else alla)
        }
        val alla = llega.associate { it.credencialId to it.entrada }
        val (resueltas, siguen) = queda.filter { it.credencialId in ids }
            .partition { it.entrada == alla[it.credencialId] }
        pendientes.ajusta(
            bases = siguen.map { Cambio(it.credencialId, alla[it.credencialId]) },
            resueltas = resueltas.map { it.credencialId }.filter { it in pendientesDeAntes }
        )

        almacen.importa(queda.filter { it.entrada != aqui[it.credencialId] })
        situa(copia)
    }

    /**
     * De donde partieron los dos. Tras volver a una copia vieja, la base apuntada puede
     * ser algo que la principal ya no recuerda: juntar con ella daria por bueno lo
     * viejo. Solo vale si ella sigue justo ahi, o para saber que se borro aqui.
     */
    private suspend fun base(id: Long, aqui: Respaldo.Entrada?, alla: Respaldo.Entrada?, sigue: Boolean) =
        pendientes.base(id).takeIf { sigue || aqui == null || it == alla }

    private suspend fun situa(copia: Copia) {
        almacen.guardaEstado(Claves.EPOCA, copia.epoca)
        almacen.guardaEstado(Claves.CURSOR, copia.hasta.toString())
        almacen.guardaEstado(Claves.RAMA, copia.rama)
    }

    private suspend fun cambios(desde: Long, rama: String): Pagina =
        canal.pregunta(Rutas.CAMBIOS, PideCambios(desde, rama, Principal.LIMITE_DE_PAGINA).aBytes()) {
            Pagina.lee(it)
        }

    // --- Empezar ----------------------------------------------------------

    /**
     * El primer encuentro con esta principal. Lo que tuviera este equipo no se
     * pierde: se junta con lo de ella y queda pendiente de mandarse.
     *
     * [alTerminar] guarda en la misma transaccion con quien queda conectado: si se
     * corta a la mitad, este equipo sigue como estaba.
     */
    suspend fun empieza(alTerminar: suspend () -> Unit) = turno.withLock {
        val primera = cambios(0L, "")
        // Ya estaba con ella y se vuelve a vincular: comparten ids, y es una ronda mas.
        val yaEraSuyo = almacen.estado(Claves.CURSOR) != null && primera.epoca == epoca()
        val copia = if (yaEraSuyo) {
            aclara()
            loNuevo()
        } else {
            todasDesde(primera, sigue = false)
        }
        almacen.enTransaccion {
            if (yaEraSuyo) copia?.let { recibe(it) } else presenta(checkNotNull(copia))
            alTerminar()
        }
    }

    /**
     * Junta dos bovedas que nunca se habian visto. No hay base ni ids en comun, asi
     * que se hace como al importar un respaldo: la misma cuenta es la que coincide en
     * titulo y usuario. Ver [Fusion].
     */
    private suspend fun presenta(copia: Copia) {
        val mias = almacen.todas().values.toList()
        val suyas = copia.lote.mapNotNull { it.entrada }
        val plan = Fusion.planifica(existentes = suyas, entrantes = mias)

        pendientes.olvidaTodo()
        almacen.vacia()
        almacen.importa(copia.lote.filter { it.entrada != null })

        val bases = suyas.associateBy { it.credencial.id }
        // Con ids nuevos: los que traian pueden ser de otra cosa en la principal.
        val nuevas = plan.nuevas.map { entrada ->
            entrada.con(Ids.nuevo(), entrada.historial.map { it.copy(id = 0) })
        }
        val juntas = (nuevas + plan.actualizadas.map { it.con(it.credencial.id, it.historial) })
            .map { Cambio(it.credencial.id, it) }
        almacen.importa(juntas)
        pendientes.ajusta(juntas.map { Cambio(it.credencialId, bases[it.credencialId]) })
        situa(copia)
    }

    private fun Respaldo.Entrada.con(id: Long, filas: List<HistorialContrasena>) =
        Respaldo.Entrada(credencial.copy(id = id), filas.conIds(id))

    // --- Escuchar ---------------------------------------------------------

    /**
     * Espera novedades y, si las hay, se pone de acuerdo. Vuelve al haberlas o al
     * vencer el plazo; si no hay conexion, lanza.
     */
    suspend fun escucha(siHayQueEsperar: Boolean = true): Situacion {
        val millis = if (siHayQueEsperar) ESPERA_DE_NOVEDADES else 0L
        val plazo = (ESPERA_DE_NOVEDADES + Canal.ESPERA_NORMAL).toInt()
        val espera = Espera(cursor(), rama(), epoca(), millis)
        val situacion = canal.pregunta(Rutas.ESPERA, espera.aBytes(), plazo) { Situacion.lee(it) }
        val alDia = situacion.epoca == epoca() && situacion.ultimo == cursor() && situacion.rama == rama() &&
            pendientes.ids().isEmpty()
        if (!alDia) sincroniza()
        return situacion
    }

    suspend fun despide() {
        canal.pide(Rutas.DESVINCULA, ByteArray(0))
    }

    private companion object {
        const val INTENTOS = 20

        /** Puede ser la boveda entera, y no contesta hasta tenerla en el disco. */
        const val ESPERA_AL_MANDAR = 30_000

        /** Cada cuanto se confirma que la principal sigue ahi cuando no pasa nada. */
        const val ESPERA_DE_NOVEDADES = 5_000L
    }
}
