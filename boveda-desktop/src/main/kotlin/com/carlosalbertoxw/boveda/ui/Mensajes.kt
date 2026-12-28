package com.carlosalbertoxw.boveda.ui

import com.carlosalbertoxw.boveda.Textos
import com.carlosalbertoxw.boveda.datos.GestorRespaldo
import com.carlosalbertoxw.boveda.seguridad.Apertura
import com.carlosalbertoxw.boveda.sincronizacion.Enlace
import com.carlosalbertoxw.boveda.sincronizacion.Motivo

/**
 * Como se cuenta al usuario lo que devolvieron las capas de abajo.
 *
 * Ninguno de estos textos distingue "contrasena mala" de "archivo manipulado":
 * en AES-GCM las dos cosas fallan igual y esta bien que asi sea.
 */

fun mensajeDe(resultado: Apertura): String? = when (resultado) {
    is Apertura.Ok -> null
    is Apertura.Incorrecta ->
        if (resultado.esperaSegundos > 0) {
            Textos.avisoIncorrectaEspera(resultado.esperaSegundos)
        } else {
            Textos.avisoIncorrecta(resultado.fallos)
        }
    is Apertura.EnEspera -> Textos.avisoEnEspera(resultado.segundos)
    is Apertura.Borrada -> Textos.AVISO_BORRADA
    is Apertura.Falla -> resultado.mensaje
}

@Suppress("CyclomaticComplexMethod") // Es una tabla: un texto por motivo.
fun mensajeDe(motivo: Motivo): String = when (motivo) {
    Motivo.OTRA_VERSION -> Textos.FALLO_OTRA_VERSION
    Motivo.CAMBIADA -> Textos.FALLO_CAMBIADA
    Motivo.ES_PRINCIPAL -> Textos.FALLO_ES_PRINCIPAL
    Motivo.YA_CONECTADO -> Textos.FALLO_YA_CONECTADO
    Motivo.NO_ES_PRINCIPAL -> Textos.FALLO_NO_ES_PRINCIPAL
    Motivo.SIN_RED -> Textos.FALLO_SIN_RED
    Motivo.NO_ENCONTRADA -> Textos.FALLO_NO_ENCONTRADA
    Motivo.CODIGO_VENCIDO -> Textos.FALLO_CODIGO_VENCIDO
    Motivo.CODIGO_AJENO -> Textos.FALLO_CODIGO_AJENO
}

/** Que le pasa a la conexion con la principal, o null si esta bien. */
fun mensajeDe(enlace: Enlace): String? = when (enlace) {
    Enlace.AL_DIA -> null
    Enlace.BUSCANDO -> Textos.ENLACE_BUSCANDO
    Enlace.SIN_CONEXION -> Textos.ENLACE_SIN_CONEXION
    Enlace.DESVINCULADO -> Textos.ENLACE_DESVINCULADO
    Enlace.OTRA_VERSION -> Textos.ENLACE_OTRA_VERSION
    Enlace.RECHAZADO -> Textos.ENLACE_RECHAZADO
    Enlace.FALLO -> Textos.ENLACE_FALLO
}

fun mensajeDe(resultado: GestorRespaldo.Exportacion): String = when (resultado) {
    is GestorRespaldo.Exportacion.Ok -> Textos.avisoRespaldoCreado(resultado.entradas)
    is GestorRespaldo.Exportacion.MaestraIncorrecta -> Textos.AVISO_RESPALDO_MAESTRA_INCORRECTA
    is GestorRespaldo.Exportacion.CerradaPorIntentos -> Textos.AVISO_CERRADA_POR_INTENTOS
    is GestorRespaldo.Exportacion.BovedaCerrada -> Textos.AVISO_RESPALDO_BOVEDA_CERRADA
    is GestorRespaldo.Exportacion.Falla -> resultado.mensaje
}

fun mensajeDe(resultado: GestorRespaldo.Importacion): String = when (resultado) {
    is GestorRespaldo.Importacion.Ok -> buildString {
        append(Textos.avisoImportadas(resultado.agregadas))
        if (resultado.actualizadas > 0) append(" ").append(Textos.avisoActualizadas(resultado.actualizadas))
        if (resultado.omitidas > 0) append(" ").append(Textos.avisoOmitidas(resultado.omitidas))
    }
    is GestorRespaldo.Importacion.ContrasenaIncorrecta -> Textos.AVISO_IMPORTAR_CLAVE_INCORRECTA
    is GestorRespaldo.Importacion.NoEsUnRespaldo -> Textos.AVISO_IMPORTAR_NO_ES_RESPALDO
    is GestorRespaldo.Importacion.BovedaCerrada -> Textos.AVISO_RESPALDO_BOVEDA_CERRADA
    is GestorRespaldo.Importacion.Falla -> resultado.mensaje
}
