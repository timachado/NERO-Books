package com.timachado.nerobooks

import android.content.Context
import androidx.room.*

@Entity(tableName = "books")
data class LibraryBook(
    @PrimaryKey val uri: String,
    val title: String,
    val format: String,
    val author: String? = null,
    val favorite: Boolean = false
)

@Dao
interface LibraryDao {
    @Query("SELECT * FROM books ORDER BY title COLLATE NOCASE")
    suspend fun all(): List<LibraryBook>
    @Upsert
    suspend fun upsert(books: List<LibraryBook>)
}

@Database(entities = [LibraryBook::class], version = 1, exportSchema = false)
abstract class LibraryDatabase : RoomDatabase() {
    abstract fun library(): LibraryDao
    companion object {
        @Volatile private var instance: LibraryDatabase? = null
        fun get(context: Context): LibraryDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, LibraryDatabase::class.java, "nero-library.db").build().also { instance = it }
        }
    }
}
