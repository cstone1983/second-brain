package io.github.cstone1983.homebrain

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/** An answer from the API that wasn't a success: [code] is the HTTP status. */
class ApiException(val code: Int, message: String) : IOException(message)

/** Talks to the Home Brain API. [baseUrl] is read on every call so a changed setting applies at
 *  once; [token] gives a fresh access token (or throws [SignInRequired]). */
class Api(private val baseUrl: () -> String, private val token: suspend (force: Boolean) -> String) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .build()
    private val json = "application/json".toMediaType()

    private fun url(path: String, query: Map<String, String> = emptyMap()): okhttp3.HttpUrl {
        val base = (baseUrl() + path).toHttpUrlOrNull() ?: throw IOException("The server address in Settings isn't a web address")
        val b = base.newBuilder()
        for ((k, v) in query) if (v.isNotEmpty()) b.addQueryParameter(k, v)
        return b.build()
    }

    suspend fun get(path: String, query: Map<String, String> = emptyMap()): JSONObject =
        call(Request.Builder().url(url(path, query)).get())

    suspend fun post(path: String, body: JSONObject = JSONObject()): JSONObject =
        call(Request.Builder().url(url(path)).post(body.toString().toRequestBody(json)))

    suspend fun patch(path: String, body: JSONObject): JSONObject =
        call(Request.Builder().url(url(path)).patch(body.toString().toRequestBody(json)))

    /** Multipart upload to /attachments/upload. */
    suspend fun upload(file: File, mime: String, fields: Map<String, String>): JSONObject {
        val b = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("file", file.name, file.asRequestBody(mime.toMediaType()))
        for ((k, v) in fields) if (v.isNotEmpty()) b.addFormDataPart(k, v)
        return call(Request.Builder().url(url("/attachments/upload")).post(b.build()))
    }

    suspend fun bytes(path: String): ByteArray = withContext(Dispatchers.IO) {
        for (attempt in 0..1) {
            val req = Request.Builder().url(url(path)).header("Authorization", "Bearer " + token(attempt > 0)).build()
            val out = http.newCall(req).execute().use { r ->
                if (r.code == 401) null
                else if (!r.isSuccessful) throw ApiException(r.code, "HTTP ${r.code}")
                else r.body?.bytes() ?: ByteArray(0)
            }
            if (out != null) return@withContext out
        }
        throw SignInRequired("Please sign in again")
    }

    /** /health needs no sign-in; used by Settings to check the address. */
    suspend fun health(): JSONObject = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url("/health")).build()).execute().use { r ->
            val text = r.body?.string() ?: ""
            // 503 still carries the health report (what is missing), so read it either way.
            try {
                JSONObject(text)
            } catch (e: Exception) {
                throw ApiException(r.code, errorText(r.code, text))
            }
        }
    }

    /** Sends the request; on a 401 it renews the sign-in once and tries again before giving up. */
    private suspend fun call(builder: Request.Builder): JSONObject = withContext(Dispatchers.IO) {
        for (attempt in 0..1) {
            val req = builder.header("Authorization", "Bearer " + token(attempt > 0)).header("Accept", "application/json").build()
            val result = http.newCall(req).execute().use { r ->
                val text = r.body?.string() ?: ""
                if (r.code == 401) null
                else if (!r.isSuccessful) throw ApiException(r.code, errorText(r.code, text))
                else if (text.isBlank()) JSONObject() else JSONObject(text)
            }
            if (result != null) return@withContext result
        }
        throw SignInRequired("Please sign in again")
    }

    companion object {
        /** The API answers errors as {"error": "..."} (409s add "detail"; 500s add a traceback,
         *  which stays out of the UI and in the server log). */
        fun errorText(code: Int, body: String): String {
            val detail = try {
                val o = JSONObject(body)
                val e = o.opt("error")
                when (e) {
                    is String -> e
                    null -> o.s("detail")
                    else -> e.toString()
                }
            } catch (e: Exception) {
                ""
            }
            return when {
                code >= 500 -> "The server hit an error, and its log has the details"
                detail.isNotEmpty() -> detail
                code == 403 -> "Your account isn't allowed to do that"
                code == 404 -> "Not found (it may have been deleted)"
                else -> "HTTP $code"
            }
        }
    }
}
