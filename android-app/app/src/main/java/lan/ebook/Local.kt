package lan.ebook

import android.content.Context
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import kotlinx.coroutines.flow.Flow

val Context.preferences by preferencesDataStore("reader")

@Entity(tableName = "shelf")
data class Book(
    @PrimaryKey val id: String,
    val title: String,
    val author: String?,
    val description: String?,
    val format: String,
    val bytes: Long,
    val sha: String,
    val cover: Boolean,
    val downloaded: Boolean = false,
    val locator: String? = null,
    val fraction: Double = 0.0,
    val modified: Long = 0,
    val dirty: Boolean = false,
    val server: String,
)

@Dao
interface Shelf {
    @Query("SELECT * FROM shelf WHERE server=:server ORDER BY title")
    fun observe(server: String): Flow<List<Book>>

    @Query("SELECT * FROM shelf WHERE id=:id") suspend fun get(id: String): Book?

    @Upsert suspend fun upsert(book: Book)

    @Query("SELECT * FROM shelf WHERE server=:server AND dirty=1")
    suspend fun pending(server: String): List<Book>

    @Query("UPDATE shelf SET downloaded=:value WHERE id=:id AND sha=:sha")
    suspend fun downloaded(id: String, sha: String, value: Boolean)

    @Query("UPDATE shelf SET downloaded=0") suspend fun clearFiles()

    @Query("DELETE FROM shelf WHERE server=:server AND id NOT IN (:ids)")
    suspend fun prune(server: String, ids: List<String>)

    @Query(
        "UPDATE shelf SET locator=:locator, fraction=:percent, modified=:now, dirty=1 WHERE id=:id"
    )
    suspend fun moved(id: String, locator: String, percent: Double, now: Long)

    @Query(
        "UPDATE shelf SET locator=:locator, fraction=:percent, modified=:time, dirty=0 WHERE id=:id AND modified=:previous"
    )
    suspend fun synced(id: String, previous: Long, locator: String, percent: Double, time: Long)
}

@Database(entities = [Book::class], version = 1, exportSchema = false)
abstract class Library : RoomDatabase() {
    abstract fun shelf(): Shelf
}
