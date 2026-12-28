package com.carlosalbertoxw.boveda.sincronizacion

import java.io.IOException

/** Por que no se pudo. Cada app lo cuenta con sus textos. */
enum class Motivo {
    OTRA_VERSION,

    /** La entrada cambio mientras se tenia abierta. */
    CAMBIADA,

    ES_PRINCIPAL,
    YA_CONECTADO,
    NO_ES_PRINCIPAL,
    SIN_RED,
    NO_ENCONTRADA,
    CODIGO_VENCIDO,
    CODIGO_AJENO
}

/** No se hizo nada: todo sigue como estaba. */
class FalloDeSincronizacion(val motivo: Motivo, causa: Throwable? = null) :
    Exception(motivo.name, causa)

/** Por que no hubo respuesta util de la principal. */
sealed class FalloDeCanal(mensaje: String, causa: Throwable? = null) : IOException(mensaje, causa) {

    /** Lo mismo, dicho segun lo que se estaba intentando. */
    internal fun como(sinConexion: Motivo, noAutorizado: Motivo) = FalloDeSincronizacion(
        when (this) {
            is SinConexion -> sinConexion
            is NoAutorizado -> noAutorizado
            is OtraVersion -> Motivo.OTRA_VERSION
        },
        this
    )
}

/**
 * No se pudo hablar con la principal. [pudoLlegar] distingue "ni siquiera
 * contesto" de "se corto a la mitad": en el segundo caso, quiza si se hizo.
 */
class SinConexion(val pudoLlegar: Boolean, causa: Throwable? = null) :
    FalloDeCanal("Sin conexion con la principal", causa)

class NoAutorizado : FalloDeCanal("La principal no reconoce a este equipo")

class OtraVersion : FalloDeCanal("La principal habla otra version del protocolo")
