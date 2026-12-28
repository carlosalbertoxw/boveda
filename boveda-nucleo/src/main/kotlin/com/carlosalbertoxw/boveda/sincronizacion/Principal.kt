package com.carlosalbertoxw.boveda.sincronizacion

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONException
import java.io.IOException

/**
 * La que manda: lo que la app principal contesta a los demas equipos.
 *
 * No sabe de puertos ni de TLS; recibe una [Peticion] y devuelve una
 * [Respuesta]. Su trabajo es uno: que cada operacion entre completa o no entre, y
 * que ninguna se decida con datos viejos. Como todo pasa por una transaccion de
 * su base, las operaciones se forman solas, una detras de otra.
 */
internal class Principal(
    private val almacen: Almacen,
    /** Como se llama esta computadora, para que quien se conecte la reconozca. */
    private val nombre: String,
    private val ramas: Ramas,
    private val reloj: () -> Long
) {
    private val registro = Registro(almacen)

    private class CodigoVigente(val huella: String, val caducaEn: Long, var fallos: Int = 0)

    private val turnoDeVinculo = Mutex()
    private var codigo: CodigoVigente? = null

    private val _vistos = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** La ultima vez que se supo de cada equipo, desde que se abrio la boveda. */
    val vistos: StateFlow<Map<String, Long>> = _vistos.asStateFlow()

    /** Un codigo nuevo para vincular. El anterior deja de servir. */
    suspend fun nuevoCodigo(): String = turnoDeVinculo.withLock {
        val texto = Azar.texto(BYTES_DEL_CODIGO)
        codigo = CodigoVigente(Azar.huella(texto), reloj() + VIGENCIA_MILLIS)
        texto
    }

    suspend fun olvidaCodigo() = turnoDeVinculo.withLock { codigo = null }

    suspend fun atiende(p: Peticion): Respuesta = try {
        if (p.version != VERSION_PROTOCOLO) {
            Respuesta(Respuesta.OTRA_VERSION)
        } else if (p.ruta == Rutas.VINCULA) {
            vincula(PeticionDeVinculo.lee(p.cuerpo(LIMITE_SIN_LLAVE)))
        } else {
            // Sin una llave buena no se lee ni el cuerpo.
            val equipo = p.llave?.let { registro.equipoDe(it) }
            if (equipo == null) Respuesta(Respuesta.NO_AUTORIZADO) else deEquipo(equipo, p)
        }
    } catch (_: JSONException) {
        Respuesta(Respuesta.MAL_PEDIDO)
    } catch (_: IOException) {
        Respuesta(Respuesta.MAL_PEDIDO)
    }

    private suspend fun deEquipo(equipo: Equipo, p: Peticion): Respuesta {
        visto(equipo)
        return when (p.ruta) {
            Rutas.ESPERA -> bien(espera(Espera.lee(p.cuerpo(LIMITE_SIN_LLAVE))).aBytes())
            Rutas.CAMBIOS -> bien(pagina(PideCambios.lee(p.cuerpo(LIMITE_SIN_LLAVE))).aBytes())
            Rutas.OPERA -> bien(opera(equipo, Operacion.lee(p.cuerpo(LIMITE))).aBytes())
            Rutas.OPERACION -> bien(consulta(equipo, Consulta.lee(p.cuerpo(LIMITE_SIN_LLAVE)).id).aBytes())
            Rutas.DESVINCULA -> {
                registro.borra(equipo.id)
                bien()
            }
            else -> Respuesta(Respuesta.NO_EXISTE)
        }
    }

    private fun bien(cuerpo: ByteArray = ByteArray(0)) = Respuesta(Respuesta.BIEN, cuerpo)

    // --- Vinculo ----------------------------------------------------------

    private suspend fun vincula(p: PeticionDeVinculo): Respuesta = turnoDeVinculo.withLock {
        val vigente = codigo?.takeIf { reloj() < it.caducaEn }
            ?: return@withLock Respuesta(Respuesta.NO_AUTORIZADO)
        if (!Azar.iguales(Azar.huella(p.codigo), vigente.huella)) {
            if (++vigente.fallos >= FALLOS_POR_CODIGO) codigo = null
            return@withLock Respuesta(Respuesta.NO_AUTORIZADO)
        }
        // Una sola vez: una foto del QR no vincula un segundo equipo.
        codigo = null
        val llave = Azar.texto()
        val limpio = p.nombre.filterNot { it.isISOControl() }.trim().take(LARGO_DEL_NOMBRE)
        registro.guarda(
            Equipo(p.equipoId, limpio.ifEmpty { "?" }, llaveHash = Azar.huella(llave), vinculadoEn = reloj())
        )
        bien(Vinculo(llave, nombre).aBytes())
    }

    private suspend fun visto(equipo: Equipo) {
        val ahora = reloj()
        _vistos.update { it + (equipo.id to ahora) }
        // Al disco solo de vez en cuando: pregunta varias veces por minuto.
        if (ahora - (equipo.vistoEn ?: 0L) > GUARDA_VISTO_MILLIS) registro.marcaVisto(equipo.id, ahora)
    }

    // --- Cambios ----------------------------------------------------------

    private suspend fun epoca(): String = almacen.estado(Claves.EPOCA).orEmpty()

    /** Contesta en cuanto haya algo nuevo, o al vencer el plazo para decir que sigue ahi. */
    private suspend fun espera(p: Espera): Situacion {
        if (p.epoca == epoca() && sigue(p.desde, p.rama)) {
            withTimeoutOrNull(p.millis.coerceIn(0L, ESPERA_MAXIMA_MILLIS)) {
                almacen.observaUltimoCambio().first { it != p.desde }
            }
        }
        return almacen.enTransaccion {
            val ultimo = almacen.ultimoCambio()
            Situacion(epoca(), ultimo, ramas.de(ultimo), reloj(), nombre)
        }
    }

    /** Si quien llego hasta el cambio [numero] de la [rama] puede seguir desde ahi. */
    private suspend fun sigue(numero: Long, rama: String): Boolean =
        numero <= almacen.ultimoCambio() && ramas.de(numero) == rama

    /** En una transaccion: la bitacora y las entradas tienen que ser del mismo instante. */
    private suspend fun pagina(p: PideCambios): Pagina = almacen.enTransaccion {
        val limite = p.limite.coerceIn(1, LIMITE_DE_PAGINA)
        val apuntes = almacen.cambiosDesde(p.desde, limite)
        val ultimo = almacen.ultimoCambio()
        val hasta = if (apuntes.size < limite) ultimo else apuntes.last().numero
        Pagina(
            epoca = epoca(),
            ultimo = ultimo,
            hasta = hasta,
            rama = ramas.de(hasta),
            sigue = sigue(p.desde, p.rama),
            lote = almacen.exporta(apuntes.map { it.credencialId })
        )
    }

    // --- Operaciones ------------------------------------------------------

    private suspend fun opera(equipo: Equipo, o: Operacion): Resultado = try {
        almacen.enTransaccion {
            val hecha = registro.operacion(o.id)
            when {
                // Llego tan tarde que ya se habia dado por perdida; ver [consulta].
                hecha?.cambio == OperacionHecha.ANULADA -> Resultado(Veredicto.RECHAZADA)

                // Ya se hizo y la respuesta se perdio: se contesta lo mismo otra vez.
                hecha != null -> aplicada(hecha.cambio)

                o.epoca != epoca() || o.base != almacen.ultimoCambio() || !sigue(o.base, o.rama) ->
                    Resultado(Veredicto.ATRASADA)

                !esCoherente(o.lote) -> Resultado(Veredicto.RECHAZADA)

                else -> {
                    ramas.vigila { almacen.importa(o.lote) }
                    val cambio = almacen.ultimoCambio()
                    registro.anota(OperacionHecha(o.id, equipo.id, cambio, reloj()))
                    aplicada(cambio)
                }
            }
        }
    } catch (_: IllegalArgumentException) {
        // El almacen no lo quiso, y la transaccion se deshizo entera.
        Resultado(Veredicto.RECHAZADA)
    }

    private suspend fun aplicada(cambio: Long) = Resultado(Veredicto.APLICADA, cambio, ramas.de(cambio))

    /**
     * En que quedo una operacion cuya respuesta se perdio.
     *
     * Si no se conoce, se anula en la misma transaccion. Contestar solo "no la
     * tengo" no basta: podria seguir en camino, y entrar cuando el equipo ya volvio a
     * mandar lo mismo.
     */
    private suspend fun consulta(equipo: Equipo, id: String): Resultado = almacen.enTransaccion {
        val hecha = registro.operacion(id)?.takeIf { it.equipoId == equipo.id }
        if (hecha != null && hecha.cambio != OperacionHecha.ANULADA) {
            aplicada(hecha.cambio)
        } else {
            if (hecha == null) registro.anota(OperacionHecha(id, equipo.id, OperacionHecha.ANULADA, reloj()))
            Resultado(Veredicto.DESCONOCIDA)
        }
    }

    /**
     * El equipo ya hizo su parte, pero la que responde por los datos es esta base:
     * no entra nada que rompa lo que el resto de la app da por hecho, sobre todo
     * que la marca del historial y la contrasena de la entrada digan lo mismo.
     */
    private fun esCoherente(lote: Lote): Boolean {
        val historial = lote.flatMap { it.entrada?.historial.orEmpty() }
        return lote.isNotEmpty() &&
            lote.all { it.credencialId > 0 } && historial.all { it.id > 0 } &&
            lote.distinctBy { it.credencialId }.size == lote.size &&
            historial.distinctBy { it.id }.size == historial.size &&
            lote.mapNotNull { it.entrada }.all { entrada ->
                entrada.historial.singleOrNull { it.actual }?.contrasena == entrada.credencial.contrasena
            }
    }

    companion object {
        /** Lo que tarda alguien en ir por el telefono y escanear, con margen. */
        const val VIGENCIA_MILLIS = 5 * 60 * 1_000L
        const val LIMITE_DE_PAGINA = 2_000
        private const val BYTES_DEL_CODIGO = 16
        private const val FALLOS_POR_CODIGO = 5
        private const val LARGO_DEL_NOMBRE = 60
        private const val ESPERA_MAXIMA_MILLIS = 20_000L
        private const val GUARDA_VISTO_MILLIS = 10 * 60_000L

        /** Topes de lo que se acepta leer. Una boveda grande pesa cientos de kilobytes. */
        private const val LIMITE_SIN_LLAVE = 8 * 1024
        private const val LIMITE = 32 * 1024 * 1024
    }
}
