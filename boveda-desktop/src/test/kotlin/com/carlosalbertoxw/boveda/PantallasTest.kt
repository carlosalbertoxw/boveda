package com.carlosalbertoxw.boveda

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import com.carlosalbertoxw.boveda.datos.BaseBoveda
import com.carlosalbertoxw.boveda.datos.Credencial
import com.carlosalbertoxw.boveda.escritorio.ServidorHttps
import com.carlosalbertoxw.boveda.seguridad.EstadoBoveda
import com.carlosalbertoxw.boveda.ui.ModeloBoveda
import com.carlosalbertoxw.boveda.ui.ModeloRespaldo
import com.carlosalbertoxw.boveda.ui.RaizBoveda
import com.carlosalbertoxw.boveda.ui.pantallas.PantallaAjustes
import com.carlosalbertoxw.boveda.ui.pantallas.PantallaAlta
import com.carlosalbertoxw.boveda.ui.pantallas.PantallaDetalle
import com.carlosalbertoxw.boveda.ui.pantallas.PantallaEditor
import com.carlosalbertoxw.boveda.ui.pantallas.PantallaSincronizacion
import com.carlosalbertoxw.boveda.ui.pantallas.SEGUNDOS_VISIBLE
import com.carlosalbertoxw.boveda.ui.tema.TemaBoveda
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.InetAddress
import java.nio.file.Files

/**
 * Las protecciones que viven en la interfaz y no en las capas de abajo.
 *
 * Que la contrasena salga tapada y se vuelva a tapar sola, o que no se pueda
 * crear la boveda con una maestra que no coincide, son decisiones de la
 * pantalla: ninguna prueba del gestor o del DAO las veria romperse. Corren en
 * la JVM, sin ventana visible, contra una boveda real en una carpeta temporal.
 */
@OptIn(ExperimentalTestApi::class)
class PantallasTest {

    @get:Rule
    val carpeta = TemporaryFolder()

    private lateinit var aplicacion: AplicacionBoveda
    private lateinit var modelo: ModeloBoveda

    private val maestra = "correcto caballo bateria grapa"
    private val secreto = "N0-la-adivinas #2026"

    @Before
    fun arranca() {
        aplicacion = AplicacionBoveda(
            carpeta.root.toPath(),
            servidor = ServidorHttps(InetAddress.getLoopbackAddress())
        )
        modelo = ModeloBoveda(aplicacion)
    }

    @After
    fun termina() {
        runCatching { modelo.libera() }
        runCatching { aplicacion.gestor.bloquea() }
    }

    /** Crea la boveda sin pasar por la interfaz y le mete una entrada. */
    private fun bovedaConUnaEntrada(): Long = runBlocking {
        aplicacion.gestor.crea(maestra.toCharArray())
        val db = (aplicacion.gestor.estado.value as EstadoBoveda.Abierta).db
        db.credencialDao().inserta(Credencial(titulo = "Banco", usuario = "carlos", contrasena = secreto))
    }

    @Test
    fun `la boveda no se crea hasta que las dos maestras coinciden`() = runComposeUiTest {
        setContent { TemaBoveda { PantallaAlta(modelo) } }

        onNodeWithText(Textos.CONTRASENA_MAESTRA).performTextInput(maestra)
        onNodeWithText(Textos.ALTA_REPITE).performTextInput("$maestra y otra cosa")
        onNodeWithText(Textos.ALTA_NO_COINCIDEN).assertExists()
        onNodeWithText(Textos.ALTA_CREAR).assertIsNotEnabled()
    }

    @Test
    fun `crear la boveda desde la pantalla de alta la deja abierta`() = runComposeUiTest {
        setContent { TemaBoveda { PantallaAlta(modelo) } }

        onNodeWithText(Textos.CONTRASENA_MAESTRA).performTextInput(maestra)
        onNodeWithText(Textos.ALTA_REPITE).performTextInput(maestra)
        onNodeWithText(Textos.ALTA_CREAR).assertIsEnabled().performClick()

        // PBKDF2 con las iteraciones reales: tarda lo suyo.
        waitUntil(timeoutMillis = 30_000) { aplicacion.gestor.abierta }
        assertTrue(aplicacion.gestor.estado.value is EstadoBoveda.Abierta)
    }

