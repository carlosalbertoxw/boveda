package com.carlosalbertoxw.boveda

import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Que el texto de licencias llegue empaquetado y diga lo que tiene que decir.
 * Si el recurso se perdiera en un cambio de build, Ajustes → Licencias se
 * quedaria vacio sin que nada mas fallara.
 */
class LicenciasTest {

    @Test
    fun `el texto de licencias esta empaquetado y nombra lo que se redistribuye`() {
        val texto = Licencias.texto

        assertTrue(texto.contains("MIT License"))
        // SQLCipher pide reproducir su aviso en la distribucion binaria.
        assertTrue(texto.contains("Copyright (c) 2008-2023, ZETETIC LLC"))
        // Igual que Skia, que va dentro de Skiko en los instaladores de escritorio.
        assertTrue(texto.contains("Copyright (c) 2011 Google Inc. All rights reserved."))
        // Y lo que Skia compila dentro, con la direccion de cada licencia.
        listOf("FreeType", "HarfBuzz", "ICU", "libpng", "zlib", "Expat", "libjpeg-turbo", "libwebp")
            .forEach { assertTrue("falta $it", texto.contains(it)) }
        assertTrue(texto.contains("ZXing"))
        assertTrue(texto.contains("CameraX"))
        assertTrue(texto.contains("Apache License"))
        assertTrue(texto.contains("Bóveda"))
    }
}
