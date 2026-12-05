package com.example.leafyapp

/** Cấu hình tính năng phụ thuộc hạ tầng Firebase. */
object AppConfig {
    /**
     * Firebase Cloud Storage chỉ bật được khi project ở gói Blaze.
     * - false: không tải ảnh cây lên, `imageUrl` = null; ảnh được giữ trên máy (thư mục plant_covers)
     *   để vẫn hiển thị trong vườn.
     * - true: tải ảnh lên users/{uid}/plants/{plantId}/cover.jpg (cần deploy storage.rules).
     */
    const val STORAGE_ENABLED = false

    /**
     * Server trợ lý LLM (backend-leafy/chat_server.py) triển khai trên Cloud Run.
     * Chạy thử trên máy: "http://10.0.2.2:8001/" (emulator) hoặc "http://<IPv4 máy tính>:8001/".
     */
    const val ASSISTANT_BASE_URL = "https://leafy-chat-713080689378.asia-southeast1.run.app/"   // Cloud Run (leafy-chat)
}
