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
    private const val BASE_URL = "https://leafy-ai-713080689378.asia-southeast1.run.app/"   // Cloud Run (leafy-ai)

    // Tạo logging cho debug API
    private val logging = HttpLoggingInterceptor().apply {
        level = if (BuildConfig.DEBUG) HttpLoggingInterceptor.Level.BASIC else HttpLoggingInterceptor.Level.NONE
        redactHeader("Authorization")
    }

    private val okHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)    // thời gian kết nối (sai địa chỉ / bị chặn → báo lỗi sau 10 s thay vì 60 s)
        .writeTimeout(120, TimeUnit.SECONDS)     // thời gian upload file
        .readTimeout(180, TimeUnit.SECONDS)      // chờ server trả về kết quả (Cloud Run khởi động lại sau khi nghỉ mất ~30–60 s)
        .retryOnConnectionFailure(true)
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
