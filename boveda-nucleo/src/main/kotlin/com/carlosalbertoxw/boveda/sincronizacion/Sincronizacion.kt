package com.carlosalbertoxw.boveda.sincronizacion

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread
import kotlin.math.abs

enum class Modo {
    /** Trabaja por su cuenta, como siempre. */
    SOLO,

    /** Guarda la boveda que comparten todos y atiende a los demas. */
    PRINCIPAL,

    /** Comparte la boveda de la principal: guarda aqui, y se ponen de acuerdo al encontrarse. */
    CONECTADO
}

/** Como va la conexion de un equipo [Modo.CONECTADO]. */
enum class Enlace {
    BUSCANDO,
    AL_DIA,
    SIN_CONEXION,
    DESVINCULADO,
    OTRA_VERSION,

    /** La principal contesta, pero no quiso lo que se le mando. */
    RECHAZADO,

    /** No es la red: algo fallo en este equipo. */
    FALLO
}

data class EstadoDeSincronizacion(
    val modo: Modo = Modo.SOLO,
    val enlace: Enlace = Enlace.BUSCANDO,
    /** Como se llama la computadora principal. */
    val principal: String = "",
    val direcciones: List<String> = emptyList(),
    /** En que puerto atiende la principal, o null si no pudo abrir ninguno. */
    val puerto: Int? = null,
    /** Cuantas entradas cambiaron aqui y la principal todavia no tiene. */
    val pendientes: Int = 0
) {
    /** Cierto si no se esta hablando con la principal. Se sigue guardando igual. */
    val separado: Boolean
        get() = modo == Modo.CONECTADO && enlace != Enlace.AL_DIA && enlace != Enlace.BUSCANDO

    /** Cierto si no va a arreglarse solo por volver a la misma red. */
    val necesitaAyuda: Boolean
        get() = separado && enlace != Enlace.SIN_CONEXION
}

data class EquipoVinculado(val id: String, val nombre: String, val vinculadoEn: Long, val vistoEn: Long?) {
    fun conectado(ahora: Long): Boolean = vistoEn != null && ahora - vistoEn < SENAL_RECIENTE_MILLIS

    private companion object {
        /** Un equipo conectado pregunta cada cinco segundos. */
        const val SENAL_RECIENTE_MILLIS = 15_000L
    }
}

/** Con que nombre se guarda cada cosa en el estado del almacen. */
internal object Claves {
    const val MODO = "modo"
    const val ENGANCHE = "enganche"
    const val IDENTIDAD = "identidad"
    const val EPOCA = "epoca"
    const val CURSOR = "cursor"

    /** La rama en que este equipo vio [CURSOR]. */
    const val RAMA = "rama"

    /** Las de esta base, si es o fue principal. Ver [com.carlosalbertoxw.boveda.sincronizacion.Ramas]. */
    const val RAMAS = "ramas"
    const val EN_VUELO = "operacion_en_vuelo"
    const val EQUIPO_ID = "equipo_id"
    const val PENDIENTES = "pendientes"
    const val DESFASE = "desfase"
}

/**
 * En que papel trabaja este equipo, y todo lo que hace falta para sostenerlo.
 *
 * Vive lo que vive la boveda abierta: se construye al desbloquearla y se descarta
 * al bloquearla. Una principal bloqueada no atiende a nadie, porque sin la boveda
 * abierta no hay llave con que leer lo que le piden.
 *
 * Todo lo que escribe en la boveda pasa por [enTransaccion], que en un equipo
 * conectado apunta que hay que mandar. El papel se lee de la propia boveda en la
 * misma transaccion: no hay forma de que un cambio se quede sin apuntar, ni al
 * arrancar ni mientras se esta vinculando.
 */
