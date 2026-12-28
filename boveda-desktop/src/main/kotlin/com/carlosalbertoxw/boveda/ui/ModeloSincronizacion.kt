package com.carlosalbertoxw.boveda.ui

import com.carlosalbertoxw.boveda.AplicacionBoveda
import com.carlosalbertoxw.boveda.Textos
import com.carlosalbertoxw.boveda.seguridad.EstadoBoveda
import com.carlosalbertoxw.boveda.sincronizacion.EquipoVinculado
import com.carlosalbertoxw.boveda.sincronizacion.Sincronizacion
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Vincular, conectar y dejar de estarlo. Vive lo que vive su pantalla.
 *
 * Las dos operaciones que comparten la boveda con otro equipo vuelven a pedir la
 * maestra: quien se siente un minuto en un equipo
 * desbloqueado no puede llevarse una copia que se actualice sola.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ModeloSincronizacion(private val aplicacion: AplicacionBoveda) : Modelo(aplicacion) {

    private val gestor = aplicacion.gestor
    private val avisos = aplicacion.avisos

    val puedeSerPrincipal: Boolean get() = abierta()?.puedeSerPrincipal == true

    val equipos: StateFlow<List<EquipoVinculado>> =
        gestor.estado
            .flatMapLatest { (it as? EstadoBoveda.Abierta)?.sincronizacion?.equipos ?: emptyFlow() }
            .catch { emit(emptyList()) }
            .stateIn(alcance, SharingStarted.Eagerly, emptyList())

    private val _codigo = MutableStateFlow<String?>(null)

    /** Lo que dice el QR que esta en pantalla, o null si no hay ninguno. */
    val codigo: StateFlow<String?> = _codigo.asStateFlow()

    init {
        // En cuanto el otro equipo entra, el codigo ya no sirve: se quita y se dice.
        alcance.launch {
            var antes = emptyMap<String, Long>()
            equipos.collect { lista ->
                val nuevo = lista.firstOrNull { antes[it.id] != it.vinculadoEn }
                antes = lista.associate { it.id to it.vinculadoEn }
                if (nuevo != null && _codigo.value != null) {
                    _codigo.value = null
                    avisos.muestra(Textos.avisoEquipoVinculado(nuevo.nombre))
                }
            }
        }
    }

    // --- Principal --------------------------------------------------------

    fun activa() = lanza {
        // El sistema puede preguntar si la app puede usar la red, y esa ventana le
        // quita el foco a esta: con "al instante" se cerraria la boveda.
        aplicacion.permiteSalidaBreve()
        abierta()?.activaPrincipal()
    }

    fun desactiva() = lanza {
        abierta()?.desactivaPrincipal() ?: return@lanza
        avisos.muestra(Textos.AVISO_PRINCIPAL_DESACTIVADA)
    }

    fun muestraCodigo(maestra: String) = lanza {
        if (esElDueno(maestra)) _codigo.value = abierta()?.nuevoVinculo()?.texto
    }

    fun ocultaCodigo() {
        _codigo.value = null
        // No en este alcance: tiene que olvidarse aunque la pantalla se este yendo.
        aplicacion.alcance.launch { abierta()?.olvidaVinculo() }
    }

    fun desvincula(equipo: EquipoVinculado) = lanza {
        abierta()?.desvincula(equipo.id) ?: return@lanza
        avisos.muestra(Textos.avisoEquipoDesvinculado(equipo.nombre))
    }

    // --- Conectado --------------------------------------------------------

    fun conecta(codigo: String, maestra: String) = lanza {
        if (!esElDueno(maestra)) return@lanza
        abierta()?.conecta(codigo) ?: return@lanza
        avisos.muestra(Textos.AVISO_CONECTADO)
    }

    fun deja() = lanza {
        abierta()?.deja() ?: return@lanza
        avisos.muestra(Textos.AVISO_DESCONECTADO)
    }

    // --- Plomeria ---------------------------------------------------------

    private suspend fun esElDueno(maestra: String): Boolean {
        val chars = maestra.toCharArray()
        try {
            if (gestor.verificaMaestra(chars)) return true
        } finally {
            chars.fill(' ')
        }
        avisos.muestra(
            // Al tercer fallo seguido el gestor cierra la boveda.
            if (gestor.abierta) Textos.AVISO_RESPALDO_MAESTRA_INCORRECTA else Textos.AVISO_CERRADA_POR_INTENTOS
        )
        return false
    }

    private fun abierta(): Sincronizacion? = (gestor.estado.value as? EstadoBoveda.Abierta)?.sincronizacion

    override fun libera() {
        if (_codigo.value != null) ocultaCodigo()
        super.libera()
    }
}
