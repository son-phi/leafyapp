package com.example.leafyapp.api

import com.example.leafyapp.AppConfig
import com.google.gson.annotations.SerializedName
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import java.util.concurrent.TimeUnit

/** Một lượt hội thoại gửi lại cho server (server không lưu lịch sử). */
data class ChatTurn(val role: String, val content: String)

data class ChatRequest(val message: String, val history: List<ChatTurn>)

/** Đề xuất hành động do trợ lý tạo; chỉ được ghi vào lịch khi người dùng xác nhận. */
data class CareProposal(
    @SerializedName("proposalId") val proposalId: String = "",
    @SerializedName("plant_id") val plantId: String = "",
    @SerializedName("plantName") val plantName: String? = null,
    @SerializedName("taskType") val taskType: String = "OTHER",
    @SerializedName("title") val title: String = "",
    @SerializedName("reason") val reason: String = "",
    @SerializedName("dueAtMs") val dueAtMs: Long = 0,
    @SerializedName("repeatIntervalDays") val repeatIntervalDays: Int? = null
)

data class ToolTrace(val tool: String = "", val ok: Boolean = true, val ms: Long = 0)

/** Gson không dùng giá trị mặc định của Kotlin, nên các trường có thể null. */
data class ChatResponse(
    val answer: String?,
    val proposals: List<CareProposal>?,
    @SerializedName("toolTrace") val toolTrace: List<ToolTrace>?,
    @SerializedName("latencyMs") val latencyMs: Long?
)

interface AssistantService {
    @POST("/chat")
    suspend fun chat(@Header("Authorization") bearer: String, @Body body: ChatRequest): ChatResponse

    @GET("/health")
    suspend fun health(): Map<String, Any>
}

object AssistantClient {
    private val okHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)   // agent có thể gọi nhiều tool trước khi trả lời
        .writeTimeout(30, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().header("ngrok-skip-browser-warning", "true").build())
        }
        .build()

    val service: AssistantService by lazy {
        Retrofit.Builder()
            .baseUrl(AppConfig.ASSISTANT_BASE_URL)
            .client(okHttp)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(AssistantService::class.java)
    }
}