class Sincronizacion(
    private val almacen: Almacen,
    private val nombreDelEquipo: String,
    /** Con que atiende a los demas, o null si este equipo no puede ser principal. */
    private val servidor: Servidor?,
    /** En segundo plano, un telefono no tiene por que seguir preguntando. */
    private val alFrente: StateFlow<Boolean> = MutableStateFlow(true),
    private val reloj: () -> Long = System::currentTimeMillis,
    /** Las pruebas lo cambian para cortar la conexion en el peor momento. */
    private val envuelve: (Canal) -> Canal = { it },
    /** Donde queda dicho lo que fallo sin que nadie lo esperara. */
    private val anota: (operacion: String, error: Throwable) -> Unit = { _, _ -> }
) {

    /** Con quien esta conectado un equipo. */
    private data class Enganche(
        val direcciones: List<String>,
        val puerto: Int,
        val huella: String,
        val llave: String?,
        val principal: String
    )

    private val alcance = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val registro = Registro(almacen)
    private val pendientes = Pendientes(almacen)
    private val ramas = Ramas(almacen)
    private val turno = Mutex()

    @Volatile
    private var cargado = false

    @Volatile
    private var cerrada = false

    private val _estado = MutableStateFlow(EstadoDeSincronizacion())
    val estado: StateFlow<EstadoDeSincronizacion> = _estado.asStateFlow()

    /** Suena cada vez que se guarda algo, para mandarlo sin esperar a la siguiente vuelta. */
    private val aviso = Channel<Unit>(Channel.CONFLATED)

    private val queAtiende = MutableStateFlow<Principal?>(null)

    @Volatile
    private var puerta: Puerta? = null
    private var identidad: Identidad? = null

    @Volatile
    private var secundario: Secundario? = null
    private var escucha: Job? = null

    @Volatile
    private var desfase = 0L

    val puedeSerPrincipal: Boolean get() = servidor != null

    /**
     * La hora con la que se fecha todo. Es la de la principal: si no, un telefono
     * con el reloj atrasado dejaria su ultimo cambio como si fuera el mas viejo.
     */
    fun ahora(): Long = reloj() + desfase

    // --- Escritura --------------------------------------------------------

    /**
     * Guarda en la boveda de este equipo, de una pieza. Si comparte la de otra, lo
     * que cambio queda pendiente de mandarse, y se intenta en seguida; que se pueda o
     * no, no hace esperar ni impide guardar.
     */
    suspend fun <T> enTransaccion(bloque: suspend () -> T): T {
        val resultado = almacen.enTransaccion {
            if (modoGuardado() == Modo.CONECTADO) pendientes.vigila(bloque) else ramas.vigila(bloque)
        }
        aviso.trySend(Unit)
        return resultado
    }

    /** Si la boveda es la de otro equipo. */
    suspend fun dependeDeOtra(): Boolean = modoGuardado() == Modo.CONECTADO

    // --- Arranque y cierre ------------------------------------------------

    /** Retoma el papel que tenia este equipo, sin hacer esperar a quien abre la boveda. */
    fun arranca() {
        alcance.launch { sinTumbarLaApp("arrancar la sincronizacion") { carga() } }
    }

    private suspend fun carga() {
        if (cargado) return
        turno.withLock {
            if (cargado) return@withLock
            when (modoGuardado()) {
                Modo.SOLO -> Unit
                Modo.PRINCIPAL -> atiende()
                Modo.CONECTADO -> {
                    desfase = almacen.estado(Claves.DESFASE)?.toLongOrNull() ?: 0L
                    conectaCon(checkNotNull(enganche()))
                }
            }
            cargado = true
        }
    }

    /** Al bloquear la boveda: deja de atender y de escuchar. */
    fun cierra() {
        cerrada = true
        alcance.cancel()
        // En otro hilo: cerrar conexiones puede tardar, y bloquear no debe.
        puerta?.let { thread(isDaemon = true, name = "cierra-sincronizacion") { it.cierra() } }
    }

    /**
     * Lo de fondo no tiene a quien contarle un fallo, y no debe llevarse la app por
     * delante. Lo que no sea de la red queda anotado. Devuelve el fallo, o null si no hubo.
     */
    private suspend fun sinTumbarLaApp(operacion: String, bloque: suspend () -> Unit): Exception? = try {
        bloque()
        null
    } catch (cancelada: CancellationException) {
        throw cancelada
    } catch (deRed: IOException) {
        deRed
    } catch (fallo: Exception) {
        // Con la boveda ya cerrada, lo que iba a medias falla y es lo normal.
        if (!cerrada) anota(operacion, fallo)
        fallo
    }

    private suspend fun modoGuardado(): Modo =
        almacen.estado(Claves.MODO)?.let { guardado -> Modo.entries.firstOrNull { it.name == guardado } }
            ?: Modo.SOLO

    // --- Principal --------------------------------------------------------

    @OptIn(ExperimentalCoroutinesApi::class)
    val equipos: Flow<List<EquipoVinculado>> = combine(
        registro.observaEquipos(),
        queAtiende.flatMapLatest { it?.vistos ?: flowOf(emptyMap()) }
    ) { equipos, vistos ->
        equipos.map { EquipoVinculado(it.id, it.nombre, it.vinculadoEn, vistos[it.id] ?: it.vistoEn) }
    }

    suspend fun activaPrincipal() {
        carga()
        turno.withLock {
            if (_estado.value.modo == Modo.CONECTADO) throw FalloDeSincronizacion(Motivo.YA_CONECTADO)
            if (servidor == null) throw FalloDeSincronizacion(Motivo.NO_ES_PRINCIPAL)
            // Lo que dice la boveda y lo que hace el equipo cambian juntos, aunque
            // la pantalla que lo pidio se cierre a la mitad.
            withContext(NonCancellable) {
                almacen.enTransaccion { ponteDePrincipal() }
                atiende()
            }
        }
    }

    private suspend fun ponteDePrincipal() {
        almacen.guardaEstado(Claves.MODO, Modo.PRINCIPAL.name)
        if (almacen.estado(Claves.EPOCA) == null) almacen.guardaEstado(Claves.EPOCA, Azar.texto(16))
        if (almacen.estado(Claves.IDENTIDAD) == null) {
            almacen.guardaEstado(Claves.IDENTIDAD, Identidad.nueva().aTexto())
        }
    }

    /** Los equipos vinculados lo siguen estando, por si se vuelve a activar. */
    suspend fun desactivaPrincipal() {
        carga()
        turno.withLock {
            if (_estado.value.modo != Modo.PRINCIPAL) return@withLock
            withContext(NonCancellable) {
                almacen.guardaEstado(Claves.MODO, null)
                dejaDeAtender()
                queAtiende.value = null
                _estado.value = EstadoDeSincronizacion()
            }
        }
    }

    private suspend fun dejaDeAtender() {
        val abierta = puerta ?: return
        puerta = null
        withContext(NonCancellable + Dispatchers.IO) { abierta.cierra() }
    }

    private suspend fun atiende() {
        dejaDeAtender()
        val mia = Identidad.deTexto(checkNotNull(almacen.estado(Claves.IDENTIDAD)))
        val principal = Principal(almacen, nombreDelEquipo, ramas, reloj)
        identidad = mia
        queAtiende.value = principal
        val puerto = try {
            // Sin poder cancelarse a medias: un servidor abierto que nadie recuerda
            // seguiria atendiendo con la boveda ya bloqueada.
            withContext(NonCancellable + Dispatchers.IO) {
                checkNotNull(servidor).abre(mia) { anotando("atender a un equipo") { principal.atiende(it) } }.also {
                    puerta = it
                    if (cerrada) it.cierra()
                }
            }.puerto
        } catch (_: IOException) {
            // La boveda sigue sirviendo por si misma; lo que no puede es atender a
            // los demas, y eso se dice en Sincronizacion.
            null
        }
        _estado.value = EstadoDeSincronizacion(
            modo = Modo.PRINCIPAL,
            enlace = if (puerto == null) Enlace.SIN_CONEXION else Enlace.AL_DIA,
            principal = nombreDelEquipo,
            direcciones = puerta?.direcciones().orEmpty(),
            puerto = puerto
        )
    }

    /** Quien atiende contesta que fallo; aqui queda por que. */
    private suspend fun <T> anotando(operacion: String, bloque: suspend () -> T): T = try {
        bloque()
    } catch (cancelada: CancellationException) {
        throw cancelada
    } catch (interrumpida: InterruptedException) {
        throw interrumpida
    } catch (fallo: Exception) {
        if (!cerrada) anota(operacion, fallo)
        throw fallo
    }

    /** Lo que se ensena en el QR. Sirve para un equipo y caduca. */
    suspend fun nuevoVinculo(): CodigoDeVinculo {
        val abierta = puerta
        val principal = queAtiende.value
        val mia = identidad
        if (abierta == null || principal == null || mia == null) {
            throw FalloDeSincronizacion(Motivo.NO_ES_PRINCIPAL)
        }
        val direcciones = abierta.direcciones()
        if (direcciones.isEmpty()) throw FalloDeSincronizacion(Motivo.SIN_RED)
        _estado.update { it.copy(direcciones = direcciones) }
        return CodigoDeVinculo(direcciones, abierta.puerto, mia.huella, principal.nuevoCodigo())
    }

    suspend fun olvidaVinculo() {
        queAtiende.value?.olvidaCodigo()
    }

    suspend fun desvincula(equipoId: String) = registro.borra(equipoId)

    // --- Conectado --------------------------------------------------------

    /**
     * Conecta este equipo con una principal. Lo que tenga cada uno se junta; si se
     * corta a la mitad, este queda como estaba.
     */
    suspend fun conecta(textoDelCodigo: String) {
        val codigo = CodigoDeVinculo.lee(textoDelCodigo)
        carga()
        turno.withLock {
            if (_estado.value.modo == Modo.PRINCIPAL) throw FalloDeSincronizacion(Motivo.ES_PRINCIPAL)
            val anterior = secundario
            escucha?.cancelAndJoin()
            var conectado = false
            try {
                val enganche = vinculate(codigo)
                withContext(NonCancellable) {
                    nuevoSecundario(enganche).empieza { olvidaLoDeAntes(enganche) }
                    conectado = true
                    conectaCon(enganche)
                }
            } catch (fallo: FalloDeCanal) {
                throw fallo.como(sinConexion = Motivo.NO_ENCONTRADA, noAutorizado = Motivo.CODIGO_VENCIDO)
            } finally {
                // No se pudo con la nueva: se sigue con la de antes, si la habia.
                if (!conectado && anterior != null) escucha = alcance.launch { acompana(anterior) }
            }
        }
    }

    private suspend fun olvidaLoDeAntes(enganche: Enganche) {
        almacen.guardaEstado(Claves.MODO, Modo.CONECTADO.name)
        // Lo que supiera de otra principal, o de cuando el mismo lo era.
        listOf(Claves.IDENTIDAD, Claves.RAMAS, Registro.EQUIPOS, Registro.OPERACIONES)
            .forEach { almacen.guardaEstado(it, null) }
        guarda(enganche)
    }

    private suspend fun vinculate(codigo: CodigoDeVinculo): Enganche {
        val sinLlave = Enganche(codigo.direcciones, codigo.puerto, codigo.huella, null, "")
        val peticion = PeticionDeVinculo(codigo.codigo, equipoId(), nombreDelEquipo)
        val vinculo = abreCanal(sinLlave).pregunta(Rutas.VINCULA, peticion.aBytes()) { Vinculo.lee(it) }
        return sinLlave.copy(llave = vinculo.llave, principal = vinculo.principal)
    }

    private suspend fun equipoId(): String = almacen.enTransaccion {
        almacen.estado(Claves.EQUIPO_ID)
            ?: UUID.randomUUID().toString().also { almacen.guardaEstado(Claves.EQUIPO_ID, it) }
    }

    private fun abreCanal(e: Enganche, alMudarse: suspend (String, Int) -> Unit = { _, _ -> }): Canal =
        envuelve(CanalHttps(e.direcciones, e.puerto, e.huella, e.llave, alMudarse))

    private fun nuevoSecundario(enganche: Enganche) = Secundario(
        almacen = almacen,
        canal = abreCanal(enganche) { direccion, puerto ->
            guarda(enganche.copy(direcciones = listOf(direccion), puerto = puerto))
        }
    )

    private suspend fun guarda(e: Enganche) = almacen.guardaEstado(
        Claves.ENGANCHE,
        JSONObject().put("direcciones", JSONArray(e.direcciones)).put("puerto", e.puerto)
            .put("huella", e.huella).put("llave", e.llave).put("principal", e.principal).toString()
    )

    private suspend fun enganche(): Enganche? = almacen.estado(Claves.ENGANCHE)?.let { texto ->
        val json = JSONObject(texto)
        val direcciones = json.getJSONArray("direcciones")
        Enganche(
            direcciones = (0 until direcciones.length()).map { direcciones.getString(it) },
            puerto = json.getInt("puerto"),
            huella = json.getString("huella"),
            llave = json.getString("llave"),
            principal = json.getString("principal")
        )
    }

    private fun conectaCon(enganche: Enganche) {
        val nuevo = nuevoSecundario(enganche)
        secundario = nuevo
        _estado.value = EstadoDeSincronizacion(
            modo = Modo.CONECTADO,
            principal = enganche.principal,
            direcciones = enganche.direcciones,
            puerto = enganche.puerto
        )
        escucha = alcance.launch { acompana(nuevo) }
    }

    /** Todo lo que se hace mientras se esta conectado. Se cancela de una vez. */
    private suspend fun acompana(con: Secundario) = coroutineScope {
        launch { sinTumbarLaApp("contar lo pendiente") { pendientes.observaCuantos().collect(::cuenta) } }
        launch { escuchaSiempre(con) }
        // Lo que se guarda aqui sale en seguida, sin esperar a que haya novedades de alla.
        for (guardado in aviso) enlaza(intenta { con.sincroniza() })
    }

    private suspend fun escuchaSiempre(con: Secundario) {
        var pausa = PAUSA_MILLIS
        while (true) {
            if (!alFrente.value) pausa = PAUSA_MILLIS
            alFrente.first { it }
            // Si no se sabia de ella, no se espera a que haya novedades para decir que esta.
            val enlace = intenta { sabeDeElla(con.escucha(_estado.value.enlace == Enlace.AL_DIA)) }
            enlaza(enlace)
            if (enlace == Enlace.AL_DIA) {
                pausa = PAUSA_MILLIS
                continue
            }
            // Estar lejos de la principal es lo normal en un telefono: cada vez se
            // pregunta menos. Si al guardar algo resulta que ya esta, no se espera mas.
            withTimeoutOrNull(pausa) { _estado.first { it.enlace == Enlace.AL_DIA } }
            pausa = (pausa * 2).coerceAtMost(PAUSA_MAXIMA_MILLIS)
        }
    }

    private suspend fun sabeDeElla(situacion: Situacion) {
        _estado.update { it.copy(principal = situacion.principal) }
        val nuevo = situacion.ahora - reloj()
        // Se recuerda para fechar bien lo que se guarde lejos de ella, sin
        // reescribir la boveda por unos milisegundos.
        if (abs(nuevo - desfase) > DESVIO_QUE_IMPORTA) almacen.guardaEstado(Claves.DESFASE, nuevo.toString())
        desfase = nuevo
    }

    private suspend fun intenta(bloque: suspend () -> Unit): Enlace =
        when (sinTumbarLaApp("sincronizar", bloque)) {
            null -> Enlace.AL_DIA
            is NoAutorizado -> Enlace.DESVINCULADO
            is OtraVersion -> Enlace.OTRA_VERSION
            is Rechazada -> Enlace.RECHAZADO
            is IOException -> Enlace.SIN_CONEXION
            else -> Enlace.FALLO
        }

    private fun cuenta(pendientes: Int) = _estado.update {
        if (it.modo == Modo.CONECTADO) it.copy(pendientes = pendientes) else it
    }

    private fun enlaza(enlace: Enlace) = _estado.update {
        if (it.modo == Modo.CONECTADO) it.copy(enlace = enlace) else it
    }

    /** Vuelve a trabajar por su cuenta, con la copia que tiene. */
    suspend fun deja() {
        carga()
        turno.withLock {
            val actual = secundario ?: return@withLock
            escucha?.cancelAndJoin()
            // De cortesia: mandarle lo ultimo y despedirse. Si no esta, lo pendiente se
            // queda solo aqui, y en su lista quedara un equipo sin llave.
            try {
                actual.sincroniza()
                actual.despide()
            } catch (_: IOException) {
                // Dejarla no depende de que conteste.
            }
            withContext(NonCancellable) {
                almacen.enTransaccion {
                    pendientes.olvidaTodo()
                    listOf(Claves.MODO, Claves.ENGANCHE, Claves.CURSOR, Claves.RAMA, Claves.EPOCA, Claves.DESFASE)
                        .forEach { almacen.guardaEstado(it, null) }
                }
                secundario = null
                desfase = 0L
                _estado.value = EstadoDeSincronizacion()
            }
        }
    }

    private companion object {
        const val PAUSA_MILLIS = 2_000L
        const val PAUSA_MAXIMA_MILLIS = 15_000L
        const val DESVIO_QUE_IMPORTA = 60_000L
    }
}
