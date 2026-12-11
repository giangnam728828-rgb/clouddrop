package app.clouddrop.android.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class ApiException(
    val code: String,
    override val message: String,
    val status: Int,
    val raw: String = "",
) : Exception(message)

data class Health(
    val ok: Boolean,
    val db: String,
    val r2: String,
    val version: String,
    val localMode: Boolean,
)

data class Stats(
    val usedBytes: Long,
    val limitBytes: Long,
    val activeTasks: Int,
    val readyFiles: Int,
    val shareCount: Long,
    val r2ClassA: Long,
    val r2Alert: Boolean,
) {
    val percent: Float get() = if (limitBytes <= 0) 0f else (usedBytes.toFloat() / limitBytes).coerceIn(0f, 1f)
}

data class RemoteFile(
    val id: String,
    val name: String,
    val ext: String,
    val sizeBytes: Long,
    val status: String,
    val createdAt: Long,
    val expiresAt: Long?,
    val permanent: Boolean,
    val remainingMs: Long?,
    val collectionId: String?,
    val collectionRevoked: Boolean,
    val collectionStatus: String?,
)

data class FilePage(val items: List<RemoteFile>, val total: Int)

data class InitUpload(
    val sessionId: String,
    val fileId: String,
    val partSize: Long,
    val totalParts: Int,
    val partMode: String,
)

data class PartUrl(val partNumber: Int, val url: String)

data class PartInfo(val partNumber: Int, val etag: String, val size: Long)

data class SessionInfo(
    val status: String,
    val partSize: Long,
    val totalParts: Int,
    val uploadedParts: List<PartInfo>,
)

data class ShareInfo(
    val collectionId: String?,
    val token: String?,
    val url: String?,
    val revoked: Boolean = false,
)

data class CompleteResult(val fileId: String, val share: ShareInfo?)

data class LoginResult(val token: String, val expiresAt: Long)

private const val AUTH_REQUIRED_HEADER = "X-CloudDrop-Auth-Required"

class ApiClient(private val settings: AppSettings, private val secureStore: SecureStore) {

