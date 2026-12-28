package com.carlosalbertoxw.boveda.datos

import androidx.room.withTransaction
import com.carlosalbertoxw.boveda.sincronizacion.Almacen
import com.carlosalbertoxw.boveda.sincronizacion.Apunte
import com.carlosalbertoxw.boveda.sincronizacion.Cambio
import com.carlosalbertoxw.boveda.sincronizacion.Lote
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged

/** Lo que la sincronizacion necesita de [BovedaDatabase]. */
class AlmacenRoom(private val db: BovedaDatabase) : Almacen {

    private val dao = db.sincronizacionDao()

    override suspend fun <T> enTransaccion(bloque: suspend () -> T): T = db.withTransaction { bloque() }

    override suspend fun ultimoCambio(): Long = dao.ultimoCambio()

    override fun observaUltimoCambio(): Flow<Long> = dao.observaUltimoCambio().distinctUntilChanged()

    override suspend fun cambiosDesde(desde: Long, limite: Int): List<Apunte> = dao.cambiosDesde(desde, limite)

    override suspend fun exporta(ids: List<Long>): Lote = enTransaccion {
        val credenciales = ids.chunked(TROZO).flatMap { dao.credenciales(it) }.associateBy { it.id }
        val historial = ids.chunked(TROZO).flatMap { dao.historial(it) }.groupBy { it.credencialId }
        ids.map { id ->
            Cambio(id, credenciales[id]?.let { Respaldo.Entrada(it, historial[id].orEmpty()) })
        }
    }

    override suspend fun importa(lote: Lote) = enTransaccion {
        val entradas = lote.mapNotNull { it.entrada }
        val historial = entradas.flatMap { it.historial }
        // Primero se quita lo que habia de todas y despues se pone lo que llega:
        // una fila del historial pudo dejar libre su id y tomarlo otra entrada.
        lote.map { it.credencialId }.chunked(TROZO).forEach {
            dao.borraHistorial(it)
            dao.borraCredenciales(it)
        }
        val ocupados = historial.map { it.id }.chunked(TROZO).sumOf { dao.cuantosDelHistorial(it) }
        require(ocupados == 0) { "Un id del historial ya es de otra entrada" }
        dao.insertaCredenciales(entradas.map { it.credencial.aFila() })
        dao.insertaHistorial(historial.map { it.aFila() })
    }

    override suspend fun vacia() = db.credencialDao().vacia()

    override suspend fun estado(clave: String): String? = dao.estado(clave)

    override fun observaEstado(clave: String): Flow<String?> = dao.observaEstado(clave).distinctUntilChanged()

    override suspend fun guardaEstado(clave: String, valor: String?) =
        if (valor == null) dao.borraEstado(clave) else dao.guardaEstado(EstadoFila(clave, valor))

    private companion object {
        /** SQLite pone tope a cuantos valores caben en un IN: 999 en los telefonos viejos. */
        const val TROZO = 500
    }
}
