package com.example.leafyapp.ui.iot

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanResult
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.addCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.example.leafyapp.R
import com.example.leafyapp.data.iot.WifiSetupRules
import com.example.leafyapp.data.iot.WifiSetupRules.Failure
import com.espressif.provisioning.DeviceConnectionEvent
import com.espressif.provisioning.ESPConstants
import com.espressif.provisioning.ESPDevice
import com.espressif.provisioning.ESPProvisionManager
import com.espressif.provisioning.WiFiAccessPoint
import com.espressif.provisioning.listeners.BleScanListener
import com.espressif.provisioning.listeners.ProvisionListener
import com.espressif.provisioning.listeners.WiFiScanListener
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import org.greenrobot.eventbus.EventBus
import org.greenrobot.eventbus.Subscribe
import org.greenrobot.eventbus.ThreadMode

/**
 * Sends home Wi-Fi credentials to a Leafy ESP32 over BLE (Espressif unified provisioning,
 * security 1 + PoP). Talks to the device only; nothing goes to the Leafy backend and the
 * password/PoP are never stored or logged. RESULT_OK means the device joined the network.
 */
@SuppressLint("MissingPermission") // Every BLE call runs only after hasBlePermissions().
class WifiSetupActivity : AppCompatActivity() {
    companion object {
        /** true: adding a device (success leads to the pairing code); false: changing Wi-Fi only. */
        const val EXTRA_NEW_DEVICE = "newDevice"
    }
    private val newDevice by lazy { intent.getBooleanExtra(EXTRA_NEW_DEVICE, true) }
    private enum class Step { INTRO, SCANNING, DEVICES, CONNECTING, NETWORKS, SENDING, DONE, FAILED }

    private lateinit var content: LinearLayout
    private val manager by lazy { ESPProvisionManager.getInstance(applicationContext) }
    private var espDevice: ESPDevice? = null
    private var step = Step.INTRO
    private val found = linkedMapOf<String, Pair<BluetoothDevice, String>>()
    private var networks = listOf<WifiSetupRules.Network>()
    private var failure: String? = null
    private var deviceName = ""
    private var ssid = ""
    private var sessionReady = false

