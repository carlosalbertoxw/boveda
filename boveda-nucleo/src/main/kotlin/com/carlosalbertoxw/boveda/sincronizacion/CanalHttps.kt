package com.carlosalbertoxw.boveda.sincronizacion

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.Socket
import java.net.URI
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSession
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

object Cabeceras {
    const val VERSION = "X-Boveda"
    const val LLAVE = "Authorization"
    const val PORTADOR = "Bearer "
}

/** Habla con la principal por HTTPS, aceptando solo el certificado de [huella]. */
class CanalHttps(
    direcciones: List<String>,
    puerto: Int,
    private val huella: String,
    private val llave: String?,
    /** Se llama al encontrarla en otra direccion, para recordarla. */
    private val alMudarse: suspend (direccion: String, puerto: Int) -> Unit = { _, _ -> }
) : Canal {

    private val fabrica = FabricaEstricta(Tls.delCliente(huella))

    /** Donde esta, la que funciono la ultima vez primero. */
    @Volatile
    private var sitios: List<Pair<String, Int>> = direcciones.map { it to puerto }

    override suspend fun pide(ruta: String, cuerpo: ByteArray, esperaMillis: Int): ByteArray {
        var fallo: SinConexion? = null
        // Se compara con lo que probo esta peticion, no con lo que haya despues: otra
        // que vaya a la vez puede encontrarla antes y apuntarla.
        val probados = sitios
        for (sitio in probados) {
            try {
                return pideA(sitio, ruta, cuerpo, esperaMillis).also { prefiere(sitio) }
            } catch (nuevo: SinConexion) {
                // Si pudo llegar no se prueba en otra parte: ya hay que aclarar esa.
                if (nuevo.pudoLlegar) throw nuevo
                fallo = nuevo
            }
        }
        // El router le pudo dar otra direccion: se pregunta en voz alta quien es.
        val nuevo = withContext(Dispatchers.IO) { Vecindario.busca(huella, probados.map { it.first }.distinct()) }
            ?.takeIf { it !in probados } ?: throw fallo ?: SinConexion(pudoLlegar = false)
        return pideA(nuevo, ruta, cuerpo, esperaMillis).also {
            prefiere(nuevo)
            alMudarse(nuevo.first, nuevo.second)
        }
    }

    private fun prefiere(sitio: Pair<String, Int>) {
        if (sitios.firstOrNull() != sitio) sitios = listOf(sitio) + (sitios - sitio)
    }

    private suspend fun pideA(
        sitio: Pair<String, Int>,
        ruta: String,
        cuerpo: ByteArray,
        esperaMillis: Int
    ): ByteArray = withContext(Dispatchers.IO) {
        val conexion = prepara(sitio, ruta, cuerpo.size, esperaMillis)
        try {
            conexion.connect()
        } catch (fallo: IOException) {
            conexion.disconnect()
            throw SinConexion(pudoLlegar = false, fallo)
        }
        try {
            conexion.outputStream.use { it.write(cuerpo) }
            when (val codigo = conexion.responseCode) {
                Respuesta.BIEN -> conexion.inputStream.use { it.readBytes() }
                Respuesta.NO_AUTORIZADO -> throw NoAutorizado()
                Respuesta.OTRA_VERSION -> throw OtraVersion()
                else -> throw SinConexion(pudoLlegar = true, IOException("Respuesta $codigo"))
            }
        } catch (fallo: FalloDeCanal) {
            throw fallo
        } catch (fallo: IOException) {
            conexion.disconnect()
            throw SinConexion(pudoLlegar = true, fallo)
        }
    }

    private fun prepara(sitio: Pair<String, Int>, ruta: String, largo: Int, esperaMillis: Int): HttpsURLConnection {
        val url = URI("https", null, sitio.first, sitio.second, ruta, null, null).toURL()
        // Sin proxy: es la computadora de al lado, no un sitio de internet.
        val conexion = url.openConnection(Proxy.NO_PROXY) as HttpsURLConnection
        conexion.sslSocketFactory = fabrica
        // El certificado no lleva la direccion, que cambia cuando quiere el router.
        // Lo que se comprueba es que sea exactamente el del QR.
        conexion.setHostnameVerifier { _, sesion -> esLaPrincipal(sesion) }
        conexion.requestMethod = "POST"
        conexion.doOutput = true
        conexion.useCaches = false
        conexion.instanceFollowRedirects = false
        conexion.connectTimeout = ESPERA_AL_CONECTAR
        conexion.readTimeout = esperaMillis
        // Con el largo fijo, Java no repite la peticion por su cuenta si se corta.
        conexion.setFixedLengthStreamingMode(largo)
        conexion.setRequestProperty("Content-Type", "application/json")
        conexion.setRequestProperty(Cabeceras.VERSION, VERSION_PROTOCOLO.toString())
        llave?.let { conexion.setRequestProperty(Cabeceras.LLAVE, Cabeceras.PORTADOR + it) }
        return conexion
    }

    private fun esLaPrincipal(sesion: SSLSession): Boolean = try {
        sesion.peerCertificates.firstOrNull()?.let { Azar.iguales(Tls.huella(it), huella) } ?: false
    } catch (_: SSLPeerUnverifiedException) {
        false
    }

    private companion object {
        const val ESPERA_AL_CONECTAR = 2_500
    }
}

/** Los sockets de siempre, limitados a los protocolos y cifrados de [Tls]. */
private class FabricaEstricta(contexto: SSLContext) : SSLSocketFactory() {

    private val fabrica = contexto.socketFactory
    private val protocolos = Tls.protocolos(contexto)
    private val suites = Tls.suites(contexto)

    private fun ajusta(socket: Socket): Socket = socket.apply {
        (this as? SSLSocket)?.let {
            it.enabledProtocols = protocolos
            it.enabledCipherSuites = suites
        }
    }

    override fun getDefaultCipherSuites(): Array<String> = suites.clone()

    override fun getSupportedCipherSuites(): Array<String> = suites.clone()

    override fun createSocket(): Socket = ajusta(fabrica.createSocket())

    override fun createSocket(s: Socket, host: String, port: Int, autoClose: Boolean): Socket =
        ajusta(fabrica.createSocket(s, host, port, autoClose))

    override fun createSocket(host: String, port: Int): Socket = ajusta(fabrica.createSocket(host, port))

    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket =
        ajusta(fabrica.createSocket(host, port, local, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket = ajusta(fabrica.createSocket(host, port))

    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket =
        ajusta(fabrica.createSocket(host, port, local, localPort))
}
