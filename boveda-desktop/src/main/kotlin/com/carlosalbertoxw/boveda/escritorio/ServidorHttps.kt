package com.carlosalbertoxw.boveda.escritorio

import com.carlosalbertoxw.boveda.sincronizacion.Cabeceras
import com.carlosalbertoxw.boveda.sincronizacion.Identidad
import com.carlosalbertoxw.boveda.sincronizacion.Peticion
import com.carlosalbertoxw.boveda.sincronizacion.Puerta
import com.carlosalbertoxw.boveda.sincronizacion.Respuesta
import com.carlosalbertoxw.boveda.sincronizacion.Servidor
import com.carlosalbertoxw.boveda.sincronizacion.Tls
import com.carlosalbertoxw.boveda.sincronizacion.Vecindario
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsParameters
import com.sun.net.httpserver.HttpsServer
import kotlinx.coroutines.runBlocking
import java.io.IOException
import java.net.BindException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * La puerta de la app principal: un servidor HTTPS dentro de la propia app.
 *
 * Es el que trae Java, sin nada que instalar aparte. Solo atiende a la red local;
 * lo que llegue de fuera se cierra sin contestar. Y solo existe mientras la boveda
 * esta abierta y el usuario haya hecho principal a este equipo.
 *
 * [soloEn] lo limita a una direccion, para las pruebas.
 */
class ServidorHttps(private val soloEn: InetAddress? = null) : Servidor {

    /** Baja a cero cuando la ultima puerta que se abrio termina de cerrarse. */
    @Volatile
    private var anterior = CountDownLatch(0)

    override fun abre(identidad: Identidad, atiende: suspend (Peticion) -> Respuesta): Puerta {
        // Bloquear no espera a que se cierre. Si se desbloquea enseguida, sin esta
        // espera el puerto seguiria ocupado, tocaria el siguiente y los equipos ya
        // vinculados tendrian que volver a buscar a la principal.
        anterior.await(ESPERA_AL_ANTERIOR, TimeUnit.SECONDS)

        // Sin esto, cada respuesta corta espera 40 ms a ver si hay mas que mandar.
        System.setProperty("sun.net.httpserver.nodelay", "true")
        // Quien abre la puerta y no dice nada no puede quedarse ocupandola.
        System.setProperty("sun.net.httpserver.maxReqTime", "30")

        val contexto = Tls.delServidor(identidad)
        val https = escuchaEnAlguno()
        https.httpsConfigurator = object : HttpsConfigurator(contexto) {
            override fun configure(parametros: HttpsParameters) {
                val tls = contexto.defaultSSLParameters
                tls.protocols = Tls.protocolos(contexto)
                tls.cipherSuites = Tls.suites(contexto)
                tls.useCipherSuitesOrder = true
                parametros.setSSLParameters(tls)
            }
        }
        // Cada equipo en espera ocupa un hilo; de ahi el tope, que tambien acota lo
        // que puede estorbar alguien que solo abra conexiones.
        val hilos = ThreadPoolExecutor(2, MAXIMO_DE_HILOS, 30, TimeUnit.SECONDS, SynchronousQueue()) {
            Thread(it, "sincronizacion").apply { isDaemon = true }
        }
        https.executor = hilos
        https.createContext("/") { intercambio -> contesta(intercambio, atiende) }
        https.start()
        val cerrada = CountDownLatch(1).also { anterior = it }
        return Abierta(https, hilos, seAnuncia(identidad.huella, https.address.port), cerrada)
    }

    private inner class Abierta(
        private val https: HttpsServer,
        private val hilos: ThreadPoolExecutor,
        private val anuncio: DatagramSocket?,
        private val cerrada: CountDownLatch
    ) : Puerta {
        override val puerto: Int = https.address.port

        override fun direcciones(): List<String> =
            soloEn?.let { listOf(it.hostAddress) } ?: Vecindario.direccionesPropias()

        override fun cierra() {
            try {
                anuncio?.close()
                // Primero los hilos: quien este esperando novedades se interrumpe ya.
                hilos.shutdownNow()
                https.stop(0)
            } finally {
                cerrada.countDown()
            }
        }
    }

