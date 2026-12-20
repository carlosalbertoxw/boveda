package com.carlosalbertoxw.boveda.ui.pantallas

import android.view.View
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.seguridad.Generador
import com.carlosalbertoxw.boveda.seguridad.Kdf

/**
 * Segundos que una contrasena descubierta aguanta antes de taparse sola.
 *
 * Vive aqui y no en la pantalla del detalle porque ahora hay dos sitios donde
 * se puede descubrir una —el detalle y el historial— y las dos tienen que
 * taparse con el mismo criterio: descubrir una contrasena es un acto deliberado
 * y momentaneo, no un estado en el que se deje la pantalla.
 */
const val SEGUNDOS_VISIBLE = 20

/**
 * Un dialogo con las mismas defensas que la pantalla que hay debajo.
 *
 * Aqui esta el detalle que se escapa facil: `filterTouchesWhenObscured` e
 * `importantForAutofill` se fijan en MainActivity sobre el decorView de la
 * Activity, pero un dialogo de Compose se pinta en **su propia ventana**, con
 * su propio decorView, que no hereda ninguno de los dos. Sin esto, justo las
 * pantallas donde se teclea la maestra —exportar, cambiar contrasena— y las
 * que destruyen datos quedaban fuera de las dos protecciones: un servicio de
 * autocompletado podia ofrecerse a guardar la maestra, y una app con permiso
 * de dibujar encima podia tapar el dialogo y hacer pulsar "Borrar todo".
 *
 * FLAG_SECURE no hace falta repetirlo: DialogProperties lo hereda de la
 * ventana de la Activity por omision (SecureFlagPolicy.Inherit).
 */
@Composable
fun DialogoSeguro(
    alCerrar: () -> Unit,
    titulo: @Composable () -> Unit,
    contenido: @Composable () -> Unit,
    botonConfirmar: @Composable () -> Unit,
    botonCancelar: @Composable (() -> Unit)? = null
) {
    AlertDialog(
        onDismissRequest = alCerrar,
        title = titulo,
        text = {
            EndureceVentanaDelDialogo()
            contenido()
        },
        confirmButton = botonConfirmar,
        dismissButton = botonCancelar
    )
}

@Composable
private fun EndureceVentanaDelDialogo() {
    val vista = LocalView.current
    SideEffect {
        val ventana = (vista.parent as? DialogWindowProvider)?.window ?: return@SideEffect
        val decorado = ventana.decorView
        decorado.filterTouchesWhenObscured = true
        decorado.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    }
}

/**
 * Campo de contrasena. Oculto por omision y con teclado de tipo Password, que
 * es lo que le pide al teclado que no guarde lo escrito en su diccionario de
 * autocorreccion ni lo mande a sus servidores de prediccion.
 */
@Composable
fun CampoSecreto(
    valor: String,
    alCambiar: (String) -> Unit,
    etiqueta: String,
    modifier: Modifier = Modifier,
    imeAction: ImeAction = ImeAction.Next,
    alEnviar: (() -> Unit)? = null
) {
    var visible by remember { mutableStateOf(false) }

    // Compose 1.13 da por obsoleto VisualTransformation, pero su relevo,
    // OutlinedSecureTextField, no es el mismo campo con otro nombre: no deja
    // copiar la contrasena ni cuando esta a la vista (hoy solo se bloquea
    // tapada), y pide un TextFieldState en vez del String con el que trabajan
    // las pantallas. El campo de escritorio es este mismo, asi que cambiarlo
    // es una decision aparte y no un arreglo de avisos.
    @Suppress("DEPRECATION")
    val transformacion =
        if (visible) VisualTransformation.None else PasswordVisualTransformation()

    OutlinedTextField(
        value = valor,
        onValueChange = alCambiar,
        label = { Text(etiqueta) },
        singleLine = true,
        visualTransformation = transformacion,
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            imeAction = imeAction
        ),
        keyboardActions = KeyboardActions(
            onDone = { alEnviar?.invoke() },
            onGo = { alEnviar?.invoke() }
        ),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector =
                    if (visible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = stringResource(
                        if (visible) R.string.ocultar else R.string.mostrar
                    )
                )
            }
        },
        modifier = modifier.fillMaxWidth()
    )
}

