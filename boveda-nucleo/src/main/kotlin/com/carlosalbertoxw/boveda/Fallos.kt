package com.carlosalbertoxw.boveda

import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Un renglon de [Fallos]. [veces] cuenta los iguales que llegaron seguidos. */
data class Fallo(val cuando: Long, val operacion: String, val tipo: String, val veces: Int = 1)

/**
 * Los ultimos fallos que la app no esperaba, en un archivo de texto de su carpeta.
 *
 * Solo guarda cuando paso, que se estaba haciendo y de que tipo fue el error. Nunca el
 * mensaje de la excepcion, que puede traer datos de la boveda. No sale del equipo: se
 * ve y se borra desde Ajustes.
 *
 * Va fuera de la boveda y sin cifrar porque uno de los fallos que interesa es que no
 * se pueda abrir. Si no se puede escribir, se sigue como si nada.
 */
class Fallos(private val archivo: File, private val ahora: () -> Long = System::currentTimeMillis) {

    @Synchronized
    fun anota(operacion: String, error: Throwable) {
        val nuevo = Fallo(ahora(), operacion, tipo(error))
        val antes = lee()
        val ultimo = antes.lastOrNull()
        // Lo que se reintenta solo falla igual una y otra vez, y taparia lo demas.
        val juntos = if (ultimo?.operacion == nuevo.operacion && ultimo.tipo == nuevo.tipo) {
            antes.dropLast(1) + nuevo.copy(veces = ultimo.veces + 1)
        } else {
            antes + nuevo
        }
        try {
            archivo.writeText(juntos.takeLast(MAXIMO).joinToString("") { renglon(it) })
        } catch (_: IOException) {
            // Ver arriba: quedarse sin apunte no es motivo para fallar.
        }
    }

    @Synchronized
    fun lee(): List<Fallo> = try {
        if (archivo.exists()) archivo.readLines().mapNotNull(::deRenglon) else emptyList()
    } catch (_: IOException) {
        emptyList()
    }

    @Synchronized
    fun borra() {
        archivo.delete()
    }

    private fun renglon(f: Fallo) = "${f.cuando}\t${f.operacion}\t${f.tipo}\t${f.veces}\n"

    private fun deRenglon(texto: String): Fallo? {
        val partes = texto.split('\t')
        val cuando = partes.getOrNull(0)?.toLongOrNull()
        val veces = partes.getOrNull(3)?.toIntOrNull()
        return if (cuando == null || veces == null) null else Fallo(cuando, partes[1], partes[2], veces)
    }

    /** El nombre de la clase y el de la que lo causo. */
    private fun tipo(error: Throwable): String =
        generateSequence(error) { it.cause }.take(CAUSAS).joinToString(" < ") { it.javaClass.simpleName }

    companion object {
        const val NOMBRE = "fallos.txt"
        private const val MAXIMO = 50
        private const val CAUSAS = 3

        /** Como se ensenan: uno por renglon, el mas reciente primero. */
        fun texto(fallos: List<Fallo>): String {
            val fecha = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
            return fallos.asReversed().joinToString("\n") {
                val veces = if (it.veces > 1) " (x${it.veces})" else ""
                "${fecha.format(Date(it.cuando))} · ${it.operacion} · ${it.tipo}$veces"
            }
        }
    }
}
