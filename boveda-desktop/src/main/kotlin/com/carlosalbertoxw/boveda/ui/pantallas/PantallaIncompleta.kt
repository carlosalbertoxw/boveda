package com.carlosalbertoxw.boveda.ui.pantallas

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.carlosalbertoxw.boveda.Textos
import com.carlosalbertoxw.boveda.datos.BaseBoveda
import com.carlosalbertoxw.boveda.seguridad.Pieza
import com.carlosalbertoxw.boveda.seguridad.PreferenciasBoveda
import com.carlosalbertoxw.boveda.ui.ModeloBoveda

/**
 * De los dos archivos de la boveda hay uno solo. Se dice cual falta y donde iba, en vez
 * de abrir una boveda vacia o de ofrecer crear otra como si nunca hubiera habido nada.
 */
@Composable
fun PantallaIncompleta(modelo: ModeloBoveda, falta: Pieza) {
    var empezando by remember { mutableStateOf(false) }

    val datos = BaseBoveda.NOMBRE
    val envoltura = PreferenciasBoveda.ARCHIVO
    val texto = when (falta) {
        Pieza.DATOS -> Textos.incompletaFalta(archivo = datos, otro = envoltura)
        Pieza.ENVOLTURA -> Textos.incompletaFalta(archivo = envoltura, otro = datos)
    }

    ColumnaDesplazable(Modifier.fillMaxSize(), espaciado = 16.dp) {
        Text(Textos.INCOMPLETA_TITULO, style = MaterialTheme.typography.headlineSmall)
        Text(texto)
        SelectionContainer { Text(Textos.incompletaDonde(modelo.carpetaDatos.toString())) }
        Button(onClick = modelo::vuelveAMirar, modifier = Modifier.fillMaxWidth()) {
            Text(Textos.INCOMPLETA_REINTENTA)
        }
        OutlinedButton(onClick = { empezando = true }, modifier = Modifier.fillMaxWidth()) {
            Text(Textos.INCOMPLETA_EMPIEZA)
        }
    }

    if (empezando) {
        DialogoSeguro(
            alCerrar = { empezando = false },
            titulo = { Text(Textos.INCOMPLETA_EMPIEZA) },
            contenido = { Text(Textos.INCOMPLETA_EMPIEZA_EXPLICACION) },
            botonConfirmar = {
                TextButton(
                    onClick = {
                        empezando = false
                        modelo.empiezaDeNuevo()
                    }
                ) { Text(Textos.INCOMPLETA_EMPIEZA_CONFIRMAR) }
            },
            botonCancelar = { TextButton(onClick = { empezando = false }) { Text(Textos.CANCELAR) } }
        )
    }
}
