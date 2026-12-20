package com.carlosalbertoxw.boveda.seguridad

/**
 * Los dos relojes del sistema, detras de una interfaz.
 *
 * Ninguno de los dos sirve solo para medir un castigo que debe sobrevivir a
 * que la app se cierre:
 *
 *  - El monotonico no se mueve aunque se cambie la fecha del equipo, pero **se
 *    reinicia al apagarlo**.
 *  - El de pared sobrevive al reinicio, pero atrasar la fecha a mano lo mueve.
 *
 * Por eso el castigo se guarda medido con los dos y se cruzan al leerlos: ver
 * [Freno.segundosDeEspera]. Cada app da el suyo (`RelojSistema`), porque el
 * monotonico de Android y el de la JVM de escritorio son llamadas distintas.
 *
 * Que sea una interfaz y no una llamada directa es lo que permite probar el
 * caso del reinicio sin reiniciar nada.
 */
interface Reloj {

    /** Milisegundos de un reloj que no retrocede, sin relacion con la fecha. */
    fun monotonico(): Long

    /** Milisegundos desde la epoca, segun la fecha del equipo. */
    fun pared(): Long
}

/**
 * Lo que el freno necesita recordar entre un arranque y el siguiente. Cada app
 * lo guarda a su manera (SharedPreferences en Android, un `.properties` en
 * escritorio), y el freno solo ve esto.
 */
interface EstadoFreno {
    var fallosSeguidos: Int
    var esperaMonotonicaHasta: Long
    var esperaParedHasta: Long

    /** Intentos fallidos tras los cuales se borra todo. 0 = nunca. */
    val borrarTrasFallos: Int

    fun limpiaEspera()
}

/**
 * El freno a la fuerza bruta del desbloqueo con la maestra.
 *
 * Vive en el nucleo porque es logica de seguridad y tiene que ser la misma en
 * las dos apps: antes estaba copiada en cada `GestorBoveda`, y cualquier
 * arreglo habia que hacerlo dos veces.
 */
class Freno(private val estado: EstadoFreno, private val reloj: Reloj) {

    /** Lo que hay que hacer tras un intento fallido. */
    sealed interface Fallo {
        /** [segundos] es la espera que entra ahora; 0 en los intentos gratis. */
        data class Castigo(val fallos: Int, val segundos: Int) : Fallo

        /** Se alcanzo el limite de intentos configurado: hay que borrar todo. */
        data object Borrar : Fallo
    }

    /**
     * Cuanto falta para volver a aceptar intentos, cruzando los dos relojes.
     *
     * El castigo se guarda medido con ambos y aqui se toma **el mayor de los
     * dos restantes**: para volver a intentar hay que haber esperado tanto en
     * el reloj monotonico como en el de pared. Adelantar la fecha no sirve,
     * porque el monotonico sigue corriendo; y atrasarla tampoco alarga nada,
     * porque ningun vencimiento puede pedir mas que el castigo mas largo
     * ([CASTIGO_MAXIMO]): si el de pared pide mas, ese reloj se movio por
     * debajo y no cuenta.
     *
     * **Reiniciar vuelve a empezar el castigo.** El monotonico se reinicia al
     * apagar el equipo, y se nota porque de pronto pide mas de lo posible.
     * Tras un reinicio solo queda el reloj de pared, y ese se puede adelantar a
     * mano: no hay forma de distinguir el tiempo que de verdad paso de un
     * cambio de fecha. Por eso el castigo se vuelve a armar completo desde ese
     * momento, medido con el monotonico nuevo. Lo paga quien reinicia a mitad
     * de una espera —como mucho [CASTIGO_MAXIMO] segundos— y a cambio reiniciar
     * y tocar la fecha deja de ser una forma de saltarse el freno.
     *
     * Una espera ya cumplida se borra en cuanto se ve vencida, para que un
     * reinicio posterior no la confunda con una pendiente.
     */
    fun segundosDeEspera(): Int {
        val hastaMonotonico = estado.esperaMonotonicaHasta
        val hastaPared = estado.esperaParedHasta
        if (hastaMonotonico == 0L && hastaPared == 0L) return 0

        val faltaMonotonico = hastaMonotonico - reloj.monotonico()
        if (faltaMonotonico > CASTIGO_MAXIMO * 1000L) {
            val castigo = castigo(estado.fallosSeguidos)
            if (castigo > 0) armaEspera(castigo) else estado.limpiaEspera()
            return castigo
        }

        val espera = maxOf(restante(faltaMonotonico), restante(hastaPared - reloj.pared()))
        if (espera == 0) estado.limpiaEspera()
        return espera
    }