    @Volatile
    var baseUrl: String = settings.serverBaseUrl

    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            // Request construction may happen from Compose's main thread. Decrypt
            // the Android Keystore token only after OkHttp has moved onto its worker.
            val original = chain.request()
            val authRequired = original.header(AUTH_REQUIRED_HEADER) == "true"
            val builder = original.newBuilder().removeHeader(AUTH_REQUIRED_HEADER)
            if (authRequired) {
                val token = secureStore.loadToken()
                if (!token.isNullOrBlank()) builder.header("Authorization", "Bearer $token")
            }
            chain.proceed(builder.build())
        }
        .build()

    /** 分片直传用：单次要传 64MiB，给足超时 */
    private val transferClient: OkHttpClient = client.newBuilder()
        .readTimeout(15, TimeUnit.MINUTES)
        .writeTimeout(15, TimeUnit.MINUTES)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    fun refreshBaseUrl() {
        baseUrl = settings.serverBaseUrl
    }

    private fun urlOf(path: String): String = baseUrl.trimEnd('/') + path

    private fun buildRequest(
        method: String,
        path: String,
        body: JSONObject? = null,
        auth: Boolean = true,
        absoluteUrl: String? = null,
    ): Request {
        val builder = Request.Builder().url(absoluteUrl ?: urlOf(path))
        if (auth) builder.header(AUTH_REQUIRED_HEADER, "true")
        builder.header("Accept", "application/json")
        val json = body?.toString()
        val requestBody: RequestBody? = when {
            json != null -> json.toRequestBody(JSON)
            method == "POST" || method == "PUT" || method == "PATCH" -> "{}".toRequestBody(JSON)
            else -> null
        }
        builder.method(method, requestBody)
        return builder.build()
    }

    private suspend fun execute(request: Request, useTransferClient: Boolean = false): String =
        withContext(Dispatchers.IO) {
            val c = if (useTransferClient) transferClient else client
            c.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) throw parseError(response.code, text)
                text
            }
        }

    private fun parseError(status: Int, text: String): ApiException {
        return try {
            val obj = JSONObject(text)
            val err = obj.optJSONObject("error")
            ApiException(
                code = err?.optString("code")?.takeIf { it.isNotBlank() } ?: "HTTP_$status",
                message = err?.optString("message")?.takeIf { it.isNotBlank() } ?: "请求失败（HTTP $status）",
                status = status,
                raw = text,
            )
        } catch (t: Throwable) {
            ApiException("HTTP_$status", "请求失败（HTTP $status）", status, text)
        }
    }

    // ---------------- 基础 ----------------

    suspend fun health(): Health {
        val text = execute(buildRequest("GET", "/api/health", auth = false))
        val o = JSONObject(text)
        return Health(
            ok = o.optBoolean("ok"),
            db = o.optString("db", "unknown"),
            r2 = o.optString("r2", "unknown"),
            version = o.optString("version", "?"),
            localMode = o.optBoolean("localMode"),
        )
    }

    suspend fun login(password: String): LoginResult {
        val body = JSONObject().put("password", password)
        val text = execute(buildRequest("POST", "/api/admin/login", body, auth = false))
        val o = JSONObject(text)
        val result = LoginResult(o.optString("token"), o.optLong("expiresAt"))
        withContext(Dispatchers.IO) { secureStore.saveToken(result.token) }
        return result
    }

    suspend fun logout() {
        try {
            execute(buildRequest("POST", "/api/admin/logout"))
        } catch (_: Exception) {
            // 本地必须清干净，即使服务端不可达
        } finally {
            secureStore.clear()
        }
    }

    suspend fun me(): Boolean {
        val text = execute(buildRequest("GET", "/api/admin/me"))
        return JSONObject(text).optBoolean("admin")
    }

    suspend fun stats(): Stats {
        val text = execute(buildRequest("GET", "/api/admin/stats"))
        val o = JSONObject(text)
        val storage = o.optJSONObject("storage") ?: JSONObject()
        val tasks = o.optJSONObject("tasks") ?: JSONObject()
        val shares = o.optJSONObject("shares") ?: JSONObject()
        val r2 = o.optJSONObject("r2") ?: JSONObject()
        return Stats(
            usedBytes = storage.optLong("usedBytes"),
            limitBytes = storage.optLong("limitBytes"),
            activeTasks = tasks.optInt("active"),
            readyFiles = storage.optInt("filesReady"),
            shareCount = shares.optLong("total"),
            r2ClassA = r2.optLong("classA"),
            r2Alert = r2.optBoolean("alert"),
        )
    }

    // ---------------- 文件 ----------------

    suspend fun files(query: String = "", ext: String = "", sort: String = "created_at", order: String = "desc", limit: Int = 50, offset: Int = 0): FilePage {
        val sb = StringBuilder("/api/admin/files?limit=$limit&offset=$offset&sort=$sort&order=$order")
        if (query.isNotBlank()) sb.append("&q=").append(java.net.URLEncoder.encode(query, "UTF-8"))
        if (ext.isNotBlank()) sb.append("&ext=").append(java.net.URLEncoder.encode(ext, "UTF-8"))
        val text = execute(buildRequest("GET", sb.toString()))
        // Parsing a large file response can be noticeable on mid-range phones.
        // Keep JSON decoding and RemoteFile mapping off the Compose/UI thread.
        return withContext(Dispatchers.Default) {
            val o = JSONObject(text)
            val array = o.optJSONArray("items") ?: JSONArray()
            val items = ArrayList<RemoteFile>(array.length())
            for (i in 0 until array.length()) items.add(parseFile(array.getJSONObject(i)))
            FilePage(items, o.optInt("total"))
        }
    }

    suspend fun deleteFile(id: String) {
        execute(buildRequest("DELETE", "/api/admin/files/$id"))
    }

    suspend fun setExpiry(id: String, expiresAt: Long?) {
        val body = JSONObject()
        if (expiresAt == null) body.put("expiresAt", JSONObject.NULL) else body.put("expiresAt", expiresAt)
        execute(buildRequest("PATCH", "/api/admin/files/$id/expiry", body))
    }

    fun fileDownloadUrl(id: String): String = urlOf("/api/admin/files/$id/download")

    private fun parseFile(o: JSONObject): RemoteFile = RemoteFile(
        id = o.optString("id"),
        name = o.optString("name"),
        ext = o.optString("ext"),
        sizeBytes = o.optLong("sizeBytes"),
        status = o.optString("status"),
        createdAt = o.optLong("createdAt"),
        expiresAt = if (o.isNull("expiresAt")) null else o.optLong("expiresAt"),
        permanent = o.optBoolean("permanent"),
        remainingMs = if (o.isNull("remainingMs")) null else o.optLong("remainingMs"),
        collectionId = if (o.isNull("collectionId")) null else o.optString("collectionId"),
        collectionRevoked = o.optBoolean("collectionRevoked"),
        collectionStatus = if (o.isNull("collectionStatus")) null else o.optString("collectionStatus"),
    )

    // ---------------- 上传 ----------------

    suspend fun initUpload(
        fileName: String,
        mimeType: String,
        sizeBytes: Long,
        expiresAt: Long?,
        collectionId: String?,
    ): InitUpload {
        val body = JSONObject()
            .put("fileName", fileName)
            .put("mimeType", mimeType)
            .put("sizeBytes", sizeBytes)
        if (expiresAt == null) body.put("expiresAt", JSONObject.NULL) else body.put("expiresAt", expiresAt)
        if (collectionId != null) body.put("collectionId", collectionId)
        val text = execute(buildRequest("POST", "/api/admin/uploads/init", body))
        val o = JSONObject(text)
        return InitUpload(
            sessionId = o.optString("sessionId"),
            fileId = o.optString("fileId"),
            partSize = o.optLong("partSize"),
            totalParts = o.optInt("totalParts"),
            partMode = o.optString("partMode", "r2"),
        )
    }

    suspend fun session(sessionId: String): SessionInfo {
        val text = execute(buildRequest("GET", "/api/admin/uploads/$sessionId"))
        val o = JSONObject(text)
        val s = o.optJSONObject("session") ?: JSONObject()
        val array = o.optJSONArray("uploadedParts") ?: JSONArray()
        val parts = ArrayList<PartInfo>(array.length())
        for (i in 0 until array.length()) {
            val p = array.getJSONObject(i)
            parts.add(PartInfo(p.optInt("partNumber"), p.optString("etag"), p.optLong("size")))
        }
        return SessionInfo(
            status = s.optString("status"),
            partSize = s.optLong("partSize"),
            totalParts = s.optInt("totalParts"),
            uploadedParts = parts,
        )
    }

    suspend fun presign(sessionId: String, partNumbers: List<Int>): List<PartUrl> {
        val arr = JSONArray()
        partNumbers.forEach { arr.put(it) }
        val text = execute(buildRequest("POST", "/api/admin/uploads/$sessionId/parts/presign", JSONObject().put("partNumbers", arr)))
        val o = JSONObject(text)
        val parts = o.optJSONArray("parts") ?: JSONArray()
        val out = ArrayList<PartUrl>(parts.length())
        for (i in 0 until parts.length()) {
            val p = parts.getJSONObject(i)
            out.add(PartUrl(p.optInt("partNumber"), p.optString("url")))
        }
        return out
    }

    suspend fun reportParts(sessionId: String, parts: List<PartInfo>) {
        val arr = JSONArray()
        for (p in parts) arr.put(JSONObject().put("partNumber", p.partNumber).put("etag", p.etag))
        execute(buildRequest("POST", "/api/admin/uploads/$sessionId/parts", JSONObject().put("parts", arr)))
    }

    suspend fun complete(sessionId: String, parts: List<PartInfo>, checksum: String?): CompleteResult {
        val arr = JSONArray()
        for (p in parts) {
            arr.put(JSONObject().put("partNumber", p.partNumber).put("etag", p.etag).put("size", p.size))
        }
        val body = JSONObject().put("parts", arr)
        if (checksum != null) body.put("checksum", checksum)
        val text = execute(buildRequest("POST", "/api/admin/uploads/$sessionId/complete", body))
        val o = JSONObject(text)
        val file = o.optJSONObject("file")
        val shareObj = o.optJSONObject("share")
        val share = shareObj?.let {
            ShareInfo(
                collectionId = if (it.isNull("collectionId")) null else it.optString("collectionId"),
                token = if (it.isNull("token")) null else it.optString("token"),
                url = if (it.isNull("url")) null else it.optString("url"),
                revoked = it.optBoolean("revoked"),
            )
        }
        return CompleteResult(file?.optString("id") ?: "", share)
    }

    suspend fun abort(sessionId: String) {
        execute(buildRequest("POST", "/api/admin/uploads/$sessionId/abort"))
    }

    /** 直传一个分片：URL 由 Worker 预签名，字节直接进 B2/本地存储。S3 ETag 在响应头中。 */
    suspend fun uploadPart(url: String, body: RequestBody): String = withContext(Dispatchers.IO) {
        val request = Request.Builder().url(url).put(body).build()
        transferClient.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw parseError(response.code, text)

            val headerEtag = response.header("ETag")
                ?.trim()
                ?.removeSurrounding("\"")
                ?.takeIf { it.isNotBlank() }
            headerEtag ?: runCatching {
                JSONObject(text).optString("etag").takeIf { it.isNotBlank() }
            }.getOrNull() ?: throw IllegalStateException("UPLOAD_ETAG_MISSING")
        }
    }

    // ---------------- 分享 ----------------

    suspend fun shares(): List<JSONObject> {
        val text = execute(buildRequest("GET", "/api/admin/shares"))
        val arr = JSONObject(text).optJSONArray("items") ?: JSONArray()
        val out = ArrayList<JSONObject>(arr.length())
        for (i in 0 until arr.length()) out.add(arr.getJSONObject(i))
        return out
    }

    suspend fun createShare(title: String?, fileIds: List<String>, expiresAt: Long?): ShareInfo {
        val body = JSONObject()
        if (title != null) body.put("title", title)
        if (fileIds.isNotEmpty()) {
            val arr = JSONArray()
            fileIds.forEach { arr.put(it) }
            body.put("fileIds", arr)
        }
        if (expiresAt == null) body.put("expiresAt", JSONObject.NULL) else body.put("expiresAt", expiresAt)
        val text = execute(buildRequest("POST", "/api/admin/shares", body))
        val o = JSONObject(text).optJSONObject("share") ?: JSONObject()
        return ShareInfo(
            collectionId = if (o.isNull("id")) null else o.optString("id"),
            token = if (o.isNull("token")) null else o.optString("token"),
            url = if (o.isNull("url")) null else o.optString("url"),
        )
    }

    suspend fun restoreFileShare(fileId: String): ShareInfo {
        val safeId = java.net.URLEncoder.encode(fileId, "UTF-8")
        val text = execute(buildRequest("POST", "/api/admin/files/$safeId/share/restore"))
        val o = JSONObject(text).optJSONObject("share") ?: JSONObject()
        return ShareInfo(
            collectionId = o.optString("id").takeIf { it.isNotBlank() },
            token = o.optString("token").takeIf { it.isNotBlank() },
            url = o.optString("url").takeIf { it.isNotBlank() },
        )
    }

    suspend fun revokeShare(collectionId: String) {
        execute(buildRequest("DELETE", "/api/admin/shares/$collectionId"))
    }

    fun isNetworkError(e: Throwable): Boolean = e is IOException

    companion object {
        private val JSON = "application/json; charset=utf-8".toMediaType()
    }
}
