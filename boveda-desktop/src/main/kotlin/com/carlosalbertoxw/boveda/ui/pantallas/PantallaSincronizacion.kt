package com.carlosalbertoxw.boveda.ui.pantallas

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.carlosalbertoxw.boveda.AplicacionBoveda
import com.carlosalbertoxw.boveda.Textos
import com.carlosalbertoxw.boveda.Trazo
import com.carlosalbertoxw.boveda.sincronizacion.CodigoQr
import com.carlosalbertoxw.boveda.sincronizacion.Enlace
import com.carlosalbertoxw.boveda.sincronizacion.EquipoVinculado
import com.carlosalbertoxw.boveda.sincronizacion.EstadoDeSincronizacion
import com.carlosalbertoxw.boveda.sincronizacion.Modo
import com.carlosalbertoxw.boveda.ui.ModeloBoveda
import com.carlosalbertoxw.boveda.ui.ModeloSincronizacion
import com.carlosalbertoxw.boveda.ui.mensajeDe
import com.carlosalbertoxw.boveda.ui.tema.imagen
import kotlinx.coroutines.delay

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PantallaSincronizacion(aplicacion: AplicacionBoveda, modelo: ModeloBoveda, alVolver: () -> Unit) {
    val sincronizacion = remember { ModeloSincronizacion(aplicacion) }
    DisposableEffect(sincronizacion) { onDispose { sincronizacion.libera() } }

    val estado by modelo.sincronizacion.collectAsState()
    val ocupado by sincronizacion.ocupado.collectAsState()
    val codigo by sincronizacion.codigo.collectAsState()
    var conectando by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(Textos.SINCRO_TITULO) },
                navigationIcon = { BotonVolver(alVolver) }
            )
        }
    ) { relleno ->
        ColumnaDesplazable(Modifier.fillMaxSize().padding(relleno), espaciado = 16.dp) {
            when (estado.modo) {
                Modo.SOLO -> PorSuCuenta(sincronizacion, ocupado, alConectar = { conectando = true })
                Modo.PRINCIPAL -> ComoPrincipal(estado, sincronizacion, ocupado)
                Modo.CONECTADO -> ComoConectado(estado, sincronizacion, ocupado, alConectar = { conectando = true })
            }
        }
    }

    codigo?.let { texto ->
        DialogoDelCodigo(
            texto = texto,
            alCopiar = { modelo.copia(texto) },
            alCerrar = sincronizacion::ocultaCodigo
        )
    }

    if (conectando) {
        DialogoConectar(
            alConfirmar = { pegado, maestra ->
                conectando = false
                sincronizacion.conecta(pegado, maestra)
            },
            alCerrar = { conectando = false }
        )
    }
}

@Composable
private fun PorSuCuenta(sincronizacion: ModeloSincronizacion, ocupado: Boolean, alConectar: () -> Unit) {
    if (sincronizacion.puedeSerPrincipal) {
        Tarjeta(Textos.SINCRO_PRINCIPAL_TITULO) {
            Explica(Textos.SINCRO_PRINCIPAL_EXPLICACION)
            Explica(Textos.SINCRO_PRINCIPAL_CONDICIONES)
            Button(onClick = sincronizacion::activa, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
                Text(Textos.SINCRO_ACTIVAR)
            }
        }
    }
    Tarjeta(Textos.SINCRO_CONECTAR_TITULO) {
        Explica(Textos.SINCRO_CONECTAR_EXPLICACION)
        OutlinedButton(onClick = alConectar, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
            Text(if (ocupado) Textos.SINCRO_CONECTANDO else Textos.SINCRO_CONECTAR)
        }
    }
}