    private val permissionRequest = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (hasBlePermissions()) ensureBluetoothThenScan()
        else fail("Cần quyền Bluetooth để tìm thiết bị. Cấp quyền trong Cài đặt ứng dụng rồi thử lại.")
    }
    private val enableBluetooth = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (bluetoothOn()) startScan() else fail("Bluetooth đang tắt. Bật Bluetooth để tìm thiết bị.")
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        supportActionBar?.hide()
        window.statusBarColor = color(R.color.leafy_primary)
        val root = column().apply { setPadding(dp(20), dp(16), dp(20), dp(24)); setBackgroundColor(color(R.color.leafy_background)) }
        val toolbar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        root.addView(toolbar)
        toolbar.addView(TextView(this).apply {
            text = "‹"; textSize = 32f; gravity = Gravity.CENTER; contentDescription = "Trở về"
            setTextColor(color(R.color.leafy_primary)); setOnClickListener { leave() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        toolbar.addView(TextView(this).apply {
            text = "Cài Wi-Fi cho thiết bị"; textSize = 22f; setTypeface(typeface, Typeface.BOLD)
            setTextColor(color(R.color.leafy_text))
        }, LinearLayout.LayoutParams(0, -2, 1f))
        content = column(); root.addView(content)
        setContentView(ScrollView(this).apply { isFillViewport = true; setBackgroundColor(color(R.color.leafy_background)); addView(root) })
        onBackPressedDispatcher.addCallback(this) { leave() }
        render()
    }

    override fun onStart() { super.onStart(); EventBus.getDefault().register(this) }
    override fun onStop() { EventBus.getDefault().unregister(this); super.onStop() }
    override fun onDestroy() {
        if (step == Step.SCANNING) runCatching { manager.stopBleScan() }
        runCatching { espDevice?.disconnectDevice() }
        super.onDestroy()
    }

    private fun leave() {
        if (step == Step.SENDING) {
            AlertDialog.Builder(this).setTitle("Đang gửi Wi-Fi")
                .setMessage("Thiết bị đang thử kết nối. Thoát lúc này có thể làm gián đoạn cài đặt.")
                .setPositiveButton("Ở lại", null).setNegativeButton("Thoát") { _, _ -> finish() }.show()
        } else finish()
    }

    // ---------- Rendering ----------
    private fun render() {
        content.removeAllViews()
        when (step) {
            Step.INTRO -> {
                val card = card()
                title(card, "Đưa thiết bị vào chế độ cài đặt")
                text(card, "1. Cắm điện cho thiết bị và chờ vài giây.")
                text(card, "2. Giữ nút BOOT trên bo mạch khoảng 4 giây, thả tay khi đèn xanh sáng.")
                text(card, "3. Đèn nháy là thiết bị sẵn sàng trong 5 phút.")
                hint(card, "Không bấm nút EN trong lúc giữ BOOT. Thiết bị chỉ dùng Wi-Fi 2,4 GHz.")
                action(content, "Tìm thiết bị", primary = true) { requestPermissionsThenScan() }
            }
            Step.SCANNING -> progress("Đang tìm thiết bị Leafy ở gần…")
            Step.DEVICES -> {
                if (found.isEmpty()) {
                    val card = card()
                    title(card, "Không tìm thấy thiết bị")
                    text(card, "Kiểm tra đèn trên bo mạch đang nháy và để điện thoại gần thiết bị. Nếu đèn không nháy, giữ BOOT 4 giây để vào lại chế độ cài đặt.")
                } else {
                    text(content, "Chọn thiết bị cần cài Wi-Fi:")
                    found.values.forEach { (device, uuid) ->
                        val name = device.name ?: WifiSetupRules.DEVICE_PREFIX
                        row(name, "Bluetooth · sẵn sàng cài đặt") { askPop(device, uuid, name) }
                    }
                }
                action(content, "Tìm lại") { requestPermissionsThenScan() }
            }
            Step.CONNECTING -> progress("Đang kết nối $deviceName…")
            Step.NETWORKS -> {
                text(content, "Chọn Wi-Fi cho $deviceName:")
                if (networks.isEmpty()) hint(content, "Thiết bị chưa thấy mạng nào. Bấm Quét lại, hoặc nhập tên mạng.")
                networks.forEach { n ->
                    row(n.ssid, WifiSetupRules.signalLabel(n.rssi) + if (n.open) " · Không mật khẩu" else "") { askPassword(n.ssid, n.open) }
                }
                action(content, "Nhập tên mạng khác") { askManualNetwork() }
                action(content, "Quét lại") { scanNetworks() }
            }
            Step.SENDING -> progress("Đang gửi Wi-Fi “$ssid” và chờ thiết bị kết nối…")
            Step.DONE -> {
                val card = card()
                title(card, "Thiết bị đã vào Wi-Fi")
                text(card, "$deviceName đã kết nối “$ssid” và tự khởi động lại. Đèn tắt là bình thường.")
                if (newDevice) hint(card, "Tiếp theo, nhập mã ghép nối được cấp cùng thiết bị để thêm vào vườn.")
                else hint(card, "Thiết bị sẽ tự kết nối lại máy chủ sau khi khởi động.")
                action(content, if (newDevice) "Tiếp tục" else "Xong", primary = true) { setResult(RESULT_OK); finish() }
            }
            Step.FAILED -> {
                val card = card()
                title(card, "Chưa cài được Wi-Fi")
                text(card, failure.orEmpty())
                if (espDevice != null) action(content, "Chọn lại Wi-Fi", primary = true) { step = Step.NETWORKS; render() }
                action(content, "Tìm lại thiết bị", primary = espDevice == null) {
                    runCatching { espDevice?.disconnectDevice() }; espDevice = null
                    requestPermissionsThenScan()
                }
            }
        }
    }

    private fun fail(message: String) { failure = message; step = Step.FAILED; render() }
    private fun fail(kind: Failure) = fail(WifiSetupRules.failureMessage(kind))
    private fun ui(block: () -> Unit) = runOnUiThread { if (!isFinishing && !isDestroyed) block() }

    // ---------- Permissions / Bluetooth ----------
    private fun blePermissions() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    private fun hasBlePermissions() = blePermissions().all {
        ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
    }

    private fun bluetoothOn() = getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    private fun requestPermissionsThenScan() {
        if (hasBlePermissions()) ensureBluetoothThenScan() else permissionRequest.launch(blePermissions())
    }

    private fun ensureBluetoothThenScan() {
        if (getSystemService(BluetoothManager::class.java)?.adapter == null) { fail("Điện thoại không hỗ trợ Bluetooth."); return }
        if (bluetoothOn()) startScan()
        else enableBluetooth.launch(Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE))
    }

    // ---------- Device discovery ----------
    private fun startScan() {
        found.clear(); step = Step.SCANNING; render()
        manager.searchBleEspDevices(WifiSetupRules.DEVICE_PREFIX, object : BleScanListener {
            override fun scanStartFailed() = ui { fail("Không bắt đầu tìm được. Bật Bluetooth (và Vị trí với Android 11 trở xuống) rồi thử lại.") }
            override fun onPeripheralFound(device: BluetoothDevice, scanResult: ScanResult) {
                val uuid = scanResult.scanRecord?.serviceUuids?.firstOrNull()?.toString() ?: return
                ui { found[device.address] = device to uuid }
            }
            override fun scanCompleted() = ui { if (step == Step.SCANNING) { step = Step.DEVICES; render() } }
            override fun onFailure(e: Exception) = ui { fail("Tìm thiết bị lỗi. Tắt rồi bật lại Bluetooth và thử lại.") }
        })
    }

    private fun askPop(device: BluetoothDevice, uuid: String, name: String) {
        val (box, input) = textField("Mã PoP trên tem thiết bị", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)
        val dialog = AlertDialog.Builder(this).setTitle("Xác nhận $name").setView(wrap(box))
            .setNegativeButton("Hủy", null).setPositiveButton("Kết nối", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val pop = input.text.toString().trim()
                WifiSetupRules.popError(pop)?.let { box.error = it; return@setOnClickListener }
                dialog.dismiss(); connect(device, uuid, name, pop)
            }
        }
        dialog.show()
    }

    private fun connect(device: BluetoothDevice, uuid: String, name: String, pop: String) {
        deviceName = name; sessionReady = false
        step = Step.CONNECTING; render()
        espDevice = manager.createESPDevice(ESPConstants.TransportType.TRANSPORT_BLE, ESPConstants.SecurityType.SECURITY_1).apply {
            proofOfPossession = pop
            connectBLEDevice(device, uuid)
        }
    }

    @Subscribe(threadMode = ThreadMode.MAIN)
    fun onConnectionEvent(event: DeviceConnectionEvent) {
        if (isFinishing || isDestroyed) return
        when (event.eventType) {
            ESPConstants.EVENT_DEVICE_CONNECTED -> if (step == Step.CONNECTING) scanNetworks()
            ESPConstants.EVENT_DEVICE_CONNECTION_FAILED -> if (step == Step.CONNECTING) {
                espDevice = null; fail("Không kết nối được $deviceName. Đưa điện thoại lại gần và thử lại.")
            }
            // After success the ESP32 restarts and drops BLE: expected, not an error.
            ESPConstants.EVENT_DEVICE_DISCONNECTED -> if (step != Step.DONE && step != Step.FAILED) {
                espDevice = null; fail(Failure.CONNECTION)
            }
        }
    }

    // ---------- Wi-Fi ----------
    private fun scanNetworks() {
        val device = espDevice ?: return
        step = Step.CONNECTING; render()
        device.scanNetworks(object : WiFiScanListener {
            override fun onWifiListReceived(list: ArrayList<WiFiAccessPoint>?) = ui {
                sessionReady = true
                networks = WifiSetupRules.networks(list.orEmpty().map {
                    WifiSetupRules.Network(it.wifiName.orEmpty(), it.rssi, it.security == ESPConstants.WIFI_OPEN.toInt())
                })
                step = Step.NETWORKS; render()
            }
            override fun onWiFiScanFailed(e: Exception?) = ui {
                // The first call also opens the secure session, so a wrong PoP fails here.
                if (!sessionReady) { runCatching { espDevice?.disconnectDevice() }; espDevice = null; fail(Failure.SESSION) }
                else { networks = emptyList(); step = Step.NETWORKS; render() }
            }
        })
    }

    private fun askManualNetwork() {
        val form = column().apply { setPadding(dp(24), dp(8), dp(24), 0) }
        val (ssidBox, ssidInput) = textField("Tên mạng Wi-Fi", InputType.TYPE_CLASS_TEXT)
        form.addView(ssidBox)
        val dialog = AlertDialog.Builder(this).setTitle("Nhập tên mạng").setView(form)
            .setNegativeButton("Hủy", null).setPositiveButton("Tiếp", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val name = ssidInput.text.toString()
                WifiSetupRules.ssidError(name)?.let { ssidBox.error = it; return@setOnClickListener }
                dialog.dismiss(); askPassword(name, open = false, allowEmpty = true)
            }
        }
        dialog.show()
    }

    private fun askPassword(network: String, open: Boolean, allowEmpty: Boolean = false) {
        if (open) { send(network, ""); return }
        val (box, input) = textField("Mật khẩu Wi-Fi", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
        box.endIconMode = TextInputLayout.END_ICON_PASSWORD_TOGGLE
        val dialog = AlertDialog.Builder(this).setTitle(network).setView(wrap(box))
            .setNegativeButton("Hủy", null).setPositiveButton("Kết nối", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val password = input.text.toString()
                // A manually typed network may be open: an empty password is allowed there.
                val error = if (allowEmpty && password.isEmpty()) null else WifiSetupRules.passwordError(password, open = false)
                error?.let { box.error = it; return@setOnClickListener }
                input.text?.clear(); dialog.dismiss(); send(network, password)
            }
        }
        dialog.show()
    }

    private fun send(network: String, password: String) {
        val device = espDevice ?: run { fail(Failure.CONNECTION); return }
        ssid = network; step = Step.SENDING; render()
        device.provision(network, password, object : ProvisionListener {
            override fun createSessionFailed(e: Exception?) = ui { fail(Failure.SESSION) }
            override fun wifiConfigSent() {}
            override fun wifiConfigFailed(e: Exception?) = ui { fail(Failure.UNKNOWN) }
            override fun wifiConfigApplied() {}
            override fun wifiConfigApplyFailed(e: Exception?) = ui { fail(Failure.UNKNOWN) }
            override fun provisioningFailedFromDevice(reason: ESPConstants.ProvisionFailureReason?) = ui {
                fail(when (reason) {
                    ESPConstants.ProvisionFailureReason.AUTH_FAILED -> Failure.AUTH
                    ESPConstants.ProvisionFailureReason.NETWORK_NOT_FOUND -> Failure.NOT_FOUND
                    ESPConstants.ProvisionFailureReason.DEVICE_DISCONNECTED -> Failure.CONNECTION
                    else -> Failure.UNKNOWN
                })
            }
            override fun deviceProvisioningSuccess() = ui { step = Step.DONE; render() }
            override fun onProvisioningFailed(e: Exception?) = ui { fail(Failure.UNKNOWN) }
        })
    }

    // ---------- Small view helpers (same look as IotActivity) ----------
    private fun color(id: Int) = ContextCompat.getColor(this, id)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun text(parent: LinearLayout, value: String, size: Float = 15f) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color(R.color.leafy_text)); setPadding(0, dp(6), 0, dp(6))
        setLineSpacing(dp(2).toFloat(), 1f); parent.addView(this)
    }
    private fun title(parent: LinearLayout, value: String) = text(parent, value, 20f).apply { setTypeface(null, Typeface.BOLD) }
    private fun hint(parent: LinearLayout, value: String) = text(parent, value, 13f).apply { setTextColor(color(R.color.leafy_text_secondary)) }
    private fun panel(fill: Int) = android.graphics.drawable.GradientDrawable().apply { setColor(fill); cornerRadius = dp(20).toFloat() }
    private fun card() = column().apply {
        setPadding(dp(18), dp(14), dp(18), dp(14)); background = panel(Color.rgb(231, 242, 234))
        content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }
    private fun row(titleText: String, subtitle: String, onClick: () -> Unit) = column().apply {
        setPadding(dp(18), dp(12), dp(18), dp(12)); background = panel(Color.WHITE)
        isClickable = true; isFocusable = true; setOnClickListener { onClick() }
        text(this, titleText, 17f).setTypeface(null, Typeface.BOLD)
        hint(this, subtitle)
        content.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
    }
    private fun action(parent: LinearLayout, title: String, primary: Boolean = false, onClick: () -> Unit) = MaterialButton(this).apply {
        text = title; cornerRadius = dp(16); minHeight = dp(52); isAllCaps = false
        val green = color(R.color.leafy_primary)
        backgroundTintList = android.content.res.ColorStateList.valueOf(if (primary) green else Color.WHITE)
        setTextColor(if (primary) Color.WHITE else green)
        if (!primary) { strokeWidth = dp(1); strokeColor = android.content.res.ColorStateList.valueOf(green) }
        setOnClickListener { onClick() }
        parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }
    private fun progress(message: String) {
        val card = card().apply { gravity = Gravity.CENTER_HORIZONTAL }
        card.addView(ProgressBar(this).apply { isIndeterminate = true })
        text(card, message).gravity = Gravity.CENTER
    }
    private fun textField(hintText: String, type: Int): Pair<TextInputLayout, TextInputEditText> {
        val box = TextInputLayout(this).apply { hint = hintText }
        val input = TextInputEditText(box.context).apply { isSingleLine = true; inputType = type }
        box.addView(input)
        return box to input
    }
    private fun wrap(view: View) = column().apply { setPadding(dp(24), dp(8), dp(24), 0); addView(view) }
}
