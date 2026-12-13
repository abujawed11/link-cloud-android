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

@Database(entities = [LibraryFileEntity::class], version = 1, exportSchema = true)
abstract class AppDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao
}

@Module
@InstallIn(SingletonComponent::class)
object DatabaseModule {
    @Provides
    @Singleton
    fun database(@ApplicationContext context: Context): AppDatabase =
        Room.databaseBuilder(context, AppDatabase::class.java, "link-cloud.db")
            // Only caches live here so far: rebuilding beats a failed migration.
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()

    @Provides
    fun libraryDao(db: AppDatabase): LibraryDao = db.library()
}
