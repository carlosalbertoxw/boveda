package com.carlosalbertoxw.boveda.sincronizacion

import com.carlosalbertoxw.boveda.datos.Respaldo
import kotlinx.coroutines.flow.Flow

/** Como quedo una entrada. [entrada] es null si se borro para siempre. */
data class Cambio(val credencialId: Long, val entrada: Respaldo.Entrada?)

/** Varias entradas que viajan juntas: entran todas o no entra ninguna. */
typealias Lote = List<Cambio>

/** Un renglon de la bitacora: la entrada [credencialId] cambio, y fue el cambio [numero]. */
data class Apunte(val numero: Long, val credencialId: Long)

/**
 * Lo que la sincronizacion necesita de la base de cada app.
 *
 * El nucleo no sabe si debajo hay un SQLite cifrado o un solo archivo: aqui esta
 * todo lo que pide, y cada app lo cumple a su manera.
 *
 * ## La bitacora
 *
 * Cada vez que una entrada cambia —ella o su historial— la base le pone el
 * numero siguiente. Lo pone la base y no quien escribe: asi no hay forma de
 * cambiar algo sin que quede apuntado, y el apunte va en la misma transaccion
 * que el cambio. Una entrada aparece una sola vez, con el numero de su ultimo
 * cambio, y sigue apareciendo despues de borrarla: es como se enteran los demas
 * equipos de que ya no existe. De una entrada borrada solo queda ese numero.
 *
 * El numero es de la base y no del reloj, asi que decide el orden de las cosas
 * aunque los relojes de los equipos no coincidan.
 *
 * ## El estado
 *
 * Datos sueltos de este equipo —con quien esta conectado, que equipos deja
 * entrar— que tienen que cambiar junto con las entradas. Viven dentro de la
 * boveda, cifrados como todo lo demas, y ni se respaldan ni viajan.
 */
interface Almacen {

    /** Todo lo que se escriba dentro queda junto o no queda. Dentro de otra, se une a ella. */
    suspend fun <T> enTransaccion(bloque: suspend () -> T): T

    suspend fun ultimoCambio(): Long

    fun observaUltimoCambio(): Flow<Long>

    /** Lo que cambio despues de [desde], en orden. */
    suspend fun cambiosDesde(desde: Long, limite: Int): List<Apunte>

    /** Como estan ahora esas entradas, con su historial y los ids de esta base. */
    suspend fun exporta(ids: List<Long>): Lote

    /**
     * Deja cada entrada del lote exactamente como viene, ids incluidos. Lanza si
     * un id del historial ya es de otra entrada.
     */
    suspend fun importa(lote: Lote)

    /** Quita todas las entradas. El estado se queda. */
    suspend fun vacia()

    suspend fun estado(clave: String): String?

    fun observaEstado(clave: String): Flow<String?>

    /** Con [valor] null, lo borra. */
    suspend fun guardaEstado(clave: String, valor: String?)
}
