package com.carlosalbertoxw.boveda.seguridad

import com.carlosalbertoxw.boveda.Explicado
import com.carlosalbertoxw.boveda.Fallos
import com.carlosalbertoxw.boveda.Textos
import com.carlosalbertoxw.boveda.datos.AlmacenBoveda
import com.carlosalbertoxw.boveda.datos.BaseBoveda
import com.carlosalbertoxw.boveda.datos.CredencialDao
import com.carlosalbertoxw.boveda.datos.Papelera
import com.carlosalbertoxw.boveda.escritorio.NombreDelEquipo
import com.carlosalbertoxw.boveda.escritorio.ServidorHttps
import com.carlosalbertoxw.boveda.sincronizacion.Servidor
import com.carlosalbertoxw.boveda.sincronizacion.Sincronizacion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.security.GeneralSecurityException

sealed interface EstadoBoveda {
    /** Primer arranque: todavia no hay contrasena maestra. */
    data object SinConfigurar : EstadoBoveda
    data object Cerrada : EstadoBoveda

    /** Hay una boveda, pero le falta uno de sus dos archivos y asi no se puede abrir. */
    data class Incompleta(val falta: Pieza) : EstadoBoveda
    data class Abierta(val db: BaseBoveda, val sincronizacion: Sincronizacion) : EstadoBoveda
}

/**
 * El guardian de la boveda: todo lo que abre, cierra o rehace la caja pasa por aqui.
 *
 * El esquema es de dos niveles, igual que en Android:
 *
 *   contrasena maestra --PBKDF2--> llave de envoltura --AES-GCM--> frase de la base
 *
 * La base se cifra con una frase larga y aleatoria, no con tu contrasena. Por
 * eso cambiar la contrasena maestra cuesta milisegundos: solo se vuelve a
 * envolver la misma frase, no se recifra la base.
 *
 * Lo que no existe en escritorio es el segundo camino, la huella. En Android la
 * llave del atajo vive en el chip seguro y el hardware se niega a usarla sin
 * una huella valida. Desde la JVM no hay una API equivalente comun a Windows
 * Hello, Touch ID y Linux, y guardar la frase en el llavero del sistema sin esa
 * atadura al hardware seria un atajo mas debil que la maestra que pretende
 * sustituir. Se prefirio no ofrecerlo.
 */
