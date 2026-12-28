package com.carlosalbertoxw.boveda.datos

import java.text.Normalizer

/**
 * Lo que las dos apps hacen igual con la boveda, sobre el almacen que cada una tenga.
 * Lo cumple el `CredencialDao` de cada una.
 */
interface Credenciales {
    suspend fun una(id: Long): Credencial?
    suspend fun inserta(credencial: Credencial): Long
    suspend fun actualiza(credencial: Credencial)
    suspend fun mandaAPapelera(id: Long, cuando: Long)
    suspend fun listaConPapelera(): List<Credencial>
    suspend fun historialCompleto(): List<HistorialContrasena>
    suspend fun reemplazaTodo(entradas: List<Respaldo.Entrada>)
    suspend fun aplicaFusion(plan: Fusion.Plan)
}

/**
 * Guarda lo que salio del editor. Devuelve false, sin tocar nada, si la entrada
 * cambio mientras estaba abierta.
 *
 * [credencial] trae el `actualizadoEn` con el que se abrio. Si ya no es el mismo, otro
 * equipo la cambio mientras tanto, y guardar encima borraria su cambio sin que nadie
 * se enterara.
 */
suspend fun Credenciales.guarda(credencial: Credencial, ahora: Long): Boolean {
    if (credencial.id == 0L) {
        inserta(credencial.copy(creadoEn = ahora, actualizadoEn = ahora))
        return true
    }
    val vigente = una(credencial.id)
    if (vigente == null || vigente.enPapelera || vigente.actualizadoEn != credencial.actualizadoEn) return false
    // Siempre hacia delante, aunque el reloj del equipo se haya atrasado.
    actualiza(credencial.copy(actualizadoEn = maxOf(ahora, vigente.actualizadoEn + 1)))
    return true
}

/** Manda la entrada a la papelera. Devuelve false si ya no estaba en la lista. */
suspend fun Credenciales.aparta(id: Long, ahora: Long): Boolean {
    if (una(id)?.enPapelera != false) return false
    mandaAPapelera(id, ahora)
    return true
}

/**
 * La boveda entera, papelera incluida, con el historial de cada entrada.
 *
 * Es lo que se exporta: un respaldo que solo llevara lo activo convertiria "restaurar"
 * en un segundo borrado, y lo que esperaba su plazo en la papelera desapareceria sin
 * que nadie lo decidiera.
 */
suspend fun Credenciales.entradas(): List<Respaldo.Entrada> {
    val historial = historialCompleto().groupBy { it.credencialId }
    return listaConPapelera().map { Respaldo.Entrada(it, historial[it.id].orEmpty()) }
}

/** Cuantas entradas de un respaldo entraron, y como. */
data class Importadas(val agregadas: Int, val omitidas: Int, val actualizadas: Int = 0)

/**
 * Mete en la boveda las entradas de un respaldo. Cada una de las dos ramas es una sola
 * transaccion: si algo falla a mitad, la boveda queda como estaba.
 *
 * Al juntar se compara contra la boveda entera, papelera incluida. Si solo se mirara lo
 * activo, importar dejaria una copia nueva al lado de la que se acaba de borrar, y el
 * borrado se desharia solo sin decir nada.
 */
suspend fun Credenciales.importa(entrantes: List<Respaldo.Entrada>, reemplazar: Boolean): Importadas {
    if (reemplazar) {
        reemplazaTodo(entrantes)
        return Importadas(entrantes.size, 0)
    }
    val plan = Fusion.planifica(entradas(), entrantes)
    aplicaFusion(plan)
    return Importadas(plan.nuevas.size, plan.omitidas, plan.actualizadas.size)
}

/**
 * El buscador del listado. Prepara el texto de cada entrada una sola vez, y no en cada
 * tecla: con una boveda grande, escribir se arrastraria.
 *
 * Ignora acentos y mayusculas: "correo" encuentra "Correo electronico" y "Corréo".
 */
class Buscador(private val credenciales: List<Credencial>) {

    private val textos = credenciales.map { sinAcentos("${it.titulo}\n${it.usuario}\n${it.sitio}") }

    fun busca(texto: String): List<Credencial> {
        if (texto.isBlank()) return credenciales
        val aguja = sinAcentos(texto)
        return credenciales.filterIndexed { i, _ -> aguja in textos[i] }
    }

    private companion object {
        /** Las marcas que deja NFD al separar cada letra de su tilde. */
        val ACENTOS = Regex("\\p{Mn}+")

        fun sinAcentos(texto: String): String =
            Normalizer.normalize(texto.lowercase(), Normalizer.Form.NFD).replace(ACENTOS, "")
    }
}
