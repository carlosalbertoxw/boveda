package com.carlosalbertoxw.boveda.ui

import android.app.Application
import androidx.lifecycle.viewModelScope
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.datos.Credencial
import com.carlosalbertoxw.boveda.datos.enPapelera
import com.carlosalbertoxw.boveda.seguridad.EstadoBoveda
import com.carlosalbertoxw.boveda.sincronizacion.FalloDeSincronizacion
import com.carlosalbertoxw.boveda.sincronizacion.Motivo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn

/**
 * Lo borrado, aparte del modelo principal.
 *
 * Va en su propio modelo por la misma razon que el respaldo: son las tres
 * operaciones que destruyen datos de verdad, y tenerlas en un archivo pequeno
 * —donde se leen las tres seguidas— vale mas que ahorrarse una clase. En
 * [ModeloBoveda] quedarian diluidas entre el candado, la huella y los ajustes.
 *
 * Vive solo mientras la pantalla de la papelera esta delante. Al salir, la
 * lista de lo borrado deja de observarse y no queda ninguna copia colgando.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModeloPapelera(app: Application) : Modelo(app) {

    /**
     * Igual que el listado: solo existe mientras la boveda esta abierta, y el
     * catch cubre la carrera entre el cierre y la ultima consulta de Room.
     */
    val entradas: StateFlow<List<Credencial>> =
        gestor.estado
            .flatMapLatest { estado ->
                if (estado is EstadoBoveda.Abierta) {
                    estado.db.credencialDao().papelera().catch { emit(emptyList()) }
                } else {
                    flowOf(emptyList())
                }
            }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun restaura(credencial: Credencial) = lanza {
        gestor.escribe { dao, _ ->
            if (dao.una(credencial.id) == null) throw FalloDeSincronizacion(Motivo.CAMBIADA)
            dao.restaura(credencial.id)
        } ?: return@lanza
        avisos.muestra(texto(R.string.aviso_restaurada, credencial.titulo))
    }

    /** Esta si borra. Con su historial detras y sin vuelta atras. */
    fun borraDeVerdad(credencial: Credencial) = lanza {
        gestor.escribe { dao, _ ->
            // Si otro equipo la acaba de restaurar, ya no es algo que se quiera destruir.
            if (dao.una(credencial.id)?.enPapelera != true) throw FalloDeSincronizacion(Motivo.CAMBIADA)
            dao.borraDeVerdad(credencial.id)
        } ?: return@lanza
        avisos.muestra(texto(R.string.aviso_borrada_para_siempre, credencial.titulo))
    }

    fun vacia() = lanza {
        val cuantas = gestor.escribe { dao, _ ->
            dao.listaConPapelera().count { it.enPapelera }.also { dao.vaciaPapelera() }
        } ?: return@lanza
        avisos.muestra(texto(R.string.aviso_papelera_vaciada, cuantas))
    }
}
