package com.carlosalbertoxw.boveda.sincronizacion

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

/**
 * Un equipo que puede entrar a la boveda de la principal. De su llave solo se
 * guarda la huella: con este registro no se puede entrar.
 */
internal data class Equipo(
    val id: String,
    val nombre: String,
    val llaveHash: String,
    val vinculadoEn: Long,
    val vistoEn: Long? = null
)

/** [cambio] es en que numero quedo la principal, o [ANULADA]. */
internal class OperacionHecha(val id: String, val equipoId: String, val cambio: Long, val en: Long) {
    companion object {
        /** Se dio por perdida: si llegara tarde, ya no debe entrar. */
        const val ANULADA = -1L
    }
}

/**
 * Lo que la principal recuerda de los demas: que equipos vinculo y que
 * operaciones hizo ya. Son listas cortas, y por eso van en el estado de la
 * boveda y no en tablas propias.
 */
internal class Registro(private val almacen: Almacen) {

    // --- Equipos ----------------------------------------------------------

    suspend fun equipos(): List<Equipo> = leeEquipos(almacen.estado(EQUIPOS))

    fun observaEquipos(): Flow<List<Equipo>> = almacen.observaEstado(EQUIPOS).map(::leeEquipos)

    /** De quien es esa llave, o null si de nadie. */
    suspend fun equipoDe(llave: String): Equipo? {
        val hash = Azar.huella(llave)
        return equipos().firstOrNull { Azar.iguales(it.llaveHash, hash) }
    }

    /** Si ya estaba, lo sustituye: su llave anterior deja de servir. */
    suspend fun guarda(equipo: Equipo) = cambiaEquipos { lista -> lista.filterNot { it.id == equipo.id } + equipo }

    suspend fun borra(id: String) = cambiaEquipos { lista -> lista.filterNot { it.id == id } }

    suspend fun marcaVisto(id: String, en: Long) = cambiaEquipos { lista ->
        lista.map { if (it.id == id) it.copy(vistoEn = en) else it }
    }

    private suspend fun cambiaEquipos(cambio: (List<Equipo>) -> List<Equipo>) = almacen.enTransaccion {
        val lista = JSONArray()
        cambio(equipos()).forEach {
            lista.put(
                JSONObject().put("id", it.id).put("nombre", it.nombre).put("llaveHash", it.llaveHash)
                    .put("vinculadoEn", it.vinculadoEn).apply { it.vistoEn?.let { en -> put("vistoEn", en) } }
            )
        }
        almacen.guardaEstado(EQUIPOS, lista.toString())
    }

    private fun leeEquipos(texto: String?): List<Equipo> = texto?.let { JSONArray(it).objetos() }.orEmpty().map {
        Equipo(
            id = it.getString("id"),
            nombre = it.getString("nombre"),
            llaveHash = it.getString("llaveHash"),
            vinculadoEn = it.getLong("vinculadoEn"),
            vistoEn = if (it.has("vistoEn")) it.getLong("vistoEn") else null
        )
    }

    // --- Operaciones ------------------------------------------------------

    suspend fun operacion(id: String): OperacionHecha? = operaciones().firstOrNull { it.id == id }

    /** Anota una operacion y olvida las que ya nadie va a preguntar. */
    suspend fun anota(hecha: OperacionHecha) = almacen.enTransaccion {
        val lista = JSONArray()
        (operaciones().filter { it.en >= hecha.en - MEMORIA_MILLIS } + hecha).forEach {
            lista.put(
                JSONObject().put("id", it.id).put("equipoId", it.equipoId)
                    .put("cambio", it.cambio).put("en", it.en)
            )
        }
        almacen.guardaEstado(OPERACIONES, lista.toString())
    }

    private suspend fun operaciones(): List<OperacionHecha> =
        almacen.estado(OPERACIONES)?.let { JSONArray(it).objetos() }.orEmpty().map {
            OperacionHecha(it.getString("id"), it.getString("equipoId"), it.getLong("cambio"), it.getLong("en"))
        }

    companion object {
        const val EQUIPOS = "equipos"
        const val OPERACIONES = "operaciones"

        /** Cuanto se recuerda una operacion, para quien se quedo sin saber si entro. */
        private const val MEMORIA_MILLIS = 30L * 24 * 60 * 60 * 1_000
    }
}
