package com.carlosalbertoxw.boveda.sincronizacion

import com.carlosalbertoxw.boveda.datos.Credencial
import com.carlosalbertoxw.boveda.datos.HistorialContrasena
import com.carlosalbertoxw.boveda.datos.Respaldo
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/*
 * Lo que se dicen un equipo y la app principal. Ver docs/sincronizacion.md.
 *
 * Todo viaja por HTTPS dentro de la red local; aqui solo esta que se dice, no
 * por donde.
 */

/**
 * La version de lo que esta escrito en este archivo. Dos equipos con versiones
 * distintas no se hablan: hay que subirla al cambiar cualquier mensaje, o al
 * agregarle a las entradas algo que un equipo sin actualizar perderia.
 */
const val VERSION_PROTOCOLO = 2

internal object Rutas {
    const val VINCULA = "/vincula"
    const val ESPERA = "/espera"
    const val CAMBIOS = "/cambios"
    const val OPERA = "/opera"
    const val OPERACION = "/operacion"
    const val DESVINCULA = "/desvincula"
}

internal class PeticionDeVinculo(val codigo: String, val equipoId: String, val nombre: String) {
    fun aBytes() = JSONObject()
        .put("codigo", codigo).put("equipoId", equipoId).put("nombre", nombre).aBytes()

    companion object {
        fun lee(bytes: ByteArray) = json(bytes).let {
            PeticionDeVinculo(it.getString("codigo"), it.getString("equipoId"), it.getString("nombre"))
        }
    }
}

/** [llave] es la de acceso del equipo. Solo viaja esta vez. */
internal class Vinculo(val llave: String, val principal: String) {
    fun aBytes() = JSONObject().put("llave", llave).put("principal", principal).aBytes()

    companion object {
        fun lee(bytes: ByteArray) =
            json(bytes).let { Vinculo(it.getString("llave"), it.getString("principal")) }
    }
}

/** "Avisame cuando haya algo despues de [desde]", que es de la rama [rama]. Ver [Ramas]. */
internal class Espera(val desde: Long, val rama: String, val epoca: String, val millis: Long) {
    fun aBytes() = JSONObject()
        .put("desde", desde).put("rama", rama).put("epoca", epoca).put("millis", millis).aBytes()

    companion object {
        fun lee(bytes: ByteArray) = json(bytes).let {
            Espera(it.getLong("desde"), it.getString("rama"), it.getString("epoca"), it.getLong("millis"))
        }
    }
}

/** [ahora] es la hora de la principal: los demas se ajustan a ella. [rama] es la de [ultimo]. */
internal class Situacion(
    val epoca: String,
    val ultimo: Long,
    val rama: String,
    val ahora: Long,
    val principal: String
) {
    fun aBytes() = JSONObject()
        .put("epoca", epoca).put("ultimo", ultimo).put("rama", rama).put("ahora", ahora)
        .put("principal", principal).aBytes()

    companion object {
        fun lee(bytes: ByteArray) = json(bytes).let {
            Situacion(
                it.getString("epoca"),
                it.getLong("ultimo"),
                it.getString("rama"),
                it.getLong("ahora"),
                it.getString("principal")
            )
        }
    }
}

internal class PideCambios(val desde: Long, val rama: String, val limite: Int) {
    fun aBytes() = JSONObject().put("desde", desde).put("rama", rama).put("limite", limite).aBytes()

    companion object {
        fun lee(bytes: ByteArray) =
            json(bytes).let { PideCambios(it.getLong("desde"), it.getString("rama"), it.getInt("limite")) }
    }
}

/**
 * [ultimo] es el ultimo cambio de la principal; [hasta], a donde llega esta pagina, que
 * es de la rama [rama].
 *
 * Sin [sigue], lo que traia quien pregunta no lleva hasta aqui: la principal volvio a
 * una copia vieja, y este lote no se puede poner encima de lo suyo.
 */
internal class Pagina(
    val epoca: String,
    val ultimo: Long,
    val hasta: Long,
    val rama: String,
    val sigue: Boolean,
    val lote: Lote
) {
    fun aBytes() = JSONObject()
        .put("epoca", epoca).put("ultimo", ultimo).put("hasta", hasta).put("rama", rama).put("sigue", sigue)
        .put("lote", LoteJson.escribe(lote)).aBytes()

    companion object {
        fun lee(bytes: ByteArray) = json(bytes).let {
            Pagina(
                it.getString("epoca"),
                it.getLong("ultimo"),
                it.getLong("hasta"),
                it.getString("rama"),
                it.getBoolean("sigue"),
                LoteJson.lee(it.getJSONArray("lote"))
            )
        }
    }
}

