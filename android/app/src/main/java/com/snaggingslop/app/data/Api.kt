package com.snaggingslop.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** The server answered, but with an error status. (Network failures are IOExceptions.) */
class ApiException(val code: Int, message: String) : Exception(message) {
    /** Retrying later might work (server trouble, login needed) vs. the request itself is bad. */
    val retryable: Boolean get() = code >= 500 || code == 401 || code == 408 || code == 429
}

class Api(private val prefs: Prefs) {
    val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    /** Shared with the image loader so photos get the same login. */
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request()
            val cfg = prefs.server.value
            val auth = cfg?.authHeader()
            if (auth != null && req.url.toString().startsWith(cfg.url)) {
                chain.proceed(req.newBuilder().header("Authorization", auth).build())
            } else {
                chain.proceed(req)
            }
        }
        .build()

    private fun base(): String = prefs.server.value?.url ?: throw IOException("No server configured")

    fun absolute(path: String): String = base() + path

    private suspend fun call(request: Request): String = withContext(Dispatchers.IO) {
        client.newCall(request).execute().use { res -> bodyOrThrow(res) }
    }

    private fun bodyOrThrow(res: Response): String {
        val body = res.body?.string() ?: ""
        if (!res.isSuccessful) {
            val msg = runCatching { json.decodeFromString(ErrorDto.serializer(), body).error }.getOrNull()
                ?.takeIf { it.isNotBlank() }
                ?: if (res.code == 401) "Wrong username or password" else "Server error ${res.code}"
            throw ApiException(res.code, msg)
        }
        return body
    }

    private val jsonType = "application/json".toMediaType()
    private fun JsonObject.body(): RequestBody = toString().toRequestBody(jsonType)

    private suspend fun get(path: String) = call(Request.Builder().url(absolute(path)).build())
    private suspend fun send(method: String, path: String, body: JsonObject?) =
        call(Request.Builder().url(absolute(path)).method(method, body?.body()).build())

    suspend fun health(url: String, username: String?, password: String?): Unit = withContext(Dispatchers.IO) {
        val ok = client.newCall(Request.Builder().url("$url/api/health").build()).execute().use { res ->
            res.isSuccessful && (res.body?.string() ?: "").contains("\"ok\"")
        }
        if (!ok) throw ApiException(0, "Something answered at $url, but it isn't the Snagging app")
        val cfg = ServerConfig(url, username, password)
        val req = Request.Builder().url("$url/api/meta").apply { cfg.authHeader()?.let { header("Authorization", it) } }.build()
        client.newCall(req).execute().use { res ->
            if (res.code == 401) {
                throw ApiException(401, if (username.isNullOrEmpty()) "This server needs a username and password" else "Wrong username or password")
            }
        }
    }

    suspend fun sync(): SyncDto = json.decodeFromString(SyncDto.serializer(), get("/api/sync"))

    suspend fun createSnag(body: JsonObject): SnagDto =
        json.decodeFromString(SnagDto.serializer(), send("POST", "/api/snags", body))

    suspend fun patchSnag(id: Int, body: JsonObject): SnagDto =
        json.decodeFromString(SnagDto.serializer(), send("PATCH", "/api/snags/$id", body))

    suspend fun deleteSnag(id: Int) {
        send("DELETE", "/api/snags/$id", null)
    }

    suspend fun uploadPhoto(snagId: Int, photoId: String, kind: String, createdAt: String, file: File): SnagDto {
        val body = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("id", photoId)
            .addFormDataPart("kind", kind)
            .addFormDataPart("created_at", createdAt)
            .addFormDataPart("photos", "$photoId.jpg", file.asRequestBody("image/jpeg".toMediaType()))
            .build()
        val res = call(Request.Builder().url(absolute("/api/snags/$snagId/photos")).post(body).build())
        return json.decodeFromString(SnagDto.serializer(), res)
    }

    suspend fun patchPhoto(id: String, kind: String) {
        send("PATCH", "/api/photos/$id", buildJsonObject { put("kind", kind) })
    }

    suspend fun deletePhoto(id: String) {
        send("DELETE", "/api/photos/$id", null)
    }

    suspend fun addRoom(name: String, floor: String) {
        send("POST", "/api/rooms", buildJsonObject { put("name", name); put("floor", floor) })
    }

    suspend fun patchRoom(id: Int, body: JsonObject) {
        send("PATCH", "/api/rooms/$id", body)
    }

    suspend fun deleteRoom(id: Int) {
        send("DELETE", "/api/rooms/$id", null)
    }

    suspend fun saveSettings(values: Map<String, String>) {
        send("PUT", "/api/settings", buildJsonObject { values.forEach { (k, v) -> put(k, v) } })
    }

    /** Downloads an export (PDF/CSV) into [dir], returning the file. */
    suspend fun download(pathAndQuery: String, dir: File): File = withContext(Dispatchers.IO) {
        client.newCall(Request.Builder().url(absolute(pathAndQuery)).build()).execute().use { res ->
            if (!res.isSuccessful) bodyOrThrow(res)
            val disposition = res.header("Content-Disposition") ?: ""
            val name = Regex("filename=\"?([^\";]+)\"?").find(disposition)?.groupValues?.get(1)
                ?.replace(Regex("[^A-Za-z0-9._-]"), "_")
                ?: "snags-export"
            dir.mkdirs()
            dir.listFiles()?.forEach { it.delete() }
            val file = File(dir, name)
            res.body!!.byteStream().use { input -> file.outputStream().use { input.copyTo(it) } }
            file
        }
    }
}