/**
 * Medidor de fuerza. Mide entropia aproximada, no si la contrasena "parece"
 * buena: 20 caracteres en minusculas resisten mucho mas que 8 con simbolos, y
 * el medidor debe decirlo aunque suene contraintuitivo.
 */
@Composable
fun MedidorFuerza(contrasena: String, modifier: Modifier = Modifier) {
    val bits = remember(contrasena) { Kdf.fuerza(contrasena) }
    val (etiqueta, color) = when {
        contrasena.isEmpty() -> null to Color.Gray
        bits < 45 -> R.string.fuerza_debil to Color(0xFFE2564E)
        bits < 70 -> R.string.fuerza_aceptable to Color(0xFFF0B44C)
        bits < 100 -> R.string.fuerza_fuerte to Color(0xFF4CAF50)
        else -> R.string.fuerza_excelente to Color(0xFF4CAF50)
    }

    Column(modifier.fillMaxWidth()) {
        LinearProgressIndicator(
            progress = { (bits / 120f).coerceIn(0f, 1f) },
            color = color,
            modifier = Modifier.fillMaxWidth()
        )
        if (etiqueta != null) {
            Spacer(Modifier.height(4.dp))
            Text(
                stringResource(R.string.fuerza_bits, stringResource(etiqueta), bits),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun DialogoGenerador(alElegir: (String) -> Unit, alCerrar: () -> Unit) {
    // El deslizador lleva su propio estado (el Slider de value y onValueChange
    // esta obsoleto desde Compose 1.13), y el largo se lee de ahi: leerlo en
    // la composicion es lo que la rehace, y con ella la propuesta, al moverlo.
    val estadoLargo = remember { SliderState(value = 20f, steps = 55, trackRange = 8f..64f) }
    val largo = estadoLargo.value
    var mayusculas by remember { mutableStateOf(true) }
    var digitos by remember { mutableStateOf(true) }
    var simbolos by remember { mutableStateOf(true) }

    val ajustes = Generador.Ajustes(largo.toInt(), mayusculas, digitos, simbolos)
    var propuesta by remember { mutableStateOf(Generador.genera(ajustes)) }

    // Cambiar el largo o los grupos rehace la propuesta al vuelo: si no, el
    // usuario mueve el deslizador y ve una contrasena que ya no corresponde.
    LaunchedEffect(largo, mayusculas, digitos, simbolos) {
        propuesta = Generador.genera(ajustes)
    }

    DialogoSeguro(
        alCerrar = alCerrar,
        titulo = { Text(stringResource(R.string.generador_titulo)) },
        contenido = {
            Column {
                Text(
                    propuesta,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                MedidorFuerza(propuesta)
                Spacer(Modifier.height(16.dp))

                Text(stringResource(R.string.generador_largo, largo.toInt()))
                // Con onValueChange el estado no se mueve solo: hay que guardarle
                // el valor que llega, ya ajustado al paso.
                Slider(state = estadoLargo, onValueChange = { estadoLargo.value = it })

                Interruptor(stringResource(R.string.generador_mayusculas), mayusculas) {
                    mayusculas = it
                }
                Interruptor(stringResource(R.string.generador_digitos), digitos) { digitos = it }
                Interruptor(stringResource(R.string.generador_simbolos), simbolos) { simbolos = it }

                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { propuesta = Generador.genera(ajustes) }) {
                    Text(stringResource(R.string.generador_otra))
                }
            }
        },
        botonConfirmar = {
            TextButton(
                onClick = {
                    alElegir(propuesta)
                    alCerrar()
                }
            ) {
                Text(stringResource(R.string.generador_usar))
            }
        },
        botonCancelar = {
            TextButton(onClick = alCerrar) { Text(stringResource(R.string.cancelar)) }
        }
    )
}

@Composable
fun Interruptor(etiqueta: String, valor: Boolean, alCambiar: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(etiqueta)
        Switch(checked = valor, onCheckedChange = alCambiar)
    }
}