/**
 * Lo que se guardo en otro equipo, para que la principal lo haga suyo.
 *
 * [base] es el ultimo cambio de ella que el equipo ya habia juntado con lo suyo, y
 * [rama], la suya. Si la principal va mas adelante, falta juntar algo y no se acepta: el equipo se pone
 * al dia y lo vuelve a mandar. Es lo que impide que dos equipos se pisen una
 * contrasena.
 */
internal class Operacion(
    val id: String,
    val epoca: String,
    val base: Long,
    val rama: String,
    val lote: Lote
) {
    fun aBytes() = JSONObject()
        .put("id", id).put("epoca", epoca).put("base", base).put("rama", rama)
        .put("lote", LoteJson.escribe(lote)).aBytes()

    companion object {
        fun lee(bytes: ByteArray) = json(bytes).let {
            Operacion(
                it.getString("id"),
                it.getString("epoca"),
                it.getLong("base"),
                it.getString("rama"),
                LoteJson.lee(it.getJSONArray("lote"))
            )
        }
    }
}

internal class Consulta(val id: String) {
    fun aBytes() = JSONObject().put("id", id).aBytes()

    companion object {
        fun lee(bytes: ByteArray) = Consulta(json(bytes).getString("id"))
    }
}

internal enum class Veredicto { APLICADA, ATRASADA, RECHAZADA, DESCONOCIDA }

/** Si se aplico, [cambio] es en que numero quedo la principal, y [rama], la de ese numero. */
internal class Resultado(val veredicto: Veredicto, val cambio: Long = 0L, val rama: String = "") {
    fun aBytes() = JSONObject()
        .put("veredicto", veredicto.name).put("cambio", cambio).put("rama", rama).aBytes()

    companion object {
        fun lee(bytes: ByteArray) = json(bytes).let { json ->
            val nombre = json.getString("veredicto")
            val veredicto = Veredicto.entries.firstOrNull { it.name == nombre }
                ?: throw JSONException("veredicto desconocido")
            Resultado(veredicto, json.getLong("cambio"), json.getString("rama"))
        }
    }
}

/**
 * Las entradas tal y como viajan. A diferencia del respaldo, aqui si van los
 * ids: la copia de cada equipo es la misma que la de la principal, fila por fila.
 */
internal object LoteJson {

    fun escribe(lote: Lote): JSONArray = JSONArray().apply { lote.forEach { put(cambio(it)) } }

    private fun cambio(cambio: Cambio) = JSONObject().apply {
        put("id", cambio.credencialId)
        // Sin "entrada" es que se borro para siempre.
        cambio.entrada?.let { put("entrada", entrada(it)) }
    }

    private fun entrada(entrada: Respaldo.Entrada) = JSONObject().apply {
        val c = entrada.credencial
        put("titulo", c.titulo)
        put("usuario", c.usuario)
        put("contrasena", c.contrasena)
        put("sitio", c.sitio)
        put("notas", c.notas)
        put("creadoEn", c.creadoEn)
        put("actualizadoEn", c.actualizadoEn)
        c.eliminadoEn?.let { put("eliminadoEn", it) }
        put(
            "historial",
            JSONArray().apply {
                entrada.historial.forEach {
                    put(
                        JSONObject().put("id", it.id).put("contrasena", it.contrasena)
                            .put("creadoEn", it.creadoEn).put("actual", it.actual)
                    )
                }
            }
        )
    }

    fun lee(lista: JSONArray): Lote = lista.objetos().map {
        val id = it.getLong("id")
        Cambio(id, if (it.has("entrada")) entrada(id, it.getJSONObject("entrada")) else null)
    }

    private fun entrada(id: Long, json: JSONObject) = Respaldo.Entrada(
        Credencial(
            id = id,
            titulo = json.getString("titulo"),
            usuario = json.getString("usuario"),
            contrasena = json.getString("contrasena"),
            sitio = json.getString("sitio"),
            notas = json.getString("notas"),
            creadoEn = json.getLong("creadoEn"),
            actualizadoEn = json.getLong("actualizadoEn"),
            eliminadoEn = if (json.has("eliminadoEn")) json.getLong("eliminadoEn") else null
        ),
        json.getJSONArray("historial").objetos().map {
            HistorialContrasena(
                id = it.getLong("id"),
                credencialId = id,
                contrasena = it.getString("contrasena"),
                creadoEn = it.getLong("creadoEn"),
                actual = it.getBoolean("actual")
            )
        }
    )
}

internal fun JSONArray.objetos(): List<JSONObject> = (0 until length()).map { getJSONObject(it) }

