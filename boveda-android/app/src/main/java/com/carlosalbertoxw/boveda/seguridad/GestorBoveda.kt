package com.carlosalbertoxw.boveda.seguridad

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.carlosalbertoxw.boveda.Fallos
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.datos.AlmacenRoom
import com.carlosalbertoxw.boveda.datos.BovedaDatabase
import com.carlosalbertoxw.boveda.datos.CredencialDao
import com.carlosalbertoxw.boveda.datos.Papelera
import com.carlosalbertoxw.boveda.sincronizacion.Sincronizacion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File
import java.security.GeneralSecurityException
import javax.crypto.Cipher

sealed interface EstadoBoveda {
    /** Primer arranque: todavia no hay contrasena maestra. */
    data object SinConfigurar : EstadoBoveda
    data object Cerrada : EstadoBoveda

    /** Hay una boveda, pero le falta una de sus dos piezas y asi no se puede abrir. */
    data class Incompleta(val falta: Pieza) : EstadoBoveda
    data class Abierta(val db: BovedaDatabase, val sincronizacion: Sincronizacion) : EstadoBoveda
}

/**
 * El guardian de la boveda: todo lo que abre, cierra o rehace la caja pasa por aqui.
 *
 * El esquema es de dos niveles, que es como lo hacen los gestores serios:
 *
 *   contrasena maestra --PBKDF2--> llave de envoltura --AES-GCM--> frase de la base
 *   huella --Keystore/TEE--------> llave de envoltura --AES-GCM--> frase de la base
 *
 * La base se cifra con una frase larga y aleatoria, no con tu contrasena. Eso
 * tiene dos consecuencias practicas: cambiar la contrasena maestra cuesta
 * milisegundos (solo se vuelve a envolver la misma frase, no se recifra la base),
 * y la huella y la contrasena son dos caminos independientes a la misma frase,
 * asi que perder uno no te deja fuera.
 */