@Composable
private fun ComoPrincipal(estado: EstadoDeSincronizacion, sincronizacion: ModeloSincronizacion, ocupado: Boolean) {
    val equipos by sincronizacion.equipos.collectAsState()
    var vinculando by remember { mutableStateOf(false) }
    var quitando by remember { mutableStateOf<EquipoVinculado?>(null) }
    var apagando by remember { mutableStateOf(false) }

    // Para que "Conectado" se apague solo cuando un equipo deja de dar senales.
    val ahora by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(3_000)
            value = System.currentTimeMillis()
        }
    }

    val puerto = estado.puerto
    Tarjeta(
        titulo = Textos.SINCRO_ES_PRINCIPAL,
        icono = if (puerto == null) Trazo.SIN_NUBE.imagen else Trazo.EQUIPO.imagen
    ) {
        Explica(
            when {
                puerto == null -> Textos.SINCRO_SIN_PUERTO
                estado.direcciones.isEmpty() -> Textos.SINCRO_SIN_RED
                else -> Textos.sincroAtendiendo(estado.direcciones.joinToString(", "), puerto)
            },
            malo = puerto == null
        )
        Explica(Textos.SINCRO_PRINCIPAL_CONDICIONES)
        Button(
            onClick = { vinculando = true },
            enabled = !ocupado && puerto != null,
            modifier = Modifier.fillMaxWidth()
        ) { Text(Textos.SINCRO_VINCULAR) }
    }

    Tarjeta(Textos.SINCRO_EQUIPOS) {
        if (equipos.isEmpty()) Explica(Textos.SINCRO_SIN_EQUIPOS)
        equipos.forEach { FilaDeEquipo(it, ahora, alQuitar = { quitando = it }) }
    }

    TextButton(onClick = { apagando = true }, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
        Text(Textos.SINCRO_DEJAR_PRINCIPAL)
    }

    if (vinculando) {
        DialogoMaestra(
            alConfirmar = {
                vinculando = false
                sincronizacion.muestraCodigo(it)
            },
            alCerrar = { vinculando = false }
        )
    }
    quitando?.let { equipo ->
        DialogoConfirma(
            titulo = Textos.sincroDesvincularTitulo(equipo.nombre),
            aviso = Textos.SINCRO_DESVINCULAR_AVISO,
            confirmar = Textos.SINCRO_DESVINCULAR,
            alConfirmar = { sincronizacion.desvincula(equipo) },
            alCerrar = { quitando = null }
        )
    }
    if (apagando) {
        DialogoConfirma(
            titulo = Textos.SINCRO_DEJAR_PRINCIPAL_TITULO,
            aviso = Textos.SINCRO_DEJAR_PRINCIPAL_AVISO,
            confirmar = Textos.SINCRO_DESACTIVAR,
            alConfirmar = sincronizacion::desactiva,
            alCerrar = { apagando = false }
        )
    }
}

@Composable
private fun FilaDeEquipo(equipo: EquipoVinculado, ahora: Long, alQuitar: () -> Unit) {
    val visto = equipo.vistoEn
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(Trazo.EQUIPOS.imagen, contentDescription = null)
        Column(Modifier.weight(1f)) {
            Text(equipo.nombre)
            Explica(
                when {
                    equipo.conectado(ahora) -> Textos.SINCRO_EQUIPO_CONECTADO
                    visto == null -> Textos.SINCRO_EQUIPO_NUNCA
                    else -> Textos.sincroEquipoVisto(fecha(visto))
                }
            )
        }
        TextButton(onClick = alQuitar) { Text(Textos.SINCRO_DESVINCULAR) }
    }
}

@Composable
private fun ComoConectado(
    estado: EstadoDeSincronizacion,
    sincronizacion: ModeloSincronizacion,
    ocupado: Boolean,
    alConectar: () -> Unit
) {
    var dejando by remember { mutableStateOf(false) }

    Tarjeta(
        titulo = Textos.sincroConectadoA(estado.principal),
        icono = if (estado.separado) Trazo.SIN_NUBE.imagen else Trazo.EQUIPO.imagen
    ) {
        Explica(mensajeDe(estado.enlace) ?: Textos.SINCRO_AL_DIA, malo = estado.necesitaAyuda)
        if (estado.pendientes > 0) Explica(Textos.sincroPendientes(estado.pendientes))
        Explica(Textos.SINCRO_CONECTADO_EXPLICACION)
        if (estado.enlace == Enlace.DESVINCULADO) {
            Button(onClick = alConectar, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
                Text(if (ocupado) Textos.SINCRO_CONECTANDO else Textos.SINCRO_VOLVER_A_CONECTAR)
            }
        }
    }
    TextButton(onClick = { dejando = true }, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
        Text(Textos.SINCRO_DESCONECTAR)
    }
    if (dejando) {
        DialogoConfirma(
            titulo = Textos.SINCRO_DESCONECTAR_TITULO,
            aviso = Textos.SINCRO_DESCONECTAR_AVISO,
            confirmar = Textos.SINCRO_DESCONECTAR_CONFIRMAR,
            alConfirmar = sincronizacion::deja,
            alCerrar = { dejando = false }
        )
    }
}

/**
 * La franja que avisa, en cualquier pantalla, de que este equipo no va a ponerse al dia
 * por si solo. Estar lejos de la principal no es motivo: es lo normal.
 */
@Composable
fun FranjaDeEnlace(enlace: Enlace) {
    val texto = mensajeDe(enlace) ?: return
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(Trazo.SIN_NUBE.imagen, contentDescription = null)
            Text(texto, style = MaterialTheme.typography.bodySmall)
        }
    }
}

// --- Dialogos --------------------------------------------------------------

