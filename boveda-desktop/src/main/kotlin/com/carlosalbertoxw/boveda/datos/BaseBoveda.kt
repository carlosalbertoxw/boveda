package com.carlosalbertoxw.boveda.datos

import com.carlosalbertoxw.boveda.Explicado
import com.carlosalbertoxw.boveda.Textos
import com.carlosalbertoxw.boveda.seguridad.Sobre
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Lo que hay dentro de la boveda en un instante dado. Inmutable: cada
 * transaccion produce uno nuevo, y solo se publica si llego entero al disco.
 */
data class Contenido(
    val credenciales: List<Credencial>,
    val historial: List<HistorialContrasena>,
    /**
     * La bitacora: de cada entrada, el numero de su ultimo cambio. Las que se
     * borraron para siempre siguen aqui, solo con su numero, para que los demas
     * equipos se enteren. La lleva [BaseBoveda], no quien escribe. Ver
     * [com.carlosalbertoxw.boveda.sincronizacion.Almacen].
     */
    val cambios: Map<Long, Long> = emptyMap(),
    /** Lo que la sincronizacion recuerda de este equipo. No se respalda ni viaja. */
    val estado: Map<String, String> = emptyMap()
) {
    val ultimoCambio: Long get() = cambios.values.maxOrNull() ?: 0L

    /** Este contenido, con un numero nuevo en cada entrada que no este igual que en [antes]. */
    internal fun apuntando(antes: Contenido): Contenido {
        if (credenciales === antes.credenciales && historial === antes.historial) return this
        val como = porEntrada()
        val eran = antes.porEntrada()
        val distintas = (como.keys + eran.keys).filter { como[it] != eran[it] }.sorted()
        if (distintas.isEmpty()) return this
        val primero = ultimoCambio + 1
        return copy(cambios = cambios + distintas.mapIndexed { i, id -> id to primero + i })
    }

    /** Cada entrada con su historial, en un orden que no depende de como se guardo. */
    private fun porEntrada(): Map<Long, Respaldo.Entrada> {
        val suyo = historial.groupBy { it.credencialId }
        return credenciales.associate { c -> c.id to Respaldo.Entrada(c, suyo[c.id].orEmpty().sortedBy { it.id }) }
    }

    companion object {
        val VACIO = Contenido(emptyList(), emptyList())
    }
}

/**
 * La base de la boveda: el equivalente de escritorio de SQLCipher + Room.
 *
 * En Android la base es un SQLite cifrado entero con SQLCipher. En escritorio no
 * hay un SQLCipher para la JVM que funcione igual en Windows, macOS y Linux sin
 * compilar codigo nativo, y meter uno a medias ampliaria la superficie de
 * confianza justo en la pieza mas delicada. Una boveda personal pesa kilobytes,
 * asi que aqui el archivo entero es un solo sobre AES-256-GCM:
 *
 * ```
 * "BVDB" || IV (12) || cifrado( JSON con credenciales, historial y bitacora ) || etiqueta (16)
 * ```
 *
 * Lo que se conserva de SQLCipher es lo que importa:
 *
 *  - El archivo es ruido sin la frase, y la etiqueta GCM detecta cualquier
 *    byte alterado (SQLCipher lo hace con un HMAC por pagina).
 *  - La frase no es la maestra: es aleatoria y la maestra solo la desenvuelve
 *    ([com.carlosalbertoxw.boveda.seguridad.GestorBoveda]).
 *  - Las transacciones son atomicas: se escribe un temporal completo y se
 *    renombra encima ([ArchivoSeguro]). Una credencial y su historial se
 *    mueven juntos o no se mueven, igual que con `@Transaction` en Room.
 *  - **Nunca se destruye lo guardado para poder abrir.** Si el esquema del
 *    archivo es mas nuevo que el que entiende esta version, no se abre y se
 *    dice por que, con los datos intactos.
 *
 * Mientras la boveda esta cerrada no existe ningun objeto de estos: se construye
 * al desbloquear y se descarta al bloquear, con la frase puesta en ceros.
 */