private fun JSONObject.aBytes(): ByteArray = toString().toByteArray(Charsets.UTF_8)

private fun json(bytes: ByteArray) = JSONObject(String(bytes, Charsets.UTF_8))

/** Lo que se pide y se contesta, sin saber de HTTP: asi se prueba sin abrir puertos. */
class Peticion(
    val ruta: String,
    val llave: String?,
    val version: Int,
    /** Lee el cuerpo, hasta un maximo. Se llama solo despues de saber quien pide. */
    val cuerpo: (limite: Int) -> ByteArray
)

class Respuesta(val codigo: Int, val cuerpo: ByteArray = ByteArray(0)) {
    companion object {
        const val BIEN = 200
        const val MAL_PEDIDO = 400
        const val NO_AUTORIZADO = 401
        const val NO_EXISTE = 404
        const val OTRA_VERSION = 426
        const val FALLO = 500
    }
}

/** Por donde habla un equipo con la principal. */
interface Canal {
    /** Lanza [SinConexion], [NoAutorizado] u [OtraVersion]. */
    suspend fun pide(ruta: String, cuerpo: ByteArray, esperaMillis: Int = ESPERA_NORMAL): ByteArray

    companion object {
        const val ESPERA_NORMAL = 6_000
    }
}

internal suspend fun <R> Canal.pregunta(
    ruta: String,
    cuerpo: ByteArray,
    esperaMillis: Int = Canal.ESPERA_NORMAL,
    lee: (ByteArray) -> R
): R {
    val respuesta = pide(ruta, cuerpo, esperaMillis)
    return try {
        lee(respuesta)
    } catch (fallo: JSONException) {
        // Contesto algo que no se entiende: no se sabe que hizo.
        throw SinConexion(pudoLlegar = true, fallo)
    }
}

/** Con que atiende la principal a los demas. Solo lo hay en escritorio. */
interface Servidor {
    /** Empieza a atender. Lanza [java.io.IOException] si no hay por donde. */
    fun abre(identidad: Identidad, atiende: suspend (Peticion) -> Respuesta): Puerta
}

/** Un servidor abierto. Cada uno se cierra a si mismo y a ningun otro. */
interface Puerta {
    val puerto: Int

    /** En que direcciones de la red local se le encuentra ahora mismo. */
    fun direcciones(): List<String>

    fun cierra()
}

internal object Azar {
    private val fuente = SecureRandom()

    val EN_URL: Base64.Encoder = Base64.getUrlEncoder().withoutPadding()

    /** 256 bits por omision: no hay forma de adivinarla probando. */
    fun texto(bytes: Int = 32): String = EN_URL.encodeToString(ByteArray(bytes).also(fuente::nextBytes))

    fun huella(texto: String): String = huella(texto.toByteArray())

    fun huella(bytes: ByteArray): String =
        EN_URL.encodeToString(MessageDigest.getInstance("SHA-256").digest(bytes))

    /** Sin delatar por el tiempo que tarda en que letra dejaron de coincidir. */
    fun iguales(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(), b.toByteArray())
}

/**
 * Lo que lleva el QR con el que se vincula un equipo.
 *
 * Trae la huella del certificado de la principal, y por eso nadie en la red
 * puede hacerse pasar por ella: quien escaneo el QR ya sabe a quien tiene que
 * encontrar del otro lado.
 */
data class CodigoDeVinculo(
    val direcciones: List<String>,
    val puerto: Int,
    val huella: String,
    /** Sirve una vez y por pocos minutos. */
    val codigo: String
) {
    val texto: String
        get() = listOf(MARCA, direcciones.joinToString(","), puerto, huella, codigo).joinToString("|")

    companion object {
        private const val MARCA = "BOVEDA1"

        /** Lanza [Motivo.CODIGO_AJENO] si no es uno de estos. */
        fun lee(texto: String): CodigoDeVinculo {
            val partes = texto.trim().split('|')
            val puerto = partes.getOrNull(2)?.toIntOrNull()?.takeIf { it in 1..65_535 }
            val esNuestro = partes.size == 5 && partes[0] == MARCA && partes.none { it.isBlank() }
            if (!esNuestro || puerto == null) throw FalloDeSincronizacion(Motivo.CODIGO_AJENO)
            // Solo se toca a puertas de la red local: un codigo ajeno no puede llevar al
            // equipo a otro sitio.
            val direcciones = partes[1].split(',')
            if (!direcciones.all(Vecindario::esDeCasa)) throw FalloDeSincronizacion(Motivo.CODIGO_AJENO)
            return CodigoDeVinculo(direcciones, puerto, partes[3], partes[4])
        }
    }
}