    /** Anota un intento fallido y dice que toca: esperar o borrar. */
    fun registraFallo(): Fallo {
        val fallos = estado.fallosSeguidos + 1
        estado.fallosSeguidos = fallos

        val limite = estado.borrarTrasFallos
        if (limite > 0 && fallos >= limite) return Fallo.Borrar

        val castigo = castigo(fallos)
        if (castigo > 0) armaEspera(castigo)
        return Fallo.Castigo(fallos, castigo)
    }

    /** Un desbloqueo correcto deja el contador y la espera a cero. */
    fun registraAcierto() {
        estado.fallosSeguidos = 0
        estado.limpiaEspera()
    }

    private fun restante(milisegundos: Long): Int = when {
        milisegundos <= 0L -> 0
        // Mas que el castigo mas largo posible: este reloj miente, no cuenta.
        milisegundos > CASTIGO_MAXIMO * 1000L -> 0
        else -> ((milisegundos + 999) / 1000).toInt()
    }

    private fun armaEspera(segundos: Int) {
        val milisegundos = segundos * 1000L
        estado.esperaMonotonicaHasta = reloj.monotonico() + milisegundos
        estado.esperaParedHasta = reloj.pared() + milisegundos
    }

    companion object {
        /** Techo del castigo, y por tanto techo de cualquier espera posible. */
        const val CASTIGO_MAXIMO = 300

        /**
         * Los primeros tres intentos salen gratis —uno se equivoca al teclear— y
         * a partir de ahi la espera se duplica hasta cinco minutos. Con 600 000
         * iteraciones de PBKDF2 por intento, probar un diccionario a mano deja de
         * ser viable mucho antes de eso.
         */
        fun castigo(fallos: Int): Int = when {
            fallos <= 3 -> 0
            fallos >= 9 -> CASTIGO_MAXIMO
            else -> 15 shl (fallos - 4)
        }
    }
}

/**
 * Los fallos al volver a pedir la maestra con la boveda ya abierta: al
 * exportar, al cambiarla o al activar la huella.
 *
 * Esos dialogos no pasan por el [Freno] —la boveda esta abierta y no hay nada
 * que esperar—, pero sin limite servirian para probar maestras una tras otra a
 * lo que tarde PBKDF2. Al tercer fallo seguido la boveda se cierra, y para
 * volver hay que desbloquearla, donde si manda el freno. No cuenta para el
 * borrado tras N fallos: equivocarse en un dialogo con la boveda abierta no
 * debe poder destruirla.
 *
 * Vive en memoria y no en disco a proposito: solo tiene sentido mientras la
 * boveda sigue abierta, y cerrarla lo reinicia.
 */
class Reautenticacion(private val limite: Int = LIMITE) {

    private var fallos = 0

    /** Anota el resultado. Devuelve true si toca cerrar la boveda. */
    @Synchronized
    fun anota(correcta: Boolean): Boolean {
        if (correcta) {
            fallos = 0
            return false
        }
        fallos++
        if (fallos < limite) return false
        fallos = 0
        return true
    }

    @Synchronized
    fun reinicia() {
        fallos = 0
    }

    companion object {
        const val LIMITE = 3
    }
}