    /** El puerto de siempre o, si otro programa lo tiene, uno de los siguientes. */
    private fun escuchaEnAlguno(): HttpsServer {
        var fallo: BindException? = null
        for (puerto in Vecindario.PUERTOS) {
            try {
                val direccion = soloEn?.let { InetSocketAddress(it, puerto) } ?: InetSocketAddress(puerto)
                return HttpsServer.create(direccion, 0)
            } catch (ocupado: BindException) {
                fallo = ocupado
            }
        }
        throw fallo ?: BindException()
    }

    private fun contesta(intercambio: HttpExchange, atiende: suspend (Peticion) -> Respuesta) = intercambio.use {
        if (it.requestMethod != "POST" || !Vecindario.esDeCasa(it.remoteAddress.address)) return@use
        val peticion = Peticion(
            ruta = it.requestURI.path,
            llave = it.requestHeaders.getFirst(Cabeceras.LLAVE)
                ?.takeIf { valor -> valor.startsWith(Cabeceras.PORTADOR) }
                ?.removePrefix(Cabeceras.PORTADOR),
            version = it.requestHeaders.getFirst(Cabeceras.VERSION)?.toIntOrNull() ?: 0,
            cuerpo = { limite ->
                val bytes = it.requestBody.readNBytes(limite + 1)
                if (bytes.size > limite) throw IOException("Demasiado grande")
                bytes
            }
        )
        val respuesta = try {
            runBlocking { atiende(peticion) }
        } catch (_: InterruptedException) {
            // Se esta bloqueando la boveda con equipos en espera: se les cuelga.
            return@use
        } catch (_: Exception) {
            // Lo mas comun, que la boveda se cerro a media peticion.
            Respuesta(Respuesta.FALLO)
        }
        val largo = if (respuesta.cuerpo.isEmpty()) -1L else respuesta.cuerpo.size.toLong()
        it.sendResponseHeaders(respuesta.codigo, largo)
        if (largo > 0) it.responseBody.write(respuesta.cuerpo)
    }

    /**
     * Contesta a quien busca a esta principal porque le cambiaron la direccion.
     * Sin anuncio tambien funciona, con la direccion del QR: un fallo aqui no
     * impide atender.
     */
    private fun seAnuncia(huella: String, puerto: Int): DatagramSocket? {
        val socket = Vecindario.PUERTOS.firstNotNullOfOrNull { libre ->
            runCatching { soloEn?.let { DatagramSocket(libre, it) } ?: DatagramSocket(libre) }.getOrNull()
        } ?: return null
        thread(name = "vecindario", isDaemon = true) {
            while (!socket.isClosed) {
                try {
                    contestaUna(socket, huella, puerto)
                } catch (_: IOException) {
                    // Cerrado, o un paquete que no se pudo contestar: el siguiente.
                }
            }
        }
        return socket
    }

    private fun contestaUna(socket: DatagramSocket, huella: String, puerto: Int) {
        val paquete = DatagramPacket(ByteArray(LARGO_DE_PREGUNTA), LARGO_DE_PREGUNTA)
        socket.receive(paquete)
        if (!Vecindario.esDeCasa(paquete.address)) return
        val pregunta = String(paquete.data, 0, paquete.length)
        val respuesta = Vecindario.contesta(pregunta, huella, puerto)?.toByteArray() ?: return
        socket.send(DatagramPacket(respuesta, respuesta.size, paquete.socketAddress))
    }

    private companion object {
        const val MAXIMO_DE_HILOS = 64
        const val LARGO_DE_PREGUNTA = 128
        const val ESPERA_AL_ANTERIOR = 3L
    }
}
