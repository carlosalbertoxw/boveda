package com.carlosalbertoxw.boveda.sincronizacion

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface

/**
 * Encuentra a la principal en la red cuando cambio de direccion.
 *
 * Se pregunta a todos y contesta la que tenga esa huella. La respuesta no se
 * cree: solo dice a que puerta tocar, y en la puerta el certificado demuestra si
 * es ella.
 *
 * La huella no se grita tal cual: va mezclada con algo al azar que cambia en
 * cada pregunta. Solo la reconoce quien ya la tiene, y quien escuche la red no
 * ve dos preguntas iguales con las que seguirle la pista a nadie.
 */
object Vecindario {

    /** El de siempre y, si otro programa lo tiene ocupado, los que siguen. */
    val PUERTOS = 47_710 until 47_720

    private const val PREGUNTA = "BOVEDA1?"
    private const val RESPUESTA = "BOVEDA1!"
    private const val ESPERA_MILLIS = 1_200
    private const val MAXIMO_DE_DIRECCIONES = 4

    /** Una pregunta nueva por la principal de [huella]. */
    internal fun pregunta(huella: String): String {
        val azar = Azar.texto(16)
        return "$PREGUNTA$azar.${Azar.huella(azar + huella)}"
    }

    /** Lo que contesta la principal a [pregunta], o null si no es con ella. */
    fun contesta(pregunta: String, huella: String, puerto: Int): String? {
        val partes = pregunta.removePrefix(PREGUNTA).split('.')
        val esConmigo = pregunta.startsWith(PREGUNTA) && partes.size == 2 &&
            Azar.iguales(partes[1], Azar.huella(partes[0] + huella))
        return if (esConmigo) RESPUESTA + puerto else null
    }

    /**
     * Donde esta ahora la principal de [huella], o null si nadie contesta.
     *
     * Se le pregunta a toda la red y tambien, directamente, a [conocidas], donde
     * estuvo antes: hay redes que no dejan pasar lo que va para todos, y lo que
     * cambio puede ser solo el puerto.
     */
    internal fun busca(huella: String, conocidas: List<String>): Pair<String, Int>? = try {
        DatagramSocket().use { socket ->
            socket.broadcast = true
            socket.soTimeout = ESPERA_MILLIS
            grita(socket, pregunta(huella).toByteArray(), conocidas)
            val respuesta = DatagramPacket(ByteArray(64), 64)
            socket.receive(respuesta)
            String(respuesta.data, 0, respuesta.length).takeIf { it.startsWith(RESPUESTA) }
                ?.removePrefix(RESPUESTA)?.toIntOrNull()?.takeIf { it in 1..65_535 }
                ?.let { respuesta.address.hostAddress.orEmpty() to it }
        }
    } catch (_: IOException) {
        null
    }

    private fun grita(socket: DatagramSocket, mensaje: ByteArray, conocidas: List<String>) {
        val directas = conocidas.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
        val destinos = (directas + difusiones()).flatMap { destino -> PUERTOS.map { InetSocketAddress(destino, it) } }
        destinos.forEach {
            // Un adaptador que no deje preguntar no impide usar los demas.
            runCatching { socket.send(DatagramPacket(mensaje, mensaje.size, it)) }
        }
    }

    private fun difusiones(): List<InetAddress> =
        interfaces().flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.distinct() +
            InetAddress.getByName("255.255.255.255")

    /** Las direcciones de este equipo dentro de la red local. */
    fun direccionesPropias(): List<String> {
        // Las maquinas virtuales ponen adaptadores que parecen de verdad, y en los
        // que ningun telefono va a encontrar a nadie.
        val (virtuales, reales) = interfaces().partition { una ->
            val nombre = "${una.name} ${una.displayName}".lowercase()
            una.isVirtual || VIRTUALES.any { it in nombre }
        }
        return reales.ifEmpty { virtuales }
            .flatMap { it.inetAddresses.toList() }
            .filter { it.address.size == 4 && it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }.distinct().take(MAXIMO_DE_DIRECCIONES)
    }

    private val VIRTUALES =
        listOf("hyper-v", "vethernet", "virtual", "vmware", "vbox", "docker", "wsl", "tap-", "vpn")

    private fun interfaces(): List<NetworkInterface> =
        NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }

    /**
     * Lo mismo, escrita. Tiene que ser una direccion y no un nombre: averiguar a quien
     * pertenece un nombre ya es preguntarle a alguien de fuera.
     */
    internal fun esDeCasa(escrita: String): Boolean {
        val esDireccion = IPV4.matches(escrita) || (':' in escrita && IPV6.matches(escrita))
        return esDireccion && runCatching { esDeCasa(InetAddress.getByName(escrita)) }.getOrDefault(false)
    }

    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val IPV6 = Regex("""[0-9a-fA-F:.]+(%\w+)?""")

    /** Si una direccion es de la red de casa. A las de fuera no se les contesta. */
    fun esDeCasa(direccion: InetAddress): Boolean =
        direccion.isLoopbackAddress || direccion.isSiteLocalAddress || direccion.isLinkLocalAddress ||
            // Las privadas de IPv6, fc00::/7, que Java no reconoce.
            (direccion.address.size == 16 && direccion.address[0].toInt() and 0xFE == 0xFC)
}
