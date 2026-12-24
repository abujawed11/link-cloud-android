package com.linkcloud.player.data.db

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

/**
 * The last library list the server sent, per account, so the app starts
 * instantly (and works offline) before the refresh answers.
 *
 * Each row keeps the server's JSON for the file as is: new server fields
 * need no migration, and the snapshot is only a cache (lost = refetched).
 */
@Entity(tableName = "library_file", primaryKeys = ["account", "id"])
data class LibraryFileEntity(
    /** Server + user, see AuthRepository.accountKey. */
    val account: String,
    val id: Int,
    /** Order the server sent the files in. */
    val position: Int,
    /** The file as JSON (FileItem). */
    val json: String,
)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM library_file WHERE account = :account ORDER BY position")
    suspend fun all(account: String): List<LibraryFileEntity>

    @Query("DELETE FROM library_file WHERE account = :account")
    suspend fun deleteAccount(account: String)

    @Query("DELETE FROM library_file")
    suspend fun deleteAll()

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rows: List<LibraryFileEntity>)

    /** Swaps the account's whole snapshot in one transaction. */
    @Transaction
    suspend fun replace(account: String, rows: List<LibraryFileEntity>) {
        deleteAccount(account)
        insert(rows)
    }
}

/**
 * One watch-state change not yet confirmed by the server (ProgressSync's
 * offline queue, the Windows app's pending-state.json). Times are epoch ms.
 */
@Entity(tableName = "pending_state", primaryKeys = ["account", "fileId"])
data class PendingStateEntity(
    val account: String,
    val fileId: Int,
    /** Queue order: oldest first. */
    val seq: Long,
    val hasProgress: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val progressAt: Long,
    val lastWatchedAt: Long?,
    val watched: Boolean?,
    val favorite: Boolean?,
    val flagsAt: Long,
    val version: Int,
)

@Dao
interface PendingStateDao {
    @Query("SELECT * FROM pending_state WHERE account = :account ORDER BY seq")
    suspend fun all(account: String): List<PendingStateEntity>

    @Query("DELETE FROM pending_state WHERE account = :account")
    suspend fun deleteAccount(account: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(rows: List<PendingStateEntity>)

    /** Writes the account's whole queue in one transaction (it is small). */
    @Transaction
    suspend fun replace(account: String, rows: List<PendingStateEntity>) {
        deleteAccount(account)
        insert(rows)
    }
}

/** One video downloaded, or being downloaded, to this phone (DownloadRepository). */
@Entity(tableName = "download", primaryKeys = ["account", "fileId"])
data class DownloadEntity(
    val account: String,
    val fileId: Int,
    /** The file as JSON (FileItem): the Downloads screen works without the library. */
    val json: String,
    /** A DownloadStatus name; "Downloading" is stored as Queued. */
    val status: String,
    /** Size in bytes, 0 = not known yet. How much is there is read from the file itself. */
    val total: Long,
    val error: String?,
    /** Queue order. */
    val addedAt: Long,
)

@Dao
interface DownloadDao {
    @Query("SELECT * FROM download WHERE account = :account ORDER BY addedAt")
    suspend fun all(account: String): List<DownloadEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(row: DownloadEntity)

    @Query("DELETE FROM download WHERE account = :account AND fileId = :fileId")
    suspend fun delete(account: String, fileId: Int)
}

/** Version 3 added the downloads. Must match what Room generates (app/schemas/…/3.json). */
private val MIGRATION_2_3 = object : Migration(2, 3) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE IF NOT EXISTS `download` (`account` TEXT NOT NULL, `fileId` INTEGER NOT NULL, " +
                "`json` TEXT NOT NULL, `status` TEXT NOT NULL, `total` INTEGER NOT NULL, `error` TEXT, " +
                "`addedAt` INTEGER NOT NULL, PRIMARY KEY(`account`, `fileId`))",
        )
    }
}

@Database(
    entities = [LibraryFileEntity::class, PendingStateEntity::class, DownloadEntity::class],
    version = 3,
    exportSchema = true,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao
    abstract fun pendingState(): PendingStateDao
    abstract fun downloads(): DownloadDao
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "link-cloud.db")
            // Version 1 held only the library snapshot (a cache). From version 2
            // on, pending_state holds unsent watch progress: later schema
            // changes need real migrations (schemas are exported to app/schemas).
            .addMigrations(MIGRATION_2_3)
            .fallbackToDestructiveMigrationFrom(dropAllTables = true, 1)
            .build()

    @Provides
    fun libraryDao(db: AppDatabase): LibraryDao = db.library()

    @Provides
    fun pendingStateDao(db: AppDatabase): PendingStateDao = db.pendingState()

    @Provides
    fun downloadDao(db: AppDatabase): DownloadDao = db.downloads()
}
