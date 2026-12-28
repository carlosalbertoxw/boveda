package com.carlosalbertoxw.boveda.datos

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * La bitacora: que entrada cambio, y en que orden. Una fila por entrada, con el
 * numero de su ultimo cambio; tambien de las que ya se borraron, que es como se
 * enteran los demas equipos. La llenan los disparadores de [BovedaDatabase], no
 * el codigo: asi no hay forma de cambiar algo sin que quede apuntado.
 */
@Entity(tableName = "cambios", indices = [Index("credencialId", unique = true)])
data class CambioFila(
    @PrimaryKey(autoGenerate = true) val numero: Long,
    val credencialId: Long
)

/** Con quien esta conectado este telefono. Ni se respalda ni viaja a otros equipos. */
@Entity(tableName = "estado_local")
data class EstadoFila(
    @PrimaryKey val clave: String,
    val valor: String
)
