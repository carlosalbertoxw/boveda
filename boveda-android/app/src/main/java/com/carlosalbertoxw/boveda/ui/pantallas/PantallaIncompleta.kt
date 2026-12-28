package com.carlosalbertoxw.boveda.ui.pantallas

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.carlosalbertoxw.boveda.R
import com.carlosalbertoxw.boveda.seguridad.Pieza
import com.carlosalbertoxw.boveda.ui.ModeloBoveda

/**
 * De las dos piezas de la boveda hay una sola. Se dice cual falta, en vez de abrir una
 * boveda vacia o de ofrecer crear otra como si nunca hubiera habido nada.
 *
 * El almacenamiento es privado de la app y nadie puede devolver el archivo a mano: lo
 * unico que se puede hacer desde aqui es empezar otra, y eso borra lo que quede.
 */
@Composable
fun PantallaIncompleta(modelo: ModeloBoveda, falta: Pieza) {
    var empezando by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text(stringResource(R.string.incompleta_titulo), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(
                when (falta) {
                    Pieza.DATOS -> R.string.incompleta_datos
                    Pieza.ENVOLTURA -> R.string.incompleta_envoltura
                }
            )
        )
        Text(stringResource(R.string.incompleta_salida))
        Button(onClick = { empezando = true }, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.incompleta_empieza))
        }
    }

    if (empezando) {
        DialogoBorradoTotal(
            alConfirmar = {
                empezando = false
                modelo.restablece()
            },
            alCerrar = { empezando = false }
        )
    }
}