    @Test
    fun `la contrasena sale tapada, se descubre y se vuelve a tapar sola`() = runComposeUiTest {
        val id = bovedaConUnaEntrada()
        setContent { TemaBoveda { PantallaDetalle(modelo, id, {}, {}, {}) } }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("carlos")).fetchSemanticsNodes().isNotEmpty() }

        onNodeWithText(secreto).assertDoesNotExist()

        onNodeWithContentDescription(Textos.MOSTRAR).performClick()
        onNodeWithText(secreto).assertExists()

        mainClock.advanceTimeBy(SEGUNDOS_VISIBLE * 1000L + 1_000)
        onNodeWithText(secreto).assertDoesNotExist()
        onNodeWithContentDescription(Textos.MOSTRAR).assertExists()
    }

    @Test
    fun `si falta un archivo de la boveda se dice cual y no se ofrece crear otra`() = runComposeUiTest {
        bovedaConUnaEntrada()
        aplicacion.gestor.bloquea()
        carpeta.root.resolve(BaseBoveda.NOMBRE).delete()
        aplicacion = AplicacionBoveda(carpeta.root.toPath())
        modelo = ModeloBoveda(aplicacion)
        setContent { TemaBoveda { RaizBoveda(aplicacion, modelo) } }

        onNodeWithText(Textos.INCOMPLETA_TITULO).assertExists()
        onNodeWithText("no «${BaseBoveda.NOMBRE}»", substring = true).assertExists()
        onNodeWithText(Textos.ALTA_CREAR).assertDoesNotExist()
    }

    /**
     * Mira la barra y no el buzon: un aviso que llega al buzon y se borra antes de
     * pintarse deja a quien exporta sin saber si tiene respaldo.
     */
    @Test
    fun `exportar dice en pantalla si salio bien o mal`() = runComposeUiTest {
        bovedaConUnaEntrada()
        val respaldo = ModeloRespaldo(aplicacion)
        val destino = carpeta.root.toPath().resolve("respaldo.json")
        setContent { TemaBoveda { RaizBoveda(aplicacion, modelo) } }

        respaldo.exporta(destino, "no es la maestra", "clave del archivo")
        waitUntil(timeoutMillis = 30_000) { seVe(Textos.AVISO_RESPALDO_MAESTRA_INCORRECTA) }
        assertFalse(Files.exists(destino))

        respaldo.exporta(destino, maestra, "clave del archivo")
        waitUntil(timeoutMillis = 30_000) { seVe(Textos.avisoRespaldoCreado(1)) }
        waitForIdle()
        assertTrue("el aviso tiene que quedarse a la vista", seVe(Textos.avisoRespaldoCreado(1)))
        assertTrue(Files.exists(destino))

        mainClock.advanceTimeBy(15_000)
        assertFalse("y quitarse solo", seVe(Textos.avisoRespaldoCreado(1)))
        respaldo.libera()
    }

    private fun ComposeUiTest.seVe(texto: String) =
        onAllNodes(hasText(texto)).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun `los fallos recientes se ven y se borran desde ajustes`() = runComposeUiTest {
        bovedaConUnaEntrada()
        aplicacion.gestor.fallos.anota("sincronizar", IllegalStateException(secreto))
        setContent { TemaBoveda { PantallaAjustes(aplicacion, modelo, {}, {}) } }

        onNodeWithText(Textos.AJUSTES_FALLOS_VER).performScrollTo().performClick()
        onNodeWithText("sincronizar · IllegalStateException", substring = true).assertExists()
        onNodeWithText(secreto, substring = true).assertDoesNotExist()

        onNodeWithText(Textos.AJUSTES_FALLOS_BORRAR).performClick()
        assertTrue(aplicacion.gestor.fallos.lee().isEmpty())
    }

    @Test
    fun `las licencias de terceros se pueden leer desde ajustes`() = runComposeUiTest {
        bovedaConUnaEntrada()
        setContent { TemaBoveda { PantallaAjustes(aplicacion, modelo, {}, {}) } }

        onNodeWithText(Textos.AJUSTES_LICENCIAS_VER).performScrollTo().performClick()

        onNodeWithText("ZETETIC LLC", substring = true).assertExists()
    }

    @Test
    fun `si otro equipo cambia la entrada, el editor no pierde lo tecleado ni pisa el cambio`() = runComposeUiTest {
        val id = bovedaConUnaEntrada()
        val db = (aplicacion.gestor.estado.value as EstadoBoveda.Abierta).db
        var volvio = 0
        setContent { TemaBoveda { PantallaEditor(modelo, id) { volvio++ } } }
        waitUntil(timeoutMillis = 10_000) { onAllNodes(hasText("carlos")).fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Banco").performTextInput("Mi ")

        runBlocking {
            val dao = db.credencialDao()
            val deOtro = dao.una(id)!!.copy(contrasena = "la del otro", actualizadoEn = System.currentTimeMillis() + 5)
            dao.actualiza(deOtro)
        }
        waitForIdle()
        onNodeWithText("Mi Banco", substring = true).assertExists()
        onNodeWithText(Textos.GUARDAR).performClick()

        waitUntil(timeoutMillis = 10_000) { aplicacion.avisos.mensaje.value == Textos.FALLO_CAMBIADA }
        assertEquals(0, volvio)
        onNodeWithText("Mi Banco", substring = true).assertExists()
        assertEquals("la del otro", runBlocking { db.credencialDao().una(id)!!.contrasena })
    }

    @Test
    fun `guardar vuelve una sola vez y solo cuando ya quedo guardado`() = runComposeUiTest {
        bovedaConUnaEntrada()
        val db = (aplicacion.gestor.estado.value as EstadoBoveda.Abierta).db
        var volvio = 0
        setContent { TemaBoveda { PantallaEditor(modelo, 0) { volvio++ } } }
        onNodeWithText(Textos.EDITOR_TITULO_CAMPO).performTextInput("Correo")
        onNodeWithText(Textos.EDITOR_CONTRASENA).performTextInput("melon-42")

        onNodeWithText(Textos.GUARDAR).performClick()
        waitUntil(timeoutMillis = 10_000) { volvio > 0 }

        assertEquals(1, volvio)
        assertEquals(listOf("Banco", "Correo"), runBlocking { db.credencialDao().listaCompleta().map { it.titulo } })
    }

    @Test
    fun `ser principal pide la maestra antes de ensenar el codigo`() = runComposeUiTest {
        bovedaConUnaEntrada()
        setContent { TemaBoveda { PantallaSincronizacion(aplicacion, modelo) {} } }

        onNodeWithText(Textos.SINCRO_ACTIVAR).performScrollTo().performClick()
        waitUntil(timeoutMillis = 10_000) {
            onAllNodes(hasText(Textos.SINCRO_ES_PRINCIPAL)).fetchSemanticsNodes().isNotEmpty()
        }
        onNodeWithText(Textos.SINCRO_SIN_EQUIPOS).assertExists()
        onNodeWithText(Textos.SINCRO_VINCULAR).performScrollTo().performClick()
        onNodeWithText(Textos.CONTRASENA_MAESTRA).performTextInput("no es esta")
        onNodeWithText(Textos.REAUTENTICA_CONTINUAR).performClick()
        waitUntil(timeoutMillis = 30_000) {
            aplicacion.avisos.mensaje.value == Textos.AVISO_RESPALDO_MAESTRA_INCORRECTA
        }
        onNodeWithContentDescription(Textos.VINCULO_QR).assertDoesNotExist()

        onNodeWithText(Textos.SINCRO_VINCULAR).performClick()
        onNodeWithText(Textos.CONTRASENA_MAESTRA).performTextInput(maestra)
        onNodeWithText(Textos.REAUTENTICA_CONTINUAR).performClick()
        waitUntil(timeoutMillis = 30_000) {
            onAllNodes(hasContentDescription(Textos.VINCULO_QR)).fetchSemanticsNodes().isNotEmpty()
        }
        aplicacion.gestor.bloquea()
    }
}
