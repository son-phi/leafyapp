package com.example.leafyapp.data.iot

/** Pure policy shared by UI and tests. Backend and firmware remain authoritative. */
object IotPolicy {
    fun statusText(online: Boolean, ageMs: Long, pumpOn: Boolean?, fault: Boolean,
                   linked: Boolean, synced: Boolean, pending: Boolean, enabled: Boolean,
                   mode: String, phase: String): String = when {
        !online || ageMs !in 0..45000 -> "Chưa có dữ liệu mới. Kiểm tra nguồn và Wi-Fi; chưa xác nhận bơm đã dừng."
        fault -> "Thiết bị báo lỗi. Dừng tưới và kiểm tra thiết bị trước khi tiếp tục."
        pumpOn == true -> "Đang tưới. Có thể bấm Dừng và khóa tưới."
        !linked -> "Chưa chọn cây chuẩn. Mở Tùy chọn để gắn cây."
        pending -> "Đang chờ xác nhận yêu cầu. Không gửi lại lệnh tưới."
        !synced -> "Đang đồng bộ thiết lập. Chờ thiết bị xác nhận."
        !enabled -> "Đầu tưới đang khóa. Chọn Thiết lập tưới để cho phép hoạt động."
        pumpOn == null -> "Chưa xác định trạng thái bơm. Chờ dữ liệu mới trước khi tưới."
        phase == "COOLDOWN" -> "Đang chờ đất thấm nước. Chờ đầu tưới sẵn sàng."
        mode == "AUTO" -> "Chế độ tự động: tưới khi đất đạt ngưỡng. Chuyển sang thủ công để Tưới ngay."
        phase != "IDLE" -> "Đầu tưới chưa sẵn sàng. Kiểm tra trạng thái trong Tùy chọn."
        else -> "Sẵn sàng tưới. Chọn Tưới ngay và thời lượng phù hợp."
    }

    fun canStart(online: Boolean, ageMs: Long, enabled: Boolean, mode: String,
                 desired: Int, applied: Int, phase: String, pumpOn: Boolean?,
                 linked: Boolean, pending: Boolean): Boolean =
        online && ageMs in 0..45000 && enabled && mode == "MANUAL" && desired > 0 &&
            desired == applied && phase == "IDLE" && pumpOn == false && linked && !pending

    fun validThresholds(values: List<Double>): Boolean = values.size == 4 &&
        values.all { it.isFinite() && it in 0.0..100.0 } && values.zipWithNext().all { it.first < it.second }

    fun validTiming(v: List<Int>): Boolean = v.size == 7 &&
        v[0] in 1..15 && v[1] in 10..3600 && v[2] in 1..15 && v[3] in 1..60 &&
        v[4] in 60..86400 && v[5] in 1..60 && v[6] in 1..15 &&
        v[0] <= v[2] && v[0] <= v[3] && v[3] <= v[5] && v[6] <= v[2]
}
