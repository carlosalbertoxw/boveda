package com.carlosalbertoxw.boveda.sincronizacion

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import java.security.cert.Certificate
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Base64
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Quien es la principal: una llave privada que nunca sale de ella y el
 * certificado que la acompana. Se guarda dentro de la boveda.
 */
class Identidad(val llave: PrivateKey, val certificado: X509Certificate) {

    /** SHA-256 del certificado. Es lo que va en el QR. */
    val huella: String get() = Tls.huella(certificado)

    fun aTexto(): String = listOf(llave.encoded, certificado.encoded)
        .joinToString(".") { Base64.getEncoder().encodeToString(it) }

    companion object {
        fun deTexto(texto: String): Identidad {
            val (llave, certificado) = texto.split('.').map { Base64.getDecoder().decode(it) }
            return Identidad(
                KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(llave)),
                certificado(certificado)
            )
        }

        fun nueva(): Identidad {
            val llaves = KeyPairGenerator.getInstance("EC")
                .apply { initialize(ECGenParameterSpec("secp256r1"), SecureRandom()) }
                .generateKeyPair()
            val firma = Signature.getInstance("SHA256withECDSA").apply { initSign(llaves.private) }
            return Identidad(llaves.private, certificado(CertificadoPropio.crea(llaves.public.encoded, firma)))
        }

        private fun certificado(bytes: ByteArray) = CertificateFactory.getInstance("X.509")
            .generateCertificate(ByteArrayInputStream(bytes)) as X509Certificate
    }
}

/**
 * Arma un certificado X.509 firmado por si mismo.
 *
 * Java sabe leerlos pero no hacerlos: el que los hace es `keytool`, que no viaja
 * en la app empaquetada, o Bouncy Castle, que son varios megas para esto. Es
 * solo el sobre: las llaves, la firma y el cifrado los pone Java.
 *
 * No lo avala ninguna autoridad, ni hace falta: quien se conecta trae la huella
 * de este certificado exacto, que es una garantia mas estrecha que la de
 * cualquier sitio web.
 */
private object CertificadoPropio {

    private val FECHA = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)

    // ecdsa-with-SHA256, 1.2.840.10045.4.3.2
    private val ALGORITMO = secuencia(
        byteArrayOf(0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02)
    )

    // Un nombre con solo CN (2.5.4.3).
    private val NOMBRE = secuencia(
        bloque(0x31, secuencia(byteArrayOf(0x06, 0x03, 0x55, 0x04, 0x03), bloque(0x0C, "Boveda".toByteArray())))
    )

    fun crea(llavePublica: ByteArray, firma: Signature): ByteArray {
        val ahora = Instant.now().truncatedTo(ChronoUnit.SECONDS)
        val cuerpo = secuencia(
            // Version 3 y un numero de serie al azar, siempre positivo.
            bloque(0xA0, bloque(0x02, byteArrayOf(2))),
            bloque(0x02, BigInteger(120, SecureRandom()).setBit(120).toByteArray()),
            ALGORITMO,
            NOMBRE,
            secuencia(
                fecha(ahora.minus(1, ChronoUnit.DAYS)),
                // Lejos a proposito: nadie va a renovar este certificado, y lo que
                // se comprueba es la huella, no la fecha.
                fecha(ahora.plus(365L * 50, ChronoUnit.DAYS))
            ),
            NOMBRE,
            llavePublica
        )
        firma.update(cuerpo)
        // El cero delante dice que la firma ocupa bytes completos.
        return secuencia(cuerpo, ALGORITMO, bloque(0x03, byteArrayOf(0) + firma.sign()))
    }

    private fun fecha(instante: Instant) = bloque(0x18, FECHA.format(instante).toByteArray())

    private fun secuencia(vararg partes: ByteArray) = bloque(0x30, *partes)

    /** Etiqueta, largo y contenido: la unica regla que hay en DER. */
    private fun bloque(etiqueta: Int, vararg partes: ByteArray): ByteArray {
        val salida = ByteArrayOutputStream()
        salida.write(etiqueta)
        val largo = partes.sumOf { it.size }
        if (largo < 128) {
            salida.write(largo)
        } else {
            val bytes = BigInteger.valueOf(largo.toLong()).toByteArray().dropWhile { it == 0.toByte() }
            salida.write(0x80 or bytes.size)
            bytes.forEach { salida.write(it.toInt()) }
        }
        partes.forEach { salida.write(it, 0, it.size) }
        return salida.toByteArray()
    }
}

/** TLS 1.3, o 1.2 con las mismas garantias en un Android 8 o 9. Nada mas viejo. */
object Tls {

    private val PROTOCOLOS = setOf("TLSv1.3", "TLSv1.2")

    /**
     * Solo cifrados que ademas autentican, y con llave nueva en cada conexion:
     * quien grabe el trafico hoy no podra leerlo aunque un dia consiga la llave.
     */
    private val SUITES = setOf(
        "TLS_AES_256_GCM_SHA384",
        "TLS_CHACHA20_POLY1305_SHA256",
        "TLS_AES_128_GCM_SHA256",
        "TLS_ECDHE_ECDSA_WITH_AES_256_GCM_SHA384",
        "TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_SHA256",
        "TLS_ECDHE_ECDSA_WITH_AES_128_GCM_SHA256"
    )

    fun suites(contexto: SSLContext): Array<String> =
        contexto.supportedSSLParameters.cipherSuites.filter { it in SUITES }.toTypedArray()

    fun protocolos(contexto: SSLContext): Array<String> =
        contexto.supportedSSLParameters.protocols.filter { it in PROTOCOLOS }.toTypedArray()

    fun huella(certificado: Certificate): String = Azar.huella(certificado.encoded)

    fun delServidor(identidad: Identidad): SSLContext {
        // El almacen vive solo en memoria; en disco, la llave esta en la boveda.
        val clave = Azar.texto().toCharArray()
        val almacen = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry("principal", identidad.llave, clave, arrayOf(identidad.certificado))
        }
        val llaves = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm())
            .apply { init(almacen, clave) }
        return SSLContext.getInstance("TLS").apply { init(llaves.keyManagers, null, SecureRandom()) }
    }

    fun delCliente(huella: String): SSLContext = SSLContext.getInstance("TLS")
        .apply { init(null, arrayOf(SoloLaPrincipal(huella)), SecureRandom()) }

    /**
     * Confia en un solo certificado en el mundo: el de la huella del QR. No mira
     * autoridades, nombres ni fechas, porque ninguna de las tres cosas dice quien
     * es la computadora de casa.
     */
    private class SoloLaPrincipal(private val huella: String) : X509TrustManager {
        override fun checkServerTrusted(cadena: Array<out X509Certificate>?, tipo: String?) {
            val suya = cadena?.firstOrNull()?.let { huella(it) }.orEmpty()
            if (!Azar.iguales(suya, huella)) {
                throw CertificateException("No es la app principal con la que se vinculo")
            }
        }

        override fun checkClientTrusted(cadena: Array<out X509Certificate>?, tipo: String?): Unit =
            throw CertificateException("Los equipos se identifican con su llave")

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }
}
