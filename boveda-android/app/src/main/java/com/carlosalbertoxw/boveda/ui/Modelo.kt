package com.carlosalbertoxw.boveda.ui

import android.app.Application
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.carlosalbertoxw.boveda.AplicacionBoveda
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.sincronizacion.FalloDeSincronizacion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Lo que comparten todos los modelos: un indicador de "trabajando" y el patron de
 * lanzar una operacion contando cualquier fallo en la barra de avisos en vez de
 * tumbar la app.
 */
abstract class Modelo(app: Application) : AndroidViewModel(app) {

    protected val aplicacion = AplicacionBoveda.de(app)
    protected val gestor = aplicacion.gestor
    protected val avisos = aplicacion.avisos

    private val _ocupado = MutableStateFlow(false)
    val ocupado: StateFlow<Boolean> = _ocupado.asStateFlow()

    /** Atajo para los textos: el modelo tambien habla, y habla en strings.xml. */
    protected fun texto(@StringRes id: Int, vararg formato: Any): String =
        getApplication<Application>().getString(id, *formato)

    protected fun lanza(bloque: suspend () -> Unit) {
        // Antes de lanzar y no dentro: dos toques seguidos no deben guardar dos veces.
        _ocupado.value = true
        viewModelScope.launch {
            try {
                bloque()
            } catch (e: CancellationException) {
                // La pantalla se fue a media operacion: no hay nada que contar.
                throw e
            } catch (e: FalloDeSincronizacion) {
                avisos.muestra(texto(mensajeDe(e.motivo)))
            } catch (e: Exception) {
                // Al usuario, sin detalles; el tipo de fallo queda en Ajustes.
                gestor.fallos.anota("usar la app", e)
                avisos.muestra(texto(R.string.aviso_generico))
            } finally {
                _ocupado.value = false
            }
        }
    }
}
