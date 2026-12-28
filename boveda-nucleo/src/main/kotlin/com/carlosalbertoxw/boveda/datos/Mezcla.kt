package com.carlosalbertoxw.boveda.datos

/**
 * Que queda de una entrada que cambio en dos equipos mientras no se veian.
 *
 * Se decide con tres versiones y no con dos: la de aqui, la de alla y la base, que
 * es como estaba la ultima vez que los dos coincidieron. Sin la base no se puede
 * saber quien cambio que, y corregir una nota en el telefono devolveria la
 * contrasena vieja a una cuenta que ya se habia cambiado en la computadora.
 *
 *  - Lo que cambio un solo lado se queda, campo por campo.
 *  - Si los dos cambiaron el mismo campo, gana la version mas reciente. Las notas no:
 *    se conservan las dos, una debajo de la otra.
 *  - **Ninguna contrasena se pierde:** el historial es la union de los dos, menos
 *    lo que alguno borro de el a proposito.
 *  - Papelera contra edicion: gana lo ultimo que se hizo.
 *  - Borrado definitivo contra edicion: gana la edicion. Un borrado se repite con
 *    un toque; una contrasena que ya no existe no se recupera.
 *
 * Va aparte y sin tocar ningun almacen, igual que [Fusion], que es su pariente
 * para cuando no hay base: dos bovedas que nunca se habian visto.
 *
 * Supone que el historial de las tres viene en el mismo orden, que es como lo
 * entrega cada almacen: por id.
 */
object Mezcla {

    /** Una version null es que la entrada no existe: se borro, o todavia no nacia. */
    fun de(base: Respaldo.Entrada?, aqui: Respaldo.Entrada?, alla: Respaldo.Entrada?): Respaldo.Entrada? = when {
        aqui == alla || aqui == base -> alla
        alla == base -> aqui
        aqui == null -> alla?.takeIf { sigueViva(base, it) }
        alla == null -> aqui.takeIf { sigueViva(base, it) }
        else -> junta(base, aqui, alla)
    }

    /** Si lo que le hicieron merece deshacer un borrado definitivo del otro lado. */
    private fun sigueViva(base: Respaldo.Entrada?, entrada: Respaldo.Entrada): Boolean =
        editada(base, entrada) ||
            (base?.credencial?.eliminadoEn != null && entrada.credencial.eliminadoEn == null)

    private fun editada(base: Respaldo.Entrada?, entrada: Respaldo.Entrada): Boolean =
        base == null || CAMPOS.any { it(base.credencial) != it(entrada.credencial) }

    private fun junta(base: Respaldo.Entrada?, aqui: Respaldo.Entrada, alla: Respaldo.Entrada): Respaldo.Entrada {
        val a = aqui.credencial
        val b = alla.credencial
        // Si empatan, la de alla: los dos equipos tienen que decidir lo mismo.
        val reciente = if (a.actualizadoEn > b.actualizadoEn) a else b

        fun campo(de: (Credencial) -> String): String {
            val antes = base?.let { de(it.credencial) }
            return when {
                antes == de(a) -> de(b)
                antes == de(b) -> de(a)
                else -> de(reciente)
            }
        }

        val credencial = b.copy(
            titulo = campo { it.titulo },
            usuario = campo { it.usuario },
            contrasena = campo { it.contrasena },
            sitio = campo { it.sitio },
            notas = notas(base?.credencial, reciente, if (reciente === a) b else a),
            actualizadoEn = reciente.actualizadoEn,
            eliminadoEn = papelera(base, aqui, alla)
        )
        val entrada = Respaldo.normaliza(credencial, historial(base, aqui, alla))
        return entrada.copy(historial = entrada.historial.conIds(credencial.id))
    }

    /**
     * Si las dos notas cambiaron se conservan las dos, la mas reciente primero: el
     * historial solo guarda contrasenas, y una nota pisada no se podria recuperar.
     */
    private fun notas(base: Credencial?, reciente: Credencial, otra: Credencial): String = when {
        base?.notas == reciente.notas -> otra.notas
        base?.notas == otra.notas -> reciente.notas
        otra.notas in reciente.notas -> reciente.notas
        reciente.notas in otra.notas -> otra.notas
        else -> reciente.notas + "\n\n" + otra.notas
    }

    private fun papelera(base: Respaldo.Entrada?, aqui: Respaldo.Entrada, alla: Respaldo.Entrada): Long? {
        val antes = base?.credencial?.eliminadoEn
        val a = aqui.credencial.eliminadoEn
        val b = alla.credencial.eliminadoEn
        if (a != null && b != null) return maxOf(a, b)
        val borrada = a ?: b ?: return null
        // Estaba en la papelera y un lado la saco.
        if (antes != null) return null
        val laOtra = if (a == null) aqui else alla
        val editadaDespues = editada(base, laOtra) && laOtra.credencial.actualizadoEn > borrada
        return borrada.takeUnless { editadaDespues }
    }

    private fun historial(
        base: Respaldo.Entrada?,
        aqui: Respaldo.Entrada,
        alla: Respaldo.Entrada
    ): List<HistorialContrasena> {
        val estaban = base?.historial.orEmpty().mapTo(HashSet()) { it.id }
        val deAqui = aqui.historial.mapTo(HashSet()) { it.id }
        val deAlla = alla.historial.mapTo(HashSet()) { it.id }
        // Lo que estaba y falta en un lado, ese lado lo borro.
        val suyas = alla.historial.filter { it.id in deAqui || it.id !in estaban }
        val nuevasDeAlla = suyas.filter { it.id !in estaban }.mapTo(HashSet()) { it.contrasena }
        // La misma contrasena anotada en los dos equipos, una sola vez.
        val mias = aqui.historial.filter {
            it.id !in deAlla && it.id !in estaban && it.contrasena !in nuevasDeAlla
        }
        return suyas + mias
    }

    private val CAMPOS: List<(Credencial) -> String> =
        listOf({ it.titulo }, { it.usuario }, { it.contrasena }, { it.sitio }, { it.notas })
}

/** Las filas de la entrada [credencialId], en orden, con id nuevo las que aun no tenian. */
fun List<HistorialContrasena>.conIds(credencialId: Long): List<HistorialContrasena> =
    map { it.copy(id = if (it.id == 0L) Ids.nuevo() else it.id, credencialId = credencialId) }.sortedBy { it.id }
