package foo.tomu.data

import android.content.Context
import androidx.room3.AutoMigration
import androidx.room3.Database
import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver

@Database(
    entities = [
        DocEntity::class,
        OutboxEntity::class,
        TombstoneEntity::class,
        LabelEntity::class,
        FolderEntity::class,
        SettingsEntity::class,
    ],
    version = 3,
    autoMigrations = [AutoMigration(from = 1, to = 2), AutoMigration(from = 2, to = 3)],
    exportSchema = true,
)
abstract class TomuDatabase : RoomDatabase() {
    abstract fun dao(): TomuDao
}

fun openTomuDatabase(context: Context): TomuDatabase = openTomuDatabase(context, "tomu.db")

// No destructive migration fallback: the data exists only here, so later schema versions ship real migrations.
// The bundled SQLite behaves the same on every Android version and has no 2 MB limit per row.
internal fun openTomuDatabase(context: Context, name: String): TomuDatabase =
    Room.databaseBuilder(context, TomuDatabase::class.java, name)
        .setDriver(BundledSQLiteDriver())
        .build()
