package com.example.leafyapp.data.iot

import android.content.Context
import com.example.leafyapp.R
import com.example.leafyapp.BuildConfig
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class IotError(val code: String, val status: Int = 0) : Exception(code)

class IotApi(context: Context) {
    private val base = context.getString(R.string.iot_backend_url).trimEnd('/') + "/api/iot/v1"
    private val client = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false).build()

    suspend fun request(path: String, method: String = "GET", body: JSONObject? = null,
                        key: String? = null): JSONObject {
        require(base.startsWith("https://"))
        if (BuildConfig.USE_DEV_BACKEND && base.contains("dev-not-configured.invalid")) throw IotError("DEV_NOT_CONFIGURED")
        if (BuildConfig.USE_DEV_BACKEND && FirebaseAuth.getInstance().app.options.projectId != "admin-leafyapp") throw IotError("WRONG_DEV_PROJECT", 403)
        val user = FirebaseAuth.getInstance().currentUser ?: throw IotError("UNAUTHENTICATED", 401)
        for (attempt in 0..1) {
            val resultToken = withTimeoutOrNull(15000) { user.getIdToken(attempt == 1).await() }
                ?: throw IotError("AUTH_TIMEOUT", 503)
            val token = resultToken.token ?: throw IotError("UNAUTHENTICATED", 401)
            if (FirebaseAuth.getInstance().currentUser?.uid != user.uid) throw IotError("UNAUTHENTICATED", 401)
            val result = withContext(Dispatchers.IO) {
                val builder = Request.Builder().url(base + path).header("Authorization", "Bearer $token")
                if (key != null) builder.header("Idempotency-Key", key)
                builder.method(method, if (method in listOf("POST", "PUT"))
                    (body ?: JSONObject()).toString().toRequestBody("application/json".toMediaType()) else null)
                client.newCall(builder.build()).execute().use { response ->
                    response.code to runCatching { JSONObject(response.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                }
            }
            if (result.first in 200..299) return result.second
            if (result.first == 401 && attempt == 0) continue
            throw IotError(result.second.optJSONObject("error")?.optString("code") ?: "HTTP_${result.first}", result.first)
        }
        throw IotError("UNAUTHENTICATED", 401)
    }
}
