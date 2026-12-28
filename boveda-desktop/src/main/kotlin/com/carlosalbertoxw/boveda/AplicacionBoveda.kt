package com.carlosalbertoxw.boveda

import androidx.compose.ui.input.key.KeyEvent
import com.carlosalbertoxw.boveda.escritorio.ServidorHttps
import com.carlosalbertoxw.boveda.seguridad.GestorBoveda
import com.carlosalbertoxw.boveda.seguridad.Portapapeles
import com.carlosalbertoxw.boveda.seguridad.Reloj
import com.carlosalbertoxw.boveda.seguridad.RelojSistema
import com.carlosalbertoxw.boveda.sincronizacion.Servidor
import com.carlosalbertoxw.boveda.ui.Avisos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.nio.file.Path

/**
 * Aqui vive el estado de la boveda, no en la ventana.
 *
 * Es el `Application` de Android: el candado, el buzon de avisos y las reglas
 * de cuando cerrar. En escritorio "irse a segundo plano" significa que la
 * ventana pierde el foco —se cambio a otra aplicacion o se minimizo—, y eso es
 * lo que llega a [alPerderFoco] y [alRecuperarFoco].
 *
 * **El tiempo del cierre se mide con los dos relojes, y manda el que mas
 * avanzo.** En macOS y Linux el monotonico no corre mientras el equipo esta
 * suspendido: un portatil que se cierra con la boveda abierta y se abre horas
 * despues la encontraria abierta, como si no hubiera pasado nada. El de pared
 * si cuenta ese tiempo. Cerrar antes de lo previsto no cuesta nada, asi que
 * aqui basta con que cualquiera de los dos diga que ya toca: adelantar la fecha
 * solo adelanta el cierre. Es lo contrario del freno, que exige haber esperado
 * en los dos. Ademas, donde el sistema avisa, la boveda se cierra al suspender
 * o al bloquear la sesion ([alSuspenderOBloquearSesion]).
 */
class AplicacionBoveda(
    directorio: Path,
    private val reloj: Reloj = RelojSistema,
    servidor: Servidor = ServidorHttps()
) {

    val gestor = GestorBoveda(directorio, reloj, servidor)

    /** Buzon unico de mensajes: lo llenan los modelos, lo vacia la barra de avisos. */
    val avisos = Avisos()

    /** Para tareas que deben sobrevivir a la pantalla, como borrar el portapapeles. */
    val alcance = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Los atajos de teclado de la pantalla que este delante, si los tiene. */
    @Volatile
    var atajos: ((KeyEvent) -> Boolean)? = null

    /** Un instante medido con los dos relojes. */
    private class Instante(val monotonico: Long, val pared: Long)

    private fun ahora() = Instante(reloj.monotonico(), reloj.pared())

    /** Lo que paso desde [desde], segun el reloj que mas avanzo. */
    private fun transcurridoDesde(desde: Instante): Long =
        maxOf(reloj.monotonico() - desde.monotonico, reloj.pared() - desde.pared)

    private var salidaEn: Instante? = null
    private var permisoSalidaHasta = Instante(0L, 0L)

    /** Ultimo gesto del usuario (tecla, clic o rueda) dentro de la app. */
    @Volatile
    private var ultimoToque = ahora()

    fun registraToque() {
        ultimoToque = ahora()
    }

    /** Si toca cerrar por llevar demasiado tiempo sin que nadie toque nada. */
    fun caducoPorInactividad(): Boolean {
        if (salidaPermitida) {
            // El selector de archivos esta al frente: no hay gestos que
            // registrar, y eso no es haber dejado la app sola.
            registraToque()
            return false
        }
        // Con "al instante" configurado, con la ventana al frente se toma un
        // minuto: cerrar la boveda mientras la miras seria absurdo.
        val minutos = gestor.prefs.minutosAutobloqueo.coerceAtLeast(1)
        return transcurridoDesde(ultimoToque) >= minutos * 60_000L
    }

    /**
     * Abrir el selector de archivos del sistema le quita el foco a la ventana,
     * y el cierre automatico la bloquearia a media exportacion. Esto concede
     * una excepcion corta y acotada en el tiempo: si el usuario abandona el
     * selector y no vuelve, el permiso caduca solo.
     */
    fun permiteSalidaBreve(segundos: Int = 180) {
        val margen = segundos * 1000L
        permisoSalidaHasta = Instante(reloj.monotonico() + margen, reloj.pared() + margen)
    }

    /** El permiso caduca en cuanto cualquiera de los dos relojes lo da por vencido. */
    val salidaPermitida: Boolean
        get() = reloj.monotonico() < permisoSalidaHasta.monotonico &&
            reloj.pared() < permisoSalidaHasta.pared

    fun alPerderFoco() {
        if (salidaPermitida) {
            // Salida esperada: el selector de archivos. No cuenta.
            salidaEn = null
            return
        }
        salidaEn = ahora()
        if (gestor.prefs.minutosAutobloqueo == 0) gestor.bloquea()
    }

    fun alRecuperarFoco() {
        permisoSalidaHasta = Instante(0L, 0L)
        registraToque()
        val desde = salidaEn ?: return
        val limite = gestor.prefs.minutosAutobloqueo * 60_000L
        if (transcurridoDesde(desde) >= limite) gestor.bloquea()
        salidaEn = null
    }

    /**
     * El equipo se va a suspender, apaga la pantalla o bloquea la sesion. Lo
     * que haya en el portapapeles se limpia y la boveda se cierra, sin esperar
     * al plazo: quien levante la tapa no tiene por que encontrarla abierta.
     */
    fun alSuspenderOBloquearSesion() {
        Portapapeles.limpiaTodo()
        gestor.bloquea()
    }

    /** Al cerrar la ventana: nada de lo copiado se queda atras, y la base se cierra. */
    fun alSalir() {
        Portapapeles.limpiaTodo()
        gestor.bloquea()
    }
}
