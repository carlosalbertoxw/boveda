package com.carlosalbertoxw.boveda

import com.carlosalbertoxw.boveda.datos.Credencial
import com.carlosalbertoxw.boveda.datos.Respaldo
import com.carlosalbertoxw.boveda.sincronizacion.Cambio
import com.carlosalbertoxw.boveda.sincronizacion.CodigoDeVinculo
import com.carlosalbertoxw.boveda.sincronizacion.CodigoQr
import com.carlosalbertoxw.boveda.sincronizacion.FalloDeSincronizacion
import com.carlosalbertoxw.boveda.sincronizacion.Identidad
import com.carlosalbertoxw.boveda.sincronizacion.Motivo
import com.carlosalbertoxw.boveda.sincronizacion.Operacion
import com.carlosalbertoxw.boveda.sincronizacion.Tls
import com.carlosalbertoxw.boveda.sincronizacion.Vecindario
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetAddress
import java.security.cert.CertificateException
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/** Lo que los equipos se dicen y con que se reconocen. El dialogo entero se prueba en escritorio. */
class ProtocoloTest {

    // --- Mensajes ---------------------------------------------------------

    @Test
    fun `una entrada viaja entera, ids y papelera incluidos`() {
        val credencial = Credencial(
            id = 7,
            titulo = "Banco «ñandú» 🔐",
            usuario = "carlos",
            contrasena = "a\"b\\c\n\u0000</script>",
            sitio = "",
            notas = "línea 1\nlínea 2",
            creadoEn = 1L,
            actualizadoEn = Long.MAX_VALUE,
            eliminadoEn = 3L
        )
        val normal = Respaldo.normaliza(credencial, emptyList())
        val entrada = normal.copy(historial = normal.historial.map { it.copy(id = 9, credencialId = 7) })
        val lote = listOf(Cambio(7, entrada), Cambio(8, null))

        val leida = Operacion.lee(Operacion("id", "epoca", 41, "rama", lote).aBytes())

        assertEquals(lote, leida.lote)
        assertEquals(41, leida.base)
    }

    @Test
    fun `el codigo de vinculo se escribe y se lee igual`() {
        val codigo = CodigoDeVinculo(listOf("192.168.1.5", "10.0.0.2"), 47_710, "huella", "codigo")

        assertEquals(codigo, CodigoDeVinculo.lee(" ${codigo.texto}\n"))
    }

    @Test
    fun `lo que no es un codigo de vinculo se rechaza`() {
        listOf("", "hola", "BOVEDA1|1.1.1.1|0|h|c", "BOVEDA1|1.1.1.1|47710||c", "OTRA1|1.1.1.1|47710|h|c").forEach {
            try {
                CodigoDeVinculo.lee(it)
                fail("Acepto «$it»")
            } catch (fallo: FalloDeSincronizacion) {
                assertEquals(Motivo.CODIGO_AJENO, fallo.motivo)
            }
        }
    }

    // --- QR ---------------------------------------------------------------

    /** El QR en grises, a [lado] pixeles por modulo y con margen blanco alrededor. */
    private fun foto(texto: String, lado: Int): Triple<ByteArray, Int, Int> {
        val modulos = CodigoQr.dibuja(texto)
        val ancho = (modulos.size + 8) * lado
        val paso = ancho + 13
        val grises = ByteArray(paso * ancho) { 0xFF.toByte() }
        for (y in 0 until ancho) {
            for (x in 0 until ancho) {
                val negro = modulos.getOrNull(y / lado - 4)?.getOrNull(x / lado - 4) ?: false
                if (negro) grises[y * paso + x] = 0x10
            }
        }
        return Triple(grises, paso, ancho)
    }

    @Test
    fun `el QR que se dibuja se puede leer`() {
        val huella = Identidad.nueva().huella
        val texto = CodigoDeVinculo(List(4) { "192.168.100.10$it" }, 47_719, huella, "A".repeat(22)).texto
        val (grises, paso, ancho) = foto(texto, 4)

        assertEquals(texto, CodigoQr.lee(grises, paso, ancho, ancho))
    }

