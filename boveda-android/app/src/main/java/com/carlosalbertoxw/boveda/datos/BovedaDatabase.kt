package com.carlosalbertoxw.boveda.datos

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory

@Database(
    entities = [CredencialFila::class, HistorialFila::class, CambioFila::class, EstadoFila::class],
    version = 3,
    exportSchema = true
)
abstract class BovedaDatabase : RoomDatabase() {

    abstract fun credencialDao(): CredencialDao

    abstract fun sincronizacionDao(): SincronizacionDao

    companion object {
        const val NOMBRE = "boveda.db"

        /**
         * De la boveda de una sola tabla a la que tiene papelera e historial.
         *
         * Las dos cosas que agrega son aditivas y ninguna toca lo que ya estaba
         * guardado: `eliminadoEn` entra como columna nueva y nula, que es
         * exactamente lo que significa "esta entrada no esta borrada", asi que
         * todas las filas viejas quedan activas sin escribir en ellas.
         *
         * La columna se agrega sin clausula DEFAULT a proposito. `ADD COLUMN
         * ... DEFAULT NULL` deja un valor por omision registrado en el esquema
         * que la entidad no declara, y la validacion de Room al abrir compara
         * eso campo por campo: la base se abriria con error justo despues de
         * una migracion correcta.
         *
         * El ultimo INSERT es la parte que no se puede omitir. Sin el, las
         * entradas anteriores a esta version quedarian con el historial vacio y
         * la pantalla no tendria ninguna fila que marcar como actual; su
         * contrasena de hoy —la que mas falta hace tener anotada— seria la unica
         * que nunca estuvo en el historial. Se les abre con lo que tienen ahora
         * mismo, fechada en su ultima actualizacion, que es lo mas cercano a la
         * verdad que se puede reconstruir.
         */
        private val DE_1_A_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `credenciales` ADD COLUMN `eliminadoEn` INTEGER")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `historial_contrasenas` (" +
                        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`credencialId` INTEGER NOT NULL, " +
                        "`contrasena` TEXT NOT NULL, " +
                        "`creadoEn` INTEGER NOT NULL, " +
                        "`actual` INTEGER NOT NULL, " +
                        "FOREIGN KEY(`credencialId`) REFERENCES `credenciales`(`id`) " +
                        "ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_historial_contrasenas_credencialId` " +
                        "ON `historial_contrasenas` (`credencialId`)"
                )
                db.execSQL(
                    "INSERT INTO `historial_contrasenas` " +
                        "(`credencialId`, `contrasena`, `creadoEn`, `actual`) " +
                        "SELECT `id`, `contrasena`, `actualizadoEn`, 1 FROM `credenciales`"
                )
            }
        }

        /**
         * Las dos tablas de la sincronizacion. No toca nada de lo que ya habia.
         *
         * El INSERT apunta todas las entradas en la bitacora, papelera incluida:
         * sin el, no constarian hasta que alguien las cambiara.
         */
        private val DE_2_A_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `cambios` (" +
                        "`numero` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "`credencialId` INTEGER NOT NULL)"
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_cambios_credencialId` " +
                        "ON `cambios` (`credencialId`)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `estado_local` (" +
                        "`clave` TEXT NOT NULL, `valor` TEXT NOT NULL, PRIMARY KEY(`clave`))"
                )
                db.execSQL("INSERT INTO `cambios` (`credencialId`) SELECT `id` FROM `credenciales` ORDER BY `id`")
            }
        }

        /**
         * Los disparadores que llenan la bitacora: cualquier escritura en una
         * entrada o en su historial le da el numero siguiente, en la misma
         * transaccion. Room no sabe declararlos en el esquema, asi que se crean al
         * abrir, y valen igual para una base nueva que para una migrada.
         *
         * Se borra la fila y se pone otra, en vez de INSERT OR REPLACE: dentro de un
         * disparador manda la politica de conflictos de quien lo disparo, y un
         * INSERT normal de Room convertiria el REPLACE en un error.
         */
        internal val BITACORA = object : Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                val vigiladas = listOf("credenciales" to "id", "historial_contrasenas" to "credencialId")
                for ((tabla, columna) in vigiladas) {
                    for ((cuando, fila) in listOf("INSERT" to "NEW", "UPDATE" to "NEW", "DELETE" to "OLD")) {
                        db.execSQL(
                            "CREATE TRIGGER IF NOT EXISTS `bitacora_${tabla}_$cuando` " +
                                "AFTER $cuando ON `$tabla` BEGIN " +
                                "DELETE FROM `cambios` WHERE `credencialId` = $fila.`$columna`; " +
                                "INSERT INTO `cambios` (`credencialId`) VALUES ($fila.`$columna`); END"
                        )
                    }
                }
            }
        }

        /**
         * Politica de migracion: **siempre explicita, nunca destructiva.**
         *
         * En una app normal, `fallbackToDestructiveMigration` es una salida
         * comoda: se pierde una cache y se vuelve a bajar. Aqui borraria la
         * unica copia que existe de las contrasenas del usuario, que no estan
         * en ningun servidor ni se pueden volver a pedir. Por eso no se usa, y
         * por eso no debe usarse nunca aunque una build falle al abrir.
         *
         * Al cambiar el esquema hay que subir la version en @Database, escribir
         * la Migration correspondiente y anadirla a esta lista. El esquema de
         * cada version se exporta a app/schemas (ver ksp room.schemaLocation) y
         * se versiona: es lo que permite escribir la migracion y probarla con
         * MigrationTestHelper. Si se sube la version sin migracion, Room lanza
         * IllegalStateException al abrir y el usuario ve "no se pudo abrir la
         * boveda" con sus datos intactos pero inalcanzables.
         *
         * Es `internal` y no privada para que MigracionTest pruebe exactamente
         * esta lista: el ayudante de Room no ve las que se pasan al builder.
         */
        internal val MIGRACIONES: Array<Migration> = arrayOf(DE_1_A_2, DE_2_A_3)

        /**
         * A diferencia de una app normal, esta base NO se abre al arrancar: se
         * construye en el momento del desbloqueo, con la frase que acaba de
         * salir de la envoltura, y se cierra al bloquear. Mientras la boveda
         * este cerrada no existe ninguna conexion abierta, asi que no hay un
         * handle vivo del que sacar datos.
         *
         * No hay camino sin cifrar ni fallback: si SQLCipher no carga, la app no
         * abre. Es preferible a guardar contrasenas en claro sin avisar.
         *
         * [frase] se recibe como ByteArray y no como String a proposito: un
         * String es inmutable y no se puede poner en ceros, asi que el secreto
         * mas importante de la app se quedaria en el heap hasta que pasara el
         * recolector. SupportOpenHelperFactory llena de ceros el arreglo que
         * recibe en cuanto abre la base, asi que este es el ultimo sitio donde
         * la frase existe, y dura lo que tarda la apertura. Quien llama debe
         * pasar una copia suya, no el original que quiera conservar.
         */
        fun abre(contexto: Context, frase: ByteArray): BovedaDatabase {
            System.loadLibrary("sqlcipher")
            return Room.databaseBuilder(
                contexto.applicationContext,
                BovedaDatabase::class.java,
                NOMBRE
            )
                .openHelperFactory(SupportOpenHelperFactory(frase))
                .addMigrations(*MIGRACIONES)
                .addCallback(BITACORA)
                .build()
        }

        fun existe(contexto: Context): Boolean =
            contexto.applicationContext.getDatabasePath(NOMBRE).exists()

        /** Borra el archivo y sus diarios. Se usa al restablecer la boveda. */
        fun borraArchivos(contexto: Context) {
            val app = contexto.applicationContext
            listOf(NOMBRE, "$NOMBRE-wal", "$NOMBRE-shm", "$NOMBRE-journal").forEach {
                app.getDatabasePath(it).delete()
            }
        }
    }
}
