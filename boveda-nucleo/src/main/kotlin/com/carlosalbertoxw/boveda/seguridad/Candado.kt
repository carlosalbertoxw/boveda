package com.carlosalbertoxw.boveda.seguridad

import java.security.GeneralSecurityException

/** Como acabo un intento de abrir la boveda. */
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
 * Una boveda son dos cosas, y ninguna sirve sin la otra: los datos cifrados y la
 * envoltura con la frase que los abre.
 */
enum class Pieza { DATOS, ENVOLTURA }

/** La pieza que falta de una boveda, o null si estan las dos o no hay ninguna. */
fun piezaQueFalta(hayDatos: Boolean, hayEnvoltura: Boolean): Pieza? = when {
    hayDatos == hayEnvoltura -> null
    hayDatos -> Pieza.ENVOLTURA
    else -> Pieza.DATOS
}

/** Donde guarda cada app la envoltura: la sal, las iteraciones y el sobre con la frase. */
interface EstadoCandado : EstadoFreno {
    val sal: ByteArray?
    val iteraciones: Int
    val sobreMaestra: ByteArray?

    /** Las tres cosas en una sola escritura: el sobre solo se abre con su sal y sus iteraciones. */
    fun guardaEnvoltura(sal: ByteArray, iteraciones: Int, sobre: ByteArray)
}

/**
 * El camino de la contrasena maestra a la frase de la base.
 *
 * ```
 * maestra --PBKDF2--> llave de envoltura --AES-GCM--> frase de la base
 * ```
 *
 * La base se cifra con una frase larga y aleatoria, no con la maestra. Por eso
 * cambiarla cuesta milisegundos: se vuelve a envolver la misma frase y no se
 * recifra nada.
 *
 * Aqui no se sabe que hay detras de la frase: abrir la base, cerrarla y decir en
 * que estado esta es cosa del `GestorBoveda` de cada app. Lo que devuelve una frase
 * la entrega en propiedad, y quien la recibe la pone en ceros.
 */
class Candado(private val guardado: EstadoCandado, reloj: Reloj) {

    /** Lo que da un intento de abrir. */
    sealed interface Intento {
        class Abierto(val frase: ByteArray) : Intento
        data class EnEspera(val segundos: Int) : Intento
        data class Incorrecta(val fallos: Int, val segundos: Int) : Intento

        /** Se llego al limite de intentos: hay que borrar todo. */
        data object Borrar : Intento
        data object SinEnvoltura : Intento
    }

    private val freno = Freno(guardado, reloj)
    private val reautenticacion = Reautenticacion()

    fun segundosDeEspera(): Int = freno.segundosDeEspera()

    /** Guarda [frase] envuelta con una maestra que estrena boveda. */
    fun estrena(maestra: CharArray, frase: ByteArray) {
        envuelve(maestra, frase)
        freno.registraAcierto()
    }

    fun intenta(maestra: CharArray): Intento {
        val espera = freno.segundosDeEspera()
        if (espera > 0) return Intento.EnEspera(espera)
        if (guardado.sal == null || guardado.sobreMaestra == null) return Intento.SinEnvoltura

        val frase = desenvuelve(maestra) ?: return when (val fallo = freno.registraFallo()) {
            is Freno.Fallo.Borrar -> Intento.Borrar
            is Freno.Fallo.Castigo -> Intento.Incorrecta(fallo.fallos, fallo.segundos)
        }
        freno.registraAcierto()
        // La maestra correcta esta en memoria justo ahora y en ningun otro momento: es
        // la unica ocasion de encarecer la derivacion sin pedirle nada al usuario. Sin
        // esto, una boveda de hoy seguiria con las iteraciones de hoy en diez anos.
        if (guardado.iteraciones < Kdf.ITERACIONES) envuelve(maestra, frase)
        return Intento.Abierto(frase)
    }

    /** Se entro por otro camino que no es la maestra, como la huella. */
    fun seAbrio() = freno.registraAcierto()

    // --- Con la boveda abierta -------------------------------------------

    /**
     * Cambia la maestra sin tocar la base. Devuelve si la actual era correcta.
     *
     * [alPasarse] corre al tercer fallo seguido, igual que en [verifica].
     */
    fun cambia(actual: CharArray, nueva: CharArray, alPasarse: () -> Unit): Boolean {
        val frase = desenvuelve(actual)
        if (reautenticacion.anota(frase != null)) alPasarse()
        if (frase == null) return false
        try {
            envuelve(nueva, frase)
        } finally {
            Sobre.borra(frase)
        }
        return true
    }

    /**
     * Comprueba la maestra sin abrir nada, para autorizar algo grave con la boveda ya
     * abierta. El atacante posible es quien se encontro el equipo desbloqueado, y no
     * puede servirle para probar maestras sin limite: al tercer fallo seguido corre
     * [alPasarse], que cierra la boveda. No cuenta para el borrado tras N fallos.
     */
    fun verifica(maestra: CharArray, alPasarse: () -> Unit): Boolean {
        val frase = desenvuelve(maestra)
        Sobre.borra(frase)
        if (reautenticacion.anota(frase != null)) alPasarse()
        return frase != null
    }

    /** Los fallos de los dialogos solo cuentan mientras la boveda sigue abierta. */
    fun reinicia() = reautenticacion.reinicia()

    // --- Envoltura --------------------------------------------------------

    /** La frase, o null si la maestra no es la correcta. */
    private fun desenvuelve(maestra: CharArray): ByteArray? {
        val sal = guardado.sal ?: return null
        val sobre = guardado.sobreMaestra ?: return null
        val llave = Kdf.deriva(maestra, sal, guardado.iteraciones)
        return try {
            Sobre.abre(llave, sobre)
        } catch (_: GeneralSecurityException) {
            // La etiqueta GCM no cuadro: la contrasena no es la correcta.
            null
        } finally {
            Sobre.borra(llave)
        }
    }

    /** Siempre con sal nueva y las iteraciones de hoy. */
    private fun envuelve(maestra: CharArray, frase: ByteArray) {
        val sal = Sobre.aleatorio(Kdf.BYTES_SAL)
        val llave = Kdf.deriva(maestra, sal, Kdf.ITERACIONES)
        try {
            guardado.guardaEnvoltura(sal, Kdf.ITERACIONES, Sobre.cierra(llave, frase))
        } finally {
            Sobre.borra(llave)
        }
    }
}
