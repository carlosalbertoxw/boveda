package com.carlosalbertoxw.boveda.sincronizacion

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter

/**
 * Dibuja y lee el QR de [CodigoDeVinculo]. Corre entero en el equipo.
 *
 * Las dos mitades estan juntas, y no cada una en su app, para poder probarlas
 * dibujando un codigo y leyendolo de vuelta, sin camara de por medio.
 */
object CodigoQr {

    /** Un cuadro por modulo, sin margen: `[y][x]` es cierto si va en negro. */
    fun dibuja(texto: String): List<BooleanArray> {
        val matriz = QRCodeWriter()
            .encode(texto, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
        return List(matriz.height) { y -> BooleanArray(matriz.width) { x -> matriz[x, y] } }
    }

    /**
     * Lo que dice el QR de una imagen en grises, o null si no se ve ninguno.
     * [grises] lleva un byte por pixel, en renglones de [paso] bytes.
     */
    fun lee(grises: ByteArray, paso: Int, ancho: Int, alto: Int): String? {
        if (paso < ancho || grises.size < paso * (alto - 1) + ancho) return null
        val imagen = PlanarYUVLuminanceSource(grises, paso, alto, 0, 0, ancho, alto, false)
        return try {
            QRCodeReader()
                .decode(BinaryBitmap(HybridBinarizer(imagen)), mapOf(DecodeHintType.TRY_HARDER to true))
                .text
        } catch (_: ReaderException) {
            null
        }
    }
}
