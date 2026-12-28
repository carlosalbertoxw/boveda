package com.carlosalbertoxw.boveda.ui.tema

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp
import com.carlosalbertoxw.boveda.Trazo

/** El trazo del nucleo, como lo dibuja Compose. El color se lo pone `Icon`. */
val Trazo.imagen: ImageVector get() = imagenes.getValue(this)

private val imagenes = Trazo.entries.associateWith { trazo ->
    ImageVector.Builder(
        name = trazo.name,
        defaultWidth = Trazo.LADO.dp,
        defaultHeight = Trazo.LADO.dp,
        viewportWidth = Trazo.LADO,
        viewportHeight = Trazo.LADO,
        autoMirror = trazo.seVoltea
    ).addPath(addPathNodes(trazo.datos), fill = SolidColor(Color.Black)).build()
}
