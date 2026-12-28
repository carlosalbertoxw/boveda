package com.carlosalbertoxw.boveda.sincronizacion

import org.json.JSONArray
import org.json.JSONObject

/**
 * Con que reconoce la principal que un numero de cambio es suyo.
 *
 * El numero solo no basta. Si el archivo de la principal se cambia por una copia
 * vieja, la cuenta sigue desde mas atras y los mismos numeros acaban nombrando
 * cosas distintas: un equipo que iba por el 9 no notaria que ese 9 ya es otro.
 *
 * Por eso, la primera vez que algo cambia desde que se abrio la boveda empieza una
 * **rama**: un nombre al azar y el numero desde el que cuenta. La copia vieja no
 * trae las ramas que empezaron despues de ella, y al volver a escribir empieza la
 * suya. Quien pregunta dice su numero y la rama en que lo vio; si no coinciden, lo
 * que tiene ya no es la continuacion de lo que hay aqui.
 *
 * Todo lo que escribe aqui supone una transaccion ya abierta.
 */
internal class Ramas(private val almacen: Almacen) {

    private class Rama(val id: String, val desde: Long)

    /** La de esta vez que se abrio la boveda. No se apunta hasta que algo cambia. */
    private val mia = Azar.texto(BYTES)

    /** En que rama se hizo el cambio [numero]. Vacio si es de antes de la primera. */
    suspend fun de(numero: Long): String = lee().lastOrNull { it.desde < numero }?.id.orEmpty()

    /** Corre [bloque] y, si cambio alguna entrada, deja apuntada la rama de esta vez. */
    suspend fun <T> vigila(bloque: suspend () -> T): T {
        val antes = almacen.ultimoCambio()
        val resultado = bloque()
        if (almacen.ultimoCambio() != antes) apunta(antes)
        return resultado
    }

    private suspend fun apunta(desde: Long) {
        // Quien nunca fue principal no tiene a quien darle numeros.
        if (almacen.estado(Claves.EPOCA) == null) return
        val ramas = lee()
        if (ramas.lastOrNull()?.id == mia) return
        val lista = JSONArray()
        (ramas + Rama(mia, desde)).takeLast(MAXIMO).forEach {
            lista.put(JSONObject().put("id", it.id).put("desde", it.desde))
        }
        almacen.guardaEstado(Claves.RAMAS, lista.toString())
    }

    private suspend fun lee(): List<Rama> =
        almacen.estado(Claves.RAMAS)?.let { JSONArray(it).objetos() }.orEmpty()
            .map { Rama(it.getString("id"), it.getLong("desde")) }

    private companion object {
        const val BYTES = 9

        /**
         * Hay una por cada vez que se abre la boveda y se cambia algo, asi que son
         * anos. A quien vuelva despues se le trata como si se hubiera restaurado una
         * copia: se junta todo.
         */
        const val MAXIMO = 1_000
    }
}
