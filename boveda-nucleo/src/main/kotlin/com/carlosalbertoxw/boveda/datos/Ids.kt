package com.carlosalbertoxw.boveda.datos

import kotlin.random.Random

/**
 * Los ids de las entradas y de las filas de su historial.
 *
 * Son al azar y no una cuenta. Dos equipos separados guardan cada uno por su
 * lado, y con una cuenta los dos le pondrian el 7 a cosas distintas; al juntarse,
 * una taparia a la otra. Con sesenta y dos bits, que dos coincidan no va a pasar.
 */
object Ids {
    fun nuevo(): Long = Random.nextLong(1, Long.MAX_VALUE / 2)
}
