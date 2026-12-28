package com.carlosalbertoxw.boveda.ui.pantallas

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.Trazo
import com.carlosalbertoxw.boveda.sincronizacion.Enlace
import com.carlosalbertoxw.boveda.sincronizacion.EstadoDeSincronizacion
import com.carlosalbertoxw.boveda.sincronizacion.Modo
import com.carlosalbertoxw.boveda.ui.ModeloBoveda
import com.carlosalbertoxw.boveda.ui.ModeloSincronizacion
import com.carlosalbertoxw.boveda.ui.mensajeDe
import com.carlosalbertoxw.boveda.ui.tema.imagen

/** Un telefono solo se conecta: la principal es siempre una computadora. */
@Composable
fun PantallaSincronizacion(
    modelo: ModeloBoveda,
    alVolver: () -> Unit,
    sincronizacion: ModeloSincronizacion = viewModel()
) {
    var escaneando by remember { mutableStateOf(false) }
    // Lo escaneado o, si se va a pegar, vacio. Null mientras no se este conectando.
    var codigo by remember { mutableStateOf<String?>(null) }

    if (escaneando) {
        EscanerQr(
            alLeer = { leido ->
                if (escaneando && sincronizacion.esDeBoveda(leido)) {
                    escaneando = false
                    codigo = leido
                }
            },
            alSalirAlSistema = sincronizacion::permiteSalidaBreve,
            alVolver = { escaneando = false }
        )
    } else {
        Contenido(
            modelo = modelo,
            sincronizacion = sincronizacion,
            alEscanear = { escaneando = true },
            alPegar = { codigo = "" },
            alVolver = alVolver
        )
    }

    codigo?.let { inicial ->
        DialogoConectar(
            inicial = inicial,
            alConfirmar = { elegido, maestra ->
                codigo = null
                sincronizacion.conecta(elegido, maestra)
            },
            alCerrar = { codigo = null }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Contenido(
    modelo: ModeloBoveda,
    sincronizacion: ModeloSincronizacion,
    alEscanear: () -> Unit,
    alPegar: () -> Unit,
    alVolver: () -> Unit
) {
    val estado by modelo.sincronizacion.collectAsStateWithLifecycle()
    val ocupado by sincronizacion.ocupado.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.sincro_titulo)) },
                navigationIcon = {
                    IconButton(onClick = alVolver) {
                        Icon(
                            Trazo.VOLVER.imagen,
                            contentDescription = stringResource(R.string.volver)
                        )
                    }
                }
            )
        }
    ) { relleno ->
        Column(
            Modifier.fillMaxSize().padding(relleno).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (estado.modo == Modo.CONECTADO) {
                ComoConectado(estado, ocupado, alDejar = sincronizacion::deja) {
                    Conectar(ocupado, alEscanear, alPegar)
                }
            } else {
                Tarjeta(stringResource(R.string.sincro_conectar_titulo)) {
                    Explica(stringResource(R.string.sincro_conectar_explicacion))
                    Explica(stringResource(R.string.sincro_conectar_condiciones))
                    Conectar(ocupado, alEscanear, alPegar)
                }
            }
        }
    }
}

@Composable
private fun Conectar(ocupado: Boolean, alEscanear: () -> Unit, alPegar: () -> Unit) {
    Button(onClick = alEscanear, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(if (ocupado) R.string.sincro_conectando else R.string.sincro_escanear))
    }
    OutlinedButton(onClick = alPegar, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.sincro_pegar))
    }
}

@Composable
private fun ComoConectado(
    estado: EstadoDeSincronizacion,
    ocupado: Boolean,
    alDejar: () -> Unit,
    volverAConectar: @Composable () -> Unit
) {
    var dejando by remember { mutableStateOf(false) }

    Tarjeta(
        titulo = stringResource(R.string.sincro_conectado_a, estado.principal),
        icono = if (estado.separado) Trazo.SIN_NUBE.imagen else Trazo.EQUIPO.imagen
    ) {
        Explica(stringResource(mensajeDe(estado.enlace) ?: R.string.sincro_al_dia), malo = estado.necesitaAyuda)
        if (estado.pendientes > 0) Explica(stringResource(R.string.sincro_pendientes, estado.pendientes))
        Explica(stringResource(R.string.sincro_conectado_explicacion))
        if (estado.enlace == Enlace.DESVINCULADO) volverAConectar()
    }
    TextButton(onClick = { dejando = true }, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(R.string.sincro_desconectar))
    }

    if (dejando) {
        DialogoSeguro(
            alCerrar = { dejando = false },
            titulo = { Text(stringResource(R.string.sincro_desconectar_titulo)) },
            contenido = { Text(stringResource(R.string.sincro_desconectar_aviso)) },
            botonConfirmar = {
                TextButton(
                    onClick = {
                        dejando = false
                        alDejar()
                    }
                ) { Text(stringResource(R.string.sincro_desconectar_confirmar)) }
            },
            botonCancelar = {
                TextButton(onClick = { dejando = false }) { Text(stringResource(R.string.cancelar)) }
            }
        )
    }
}

/**
 * La franja que avisa, en cualquier pantalla, de que este telefono no va a ponerse al
 * dia por si solo. Estar lejos de la principal no es motivo: es lo normal.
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
            Text(stringResource(texto), style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun DialogoConectar(inicial: String, alConfirmar: (String, String) -> Unit, alCerrar: () -> Unit) {
    var codigo by remember { mutableStateOf(inicial) }
    var maestra by remember { mutableStateOf("") }
    val valido = codigo.isNotBlank() && maestra.isNotEmpty()

    DialogoSeguro(
        alCerrar = alCerrar,
        titulo = { Text(stringResource(R.string.sincro_conectar_titulo)) },
        contenido = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(stringResource(R.string.conectar_aviso), color = MaterialTheme.colorScheme.error)
                // Si ya se escaneo, no hay nada que teclear ni que ensenar.
                if (inicial.isEmpty()) {
                    OutlinedTextField(
                        value = codigo,
                        onValueChange = { codigo = it },
                        label = { Text(stringResource(R.string.conectar_codigo)) },
                        singleLine = true,
                        keyboardOptions = SIN_APRENDIZAJE,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                CampoSecreto(
                    valor = maestra,
                    alCambiar = { maestra = it },
                    etiqueta = stringResource(R.string.contrasena_maestra)
                )
                Explica(stringResource(R.string.conectar_maestra))
            }
        },
        botonConfirmar = {
            TextButton(onClick = { alConfirmar(codigo, maestra) }, enabled = valido) {
                Text(stringResource(R.string.conectar_confirmar))
            }
        },
        botonCancelar = { TextButton(onClick = alCerrar) { Text(stringResource(R.string.cancelar)) } }
    )
}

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
