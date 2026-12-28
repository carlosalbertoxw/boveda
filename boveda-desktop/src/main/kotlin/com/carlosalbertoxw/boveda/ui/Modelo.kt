package com.carlosalbertoxw.boveda.ui

import com.carlosalbertoxw.boveda.AplicacionBoveda
import com.carlosalbertoxw.boveda.Textos
import com.carlosalbertoxw.boveda.sincronizacion.FalloDeSincronizacion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Lo que en Android daba `ViewModel`: un alcance de corrutinas que vive lo que
 * vive la pantalla, un indicador de "trabajando" y el patron de lanzar una
 * operacion contando cualquier fallo en la barra de avisos en vez de tumbar la
 * app.
 */
abstract class Modelo(private val aplicacion: AplicacionBoveda) {

    protected val alcance = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _ocupado = MutableStateFlow(false)
    val ocupado: StateFlow<Boolean> = _ocupado.asStateFlow()

    protected fun lanza(bloque: suspend () -> Unit) {
        // Antes de lanzar y no dentro: dos Enter seguidos no deben guardar dos veces.
        _ocupado.value = true
        alcance.launch {
            try {
                bloque()
            } catch (e: CancellationException) {
                // La pantalla se fue a media operacion: no hay nada que contar.
                throw e
            } catch (e: FalloDeSincronizacion) {
                aplicacion.avisos.muestra(mensajeDe(e.motivo))
            } catch (e: Exception) {
                cuenta(e)
            } finally {
                _ocupado.value = false
            }
        }
    }

    /** Un fallo que nadie esperaba: al usuario, sin detalles; el tipo queda en Ajustes. */
    protected fun cuenta(e: Throwable) {
        aplicacion.gestor.fallos.anota("usar la app", e)
        aplicacion.avisos.muestra(Textos.AVISO_GENERICO)
    }

    /** El `onCleared` de Android: se llama cuando la pantalla sale de la composicion. */
    open fun libera() {
        alcance.cancel()
    }
}
