package com.example.leafyapp.data.iot

/**
 * Pure rules for the BLE Wi-Fi setup screen. Firmware limits: SSID 1..32 bytes,
 * password empty (open network) or 8..63 bytes (WPA passphrase), PoP >= 8 chars.
 */
object WifiSetupRules {
    const val DEVICE_PREFIX = "Leafy-"

    data class Network(val ssid: String, val rssi: Int, val open: Boolean)

    fun popError(pop: String): String? = when {
        pop.isBlank() -> "Nhập mã PoP in trên tem thiết bị."
        pop.trim().length < 8 -> "Mã PoP có ít nhất 8 ký tự."
        else -> null
    }

    fun ssidError(ssid: String): String? {
        val bytes = ssid.toByteArray(Charsets.UTF_8).size
        return when {
            ssid.isBlank() -> "Nhập tên mạng Wi-Fi."
            bytes > 32 -> "Tên mạng quá dài (tối đa 32 byte)."
            else -> null
        }
    }

    fun passwordError(password: String, open: Boolean): String? {
        if (open) return null
        val bytes = password.toByteArray(Charsets.UTF_8).size
        return when {
            bytes == 0 -> "Nhập mật khẩu Wi-Fi."
            bytes < 8 -> "Mật khẩu Wi-Fi có ít nhất 8 ký tự."
            bytes > 63 -> "Mật khẩu quá dài (tối đa 63 ký tự)."
            else -> null
        }
    }

    /** One entry per SSID with its strongest signal, hidden SSIDs dropped, strongest first. */
    fun networks(raw: List<Network>): List<Network> = raw
        .filter { it.ssid.isNotBlank() }
        .groupBy { it.ssid }
        .map { (_, same) -> same.maxByOrNull { it.rssi }!! }
        .sortedByDescending { it.rssi }

    fun signalLabel(rssi: Int) = when {
        rssi >= -60 -> "Sóng mạnh"
        rssi >= -75 -> "Sóng trung bình"
        else -> "Sóng yếu"
    }

    enum class Failure { AUTH, NOT_FOUND, SESSION, CONNECTION, UNKNOWN }

    fun failureMessage(failure: Failure) = when (failure) {
        Failure.AUTH -> "Sai mật khẩu Wi-Fi. Kiểm tra lại rồi thử lần nữa."
        Failure.NOT_FOUND -> "Thiết bị không thấy mạng này. ESP32 chỉ dùng Wi-Fi 2,4 GHz; đưa thiết bị lại gần bộ phát."
        Failure.SESSION -> "Không tạo được kết nối bảo mật. Mã PoP có thể sai; kiểm tra tem thiết bị."
        Failure.CONNECTION -> "Mất kết nối Bluetooth với thiết bị. Giữ nút BOOT 4 giây để vào lại chế độ cài đặt."
        Failure.UNKNOWN -> "Cài Wi-Fi chưa thành công. Thử lại hoặc giữ nút BOOT để vào lại chế độ cài đặt."
    }
}