@Composable
private fun DialogoMaestra(alConfirmar: (String) -> Unit, alCerrar: () -> Unit) {
    var maestra by remember { mutableStateOf("") }
    DialogoSeguro(
        alCerrar = alCerrar,
        titulo = { Text(Textos.REAUTENTICA_TITULO) },
        contenido = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(Textos.REAUTENTICA_VINCULAR)
                CampoSecreto(
                    valor = maestra,
                    alCambiar = { maestra = it },
                    etiqueta = Textos.CONTRASENA_MAESTRA,
                    alEnviar = { if (maestra.isNotEmpty()) alConfirmar(maestra) }
                )
            }
        },
        botonConfirmar = {
            TextButton(onClick = { alConfirmar(maestra) }, enabled = maestra.isNotEmpty()) {
                Text(Textos.REAUTENTICA_CONTINUAR)
            }
        },
        botonCancelar = { TextButton(onClick = alCerrar) { Text(Textos.CANCELAR) } }
    )
}

@Composable
private fun DialogoDelCodigo(texto: String, alCopiar: () -> Unit, alCerrar: () -> Unit) {
    DialogoSeguro(
        alCerrar = alCerrar,
        titulo = { Text(Textos.SINCRO_VINCULAR) },
        contenido = {
            ColumnaDesplazable(Modifier.heightIn(max = 520.dp), espaciado = 12.dp, relleno = 0.dp) {
                Text(Textos.VINCULO_INSTRUCCIONES)
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    DibujoQr(texto, Modifier.widthIn(max = 280.dp))
                }
                Explica(Textos.VINCULO_AVISO)
            }
        },
        botonConfirmar = { TextButton(onClick = alCerrar) { Text(Textos.VINCULO_LISTO) } },
        botonCancelar = { TextButton(onClick = alCopiar) { Text(Textos.VINCULO_COPIAR) } }
    )
}

/** Siempre negro sobre blanco y con margen, tambien en el tema oscuro: si no, no se lee. */
@Composable
private fun DibujoQr(texto: String, modifier: Modifier = Modifier) {
    val modulos = remember(texto) { CodigoQr.dibuja(texto) }
    Canvas(
        modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp)).background(Color.White)
            .semantics { contentDescription = Textos.VINCULO_QR }
    ) {
        val lado = size.width / (modulos.size + MARGEN_DEL_QR * 2)
        modulos.forEachIndexed { y, renglon ->
            renglon.forEachIndexed { x, negro ->
                if (negro) {
                    drawRect(
                        Color.Black,
                        Offset((x + MARGEN_DEL_QR) * lado, (y + MARGEN_DEL_QR) * lado),
                        // Un pelo mas: sin eso quedan rayas blancas entre modulos.
                        Size(lado + 0.6f, lado + 0.6f)
                    )
                }
            }
        }
    }
}

private const val MARGEN_DEL_QR = 4

@Composable
private fun DialogoConectar(alConfirmar: (String, String) -> Unit, alCerrar: () -> Unit) {
    var codigo by remember { mutableStateOf("") }
    var maestra by remember { mutableStateOf("") }
    val valido = codigo.isNotBlank() && maestra.isNotEmpty()

    DialogoSeguro(
        alCerrar = alCerrar,
        titulo = { Text(Textos.SINCRO_CONECTAR_TITULO) },
        contenido = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(Textos.CONECTAR_AVISO, color = MaterialTheme.colorScheme.error)
                OutlinedTextField(
                    value = codigo,
                    onValueChange = { codigo = it },
                    label = { Text(Textos.CONECTAR_CODIGO) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                CampoSecreto(
                    valor = maestra,
                    alCambiar = { maestra = it },
                    etiqueta = Textos.CONTRASENA_MAESTRA,
                    alEnviar = { if (valido) alConfirmar(codigo, maestra) }
                )
                Explica(Textos.CONECTAR_MAESTRA)
            }
        },
        botonConfirmar = {
            TextButton(onClick = { alConfirmar(codigo, maestra) }, enabled = valido) {
                Text(Textos.CONECTAR_CONFIRMAR)
            }
        },
        botonCancelar = { TextButton(onClick = alCerrar) { Text(Textos.CANCELAR) } }
    )
}

@Composable
private fun DialogoConfirma(
    titulo: String,
    aviso: String,
    confirmar: String,
    alConfirmar: () -> Unit,
    alCerrar: () -> Unit
) {
    DialogoSeguro(
        alCerrar = alCerrar,
        titulo = { Text(titulo) },
        contenido = { Text(aviso) },
        botonConfirmar = {
            TextButton(
                onClick = {
                    alCerrar()
                    alConfirmar()
                }
            ) { Text(confirmar) }
        },
        botonCancelar = { TextButton(onClick = alCerrar) { Text(Textos.CANCELAR) } }
    )
}

// --- Piezas ----------------------------------------------------------------

@Composable
private fun Tarjeta(titulo: String, icono: ImageVector? = null, contenido: @Composable () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                icono?.let { Icon(it, contentDescription = null) }
                Text(titulo, style = MaterialTheme.typography.titleMedium)
            }
            contenido()
        }
    }
}

@Composable
private fun Explica(texto: String, malo: Boolean = false) {
    Text(
        texto,
        style = MaterialTheme.typography.bodySmall,
        color = if (malo) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
    )
}
