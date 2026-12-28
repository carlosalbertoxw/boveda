package com.carlosalbertoxw.boveda.sincronizacion

import com.carlosalbertoxw.boveda.datos.Respaldo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import org.json.JSONArray

/**
 * Lo que se guardo en un equipo conectado y la principal todavia no tiene.
 *
 * De cada entrada pendiente se recuerda su **base**: como estaba la ultima vez que
 * los dos coincidieron. Es lo que permite juntar despues lo que hizo cada uno; ver
 * [com.carlosalbertoxw.boveda.datos.Mezcla].
 *
 * Va en el estado del almacen, y por eso dentro de la boveda, cifrado y en la misma
 * transaccion que el cambio: no puede haber un cambio sin apuntar. Cada base ocupa
 * su propio renglon, porque un renglon con todas podria no caber en la lectura de
 * SQLite en Android.
 *
 * Todo lo que escribe aqui supone una transaccion ya abierta.
 */
internal class Pendientes(private val almacen: Almacen) {

    suspend fun ids(): Set<Long> = lee(almacen.estado(Claves.PENDIENTES))

    fun observaCuantos(): Flow<Int> =
        almacen.observaEstado(Claves.PENDIENTES).map { lee(it).size }.distinctUntilChanged()

    suspend fun base(id: Long): Respaldo.Entrada? = guardada(BASE + id)

    /** Corre [bloque] y apunta como pendiente todo lo que haya cambiado. */
    suspend fun <T> vigila(bloque: suspend () -> T): T {
        val desde = almacen.ultimoCambio()
        // La boveda entera, porque no se sabe que va a tocar. Son kilobytes, y se
        // guarda al ritmo al que escribe una persona.
        val antes = almacen.todas()
        val resultado = bloque()
        val tocadas = almacen.cambiosDesde(desde, Int.MAX_VALUE).map { it.credencialId }
        if (tocadas.isEmpty()) return resultado

        val ids = ids().toMutableSet()
        // Con algo en el aire no se sabe si la base sigue siendo la base.
        val enElAire = almacen.estado(Claves.EN_VUELO) != null
        almacen.exporta(tocadas).forEach { (id, ahora) ->
            if (id !in ids) {
                if (ahora != antes[id]) {
                    ids += id
                    apunta(BASE + id, id, antes[id])
                }
            } else if (!enElAire && ahora == base(id)) {
                // Volvio a como estaba: ya no hay nada que mandar.
                ids -= id
                almacen.guardaEstado(BASE + id, null)
            }
        }
        guarda(ids)
        return resultado
    }

    /** Sustituye las bases de esas entradas; las de [resueltas] dejan de estar pendientes. */
    suspend fun ajusta(bases: Lote, resueltas: Collection<Long> = emptyList()) {
        bases.forEach { apunta(BASE + it.credencialId, it.credencialId, it.entrada) }
        resueltas.forEach { almacen.guardaEstado(BASE + it, null) }
        guarda(ids() + bases.map { it.credencialId } - resueltas.toSet())
    }

    // --- Lo que va de camino ----------------------------------------------

    /**
     * Prepara un envio con todo lo pendiente, o null si no hay nada. Se apunta que y
     * con que id **antes** de mandarlo: si la respuesta se pierde, o la app muere en
     * medio, al volver se pregunta en que quedo.
     */
    suspend fun prepara(id: String): Lote? {
        val lote = almacen.exporta(ids().sorted())
        if (lote.isEmpty()) return null
        almacen.guardaEstado(Claves.EN_VUELO, id)
        lote.forEach { apunta(ENVIADA + it.credencialId, it.credencialId, it.entrada) }
        return lote
    }

    /**
     * La principal ya tiene lo que se le mando: esa es la nueva base. Lo que se haya
     * vuelto a cambiar aqui mientras viajaba sigue pendiente.
     */
    suspend fun llego() {
        val ids = ids()
        val enviado = ids.map { Cambio(it, guardada(ENVIADA + it)) }.filter { ENVIADA.existe(it.credencialId) }
        val ahora = almacen.exporta(enviado.map { it.credencialId }).associate { it.credencialId to it.entrada }
        val (resuelto, sigue) = enviado.partition { ahora[it.credencialId] == it.entrada }
        ajusta(sigue, resuelto.map { it.credencialId })
        olvidaEnvio()
    }

    /** El envio no entro: todo sigue pendiente, con la base que tenia. */
    suspend fun olvidaEnvio() {
        ids().forEach { almacen.guardaEstado(ENVIADA + it, null) }
        almacen.guardaEstado(Claves.EN_VUELO, null)
    }

    suspend fun olvidaTodo() {
        olvidaEnvio()
        ids().forEach { almacen.guardaEstado(BASE + it, null) }
        guarda(emptySet())
    }

    // --- Plomeria ---------------------------------------------------------

    private suspend fun String.existe(id: Long) = almacen.estado(this + id) != null

    private suspend fun apunta(clave: String, id: Long, entrada: Respaldo.Entrada?) =
        almacen.guardaEstado(clave, LoteJson.escribe(listOf(Cambio(id, entrada))).toString())

    private suspend fun guardada(clave: String): Respaldo.Entrada? =
        almacen.estado(clave)?.let { LoteJson.lee(JSONArray(it)).single().entrada }

    private suspend fun guarda(ids: Set<Long>) =
        almacen.guardaEstado(Claves.PENDIENTES, if (ids.isEmpty()) null else JSONArray(ids).toString())

    private fun lee(texto: String?): Set<Long> = texto?.let(::JSONArray)?.let { lista ->
        (0 until lista.length()).mapTo(LinkedHashSet()) { lista.getLong(it) }
    }.orEmpty()

    private companion object {
        const val BASE = "base:"
        const val ENVIADA = "enviada:"
    }
}

/** Todas las entradas que hay, papelera incluida. */
internal suspend fun Almacen.todas(): Map<Long, Respaldo.Entrada> =
    exporta(cambiosDesde(0L, Int.MAX_VALUE).map { it.credencialId })
        .mapNotNull { (id, entrada) -> entrada?.let { id to it } }.toMap()