class GestorBoveda(
    private val app: Context,
    private val reloj: Reloj = RelojSistema,
    /** Si la app esta a la vista. En segundo plano no se le pregunta nada a la principal. */
    private val alFrente: StateFlow<Boolean> = MutableStateFlow(true)
) {

    val prefs = PreferenciasBoveda(app)

    /** Lo ultimo que fallo sin esperarlo. Se ve y se borra desde Ajustes. */
    val fallos = Fallos(File(app.filesDir, Fallos.NOMBRE), reloj::pared)

    /** De la maestra a la frase de la base, con el freno a la fuerza bruta. */
    private val candado = Candado(prefs, reloj)

    private val _estado = MutableStateFlow(enDisco())
    val estado: StateFlow<EstadoBoveda> = _estado.asStateFlow()

    /**
     * La frase viva mientras la boveda esta abierta. Hace falta guardarla para
     * poder activar la huella o cambiar la maestra sin volver a pedir nada. Se
     * sobreescribe con ceros al bloquear.
     *
     * Se toca desde tres sitios con hilos distintos —Dispatchers.Default al
     * abrir con maestra, IO al abrir con huella y el hilo principal al activar
     * la huella o bloquear—, asi que las lecturas van con @Volatile y todo
     * cambio pasa por [cerrojo]. Es un cerrojo normal y no un Mutex de
     * corrutinas porque [bloquea] y [restablece] no son suspend y las secciones
     * duran lo que tarda asignar un puntero y llenar 32 bytes de ceros.
     */
    @Volatile
    private var fraseViva: ByteArray? = null

    private val cerrojo = Any()

    val abierta: Boolean get() = _estado.value is EstadoBoveda.Abierta

    /** Que hay guardado, con la boveda cerrada. */
    private fun enDisco(): EstadoBoveda {
        val falta = piezaQueFalta(hayDatos = BovedaDatabase.existe(app), hayEnvoltura = prefs.estaConfigurada)
        return when {
            falta != null -> EstadoBoveda.Incompleta(falta)
            prefs.estaConfigurada -> EstadoBoveda.Cerrada
            else -> EstadoBoveda.SinConfigurar
        }
    }

    // --- Alta ------------------------------------------------------------

    /** Solo estrena donde no hay nada: lo que hubiera de otra boveda no se toca. */
    suspend fun crea(maestra: CharArray): Apertura = withContext(Dispatchers.Default) {
        val hay = enDisco()
        if (hay != EstadoBoveda.SinConfigurar) {
            _estado.value = hay
            return@withContext Apertura.Falla(texto(R.string.error_ya_hay_boveda))
        }
        val aleatoria = Sobre.aleatorio(32)
        val frase = enHex(aleatoria)
        Sobre.borra(aleatoria)
        val resultado = try {
            candado.estrena(maestra, frase)
            abreBase(frase)
        } catch (e: Exception) {
            Sobre.borra(frase)
            borraTodo()
            throw e
        }
        // Lo que quedo a medias es de este intento: sin quitarlo no se podria repetir.
        if (resultado != Apertura.Ok) borraTodo()
        resultado
    }

    // --- Desbloqueo ------------------------------------------------------

    suspend fun abreConMaestra(maestra: CharArray): Apertura = withContext(Dispatchers.Default) {
        when (val intento = candado.intenta(maestra)) {
            is Candado.Intento.Abierto -> abreLaQueHay(intento.frase)
            is Candado.Intento.EnEspera -> Apertura.EnEspera(intento.segundos)
            is Candado.Intento.Incorrecta -> Apertura.Incorrecta(intento.fallos, intento.segundos)
            Candado.Intento.SinEnvoltura -> Apertura.Falla(texto(R.string.error_no_configurada))
            Candado.Intento.Borrar -> {
                restablece()
                Apertura.Borrada
            }
        }
    }

    /**
     * Segundo camino a la misma frase. Recibe el Cipher que BiometricPrompt ya
     * autentico: si no hubo huella valida, el hardware habria hecho fallar el
     * doFinal, asi que llegar aqui con el descifrado hecho ya es la prueba.
     */
    suspend fun abreConBiometrico(cifradorAutenticado: Cipher): Apertura =
        withContext(Dispatchers.IO) {
            val sobre = prefs.sobreBiometrico
                ?: return@withContext Apertura.Falla(texto(R.string.error_atajo_inactivo))
            val frase = try {
                cifradorAutenticado.doFinal(sobre, Sobre.BYTES_IV, sobre.size - Sobre.BYTES_IV)
            } catch (_: GeneralSecurityException) {
                prefs.apagaBiometrico()
                return@withContext Apertura.Falla(
                    texto(R.string.error_atajo_invalido)
                )
            }
            candado.seAbrio()
            abreLaQueHay(frase)
        }

    /** Room crearia una base vacia si no estuviera, y pareceria que se perdio todo. */
    private fun abreLaQueHay(frase: ByteArray): Apertura {
        if (BovedaDatabase.existe(app)) return abreBase(frase)
        Sobre.borra(frase)
        _estado.value = EstadoBoveda.Incompleta(Pieza.DATOS)
        return Apertura.Falla(texto(R.string.aviso_no_se_pudo_abrir))
    }

    private fun abreBase(frase: ByteArray): Apertura = try {
        // Copia defensiva: SupportOpenHelperFactory pone en ceros el arreglo que
        // recibe en cuanto abre la base, y aqui hace falta conservar la frase
        // para poder activar la huella o cambiar la maestra despues.
        val db = BovedaDatabase.abre(app, frase.copyOf())
        // Room abre en diferido, en la primera consulta. Se fuerza la apertura
        // aqui, que ya vamos fuera del hilo principal, para que un archivo
        // corrupto falle ahora y no a media pantalla de listado.
        db.openHelper.writableDatabase
        synchronized(cerrojo) {
            fraseViva?.let { Sobre.borra(it) }
            fraseViva = frase
        }
        candado.reinicia()
        val sincronizacion = Sincronizacion(
            almacen = AlmacenRoom(db),
            nombreDelEquipo = nombreDelTelefono(),
            // Un telefono se conecta a la principal, pero no puede serlo: el sistema
            // duerme lo que no esta a la vista, y los demas se quedarian sin guardar.
            servidor = null,
            alFrente = alFrente,
            reloj = reloj::pared,
            anota = fallos::anota
        )
        _estado.value = EstadoBoveda.Abierta(db, sincronizacion)
        sincronizacion.arranca()
        Apertura.Ok
    } catch (e: Exception) {
        Sobre.borra(frase)
        fallos.anota("abrir la boveda", e)
        Apertura.Falla(texto(R.string.aviso_no_se_pudo_abrir))
    } catch (e: LinkageError) {
        // System.loadLibrary("sqlcipher") no lanza una Exception sino un Error,
        // que el catch de arriba no recoge. Si la libreria nativa no carga
        // —instalacion a medias, ABI que no toca— sin esto la app se cae en vez
        // de decir que no pudo abrir la boveda. Y caerse aqui es peor de lo
        // normal: pasa en la pantalla de desbloqueo, sin ninguna explicacion.
        Sobre.borra(frase)
        fallos.anota("cargar SQLCipher", e)
        Apertura.Falla(texto(R.string.aviso_no_se_pudo_abrir))
    }

    /** El que le puso su dueno, que es el que va a reconocer en la lista de la principal. */
    private fun nombreDelTelefono(): String =
        Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: Build.MODEL

    /**
     * La unica puerta para cambiar lo que hay en la boveda. En un equipo conectado
     * a otra app principal, lo que entre por otro lado no le llegaria nunca: por eso
     * ninguna pantalla escribe en el DAO por su cuenta.
     *
     * [bloque] recibe la hora con la que hay que fechar el cambio. Devuelve null si
     * la boveda ya no esta abierta; si [bloque] lanza, no queda nada de lo que hizo.
     */
    suspend fun <T : Any> escribe(bloque: suspend (dao: CredencialDao, ahora: Long) -> T): T? {
        val abierta = _estado.value as? EstadoBoveda.Abierta ?: return null
        val sincronizacion = abierta.sincronizacion
        return sincronizacion.enTransaccion { bloque(abierta.db.credencialDao(), sincronizacion.ahora()) }
    }

    /** Lo que ya cumplio su plazo en la papelera. De lo compartido se encarga la principal. */
    suspend fun purga() {
        val abierta = _estado.value as? EstadoBoveda.Abierta ?: return
        if (abierta.sincronizacion.dependeDeOtra()) return
        escribe { dao, ahora -> dao.purga(Papelera.limite(ahora)) }
    }

    // --- Cierre ----------------------------------------------------------

    fun bloquea() {
        val abierta = _estado.value as? EstadoBoveda.Abierta ?: return
        // Primero se anuncia el cierre y solo despues se cierra la base: asi los
        // flujos de la interfaz dejan de escucharla antes de que desaparezca.
        // La carrera que queda la absorbe el catch del modelo de vista.
        _estado.value = enDisco()
        abierta.sincronizacion.cierra()
        runCatching { abierta.db.close() }
        synchronized(cerrojo) {
            fraseViva?.let { Sobre.borra(it) }
            fraseViva = null
        }
        candado.reinicia()
    }

    // --- Mantenimiento ---------------------------------------------------

    /** Ver [Candado.cambia]. Al tercer fallo seguido la boveda se cierra: [abierta] pasa a false. */
    suspend fun cambiaMaestra(actual: CharArray, nueva: CharArray): Boolean =
        withContext(Dispatchers.Default) { candado.cambia(actual, nueva, alPasarse = ::bloquea) }

    /** Ver [Candado.verifica]. Al tercer fallo seguido la boveda se cierra: [abierta] pasa a false. */
    suspend fun verificaMaestra(maestra: CharArray): Boolean =
        withContext(Dispatchers.Default) { candado.verifica(maestra, alPasarse = ::bloquea) }

    /** Envuelve la frase viva con la llave del Keystore ya autenticada. */
    fun activaBiometrico(cifradorAutenticado: Cipher): Boolean {
        val frase = synchronized(cerrojo) { fraseViva } ?: return false
        return runCatching {
            prefs.sobreBiometrico = cifradorAutenticado.iv + cifradorAutenticado.doFinal(frase)
            true
        }.getOrElse {
            prefs.apagaBiometrico()
            false
        }
    }

    /** Borrado total e irreversible: base, envolturas, llave del Keystore y lo anotado de los fallos. */
    fun restablece() {
        (_estado.value as? EstadoBoveda.Abierta)?.let {
            it.sincronizacion.cierra()
            runCatching { it.db.close() }
        }
        synchronized(cerrojo) {
            fraseViva?.let { Sobre.borra(it) }
            fraseViva = null
        }
        borraTodo()
        fallos.borra()
        _estado.value = EstadoBoveda.SinConfigurar
    }

    private fun borraTodo() {
        BovedaDatabase.borraArchivos(app)
        AlmacenBiometrico.borraLlave()
        prefs.borraTodo()
    }

    /** Cuanto falta para volver a aceptar intentos. Ver [Freno]. */
    fun segundosDeEspera(): Int = candado.segundosDeEspera()

    private fun texto(id: Int): String = app.getString(id)

    /**
     * La frase de SQLCipher en hexadecimal, escrita directamente en bytes. Antes
     * pasaba por un String (y por 32 mas, de dos caracteres cada uno), que no se
     * pueden poner en ceros: justo lo que [BovedaDatabase.abre] evita al recibir
     * la frase como ByteArray.
     */
    private fun enHex(bytes: ByteArray): ByteArray {
        val salida = ByteArray(bytes.size * 2)
        bytes.forEachIndexed { i, byte ->
            val valor = byte.toInt() and 0xFF
            salida[i * 2] = DIGITOS_HEX[valor ushr 4]
            salida[i * 2 + 1] = DIGITOS_HEX[valor and 0x0F]
        }
        return salida
    }

    companion object {
        /** Techo del castigo, y por tanto techo de cualquier espera posible. */
        const val CASTIGO_MAXIMO = Freno.CASTIGO_MAXIMO

        private val DIGITOS_HEX = "0123456789abcdef".toByteArray(Charsets.US_ASCII)
    }
}