class BaseBoveda private constructor(
    private val archivo: Path,
    private var frase: ByteArray?,
    inicial: Contenido
) {

    private val cerrojo = Any()

    /** Una transaccion a la vez, dure lo que dure. */
    private val turno = Mutex()

    /**
     * La transaccion en curso, atada a la corrutina que la abrio: quien este
     * dentro ve lo que lleva escrito, y nadie mas hasta que se confirme.
     */
    private class EnCurso(val base: BaseBoveda, var contenido: Contenido) :
        AbstractCoroutineContextElement(EnCurso) {
        companion object : CoroutineContext.Key<EnCurso>
    }

    private val _contenido = MutableStateFlow(inicial)

    /** Lo que se observa desde la interfaz. Al cerrar pasa a vacio. */
    val contenido: StateFlow<Contenido> = _contenido.asStateFlow()

    private val dao = CredencialDao(this)

    fun credencialDao(): CredencialDao = dao

    val abierta: Boolean get() = synchronized(cerrojo) { frase != null }

    /**
     * Lectura de una sola vez. Falla si la base ya se cerro, igual que Room
     * contra una base cerrada: devolver una lista vacia haria creer a quien
     * exporta que la boveda estaba vacia.
     */
    internal suspend fun lee(): Contenido = enCurso()?.contenido ?: confirmado()

    private fun confirmado(): Contenido = synchronized(cerrojo) {
        checkNotNull(frase) { Textos.ERROR_BASE_CERRADA }
        _contenido.value
    }

    private suspend fun enCurso(): EnCurso? = currentCoroutineContext()[EnCurso]?.takeIf { it.base === this }

    /**
     * Varios cambios de una sola pieza. Lo que se escriba dentro se va juntando en
     * memoria y llega al disco al terminar, en una sola escritura; si algo falla
     * antes, no llega nada. Dentro de otra transaccion, se une a ella.
     *
     * El turno es un Mutex, que no ocupa ningun hilo: quien espera puede ser la
     * interfaz.
     */
    internal suspend fun <T> enTransaccion(bloque: suspend () -> T): T {
        if (enCurso() != null) return bloque()
        return turno.withLock {
            val antes = confirmado()
            val curso = EnCurso(this, antes)
            val respuesta = withContext(curso) { bloque() }
            if (curso.contenido !== antes) withContext(Dispatchers.IO) { confirma(curso.contenido) }
            respuesta
        }
    }

    /**
     * El cerrojo de aqui es normal y no el Mutex porque dentro no hay ninguna
     * suspension: cifrar y escribir unos kilobytes. Asi [cierra] puede esperar a que
     * termine la escritura en curso sin ser suspend, y la frase no se pone en ceros
     * a media escritura.
     */
    private fun confirma(nuevo: Contenido) = synchronized(cerrojo) {
        val llave = checkNotNull(frase) { Textos.ERROR_BASE_CERRADA }
        escribe(archivo, llave, nuevo)
        _contenido.value = nuevo
    }

    /**
     * Aplica un cambio de forma atomica. El bloque recibe el contenido actual y
     * devuelve el nuevo junto con lo que la operacion quiera contestar. Si
     * devuelve el mismo objeto no se escribe nada.
     */
    internal suspend fun <T> transaccion(cambio: (Contenido) -> Pair<Contenido, T>): T = enTransaccion {
        val curso = checkNotNull(enCurso())
        val (nuevo, respuesta) = cambio(curso.contenido)
        if (nuevo !== curso.contenido) curso.contenido = nuevo.apuntando(curso.contenido)
        respuesta
    }

    fun cierra() {
        synchronized(cerrojo) {
            frase?.let { Sobre.borra(it) }
            frase = null
            _contenido.value = Contenido.VACIO
        }
    }

    companion object {
        const val NOMBRE = "boveda.dat"

        /**
         * Version de la estructura de dentro. Va a la par de la de Android: la 2
         * trajo `eliminadoEn` y el historial; la 3, la bitacora de cambios y el
         * estado de la sincronizacion.
         *
         * Politica de migracion: **siempre explicita, nunca destructiva.** Al
         * cambiar la estructura hay que subir este numero y escribir en
         * [migra] el paso desde la anterior. Un archivo de un esquema mas nuevo
         * no se abre ni se toca.
         */
        const val ESQUEMA = 3

        private val MAGIA = "BVDB".toByteArray(Charsets.US_ASCII)

        /** La cabecera va autenticada: nadie puede hacer pasar el archivo por otro formato. */
        private val AAD = "boveda-base|1|AES-256-GCM".toByteArray(Charsets.UTF_8)

        /**
         * Abre la base con [frase]. La base se queda con el arreglo y lo pone en
         * ceros al cerrar, asi que quien llama debe pasar una copia suya, igual
         * que con SupportOpenHelperFactory.
         *
         * Lanza [java.nio.file.NoSuchFileException] si no hay archivo —crear uno
         * vacio en su lugar haria creer que se perdio todo— y
         * [java.security.GeneralSecurityException] si la frase no lo abre o si
         * alguien lo altero.
         */
        fun abre(directorio: Path, frase: ByteArray): BaseBoveda =
            con(directorio, frase) { leeArchivo(it, frase) }

        /** Una base nueva y vacia. No pisa la que hubiera: lanza [FileAlreadyExistsException]. */
        fun crea(directorio: Path, frase: ByteArray): BaseBoveda = con(directorio, frase) { archivo ->
            if (Files.exists(archivo)) throw FileAlreadyExistsException(archivo.toString())
            Contenido.VACIO.also { escribe(archivo, frase, it) }
        }

        private fun con(directorio: Path, frase: ByteArray, obten: (Path) -> Contenido): BaseBoveda {
            val archivo = directorio.resolve(NOMBRE)
            try {
                return BaseBoveda(archivo, frase, obten(archivo))
            } catch (e: Throwable) {
                Sobre.borra(frase)
                throw e
            }
        }

        fun existe(directorio: Path): Boolean = Files.exists(directorio.resolve(NOMBRE))

        /** Borra el archivo y su temporal. Se usa al restablecer la boveda. */
        fun borraArchivos(directorio: Path) {
            listOf(NOMBRE, "$NOMBRE.tmp").forEach { Files.deleteIfExists(directorio.resolve(it)) }
        }

        // --- Disco ------------------------------------------------------

        private fun escribe(archivo: Path, frase: ByteArray, contenido: Contenido) {
            val claro = aJson(contenido).toString().toByteArray(Charsets.UTF_8)
            try {
                ArchivoSeguro.escribe(archivo, MAGIA + Sobre.cierra(frase, claro, AAD))
            } finally {
                Sobre.borra(claro)
            }
        }

        private fun leeArchivo(archivo: Path, frase: ByteArray): Contenido {
            val bytes = Files.readAllBytes(archivo)
            val esNuestro = bytes.size > MAGIA.size + Sobre.BYTES_IV &&
                bytes.copyOfRange(0, MAGIA.size).contentEquals(MAGIA)
            if (!esNuestro) throw Explicado(Textos.ERROR_BASE_ILEGIBLE)
            val claro = Sobre.abre(frase, bytes.copyOfRange(MAGIA.size, bytes.size), AAD)
            try {
                return migra(JSONObject(String(claro, Charsets.UTF_8)))
            } finally {
                Sobre.borra(claro)
            }
        }

        /**
         * Lleva el JSON de cualquier esquema conocido al actual, sin descartar nada.
         *
         * De la 2 a la 3, cada entrada estrena su renglon en la bitacora: sin el, un
         * equipo que se conectara no sabria que existe.
         */
        private fun migra(json: JSONObject): Contenido {
            val esquema = json.optInt("esquema", -1)
            if (esquema !in 1..ESQUEMA) throw Explicado(Textos.errorEsquemaFuturo(esquema, ESQUEMA))
            val contenido = deJson(json)
            return if (esquema < 3) contenido.apuntando(Contenido.VACIO) else contenido
        }

        private fun aJson(contenido: Contenido): JSONObject = JSONObject().apply {
            put("esquema", ESQUEMA)
            put(
                "cambios",
                JSONObject().apply { contenido.cambios.forEach { (id, numero) -> put(id.toString(), numero) } }
            )
            put("estado", JSONObject().apply { contenido.estado.forEach { (clave, valor) -> put(clave, valor) } })
            put(
                "credenciales",
                JSONArray().apply {
                    contenido.credenciales.forEach { c ->
                        put(
                            JSONObject().apply {
                                put("id", c.id)
                                put("titulo", c.titulo)
                                put("usuario", c.usuario)
                                put("contrasena", c.contrasena)
                                put("sitio", c.sitio)
                                put("notas", c.notas)
                                put("creadoEn", c.creadoEn)
                                put("actualizadoEn", c.actualizadoEn)
                                c.eliminadoEn?.let { put("eliminadoEn", it) }
                            }
                        )
                    }
                }
            )
            put(
                "historial",
                JSONArray().apply {
                    contenido.historial.forEach { h ->
                        put(
                            JSONObject().apply {
                                put("id", h.id)
                                put("credencialId", h.credencialId)
                                put("contrasena", h.contrasena)
                                put("creadoEn", h.creadoEn)
                                put("actual", h.actual)
                            }
                        )
                    }
                }
            )
        }

        private fun deJson(json: JSONObject): Contenido {
            val credenciales = json.getJSONArray("credenciales").let { lista ->
                (0 until lista.length()).map { i ->
                    val c = lista.getJSONObject(i)
                    Credencial(
                        id = c.getLong("id"),
                        titulo = c.getString("titulo"),
                        usuario = c.getString("usuario"),
                        contrasena = c.getString("contrasena"),
                        sitio = c.optString("sitio"),
                        notas = c.optString("notas"),
                        creadoEn = c.getLong("creadoEn"),
                        actualizadoEn = c.getLong("actualizadoEn"),
                        eliminadoEn = if (c.has("eliminadoEn")) c.getLong("eliminadoEn") else null
                    )
                }
            }
            val historial = json.getJSONArray("historial").let { lista ->
                (0 until lista.length()).map { i ->
                    val h = lista.getJSONObject(i)
                    HistorialContrasena(
                        id = h.getLong("id"),
                        credencialId = h.getLong("credencialId"),
                        contrasena = h.getString("contrasena"),
                        creadoEn = h.getLong("creadoEn"),
                        actual = h.getBoolean("actual")
                    )
                }
            }
            return Contenido(
                credenciales = credenciales,
                historial = historial,
                cambios = json.optJSONObject("cambios")?.let { cambios ->
                    cambios.keySet().associate { it.toLong() to cambios.getLong(it) }
                }.orEmpty(),
                estado = json.optJSONObject("estado")?.let { estado ->
                    estado.keySet().associateWith { estado.getString(it) }
                }.orEmpty()
            )
        }
    }
}
