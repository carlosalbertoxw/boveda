package com.carlosalbertoxw.boveda.datos

import android.content.Context
import android.net.Uri
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.seguridad.EstadoBoveda
import com.carlosalbertoxw.boveda.seguridad.GestorBoveda
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

/**
 * Exportar e importar el respaldo.
 *
 * Esta es la unica parte de la app que toca el mundo exterior, y lo hace por el
 * selector de archivos del sistema: la app no pide permisos de almacenamiento,
 * no ve el disco y no elige donde escribir. Recibe un Uri concreto que el
 * usuario acaba de senalar con el dedo, escribe ahi y se acaba el acceso.
 *
 * Aun asi, en cuanto el archivo existe deja de estar bajo el control de la app.
 * Por eso sale cifrado con su propia contrasena y no en claro: si acaba en la
 * carpeta de descargas, en una copia automatica a la nube o en un chat, sigue
 * siendo un bloque ilegible.
 */
class GestorRespaldo(private val app: Context, private val gestor: GestorBoveda) {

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
        destino: Uri,
        maestra: CharArray,
        contrasenaArchivo: CharArray
    ): Exportacion = withContext(Dispatchers.IO) {
        val db = (gestor.estado.value as? EstadoBoveda.Abierta)?.db
            ?: return@withContext Exportacion.BovedaCerrada

        // Sacar todas las contrasenas de golpe es la operacion mas peligrosa de
        // la app. Se vuelve a pedir la maestra aunque la boveda ya este abierta,
        // y al tercer fallo seguido el gestor la cierra.
        if (!gestor.verificaMaestra(maestra)) {
            return@withContext if (gestor.abierta) {
                Exportacion.MaestraIncorrecta
            } else {
                Exportacion.CerradaPorIntentos
            }
        }

        // Se exporta la boveda entera, papelera incluida, con el historial de
        // cada entrada. Un respaldo que solo llevara lo activo convertiria
        // "restaurar" en un segundo borrado: lo que estaba en la papelera
        // esperando su plazo desapareceria sin que nadie lo decidiera.
        val dao = db.credencialDao()
        val credenciales = dao.listaConPapelera()
        val historial = dao.historialCompleto().groupBy { it.credencialId }
        val entradas = credenciales.map {
            Respaldo.Entrada(it, historial[it.id].orEmpty())
        }
        val archivo = Respaldo.escribe(entradas, contrasenaArchivo)

        try {
            app.contentResolver.openOutputStream(destino, "wt")?.use { it.write(archivo) }
                ?: return@withContext Exportacion.Falla(texto(R.string.error_destino_no_escribible))
        } catch (e: IOException) {
            return@withContext Exportacion.Falla(
                e.message ?: texto(R.string.error_escribir_archivo)
            )
        } catch (e: SecurityException) {
            return@withContext Exportacion.Falla(texto(R.string.error_sin_permiso_escritura))
        }

        Exportacion.Ok(credenciales.size)
    }

    suspend fun importa(
        origen: Uri,
        contrasenaArchivo: CharArray,
        reemplazar: Boolean
    ): Importacion = withContext(Dispatchers.IO) {
        val db = (gestor.estado.value as? EstadoBoveda.Abierta)?.db
            ?: return@withContext Importacion.BovedaCerrada

        val bytes = try {
            app.contentResolver.openInputStream(origen)?.use { flujo ->
                // Se lee un byte de mas que el limite y se corta ahi. Antes se
                // cargaba el archivo entero y solo despues se comparaba con el
                // limite, asi que elegir por error un video en el selector
                // tumbaba el proceso por falta de memoria justo antes de poder
                // mostrar el mensaje que explica el problema.
                val leido = leeHasta(flujo, limiteBytes + 1)
                if (leido.size > limiteBytes) {
                    return@withContext Importacion.Falla(texto(R.string.error_archivo_grande))
                }
                leido
            } ?: return@withContext Importacion.Falla(texto(R.string.error_leer_archivo))
        } catch (e: IOException) {
            return@withContext Importacion.Falla(e.message ?: texto(R.string.error_leer_archivo))
        } catch (e: SecurityException) {
            return@withContext Importacion.Falla(texto(R.string.error_sin_permiso_lectura))
        }

        when (val lectura = Respaldo.lee(bytes, contrasenaArchivo)) {
            is Respaldo.Lectura.ContrasenaIncorrecta -> Importacion.ContrasenaIncorrecta
            is Respaldo.Lectura.NoEsUnRespaldo -> Importacion.NoEsUnRespaldo
            is Respaldo.Lectura.VersionNoSoportada -> Importacion.Falla(
                app.getString(
                    R.string.error_version_no_soportada,
                    lectura.version,
                    Respaldo.VERSION
                )
            )
            is Respaldo.Lectura.Corrupto ->
                Importacion.Falla(app.getString(R.string.error_respaldo_danado, lectura.detalle))
            is Respaldo.Lectura.Ok -> vuelca(db, lectura.entradas, reemplazar)
        }
    }

    private fun texto(id: Int): String = app.getString(id)

    private suspend fun vuelca(
        db: BovedaDatabase,
        entrantes: List<Respaldo.Entrada>,
        reemplazar: Boolean
    ): Importacion {
        val dao = db.credencialDao()

        // Las dos ramas escriben en una sola transaccion: si algo falla a
        // mitad, la boveda queda como estaba y no a medio reemplazar.
        if (reemplazar) {
            dao.reemplazaTodo(entrantes)
            return Importacion.Ok(entrantes.size, 0)
        }

        // Se compara contra la boveda entera, papelera incluida: si solo se
        // mirara lo activo, importar dejaria una copia nueva al lado de la que
        // el usuario acaba de mandar a la papelera, y el borrado se desharia
        // solo sin decir nada. Lo que sigue en la papelera se recupera desde
        // ahi, que es donde el usuario lo dejo.
        val historial = dao.historialCompleto().groupBy { it.credencialId }
        val existentes = dao.listaConPapelera().map {
            Respaldo.Entrada(it, historial[it.id].orEmpty())
        }
        val plan = Fusion.planifica(existentes, entrantes)
        dao.aplicaFusion(plan)
        return Importacion.Ok(plan.nuevas.size, plan.omitidas, plan.actualizadas.size)
    }

    /**
     * Lee como mucho [maximo] bytes. Hace lo que `InputStream.readNBytes`, que
     * en Android solo existe desde la API 33: con minSdk 26, usarlo tumbaba la
     * importacion en Android 8 a 12.
     */
    private fun leeHasta(flujo: InputStream, maximo: Int): ByteArray {
        val salida = ByteArrayOutputStream()
        val trozo = ByteArray(TROZO)
        while (salida.size() < maximo) {
            val leidos = flujo.read(trozo, 0, minOf(trozo.size, maximo - salida.size()))
            if (leidos < 0) break
            salida.write(trozo, 0, leidos)
        }
        return salida.toByteArray()
    }

    private companion object {
        const val TROZO = 8 * 1024
    }
}
