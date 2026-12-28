package com.carlosalbertoxw.boveda.datos

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.carlosalbertoxw.boveda.sincronizacion.Apunte
import kotlinx.coroutines.flow.Flow

/** Los ladrillos de [AlmacenRoom]. Sueltos dejan la base descuadrada: no son para nadie mas. */
@Dao
abstract class SincronizacionDao {

    @Query("SELECT COALESCE(MAX(numero), 0) FROM cambios")
    abstract suspend fun ultimoCambio(): Long

    @Query("SELECT COALESCE(MAX(numero), 0) FROM cambios")
    abstract fun observaUltimoCambio(): Flow<Long>

    @Query("SELECT numero, credencialId FROM cambios WHERE numero > :desde ORDER BY numero LIMIT :limite")
    abstract suspend fun cambiosDesde(desde: Long, limite: Int): List<Apunte>

    @Query("SELECT * FROM credenciales WHERE id IN (:ids)")
    abstract suspend fun credenciales(ids: List<Long>): List<Credencial>

    @Query("SELECT * FROM historial_contrasenas WHERE credencialId IN (:ids) ORDER BY id")
    abstract suspend fun historial(ids: List<Long>): List<HistorialContrasena>

    @Query("DELETE FROM historial_contrasenas WHERE credencialId IN (:ids)")
    abstract suspend fun borraHistorial(ids: List<Long>)

    @Query("DELETE FROM credenciales WHERE id IN (:ids)")
    abstract suspend fun borraCredenciales(ids: List<Long>)

    @Query("SELECT COUNT(*) FROM historial_contrasenas WHERE id IN (:ids)")
    abstract suspend fun cuantosDelHistorial(ids: List<Long>): Int

    @Insert
    abstract suspend fun insertaCredenciales(filas: List<CredencialFila>)

    @Insert
    abstract suspend fun insertaHistorial(filas: List<HistorialFila>)

    @Query("SELECT valor FROM estado_local WHERE clave = :clave")
    abstract suspend fun estado(clave: String): String?

    @Query("SELECT valor FROM estado_local WHERE clave = :clave")
    abstract fun observaEstado(clave: String): Flow<String?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun guardaEstado(fila: EstadoFila)

    @Query("DELETE FROM estado_local WHERE clave = :clave")
    abstract suspend fun borraEstado(clave: String)
}
