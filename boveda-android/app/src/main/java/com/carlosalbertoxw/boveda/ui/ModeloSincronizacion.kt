package com.carlosalbertoxw.boveda.ui

import android.app.Application
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.seguridad.EstadoBoveda
import com.carlosalbertoxw.boveda.sincronizacion.CodigoDeVinculo
import com.carlosalbertoxw.boveda.sincronizacion.FalloDeSincronizacion
import com.carlosalbertoxw.boveda.sincronizacion.Sincronizacion

/**
 * Conectarse a la app principal y dejar de estarlo.
 *
 * Conectar le da la boveda entera a otro equipo, asi que vuelve a pedir la maestra:
 * quien tenga un minuto el telefono desbloqueado no puede llevarsela.
 */
class ModeloSincronizacion(app: Application) : Modelo(app) {

    /** Si lo que leyo la camara es de esta app. Si no, lo dice y se sigue buscando. */
    fun esDeBoveda(codigo: String): Boolean = try {
        CodigoDeVinculo.lee(codigo)
        true
    } catch (e: FalloDeSincronizacion) {
        avisos.muestra(texto(mensajeDe(e.motivo)))
        false
    }

    /** Para ir a los permisos del sistema sin que el candado se cierre por el camino. */
    fun permiteSalidaBreve() = aplicacion.permiteSalidaBreve()

    fun conecta(codigo: String, maestra: String) = lanza {
        if (!esElDueno(maestra)) return@lanza
        abierta()?.conecta(codigo) ?: return@lanza
        avisos.muestra(texto(R.string.aviso_conectado))
    }

    fun deja() = lanza {
        abierta()?.deja() ?: return@lanza
        avisos.muestra(texto(R.string.aviso_desconectado))
    }

    private suspend fun esElDueno(maestra: String): Boolean {
        val chars = maestra.toCharArray()
        try {
            if (gestor.verificaMaestra(chars)) return true
        } finally {
            chars.fill(' ')
        }
        avisos.muestra(
            texto(
                // Al tercer fallo seguido el gestor cierra la boveda.
                if (gestor.abierta) R.string.aviso_maestra_incorrecta else R.string.aviso_cerrada_por_intentos
            )
        )
        return false
    }

    private fun abierta(): Sincronizacion? = (gestor.estado.value as? EstadoBoveda.Abierta)?.sincronizacion
}
