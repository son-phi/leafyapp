package com.example.leafyapp.api

import com.example.leafyapp.BuildConfig
import com.google.firebase.auth.FirebaseAuth
import com.google.android.gms.tasks.Tasks
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object ApiClient {

    // IP Wi-Fi của máy chạy server (xem dòng "App mobile ... [Wi-Fi]" khi chạy `python main.py`).
    // Emulator Android: "http://10.0.2.2:8000/"
    private val BASE_URL = BuildConfig.AI_BASE_URL

    // Tạo logging cho debug API
    private val logging = HttpLoggingInterceptor().apply {
        level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
        redactHeader("Authorization")
    }

    // Tăng timeout + Thêm header ngrok-skip-browser-warning để tránh trang cảnh báo của Ngrok
    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)    // thời gian kết nối (sai IP / bị chặn → báo lỗi sau 10 s thay vì 60 s)
        .writeTimeout(120, TimeUnit.SECONDS)     // thời gian upload file
        .readTimeout(120, TimeUnit.SECONDS)      // chờ server trả về kết quả
        .retryOnConnectionFailure(true)
        .addInterceptor { chain ->
            val builder = chain.request().newBuilder()
            if (BuildConfig.USE_DEV_BACKEND) {
                val auth = FirebaseAuth.getInstance()
                if (auth.app.options.projectId != "admin-leafyapp") throw java.io.IOException("Sai Firebase project dev")
                val user = auth.currentUser ?: throw java.io.IOException("Vui lòng đăng nhập")
                val token = Tasks.await(user.getIdToken(false), 15, TimeUnit.SECONDS).token
                    ?: throw java.io.IOException("Không lấy được phiên đăng nhập")
                builder.header("Authorization", "Bearer $token")
            }
            val request = builder
                .header("ngrok-skip-browser-warning", "true")
                .build()
            chain.proceed(request)
        }
        .addInterceptor(logging)
        .build()

    val instance: ApiService by lazy {
        Retrofit.Builder()
            .baseUrl(BASE_URL)
            .client(okHttpClient)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(ApiService::class.java)
    }
}
