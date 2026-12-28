package com.carlosalbertoxw.boveda

/**
 * Un fallo cuyo mensaje se escribio para quien usa la app.
 *
 * El de cualquier otra excepcion no se ensena: lo redacto la libreria que fallo, suele
 * estar en ingles y puede llevar rutas o trozos de datos.
 */
class Explicado(override val message: String) : Exception(message)
