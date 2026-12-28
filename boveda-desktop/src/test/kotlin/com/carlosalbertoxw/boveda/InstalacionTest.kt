package com.carlosalbertoxw.boveda

import com.carlosalbertoxw.boveda.escritorio.Rutas
import org.junit.Assert.assertFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.nio.file.Path

/**
 * Que la app no se instale donde estan los datos. El desinstalador de Windows borra
 * su carpeta entera, y con ella se iria la boveda.
 */
class InstalacionTest {

    @Test
    fun `en Windows la app se instala fuera de la carpeta de los datos`() {
        assumeTrue("win" in System.getProperty("os.name").lowercase())
        assumeTrue(System.getProperty(Rutas.PROPIEDAD_DATOS) == null)

        // La fija build.gradle.kts, y es relativa a la misma carpeta que usa Rutas.
        val datos = Rutas.directorioDatos().toAbsolutePath()
        val instalacion: Path = datos.parent.resolve(System.getProperty("boveda.instalacion"))

        assertFalse(datos.startsWith(instalacion))
        assertFalse(instalacion.startsWith(datos))
    }
}
