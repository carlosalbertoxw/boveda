package com.carlosalbertoxw.boveda.ui

import android.content.Context
import androidx.annotation.StringRes
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.datos.GestorRespaldo
import com.carlosalbertoxw.boveda.seguridad.Apertura
import com.carlosalbertoxw.boveda.sincronizacion.Enlace
import com.carlosalbertoxw.boveda.sincronizacion.Motivo

/**
 * Como se cuenta al usuario lo que devolvieron las capas de abajo.
 *
 * Estaba metido en los `when` del modelo de vista, mezclado con la
 * orquestacion. Separado se lee de un vistazo si un mensaje es claro, se puede
 * probar sin levantar nada, y los textos salen de strings.xml en vez de estar
 * incrustados a mitad de un cuando.
 *
 * Ninguno de estos textos distingue "contrasena mala" de "archivo manipulado":
 * en AES-GCM las dos cosas fallan igual y esta bien que asi sea.
 */

fun mensajeDe(contexto: Context, resultado: Apertura): String? = when (resultado) {
    is Apertura.Ok -> null
    is Apertura.Incorrecta ->
        if (resultado.esperaSegundos > 0) {
            contexto.getString(R.string.aviso_incorrecta_espera, resultado.esperaSegundos)
        } else {
            contexto.getString(R.string.aviso_incorrecta, resultado.fallos)
        }
    is Apertura.EnEspera -> contexto.getString(R.string.aviso_en_espera, resultado.segundos)
    is Apertura.Borrada -> contexto.getString(R.string.aviso_borrada)
    is Apertura.Falla -> resultado.mensaje
}

@StringRes
@Suppress("CyclomaticComplexMethod") // Es una tabla: un texto por motivo.
fun mensajeDe(motivo: Motivo): Int = when (motivo) {
    Motivo.OTRA_VERSION -> R.string.fallo_otra_version
    Motivo.CAMBIADA -> R.string.fallo_cambiada
    Motivo.ES_PRINCIPAL -> R.string.fallo_es_principal
    Motivo.YA_CONECTADO -> R.string.fallo_ya_conectado
    Motivo.NO_ES_PRINCIPAL -> R.string.fallo_no_es_principal
    Motivo.SIN_RED -> R.string.fallo_sin_red
    Motivo.NO_ENCONTRADA -> R.string.fallo_no_encontrada
    Motivo.CODIGO_VENCIDO -> R.string.fallo_codigo_vencido
    Motivo.CODIGO_AJENO -> R.string.fallo_codigo_ajeno
}

/** Que le pasa a la conexion con la principal, o null si esta bien. */
@StringRes
fun mensajeDe(enlace: Enlace): Int? = when (enlace) {
    Enlace.AL_DIA -> null
    Enlace.BUSCANDO -> R.string.enlace_buscando
    Enlace.SIN_CONEXION -> R.string.enlace_sin_conexion
    Enlace.DESVINCULADO -> R.string.enlace_desvinculado
    Enlace.OTRA_VERSION -> R.string.enlace_otra_version
    Enlace.RECHAZADO -> R.string.enlace_rechazado
    Enlace.FALLO -> R.string.enlace_fallo
}

fun mensajeDe(contexto: Context, resultado: GestorRespaldo.Exportacion): String = when (resultado) {
    is GestorRespaldo.Exportacion.Ok ->
        contexto.getString(R.string.aviso_respaldo_creado, resultado.entradas)
    is GestorRespaldo.Exportacion.MaestraIncorrecta ->
        contexto.getString(R.string.aviso_respaldo_maestra_incorrecta)
    is GestorRespaldo.Exportacion.CerradaPorIntentos ->
        contexto.getString(R.string.aviso_cerrada_por_intentos)
    is GestorRespaldo.Exportacion.BovedaCerrada ->
        contexto.getString(R.string.aviso_respaldo_boveda_cerrada)
    is GestorRespaldo.Exportacion.Falla -> resultado.mensaje
}

fun mensajeDe(contexto: Context, resultado: GestorRespaldo.Importacion): String = when (resultado) {
    is GestorRespaldo.Importacion.Ok -> buildString {
        append(contexto.getString(R.string.aviso_importadas, resultado.agregadas))
        if (resultado.actualizadas > 0) {
            append(" ")
            append(contexto.getString(R.string.aviso_actualizadas, resultado.actualizadas))
        }
        if (resultado.omitidas > 0) {
            append(" ")
            append(contexto.getString(R.string.aviso_omitidas, resultado.omitidas))
        }
    }
    is GestorRespaldo.Importacion.ContrasenaIncorrecta ->
        contexto.getString(R.string.aviso_importar_clave_incorrecta)
    is GestorRespaldo.Importacion.NoEsUnRespaldo ->
        contexto.getString(R.string.aviso_importar_no_es_respaldo)
    is GestorRespaldo.Importacion.BovedaCerrada ->
        contexto.getString(R.string.aviso_respaldo_boveda_cerrada)
    is GestorRespaldo.Importacion.Falla -> resultado.mensaje
}
