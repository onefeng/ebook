package lan.ebook

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.room.Room
import androidx.room.withTransaction
import androidx.work.*
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.*
import kotlinx.serialization.json.jsonObject
import retrofit2.HttpException

@HiltAndroidApp
class LibraryApp : Application() {
    @Inject lateinit var repository: Repository

    override fun onCreate() {
        super.onCreate()
        repository.schedule(0)
    }
}

data class Options(
    val address: String = "",
    val token: String = "",
    val font: Int = 0,
    val size: Int = 100,
    val palette: Int = 0,
    val leading: Int = 130,
)

private val addressKey = stringPreferencesKey("address")
private val tokenKey = stringPreferencesKey("token")
private val fontKey = intPreferencesKey("font")
private val sizeKey = intPreferencesKey("size")
private val paletteKey = intPreferencesKey("palette")
private val leadingKey = intPreferencesKey("leading")

fun Position.timestamp() = Instant.parse(requireNotNull(updated_at)).toEpochMilli()

fun merge(volume: Volume, local: Book?, server: String): Book {
    UUID.fromString(volume.id)
    require(volume.format in listOf("epub", "pdf") && volume.sha256.matches(Regex("[a-f0-9]{64}")))
    val previous = local?.takeIf { it.server == server }
    val remote = volume.progress?.takeIf { it.timestamp() >= (previous?.modified ?: 0) }
    return Book(
        volume.id,
        volume.title,
        volume.author,
        volume.description,
        volume.format,
        volume.file_size,
        volume.sha256,
        volume.cover_url != null,
        previous?.downloaded == true && previous.sha == volume.sha256,
        remote?.locator?.toString() ?: previous?.locator,
        remote?.total_progression ?: previous?.fraction ?: 0.0,
        remote?.timestamp() ?: previous?.modified ?: 0,
        remote == null && previous?.dirty == true,
        server,
    )
}

@Singleton
class Repository @Inject constructor(@param:ApplicationContext private val context: Context) {
    private val db = Room.databaseBuilder(context, Library::class.java, "library.db").build()
    private val shelf = db.shelf()
    private val files = File(context.filesDir, "library")
    private val fileLock = Mutex()
    private val syncLock = Mutex()
    val options =
        context.preferences.data.map {
            Options(
                it[addressKey].orEmpty(),
                it[tokenKey].orEmpty(),
                it[fontKey] ?: 0,
                it[sizeKey] ?: 100,
                it[paletteKey] ?: 0,
                it[leadingKey] ?: 130,
            )
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    val books = options.map { it.address }.distinctUntilChanged().flatMapLatest(shelf::observe)

    suspend fun configure(value: Options) {
        context.preferences.edit {
            it[addressKey] = value.address.trim().trimEnd('/')
            it[tokenKey] = value.token.trim()
            it[fontKey] = value.font
            it[sizeKey] = value.size
            it[paletteKey] = value.palette
            it[leadingKey] = value.leading
        }
    }

    fun file(book: Book) = File(files, book.id + "-" + book.sha + "." + book.format)

    fun cover(book: Book) = File(files, book.id + "-" + book.sha + ".webp")

    suspend fun refresh(id: String? = null) =
        withContext(Dispatchers.IO) {
            val config = options.first()
            if (config.address.isEmpty()) return@withContext
            val api = connect(config.address, config.token)
            val volumes = mutableListOf<Volume>()
            if (id == null) {
                do {
                    val page = api.list(volumes.size)
                    volumes.addAll(page)
                } while (page.size == 100)
            } else volumes += api.detail(id)
            val updated =
                db.withTransaction {
                    if (id == null) shelf.prune(config.address, volumes.map { it.id })
                    volumes.map { volume ->
                        val item = merge(volume, shelf.get(volume.id), config.address)
                        item.copy(downloaded = item.downloaded && file(item).exists()).also {
                            shelf.upsert(it)
                        }
                    }
                }
            fileLock.withLock {
                files.mkdirs()
                for (book in updated.filter { it.cover && !cover(it).exists() }) {
                    try {
                        val tmp = File(files, "cover.tmp")
                        api.cover(book.id).byteStream().use { input ->
                            tmp.outputStream().use { input.copyTo(it) }
                        }
                        tmp.renameTo(cover(book))
                    } catch (_: IOException) {
                        // A missing cover does not prevent offline reading.
                    } catch (_: HttpException) {
                        continue
                    }
                }
            }
        }

    suspend fun download(book: Book) =
        withContext(Dispatchers.IO) {
            fileLock.withLock {
                val config = options.first()
                require(config.address == book.server)
                files.mkdirs()
                val target = file(book)
                val part = File(files, target.name + ".part")
                if (part.length() >= book.bytes) part.delete()
                val offset = part.length().takeIf { it > 0 }
                val response =
                    connect(config.address, config.token)
                        .download(
                            book.id,
                            offset?.let { "bytes=$it-" },
                            offset?.let { "\"" + book.sha + "\"" },
                        )
                if (!response.isSuccessful) throw HttpException(response)
                response.body()!!.byteStream().use { input ->
                    part.outputStreamForRange(response.code() == 206).use { input.copyTo(it) }
                }
                if (part.length() != book.bytes || sha256(part) != book.sha) {
                    part.delete()
                    throw IOException("文件校验失败")
                }
                check(part.renameTo(target))
                shelf.downloaded(book.id, book.sha, true)
            }
        }

    suspend fun clear() =
        withContext(Dispatchers.IO) {
            fileLock.withLock {
                check(files.deleteRecursively())
                shelf.clearFiles()
            }
        }

    suspend fun record(id: String, locator: String, fraction: Double) {
        db.withTransaction {
            val previous = shelf.get(id) ?: return@withTransaction
            if (previous.locator != locator || previous.fraction != fraction) {
                shelf.moved(
                    id,
                    locator,
                    fraction.coerceIn(0.0, 1.0),
                    maxOf(previous.modified + 1, System.currentTimeMillis()),
                )
            }
        }
        schedule(4)
    }

    fun schedule(delay: Long) {
        val task =
            OneTimeWorkRequestBuilder<Sync>()
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
                )
                .setInitialDelay(delay, TimeUnit.SECONDS)
                .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork("progress", ExistingWorkPolicy.REPLACE, task)
    }

    suspend fun flush() =
        syncLock.withLock {
            val config = options.first()
            if (config.address.isBlank()) return@withLock
            val api = connect(config.address, config.token)
            for (row in shelf.pending(config.address)) {
                val remote =
                    try {
                        api.progress(row.id)
                    } catch (e: HttpException) {
                        if (e.code() == 404) continue else throw e
                    }
                val result =
                    if (remote != null && remote.timestamp() >= row.modified) remote
                    else
                        api.save(
                            row.id,
                            Position(
                                codec.parseToJsonElement(requireNotNull(row.locator)).jsonObject,
                                row.fraction,
                            ),
                        )
                shelf.synced(
                    row.id,
                    row.modified,
                    result.locator.toString(),
                    result.total_progression,
                    result.timestamp(),
                )
            }
        }
}

private fun File.outputStreamForRange(append: Boolean) = java.io.FileOutputStream(this, append)

fun sha256(file: File): String {
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use {
        val buffer = ByteArray(65536)
        while (true) {
            val count = it.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

class Sync(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result =
        try {
            (applicationContext as LibraryApp).repository.flush()
            Result.success()
        } catch (e: IOException) {
            Result.retry()
        } catch (e: HttpException) {
            if (e.code() >= 500) Result.retry() else Result.failure()
        }
}
