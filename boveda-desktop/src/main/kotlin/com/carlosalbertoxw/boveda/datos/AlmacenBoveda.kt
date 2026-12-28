package com.carlosalbertoxw.boveda.datos

import com.carlosalbertoxw.boveda.sincronizacion.Almacen
import com.carlosalbertoxw.boveda.sincronizacion.Apunte
import com.carlosalbertoxw.boveda.sincronizacion.Cambio
import com.carlosalbertoxw.boveda.sincronizacion.Lote
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Lo que la sincronizacion necesita de [BaseBoveda]. */
class AlmacenBoveda(private val base: BaseBoveda) : Almacen {

    override suspend fun <T> enTransaccion(bloque: suspend () -> T): T = base.enTransaccion(bloque)

    override suspend fun ultimoCambio(): Long = base.lee().ultimoCambio

    override fun observaUltimoCambio(): Flow<Long> =
        base.contenido.map { it.ultimoCambio }.distinctUntilChanged()

    override suspend fun cambiosDesde(desde: Long, limite: Int): List<Apunte> =
        base.lee().cambios.filterValues { it > desde }.map { (id, numero) -> Apunte(numero, id) }
            .sortedBy { it.numero }.take(limite)

    override suspend fun exporta(ids: List<Long>): Lote {
        val contenido = base.lee()
        val credenciales = contenido.credenciales.associateBy { it.id }
        val historial = contenido.historial.groupBy { it.credencialId }
        return ids.map { id ->
            Cambio(id, credenciales[id]?.let { Respaldo.Entrada(it, historial[id].orEmpty().sortedBy { h -> h.id }) })
        }
    }

    override suspend fun importa(lote: Lote) = base.transaccion { c ->
        val ids = lote.mapTo(HashSet()) { it.credencialId }
        val entradas = lote.mapNotNull { it.entrada }
        val suyo = entradas.flatMap { it.historial }
        // Primero se quita lo que habia de todas y despues se pone lo que llega:
        // una fila del historial pudo dejar libre su id y tomarlo otra entrada.
        val ajeno = c.historial.filterNot { it.credencialId in ids }
        val ocupados = ajeno.mapTo(HashSet()) { it.id }
        require(suyo.none { it.id in ocupados }) { "Un id del historial ya es de otra entrada" }
        c.copy(
            credenciales = c.credenciales.filterNot { it.id in ids } + entradas.map { it.credencial },
            historial = ajeno + suyo
        ) to Unit
    }

    override suspend fun vacia() = base.credencialDao().vacia()

    override suspend fun estado(clave: String): String? = base.lee().estado[clave]

    override fun observaEstado(clave: String): Flow<String?> =
        base.contenido.map { it.estado[clave] }.distinctUntilChanged()

    override suspend fun guardaEstado(clave: String, valor: String?) = base.transaccion { c ->
        val nuevo = when {
            c.estado[clave] == valor -> c
            valor == null -> c.copy(estado = c.estado - clave)
            else -> c.copy(estado = c.estado + (clave to valor))
        }
        nuevo to Unit
    }
}
