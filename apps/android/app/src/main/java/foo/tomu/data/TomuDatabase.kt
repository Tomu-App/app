package foo.tomu.data

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL

@Database(
    entities = [
        DocEntity::class,
        OutboxEntity::class,
        TombstoneEntity::class,
        LabelEntity::class,
        FolderEntity::class,
        SettingsEntity::class,
    ],
    version = 4,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
    exportSchema = true,
)
abstract class TomuDatabase : RoomDatabase() {
    abstract fun dao(): TomuDao
}

/** The large view switch became the size: on is the largest one. By hand, since an auto migration cannot convert. */
private val sizes = object : Migration(3, 4) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE settings ADD COLUMN viewSize INTEGER NOT NULL DEFAULT 18")
        connection.execSQL("UPDATE settings SET viewSize = 24 WHERE largeView = 1")
        connection.execSQL("ALTER TABLE settings DROP COLUMN largeView")
    }
}

fun openTomuDatabase(context: Context): TomuDatabase = openTomuDatabase(context, "tomu.db")

// No destructive migration fallback: the data exists only here, so later schema versions ship real migrations.
// The bundled SQLite behaves the same on every Android version and has no 2 MB limit per row.
internal fun openTomuDatabase(context: Context, name: String): TomuDatabase =
    Room.databaseBuilder(context, TomuDatabase::class.java, name)
        .setDriver(BundledSQLiteDriver())
        .addMigrations(sizes)
        .build()
