package lan.ebook

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.*

@Serializable
data class Position(
    val locator: JsonObject,
    val total_progression: Double,
    val updated_at: String? = null,
)

@Serializable
data class Volume(
    val id: String,
    val title: String,
    val author: String?,
    val description: String?,
    val format: String,
    val file_size: Long,
    val sha256: String,
    val cover_url: String?,
    val progress: Position?,
)

interface Books {
    @GET("books")
    suspend fun list(@Query("offset") offset: Int, @Query("limit") limit: Int = 100): List<Volume>

    @GET("books/{id}") suspend fun detail(@Path("id") id: String): Volume

    @GET("books/{id}/cover") suspend fun cover(@Path("id") id: String): ResponseBody

    @Streaming
    @GET("books/{id}/download")
    suspend fun download(
        @Path("id") id: String,
        @Header("Range") range: String?,
        @Header("If-Range") tag: String?,
    ): Response<ResponseBody>

    @GET("books/{id}/progress") suspend fun rawProgress(@Path("id") id: String): ResponseBody

    @PUT("books/{id}/progress")
    suspend fun save(@Path("id") id: String, @Body position: Position): Position
}

private val http = OkHttpClient.Builder().followRedirects(false).build()
val codec = Json { ignoreUnknownKeys = true }

fun connect(address: String, token: String, base: OkHttpClient = http): Books {
    val client =
        base
            .newBuilder()
            .addInterceptor { chain ->
                chain.proceed(
                    chain.request().newBuilder().header("Authorization", "Bearer $token").build()
                )
            }
            .build()
    return Retrofit.Builder()
        .baseUrl(address.trimEnd('/') + "/api/v1/")
        .client(client)
        .addConverterFactory(codec.asConverterFactory("application/json".toMediaType()))
        .build()
        .create(Books::class.java)
}

suspend fun Books.progress(id: String): Position? =
    rawProgress(id).use { codec.decodeFromString<Position?>(it.string()) }

@Serializable data class Failure(val code: String, val detail: String, val request_id: String)

fun retrofit2.HttpException.explanation(): String {
    val body = response()?.errorBody()?.string()
    val failure = body?.let { runCatching { codec.decodeFromString<Failure>(it) }.getOrNull() }
    return failure?.detail ?: if (code() == 401) "请检查阅读令牌" else "请求失败（${code()}）"
}
