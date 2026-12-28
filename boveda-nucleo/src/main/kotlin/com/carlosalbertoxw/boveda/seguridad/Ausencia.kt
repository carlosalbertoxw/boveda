package com.carlosalbertoxw.boveda.seguridad

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Cierra la boveda cuando la app lleva demasiado tiempo fuera de la vista.
 *
 * Se comprueba dos veces. Mientras la app esta fuera corre un temporizador, para que
 * la llave no se quede en memoria hasta que alguien vuelva. Y al volver se mira cuanto
 * tiempo paso, porque el sistema puede congelar la app o dormir el telefono, y con el
 * al temporizador.
 */
class Ausencia(
    private val alcance: CoroutineScope,
    /** Que no se detenga con el telefono dormido. */
    private val ahora: () -> Long,
    private val plazoMillis: () -> Long,
    private val cierra: () -> Unit
) {
    private var desde: Long? = null
    private var permisoHasta = Long.MIN_VALUE
    private var temporizador: Job? = null

    /** Una salida esperada, como el selector de archivos, no cuenta hasta que pasen [millis]. */
    fun permite(millis: Long) {
        permisoHasta = ahora() + millis
    }

    val permitida: Boolean get() = ahora() < permisoHasta

    fun empieza() {
        // Con permiso, el plazo corre desde que se acabe: quien no vuelva del selector
        // de archivos tampoco puede dejar la boveda abierta para siempre.
        val inicio = maxOf(ahora(), permisoHasta)
        desde = inicio
        temporizador?.cancel()
        val falta = inicio + plazoMillis() - ahora()
        if (falta <= 0) {
            cierra()
        } else {
            temporizador = alcance.launch {
                delay(falta)
                cierra()
            }
        }
    }

    fun termina() {
        temporizador?.cancel()
        temporizador = null
        permisoHasta = Long.MIN_VALUE
        val inicio = desde ?: return
        desde = null
        if (ahora() - inicio >= plazoMillis()) cierra()
    }
}
