package com.carlosalbertoxw.boveda

import android.content.Context
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.carlosalbertoxw.boveda.datos.Credencial
import com.carlosalbertoxw.boveda.seguridad.EstadoBoveda
import com.carlosalbertoxw.boveda.ui.pantallas.SEGUNDOS_VISIBLE
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Las protecciones que viven en la interfaz y no en las capas de abajo, con la
 * app de verdad: MainActivity, la navegacion entera y SQLCipher debajo.
 *
 * Que la contrasena salga tapada y se vuelva a tapar sola, o que no se pueda
 * crear la boveda con una maestra que no coincide, son decisiones de la
 * pantalla: ninguna prueba del gestor o del DAO las veria romperse. Son las
 * mismas que PantallasTest de escritorio.
 */
@RunWith(AndroidJUnit4::class)
class PantallasTest {

    @get:Rule
    val compose = createEmptyComposeRule()

    private val contexto: Context = ApplicationProvider.getApplicationContext()
    private val aplicacion get() = AplicacionBoveda.de(contexto)
    private var escenario: ActivityScenario<MainActivity>? = null

    private val maestra = "correcto caballo bateria grapa"
    private val secreto = "N0-la-adivinas #2026"

    private fun texto(id: Int, vararg formato: Any) = contexto.getString(id, *formato)

    @Before
    fun arranca() {
        // El gestor vive en la Application y sobrevive entre pruebas: cada una
        // empieza con la boveda sin crear.
        aplicacion.gestor.restablece()
    }

    @After
    fun termina() {
        escenario?.close()
        aplicacion.gestor.restablece()
    }

    private fun abreLaApp() {
        escenario = ActivityScenario.launch(MainActivity::class.java)
    }

    /** Crea la boveda sin pasar por la interfaz y le mete una entrada. */
    private fun bovedaConUnaEntrada() = runBlocking {
        aplicacion.gestor.crea(maestra.toCharArray())
        val db = (aplicacion.gestor.estado.value as EstadoBoveda.Abierta).db
        db.credencialDao().inserta(Credencial(titulo = "Banco", usuario = "carlos", contrasena = secreto))
    }

    private fun esperaTexto(valor: String) {
        compose.waitUntil(timeoutMillis = 30_000) {
            compose.onAllNodes(hasText(valor)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun la_boveda_no_se_crea_hasta_que_las_dos_maestras_coinciden() {
        abreLaApp()

        compose.onNodeWithText(texto(R.string.contrasena_maestra)).performTextInput(maestra)
        compose.onNodeWithText(texto(R.string.alta_repite)).performTextInput("$maestra y otra cosa")

        compose.onNodeWithText(texto(R.string.alta_no_coinciden)).assertExists()
        compose.onNodeWithText(texto(R.string.alta_crear)).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun crear_la_boveda_desde_la_pantalla_de_alta_la_deja_abierta() {
        abreLaApp()

        compose.onNodeWithText(texto(R.string.contrasena_maestra)).performTextInput(maestra)
        compose.onNodeWithText(texto(R.string.alta_repite)).performTextInput(maestra)
        compose.onNodeWithText(texto(R.string.alta_crear)).performScrollTo().assertIsEnabled().performClick()

        // PBKDF2 con las iteraciones reales: tarda lo suyo.
        compose.waitUntil(timeoutMillis = 30_000) { aplicacion.gestor.abierta }
    }

    @Test
    fun la_contrasena_sale_tapada_se_descubre_y_se_vuelve_a_tapar_sola() {
        bovedaConUnaEntrada()
        abreLaApp()
        esperaTexto("Banco")
        compose.onNodeWithText("Banco").performClick()
        esperaTexto("carlos")

        compose.onNodeWithText(secreto).assertDoesNotExist()

        compose.onNodeWithContentDescription(texto(R.string.mostrar)).performClick()
        compose.onNodeWithText(secreto).assertExists()

        compose.mainClock.advanceTimeBy(SEGUNDOS_VISIBLE * 1000L + 1_000)
        compose.onNodeWithText(secreto).assertDoesNotExist()
        compose.onNodeWithContentDescription(texto(R.string.mostrar)).assertExists()
    }

    @Test
    fun las_licencias_de_terceros_se_pueden_leer_desde_ajustes() {
        bovedaConUnaEntrada()
        abreLaApp()
        esperaTexto("Banco")

        compose.onNodeWithContentDescription(texto(R.string.listado_ajustes)).performClick()
        compose.onNodeWithText(texto(R.string.ajustes_licencias_ver)).performScrollTo().performClick()

        compose.onNodeWithText("ZETETIC LLC", substring = true).assertExists()
    }

    @Test
    fun el_editor_vuelve_solo_cuando_ya_quedo_guardado() {
        bovedaConUnaEntrada()
        abreLaApp()
        esperaTexto("Banco")

        compose.onNodeWithContentDescription(texto(R.string.listado_nueva_entrada)).performClick()
        compose.onNodeWithText(texto(R.string.editor_titulo_campo)).performTextInput("Correo")
        compose.onNodeWithText(texto(R.string.editor_contrasena)).performTextInput("melon-42")
        compose.onNodeWithText(texto(R.string.guardar)).performClick()

        // De vuelta en el listado, con las dos.
        esperaTexto("Correo")
        esperaTexto("Banco")
        val db = (aplicacion.gestor.estado.value as EstadoBoveda.Abierta).db
        assertEquals(2, runBlocking { db.credencialDao().listaCompleta().size })
    }

    @Test
    fun conectarse_pide_la_maestra_y_rechaza_un_codigo_que_no_es_de_boveda() {
        bovedaConUnaEntrada()
        abreLaApp()
        esperaTexto("Banco")
        compose.onNodeWithContentDescription(texto(R.string.listado_ajustes)).performClick()
        compose.onNodeWithText(texto(R.string.sincro_abrir)).performScrollTo().performClick()

        compose.onNodeWithText(texto(R.string.sincro_pegar)).performScrollTo().performClick()
        compose.onNodeWithText(texto(R.string.conectar_codigo)).performTextInput("https://example.com")
        compose.onNodeWithText(texto(R.string.conectar_confirmar)).assertIsNotEnabled()
        compose.onNodeWithText(texto(R.string.contrasena_maestra)).performScrollTo().performTextInput(maestra)
        compose.onNodeWithText(texto(R.string.conectar_confirmar)).performClick()

        esperaTexto(texto(R.string.fallo_codigo_ajeno))
        val db = (aplicacion.gestor.estado.value as EstadoBoveda.Abierta).db
        assertEquals(1, runBlocking { db.credencialDao().listaCompleta().size })
    }
}