class GestorBoveda(
    private val directorio: Path,
    private val reloj: Reloj = RelojSistema,
    private val servidor: Servidor? = ServidorHttps()
) {

    val prefs = PreferenciasBoveda(directorio)

    /** Lo ultimo que fallo sin esperarlo. Se ve y se borra desde Ajustes. */
    val fallos = Fallos(directorio.resolve(Fallos.NOMBRE).toFile(), reloj::pared)

    /** De la maestra a la frase de la base, con el freno a la fuerza bruta. */
    private val candado = Candado(prefs, reloj)

    private val _estado = MutableStateFlow(enDisco())
    val estado: StateFlow<EstadoBoveda> = _estado.asStateFlow()

    val abierta: Boolean get() = _estado.value is EstadoBoveda.Abierta

    /** Donde viven los archivos cifrados, para contarselo al usuario en Ajustes. */
    val carpeta: Path get() = directorio

    /** Que hay en el disco, con la boveda cerrada. */
    private fun enDisco(): EstadoBoveda {
        val falta = piezaQueFalta(hayDatos = BaseBoveda.existe(directorio), hayEnvoltura = prefs.estaConfigurada)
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
            return@withContext Apertura.Falla(Textos.ERROR_YA_HAY_BOVEDA)
        }
        val frase = Sobre.aleatorio(BYTES_FRASE)
        val resultado = try {
            candado.estrena(maestra, frase)
            abreBase(frase, BaseBoveda::crea)
        } catch (e: Exception) {
            Sobre.borra(frase)
            prefs.borraTodo()
            throw e
        }
        // Sin base, la envoltura no sirve de nada y no dejaria repetir el intento.
        if (resultado != Apertura.Ok) prefs.borraTodo()
        resultado
    }

    // --- Desbloqueo ------------------------------------------------------

    suspend fun abreConMaestra(maestra: CharArray): Apertura = withContext(Dispatchers.Default) {
        when (val intento = candado.intenta(maestra)) {
            is Candado.Intento.Abierto -> abreBase(intento.frase, BaseBoveda::abre)
            is Candado.Intento.EnEspera -> Apertura.EnEspera(intento.segundos)
            is Candado.Intento.Incorrecta -> Apertura.Incorrecta(intento.fallos, intento.segundos)
            Candado.Intento.SinEnvoltura -> Apertura.Falla(Textos.ERROR_NO_CONFIGURADA)
            Candado.Intento.Borrar -> {
                restablece()
                Apertura.Borrada
            }
        }
    }

    /**
     * La frase solo vive dentro de [BaseBoveda] mientras la boveda esta abierta
     * (le hace falta para escribir cada cambio) y se pone en ceros al cerrar.
     * A diferencia de Android, aqui no se guarda otra copia: sin huella que
     * activar, nadie mas la necesita.
     */
    private fun abreBase(frase: ByteArray, obten: (Path, ByteArray) -> BaseBoveda): Apertura = try {
        val db = obten(directorio, frase.copyOf())
        candado.reinicia()
        val sincronizacion = Sincronizacion(
            almacen = AlmacenBoveda(db),
            nombreDelEquipo = NombreDelEquipo.obten(),
            servidor = servidor,
            reloj = reloj::pared,
            anota = fallos::anota
        )
        _estado.value = EstadoBoveda.Abierta(db, sincronizacion)
        sincronizacion.arranca()
        Apertura.Ok
    } catch (_: GeneralSecurityException) {
        Apertura.Falla(Textos.ERROR_BASE_ILEGIBLE)
    } catch (_: NoSuchFileException) {
        // Se fue con la app abierta. La pantalla cuenta que falta.
        _estado.value = EstadoBoveda.Incompleta(Pieza.DATOS)
        Apertura.Falla(Textos.AVISO_NO_SE_PUDO_ABRIR)
    } catch (e: Explicado) {
        Apertura.Falla(e.message)
    } catch (e: Exception) {
        fallos.anota("abrir la boveda", e)
        Apertura.Falla(Textos.AVISO_NO_SE_PUDO_ABRIR)
    } finally {
        Sobre.borra(frase)
    }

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
        _estado.value = enDisco()
        abierta.sincronizacion.cierra()
        abierta.db.cierra()
        candado.reinicia()
    }

    // --- Mantenimiento ---------------------------------------------------

    /** Ver [Candado.cambia]. Al tercer fallo seguido la boveda se cierra: [abierta] pasa a false. */
    suspend fun cambiaMaestra(actual: CharArray, nueva: CharArray): Boolean =
        withContext(Dispatchers.Default) { candado.cambia(actual, nueva, alPasarse = ::bloquea) }

    /** Ver [Candado.verifica]. Al tercer fallo seguido la boveda se cierra: [abierta] pasa a false. */
    suspend fun verificaMaestra(maestra: CharArray): Boolean =
        withContext(Dispatchers.Default) { candado.verifica(maestra, alPasarse = ::bloquea) }

    /** Borrado total e irreversible: base, envoltura y lo anotado de los fallos. */
    fun restablece() {
        (_estado.value as? EstadoBoveda.Abierta)?.let {
            it.sincronizacion.cierra()
            it.db.cierra()
        }
        BaseBoveda.borraArchivos(directorio)
        prefs.borraTodo()
        fallos.borra()
        _estado.value = EstadoBoveda.SinConfigurar
    }

    // --- Boveda incompleta -----------------------------------------------

    /** Por si ya se devolvio a su carpeta el archivo que faltaba. */
    fun vuelveAMirar() {
        if (_estado.value !is EstadoBoveda.Incompleta) return
        prefs.relee()
        _estado.value = enDisco()
    }

    /**
     * Empieza una boveda nueva dejando lo que quedaba de la anterior en la misma
     * carpeta, con otro nombre: si algun dia aparece el archivo que falta, todavia se
     * puede abrir.
     */
    fun empiezaDeNuevo() {
        if (_estado.value !is EstadoBoveda.Incompleta) return
        val sufijo = ".anterior-${reloj.pared()}"
        listOf(BaseBoveda.NOMBRE, PreferenciasBoveda.ARCHIVO).map(directorio::resolve).filter(Files::exists).forEach {
            Files.move(it, it.resolveSibling("${it.fileName}$sufijo"))
        }
        prefs.relee()
        _estado.value = enDisco()
    }

    /** Cuanto falta para volver a aceptar intentos. Ver [Freno]. */
    fun segundosDeEspera(): Int = candado.segundosDeEspera()

    companion object {
        /** Techo del castigo, y por tanto techo de cualquier espera posible. */
        const val CASTIGO_MAXIMO = Freno.CASTIGO_MAXIMO

        /** 256 bits: la llave AES de la base sale directamente de aqui. */
        private const val BYTES_FRASE = 32
    }
}
