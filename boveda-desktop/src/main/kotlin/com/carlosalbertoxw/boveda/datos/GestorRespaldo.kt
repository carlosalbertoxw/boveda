package com.carlosalbertoxw.boveda.datos

import com.carlosalbertoxw.boveda.Textos
import com.carlosalbertoxw.boveda.seguridad.EstadoBoveda
import com.carlosalbertoxw.boveda.seguridad.GestorBoveda
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Exportar e importar el respaldo.
 *
 * Esta es la unica parte de la app que toca archivos fuera de su carpeta, y lo
 * hace por el selector de archivos del sistema: la app no recorre el disco ni
 * elige donde escribir. Recibe una ruta concreta que el usuario acaba de
 * senalar, escribe ahi y se acaba.
 *
 * Aun asi, en cuanto el archivo existe deja de estar bajo el control de la app.
 * Por eso sale cifrado con su propia contrasena y no en claro: si acaba en la
 * carpeta de descargas, en una carpeta sincronizada con la nube o en un chat,
 * sigue siendo un bloque ilegible.
 *
 * El formato es exactamente el de la app de Android ([Respaldo]): un archivo
 * exportado en el telefono se importa aqui, y al reves.
 */
class GestorRespaldo(private val gestor: GestorBoveda) {

    /** Tope defensivo: un respaldo real pesa kilobytes, no megabytes. */
    private val limiteBytes = 16 * 1024 * 1024

    sealed interface Exportacion {
        data class Ok(val entradas: Int) : Exportacion
        data object MaestraIncorrecta : Exportacion

        /** Tercera maestra equivocada seguida: la boveda se cerro. */
        data object CerradaPorIntentos : Exportacion
        data object BovedaCerrada : Exportacion
        data class Falla(val mensaje: String) : Exportacion
    }

    sealed interface Importacion {
        data class Ok(
            val agregadas: Int,
            val omitidas: Int,
            val actualizadas: Int = 0
        ) : Importacion
        data object ContrasenaIncorrecta : Importacion
        data object NoEsUnRespaldo : Importacion
        data object BovedaCerrada : Importacion
        data class Falla(val mensaje: String) : Importacion
    }

    suspend fun exporta(
        destino: Path,
        maestra: CharArray,
        contrasenaArchivo: CharArray
    ): Exportacion = withContext(Dispatchers.IO) {
        val db = (gestor.estado.value as? EstadoBoveda.Abierta)?.db
            ?: return@withContext Exportacion.BovedaCerrada

        // Sacar todas las contrasenas de golpe es la operacion mas peligrosa de
        // la app. Se vuelve a pedir la maestra aunque la boveda ya este abierta.
        if (!gestor.verificaMaestra(maestra)) {
            // Al tercer fallo seguido el gestor cierra la boveda.
            return@withContext if (gestor.abierta) {
                Exportacion.MaestraIncorrecta
            } else {
                Exportacion.CerradaPorIntentos
            }
        }

        val entradas = try {
            db.credencialDao().entradas()
        } catch (_: IllegalStateException) {
            return@withContext Exportacion.BovedaCerrada
        }
        val archivo = Respaldo.escribe(entradas, contrasenaArchivo)

        try {
            // Temporal y renombrado: si el disco se llena a mitad, el respaldo
            // anterior con ese nombre no queda sustituido por uno truncado.
            ArchivoSeguro.escribe(destino, archivo, privado = false)
        } catch (_: AccessDeniedException) {
            return@withContext Exportacion.Falla(Textos.ERROR_SIN_PERMISO_ESCRITURA)
        } catch (e: IOException) {
            gestor.fallos.anota("exportar un respaldo", e)
            return@withContext Exportacion.Falla(Textos.ERROR_ESCRIBIR_ARCHIVO)
        } catch (_: SecurityException) {
            return@withContext Exportacion.Falla(Textos.ERROR_SIN_PERMISO_ESCRITURA)
        }

        Exportacion.Ok(entradas.size)
    }

    suspend fun importa(
        origen: Path,
        contrasenaArchivo: CharArray,
        reemplazar: Boolean
    ): Importacion = withContext(Dispatchers.IO) {
        if (!gestor.abierta) return@withContext Importacion.BovedaCerrada

        val bytes = try {
            Files.newInputStream(origen).use { flujo ->
                // Se lee un byte de mas que el limite y se corta ahi: elegir por
                // error un video no debe tumbar la app por falta de memoria
                // justo antes de poder explicar el problema.
                val leido = flujo.readNBytes(limiteBytes + 1)
                if (leido.size > limiteBytes) {
                    return@withContext Importacion.Falla(Textos.ERROR_ARCHIVO_GRANDE)
                }
                leido
            }
        } catch (_: AccessDeniedException) {
            return@withContext Importacion.Falla(Textos.ERROR_SIN_PERMISO_LECTURA)
        } catch (e: IOException) {
            gestor.fallos.anota("leer un respaldo", e)
            return@withContext Importacion.Falla(Textos.ERROR_LEER_ARCHIVO)
        } catch (_: SecurityException) {
            return@withContext Importacion.Falla(Textos.ERROR_SIN_PERMISO_LECTURA)
        }

        when (val lectura = Respaldo.lee(bytes, contrasenaArchivo)) {
            is Respaldo.Lectura.ContrasenaIncorrecta -> Importacion.ContrasenaIncorrecta
            is Respaldo.Lectura.NoEsUnRespaldo -> Importacion.NoEsUnRespaldo
            is Respaldo.Lectura.VersionNoSoportada -> Importacion.Falla(
                Textos.errorVersionNoSoportada(lectura.version, Respaldo.VERSION)
            )
            is Respaldo.Lectura.Corrupto ->
                Importacion.Falla(Textos.errorRespaldoDanado(lectura.detalle))
            is Respaldo.Lectura.Ok -> guarda(lectura.entradas, reemplazar)
        }
    }

    private suspend fun guarda(entradas: List<Respaldo.Entrada>, reemplazar: Boolean): Importacion = try {
        gestor.escribe { dao, _ -> dao.importa(entradas, reemplazar) }
            ?.let { Importacion.Ok(it.agregadas, it.omitidas, it.actualizadas) }
            ?: Importacion.BovedaCerrada
    } catch (_: IllegalStateException) {
        Importacion.BovedaCerrada
    }
}