    @Test
    fun `un codigo solo puede llevar a la red local`() {
        fun con(direcciones: String) = "BOVEDA1|$direcciones|47710|huella|codigo"

        listOf("192.168.1.9", "10.0.0.2,192.168.1.9", "fd00::1", "127.0.0.1").forEach {
            assertEquals(it.split(','), CodigoDeVinculo.lee(con(it)).direcciones)
        }
        // Un nombre no vale ni aunque apunte a la red local: para saberlo habria que
        // preguntarle a alguien de fuera.
        val ajenas = listOf("8.8.8.8", "192.168.1.9,8.8.8.8", "equipo.example.com", "localhost") +
            listOf("2130706433", "192.168.1.9,", "999.1.1.1")
        ajenas.forEach {
            val fallo = assertThrows(it, FalloDeSincronizacion::class.java) { CodigoDeVinculo.lee(con(it)) }
            assertEquals(Motivo.CODIGO_AJENO, fallo.motivo)
        }
    }

    @Test
    fun `una imagen sin QR no es un error`() {
        assertNull(CodigoQr.lee(ByteArray(640 * 480), 640, 640, 480))
        assertNull(CodigoQr.lee(ByteArray(10), 640, 640, 480))
    }

    // --- TLS --------------------------------------------------------------

    @Test
    fun `la identidad se guarda y se recupera, y cada una es distinta`() {
        val una = Identidad.nueva()
        val devuelta = Identidad.deTexto(una.aTexto())

        assertEquals(una.huella, devuelta.huella)
        assertEquals(una.llave, devuelta.llave)
        assertNotEquals(una.huella, Identidad.nueva().huella)
        // Es un certificado valido por si mismo: la firma cuadra con su llave.
        una.certificado.verify(una.certificado.publicKey)
        una.certificado.checkValidity()
    }

    @Test
    fun `solo se habla con TLS 1_2 o 1_3 y cifrados que autentican`() {
        val contexto = SSLContext.getInstance("TLS").apply { init(null, null, null) }

        val protocolos = Tls.protocolos(contexto)
        assertTrue(protocolos.isNotEmpty())
        assertTrue(protocolos.all { it == "TLSv1.2" || it == "TLSv1.3" })
        val suites = Tls.suites(contexto)
        assertTrue(suites.isNotEmpty())
        assertTrue(suites.all { "GCM" in it || "POLY1305" in it })
        assertFalse(suites.any { "_RSA_" in it })
    }

    @Test
    fun `ningun certificado que no sea el de la huella pasa`() {
        val buena = Identidad.nueva()
        val revisa = Class.forName("com.carlosalbertoxw.boveda.sincronizacion.Tls\$SoloLaPrincipal")
            .getDeclaredConstructor(String::class.java).apply { isAccessible = true }
            .newInstance(buena.huella) as X509TrustManager

        revisa.checkServerTrusted(arrayOf(buena.certificado), "ECDHE_ECDSA")
        listOf(arrayOf(Identidad.nueva().certificado), emptyArray()).forEach {
            try {
                revisa.checkServerTrusted(it, "ECDHE_ECDSA")
                fail("Paso un certificado ajeno")
            } catch (_: CertificateException) {
                // Lo que tenia que pasar.
            }
        }
    }

    // --- Vecindario -------------------------------------------------------

    @Test
    fun `a quien pregunta por la principal solo le contesta ella`() {
        val pregunta = Vecindario.pregunta("mi-huella")

        assertEquals("BOVEDA1!47711", Vecindario.contesta(pregunta, "mi-huella", 47_711))
        assertNull(Vecindario.contesta(pregunta, "otra-huella", 47_711))
        assertNull(Vecindario.contesta("BOVEDA1?mi-huella", "mi-huella", 47_711))
        assertNull(Vecindario.contesta("", "mi-huella", 47_711))
    }

    @Test
    fun `la pregunta no delata por quien se pregunta`() {
        val una = Vecindario.pregunta("mi-huella")

        assertFalse("mi-huella" in una)
        assertNotEquals(una, Vecindario.pregunta("mi-huella"))
    }

    @Test
    fun `solo se atiende a la red local`() {
        fun esDeCasa(ip: String) = Vecindario.esDeCasa(InetAddress.getByName(ip))

        listOf("127.0.0.1", "192.168.1.9", "10.1.2.3", "172.16.0.4", "169.254.1.1", "fd00::1", "fe80::1", "::1")
            .forEach { assertTrue(it, esDeCasa(it)) }
        listOf("8.8.8.8", "172.32.0.1", "2001:4860:4860::8888").forEach { assertFalse(it, esDeCasa(it)) }
    }
}
