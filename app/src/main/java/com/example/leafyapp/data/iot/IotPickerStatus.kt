package com.example.leafyapp.data.iot

/** Display only: never use these summaries to authorize a pump command. */
object IotPickerStatus {
    data class Summary(val title: String, val description: String, val attention: Boolean = false)
    fun describe(hardware: String, fresh: Boolean, pump: Boolean?, fault: Boolean,
                 linked: Boolean, synced: Boolean, enabled: Boolean, phase: String): Summary = when {
        hardware == "DISABLED" -> Summary("Chưa lắp phần cứng", "Đầu tưới đang vô hiệu hóa, chưa thể tưới.")
        !fresh -> Summary("Mất kết nối", "Kiểm tra nguồn và Wi-Fi. Chưa xác nhận trạng thái bơm.", true)
        fault -> Summary("Cần kiểm tra", "Thiết bị báo lỗi. Mở chi tiết để kiểm tra.", true)
        pump == true -> Summary("Đang tưới", "Mở chi tiết để theo dõi hoặc dừng bơm.")
        !linked -> Summary("Chưa chọn cây", "Mở chi tiết và chọn cây chuẩn để thiết lập tưới.")
        !synced -> Summary("Đang đồng bộ", "Đang chờ thiết bị xác nhận thiết lập.")
        !enabled -> Summary("Đã khóa tưới", "Mở thiết lập khi bạn muốn cho phép tưới.")
        pump == null -> Summary("Chờ trạng thái", "Chưa xác định trạng thái bơm.", true)
        phase == "COOLDOWN" -> Summary("Đang nghỉ", "Chờ đất thấm nước trước lần tưới tiếp theo.")
        else -> Summary("Đã kết nối", "Mở chi tiết để xem chế độ và điều khiển tưới.")
    }
}
