package com.carlosalbertoxw.boveda.seguridad

import android.content.Context
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.datos.BovedaDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.security.GeneralSecurityException
import javax.crypto.Cipher

sealed interface EstadoBoveda {
    /** Primer arranque: todavia no hay contrasena maestra. */
    data object SinConfigurar : EstadoBoveda
    data object Cerrada : EstadoBoveda
    data class Abierta(val db: BovedaDatabase) : EstadoBoveda
}

sealed interface Apertura {
    data object Ok : Apertura

    /** Contrasena incorrecta. [esperaSegundos] > 0 cuando ademas entro el castigo. */
    data class Incorrecta(val fallos: Int, val esperaSegundos: Int) : Apertura
    data class EnEspera(val segundos: Int) : Apertura

    /** Se alcanzo el limite de intentos y la boveda se borro. */
    data object Borrada : Apertura
    data class Falla(val mensaje: String) : Apertura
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
    reloj: Reloj = RelojSistema
) {

    val prefs = PreferenciasBoveda(app)

    /** El freno a la fuerza bruta del desbloqueo: la misma logica que escritorio, en el nucleo. */
    private val freno = Freno(prefs, reloj)

    /** Los fallos al volver a pedir la maestra con la boveda abierta. */
    private val reautenticacion = Reautenticacion()

    private val _estado = MutableStateFlow<EstadoBoveda>(
        if (prefs.estaConfigurada) EstadoBoveda.Cerrada else EstadoBoveda.SinConfigurar
    )
    val estado: StateFlow<EstadoBoveda> = _estado.asStateFlow()

    /**
     * La frase viva mientras la boveda esta abierta. Hace falta guardarla para
     * poder activar la huella o cambiar la maestra sin volver a pedir nada. Se
     * sobreescribe con ceros al bloquear.
     *
     * Se toca desde tres sitios con hilos distintos —Dispatchers.Default al
     * abrir con maestra, IO al abrir con huella y el hilo principal al activar
     * la huella o bloquear—, asi que las lecturas van con @Volatile y todo
     * cambio pasa por [candado]. Es un cerrojo normal y no un Mutex de
     * corrutinas porque [bloquea] y [restablece] no son suspend y las secciones
     * duran lo que tarda asignar un puntero y llenar 32 bytes de ceros.
     */
    @Volatile
    private var fraseViva: ByteArray? = null

    private val candado = Any()

    val abierta: Boolean get() = _estado.value is EstadoBoveda.Abierta

    // --- Alta ------------------------------------------------------------

    suspend fun crea(maestra: CharArray): Apertura = withContext(Dispatchers.Default) {
        // Si quedaron restos de una boveda anterior, el archivo viejo no abriria
        // con la frase nueva. Se limpia para arrancar en limpio.
        BovedaDatabase.borraArchivos(app)

        val aleatoria = Sobre.aleatorio(32)
        val frase = enHex(aleatoria)
        Sobre.borra(aleatoria)
        val sal = Sobre.aleatorio(Kdf.BYTES_SAL)
        val kek = Kdf.deriva(maestra, sal, Kdf.ITERACIONES)
        try {
            prefs.guardaEnvoltura(sal, Kdf.ITERACIONES, Sobre.cierra(kek, frase))
            prefs.sobreBiometrico = null
            freno.registraAcierto()
            AlmacenBiometrico.borraLlave()
        } finally {
            Sobre.borra(kek)
        }
        abreBase(frase)
    }

    // --- Desbloqueo ------------------------------------------------------

    suspend fun abreConMaestra(maestra: CharArray): Apertura = withContext(Dispatchers.Default) {
        val espera = freno.segundosDeEspera()
        if (espera > 0) return@withContext Apertura.EnEspera(espera)

        val sal = prefs.sal
            ?: return@withContext Apertura.Falla(texto(R.string.error_no_configurada))
        val sobre = prefs.sobreMaestra
            ?: return@withContext Apertura.Falla(texto(R.string.error_no_configurada))

        val kek = Kdf.deriva(maestra, sal, prefs.iteraciones)
        val frase = try {
            Sobre.abre(kek, sobre)
        } catch (_: GeneralSecurityException) {
            // La etiqueta GCM no cuadro: la contrasena no es la correcta.
            null
        } finally {
            Sobre.borra(kek)
        }

        if (frase == null) return@withContext registraFallo()

        freno.registraAcierto()
        // La maestra correcta esta en memoria justo ahora y en ningun otro
        // momento: es la unica ocasion de encarecer la derivacion sin pedirle
        // nada al usuario. Sin esto, una boveda creada hoy seguiria con las
        // iteraciones de hoy dentro de diez anos.
        if (prefs.iteraciones < Kdf.ITERACIONES) reenvuelve(maestra, frase)
        abreBase(frase)
    }

    /**
     * Vuelve a envolver la misma frase con sal nueva y las iteraciones
     * actuales. No toca la base: igual que [cambiaMaestra], lo que cambia es
     * la envoltura, no lo envuelto.
     */
    private fun reenvuelve(maestra: CharArray, frase: ByteArray) {
        val salNueva = Sobre.aleatorio(Kdf.BYTES_SAL)
        val kek = Kdf.deriva(maestra, salNueva, Kdf.ITERACIONES)
        try {
            prefs.guardaEnvoltura(salNueva, Kdf.ITERACIONES, Sobre.cierra(kek, frase))
        } finally {
            Sobre.borra(kek)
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
            freno.registraAcierto()
            abreBase(frase)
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
        synchronized(candado) {
            fraseViva?.let { Sobre.borra(it) }
            fraseViva = frase
        }
        reautenticacion.reinicia()
        _estado.value = EstadoBoveda.Abierta(db)
        Apertura.Ok
    } catch (e: Exception) {
        Sobre.borra(frase)
        Apertura.Falla(e.message ?: texto(R.string.aviso_no_se_pudo_abrir))
    } catch (e: LinkageError) {
        // System.loadLibrary("sqlcipher") no lanza una Exception sino un Error,
        // que el catch de arriba no recoge. Si la libreria nativa no carga
        // —instalacion a medias, ABI que no toca— sin esto la app se cae en vez
        // de decir que no pudo abrir la boveda. Y caerse aqui es peor de lo
        // normal: pasa en la pantalla de desbloqueo, sin ninguna explicacion.
        Sobre.borra(frase)
        Apertura.Falla(e.message ?: texto(R.string.aviso_no_se_pudo_abrir))
    }

    // --- Cierre ----------------------------------------------------------

    fun bloquea() {
        val abierta = _estado.value as? EstadoBoveda.Abierta ?: return
        // Primero se anuncia el cierre y solo despues se cierra la base: asi los
        // flujos de la interfaz dejan de escucharla antes de que desaparezca.
        // La carrera que queda la absorbe el catch del modelo de vista.
        _estado.value =
            if (prefs.estaConfigurada) EstadoBoveda.Cerrada else EstadoBoveda.SinConfigurar
        runCatching { abierta.db.close() }
        synchronized(candado) {
            fraseViva?.let { Sobre.borra(it) }
            fraseViva = null
        }
        reautenticacion.reinicia()
    }

    // --- Mantenimiento ---------------------------------------------------

    /**
     * Cambiar la maestra no toca la base: se vuelve a envolver la misma frase
     * con una sal y una llave nuevas. Instantaneo, y sin ventana en la que los
     * datos queden a medio recifrar.
     *
     * Equivocarse con la actual cuenta como un fallo de reautenticacion: al
     * tercero seguido la boveda se cierra (ver [anotaReautenticacion]).
     */
    suspend fun cambiaMaestra(actual: CharArray, nueva: CharArray): Boolean =
        withContext(Dispatchers.Default) {
            val sal = prefs.sal ?: return@withContext false
            val sobre = prefs.sobreMaestra ?: return@withContext false

            val kekVieja = Kdf.deriva(actual, sal, prefs.iteraciones)
            val frase = try {
                Sobre.abre(kekVieja, sobre)
            } catch (_: GeneralSecurityException) {
                null
            } finally {
                Sobre.borra(kekVieja)
            }
            anotaReautenticacion(frase != null)
            if (frase == null) return@withContext false

            val salNueva = Sobre.aleatorio(Kdf.BYTES_SAL)
            val kekNueva = Kdf.deriva(nueva, salNueva, Kdf.ITERACIONES)
            try {
                prefs.guardaEnvoltura(salNueva, Kdf.ITERACIONES, Sobre.cierra(kekNueva, frase))
            } finally {
                Sobre.borra(kekNueva, frase)
            }
            true
        }

    /**
     * Comprueba la maestra sin abrir nada. Se usa para autorizar acciones
     * graves con la boveda ya abierta —exportar todo o activar la huella—,
     * donde el atacante posible es alguien que agarro el telefono desbloqueado.
     *
     * Por eso mismo no puede servir para probar maestras sin limite: al tercer
     * fallo seguido la boveda se cierra. Quien llama sabe que paso eso porque
     * [abierta] pasa a false.
     */
    suspend fun verificaMaestra(maestra: CharArray): Boolean = withContext(Dispatchers.Default) {
        val sal = prefs.sal ?: return@withContext false
        val sobre = prefs.sobreMaestra ?: return@withContext false
        val kek = Kdf.deriva(maestra, sal, prefs.iteraciones)
        val correcta = try {
            Sobre.abre(kek, sobre).also { Sobre.borra(it) }
            true
        } catch (_: GeneralSecurityException) {
            false
        } finally {
            Sobre.borra(kek)
        }
        anotaReautenticacion(correcta)
        correcta
    }

    /**
     * Los dialogos que vuelven a pedir la maestra no pasan por el freno del
     * desbloqueo, y no deben: la boveda esta abierta. Pero al tercer fallo
     * seguido se cierra, y para volver hay que desbloquearla, donde el freno
     * si manda. No cuenta para el borrado tras N fallos.
     */
    private fun anotaReautenticacion(correcta: Boolean) {
        if (reautenticacion.anota(correcta)) bloquea()
    }

    /** Envuelve la frase viva con la llave del Keystore ya autenticada. */
    fun activaBiometrico(cifradorAutenticado: Cipher): Boolean {
        val frase = synchronized(candado) { fraseViva } ?: return false
        return runCatching {
            prefs.sobreBiometrico = cifradorAutenticado.iv + cifradorAutenticado.doFinal(frase)
            true
        }.getOrElse {
            prefs.apagaBiometrico()
            false
        }
    }

    /** Borrado total e irreversible: base, envolturas y llave del Keystore. */
    fun restablece() {
        (_estado.value as? EstadoBoveda.Abierta)?.db?.let { runCatching { it.close() } }
        synchronized(candado) {
            fraseViva?.let { Sobre.borra(it) }
            fraseViva = null
        }
        BovedaDatabase.borraArchivos(app)
        AlmacenBiometrico.borraLlave()
        prefs.borraTodo()
        _estado.value = EstadoBoveda.SinConfigurar
    }

    // --- Freno a la fuerza bruta -----------------------------------------

    /**
     * Cuanto falta para volver a aceptar intentos. La logica —los dos relojes,
     * el reinicio que vuelve a armar el castigo— vive en el nucleo ([Freno]) y
     * es la misma que en escritorio; las propiedades estan probadas en
     * FrenoTest y, contra las preferencias de verdad, en CandadoTest.
     */
    fun segundosDeEspera(): Int = freno.segundosDeEspera()

    private fun registraFallo(): Apertura = when (val fallo = freno.registraFallo()) {
        is Freno.Fallo.Borrar -> {
            restablece()
            Apertura.Borrada
        }
        is Freno.Fallo.Castigo -> Apertura.Incorrecta(fallo.fallos, fallo.segundos)
    }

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
