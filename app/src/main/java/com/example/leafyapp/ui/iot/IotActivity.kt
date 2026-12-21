package com.example.leafyapp.ui.iot

import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.text.InputType
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.activity.addCallback
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.lifecycleScope
import com.example.leafyapp.R
import com.example.leafyapp.BuildConfig
import com.example.leafyapp.data.iot.*
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.*
import org.json.JSONObject
import java.net.URLEncoder
import java.text.DateFormat
import java.util.Date
import java.util.UUID

/** All mutations go through authenticated backend; the database listener is read-only. */
class IotActivity : AppCompatActivity() {
    companion object {
        fun forPlant(context: Context, id: String, name: String, gardenId: String? = null, v2: Boolean = true) {
            val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
            val ref = JSONObject().put("scope", if (gardenId == null) "PERSONAL" else "GARDEN")
                .put("scopeId", gardenId ?: uid).put("userPlantId", id)
                .put("plantCollection", if (gardenId == null && v2) "V2" else "LEGACY")
            context.startActivity(android.content.Intent(context, IotActivity::class.java)
                .putExtra("plantRef", ref.toString()).putExtra("plantName", name))
        }
    }
    private val targetPlant by lazy { intent.getStringExtra("plantRef")?.let { JSONObject(it) } }
    private fun plantKey(ref: JSONObject) = "${ref.optString("plantCollection", "LEGACY")}:${ref.optString("userPlantId")}"
    private fun matchesPlant(ref: JSONObject?) = ref != null && targetPlant != null &&
        plantKey(ref) == plantKey(targetPlant!!) && ref.optString("scopeId") == targetPlant!!.optString("scopeId") &&
        ref.optString("scope") == targetPlant!!.optString("scope")
    private fun nodeMatchesPlant(n: JSONObject): Boolean {
        if (matchesPlant(n.optJSONObject("plantRef"))) return true
        val refs = n.optJSONArray("companionPlantRefs") ?: return false
        return (0 until refs.length()).any { matchesPlant(refs.optJSONObject(it)) }
    }
    private fun nodeName(n: JSONObject) = "Đầu tưới ${n.getString("nodeId").removePrefix("node_")}" +
        if (n.optString("hardwareMode") == "SIMULATED") " · Mô phỏng" else ""
    /** Wi-Fi setup over BLE; only the add-device flow continues with the pairing code. */
    private var registerAfterWifi = false
    private val wifiSetup = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) {
        val register = registerAfterWifi; registerAfterWifi = false
        if (it.resultCode == RESULT_OK && register && scope?.optBoolean("canManage") == true) registerDevice()
    }
    private fun openWifiSetup(thenRegister: Boolean) {
        registerAfterWifi = thenRegister
        wifiSetup.launch(android.content.Intent(this, WifiSetupActivity::class.java).putExtra(WifiSetupActivity.EXTRA_NEW_DEVICE, thenRegister))
    }
    private val recovered = mutableSetOf<String>()
    private val expandedNodes = mutableSetOf<String>()
    private var deviceCount = 0
    private var choices = listOf<Pair<JSONObject, JSONObject>>()
    private var selectedNodeId: String? = null
    private var loading = true
    private var transferring = false
    private var lastPickerSignature: String? = null
    private var hasPickerCache = false
    private fun scopeKey(s: JSONObject) = "${s.optString("scope")}:${s.optString("scopeId")}"
    private fun rememberPicker() {
        val s = scope ?: return
        val list = org.json.JSONArray()
        choices.forEach { (d, n) -> list.put(JSONObject().put("device", d).put("node", n)) }
        IotPickerCache.save(IotPickerCache.Entry(uid, scopeKey(s), s.toString(), list.toString(),
            JSONObject(plantNames).toString(), deviceCount))
        hasPickerCache = true
    }
    private fun restorePicker() {
        if (targetPlant != null || device != null) return
        val saved = IotPickerCache.read(uid, scope?.let { scopeKey(it) }) ?: return
        try {
            scope = JSONObject(saved.scopeJson)
            val list = org.json.JSONArray(saved.choicesJson)
            choices = (0 until list.length()).map { index ->
                list.getJSONObject(index).let { it.getJSONObject("device") to it.getJSONObject("node") }
            }
            val names = JSONObject(saved.namesJson)
            plantNames = names.keys().asSequence().associateWith { names.getString(it) }
            deviceCount = saved.deviceCount; hasPickerCache = true; loading = false
            notice.text = scope!!.optString("name")
            render()
        } catch (_: Exception) { IotPickerCache.clear(); hasPickerCache = false }
    }
    private fun deviceLabel(d: JSONObject): String {
        val name = d.optString("name")
        return if (name.isBlank() || name.count { it == '?' } >= 2)
            "Thiết bị ESP32 · ${d.optString("deviceId").takeLast(6)}" else name
    }

    private lateinit var api: IotApi
    private lateinit var root: LinearLayout
    private lateinit var cards: LinearLayout
    private lateinit var notice: TextView
    private lateinit var heading: TextView
    private var screenJob: Job? = null
    private var scope: JSONObject? = null
    private var device: JSONObject? = null
    private var snapshot: JSONObject? = null
    private var nodes = listOf<JSONObject>()
    private var plantNames = mapOf<String, String>()
    private var busy = false
    private val prefs by lazy { getSharedPreferences("iot_pending_v1", Context.MODE_PRIVATE) }
    private val uid get() = FirebaseAuth.getInstance().currentUser?.uid.orEmpty()
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun devicePath() = "/devices/${device!!.getString("deviceId")}"
    private fun nodePath(n: JSONObject) = devicePath() + "/nodes/${n.getString("nodeId")}"
    private fun pendingKey(n: JSONObject, op: String) = "$uid:${device!!.getString("deviceId")}:${n.getString("nodeId")}:$op"
    private fun pending(n: JSONObject, op: String) = prefs.getString(pendingKey(n, op), null)?.let { JSONObject(it) }
    private fun showCommand(path: String, message: String) {
        prefs.edit().putString("last:$uid:$path", message).apply()
        notice.text = message
        render()
    }
    private fun time(value: Long) = if (value > 0) DateFormat.getDateTimeInstance().format(Date(value)) else "Chưa có"

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        supportActionBar?.hide()
        scope = state?.getString("iotScope")?.let { JSONObject(it) }
        device = state?.getString("iotDevice")?.let { JSONObject(it) }
        selectedNodeId = state?.getString("iotNode")
        registerAfterWifi = state?.getBoolean("registerAfterWifi") ?: false
        api = IotApi(this)
        root = column().apply { setPadding(dp(20), dp(16), dp(20), dp(24)); setBackgroundColor(color(R.color.leafy_background)) }
        window.statusBarColor = androidx.core.content.ContextCompat.getColor(this, R.color.leafy_primary)
        window.navigationBarColor = Color.rgb(244, 248, 245)
        setContentView(ScrollView(this).apply { isFillViewport = true; setBackgroundColor(color(R.color.leafy_background)); addView(root) })
        val toolbar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        root.addView(toolbar)
        val back = TextView(this).apply {
            text = "‹"; textSize = 32f; gravity = android.view.Gravity.CENTER; contentDescription = "Trở về"
            setTextColor(color(R.color.leafy_primary)); setOnClickListener { navigateBack() }
        }
        toolbar.addView(back, LinearLayout.LayoutParams(dp(48), dp(48)))
        heading = TextView(this).apply { text = "Tưới cây"; textSize = 22f; setTypeface(typeface, android.graphics.Typeface.BOLD); setTextColor(color(R.color.leafy_text)) }
        toolbar.addView(heading, LinearLayout.LayoutParams(0, -2, 1f))
        val more = TextView(this).apply {
            text = "⋮"; textSize = 28f; gravity = android.view.Gravity.CENTER; contentDescription = "Tùy chọn tưới"
            setTextColor(color(R.color.leafy_primary)); setOnClickListener { screenMenu() }
        }
        toolbar.addView(more, LinearLayout.LayoutParams(dp(48), dp(48)))
        label(root, intent.getStringExtra("plantName") ?: "Thiết bị trong vườn", 15f).setTextColor(color(R.color.leafy_text_secondary))
        notice = label(root, "Đang tải thiết bị…", 14f)
        notice.doAfterTextChanged { notice.visibility = if (it.isNullOrBlank()) android.view.View.GONE else android.view.View.VISIBLE }
        cards = column(); root.addView(cards)
        restorePicker()
        onBackPressedDispatcher.addCallback(this) { navigateBack() }

    }
    override fun onStart() { super.onStart(); startScreen(background = hasPickerCache && device == null) }
    private fun navigateBack() {
        if (targetPlant == null && selectedNodeId != null) {
            screenJob?.cancel()
            device = null; selectedNodeId = null; nodes = emptyList(); snapshot = null
            loading = false; lastPickerSignature = null
            restorePicker()
            notice.text = scope?.optString("name").orEmpty()
            render()
            startScreen(background = hasPickerCache)
        } else finish()
    }
    override fun onStop() { screenJob?.cancel(); snapshot = null; super.onStop() }
    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("iotScope", scope?.toString()); outState.putString("iotDevice", device?.toString())
        outState.putString("iotNode", selectedNodeId)
        outState.putBoolean("registerAfterWifi", registerAfterWifi)
        super.onSaveInstanceState(outState)
    }
    private fun color(id: Int) = androidx.core.content.ContextCompat.getColor(this, id)
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
    private fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    private fun label(parent: LinearLayout, value: String, size: Float = 16f) = TextView(this).apply {
        text = value; textSize = size; setTextColor(Color.rgb(25, 54, 37)); setPadding(0, dp(7), 0, dp(7)); parent.addView(this)
    }
    private fun button(parent: LinearLayout, title: String, enabled: Boolean = true, action: () -> Unit) = com.google.android.material.button.MaterialButton(this).apply {
        text = title; cornerRadius = dp(16); minHeight = dp(48); isAllCaps = false; isEnabled = enabled
        val green = androidx.core.content.ContextCompat.getColor(this@IotActivity, R.color.leafy_primary)
        val primary = title.startsWith("Tưới ngay") || title.startsWith("Gắn đầu") || title.startsWith("Đăng ký") || title.startsWith("Thiết lập")
        val stop = title.startsWith("Dừng và khóa")
        val active = if (stop) Color.rgb(172, 44, 44) else if (primary) green else Color.WHITE
        backgroundTintList = android.content.res.ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(Color.rgb(226, 232, 226), active))
        setTextColor(if (primary || stop) Color.WHITE else green)
        if (!primary && !stop) { strokeWidth = dp(1); strokeColor = android.content.res.ColorStateList.valueOf(green) }
        parent.addView(this); setOnClickListener { action() }
    }
    private fun error(e: Exception): String = when ((e as? IotError)?.code) {
        "UNAUTHENTICATED" -> "Phiên đăng nhập không hợp lệ. Hãy đăng nhập lại."
        "AUTH_TIMEOUT" -> "Đăng nhập phản hồi quá lâu. Kiểm tra mạng rồi bấm Thử tải lại."
        "DEV_NOT_CONFIGURED" -> "Bản dev chưa có địa chỉ máy chủ IoT. Cần cấu hình backend dev trước khi sử dụng."
        "WRONG_DEV_PROJECT" -> "Bản dev đang dùng sai dự án Firebase. Kiểm tra cấu hình bản cài đặt."
        "NOT_FOUND" -> "Không tìm thấy dữ liệu hoặc bạn không có quyền truy cập."
            "LIFECYCLE_NOT_ENABLED" -> "Máy chủ chưa bật chức năng gỡ thiết bị. Vui lòng thử lại sau khi cập nhật backend."
            "DEVICE_OPERATION_PENDING" -> "Thiết bị đang được gỡ hoặc ngừng sử dụng. Hãy kiểm tra yêu cầu đang chờ."
            "DEVICE_RESYNC_REQUIRED" -> "ESP32 đã được gỡ khi ngoại tuyến. Bật thiết bị và kết nối Wi-Fi để đồng bộ khóa tưới, rồi nhập lại mã ghép nối."
        "NODE_OFFLINE" -> "Thiết bị offline hoặc dữ liệu đã cũ."
        "CONFIG_OUT_OF_SYNC", "VERSION_CONFLICT" -> "Cấu hình chưa đồng bộ hoặc đã thay đổi. Hãy làm mới."
        "PLANT_LINKED", "ALREADY_LINKED" -> "Cây đang gắn với đầu tưới. Mở cây để dừng và tháo đầu tưới trước."
        "PAIRING_CODE_INVALID" -> "Mã ghép nối không đúng hoặc đã được sử dụng. Kiểm tra lại mã được cấp."
        "PAIRING_CODE_EXPIRED" -> "Mã ghép nối đã hết hạn. Nhờ người cài đặt cấp mã mới."
        "DEVICE_EXISTS" -> "Thiết bị đã được đăng ký. Hãy chọn trong danh sách thiết bị của vườn."
        "RATE_LIMITED" -> "Bạn thử quá nhiều lần. Vui lòng chờ vài phút."
        "STOP_BARRIER", "STOP_NOT_CONFIRMED" -> "Thiết bị đang khóa an toàn. Chọn Chuẩn bị lại để đồng bộ trạng thái dừng."
        "STORAGE_UNAVAILABLE", "STORAGE_OR_INTEGRATION_UNAVAILABLE" -> "Máy chủ chưa đọc được dữ liệu. Hãy thử lại sau; chưa gửi lại lệnh tưới."
        "THRESHOLDS_NOT_READY" -> "Loài cây chưa có ngưỡng được duyệt. Hãy nhập ngưỡng riêng phù hợp."
        "NODE_BUSY", "NODE_DISABLED", "MODE_CONFLICT" -> "Node chưa sẵn sàng tưới. Kiểm tra chế độ, cấu hình và trạng thái."
        else -> (e as? IotError)?.code ?: "Mất kết nối. Chưa xác nhận kết quả; không tự gửi lại lệnh tưới."
    }
    private fun launchAction(action: suspend () -> Unit) {
        lifecycleScope.launch {
            try { action() } catch (e: CancellationException) { throw e }
            catch (e: Exception) { notice.text = error(e) }
        }
    }
    private suspend fun pages(path: String): List<JSONObject> {
        val result = mutableListOf<JSONObject>(); var cursor: String? = null
        do {
            val page = api.request(path + (if (path.contains('?')) "&" else "?") + "limit=100" + (cursor?.let { "&cursor=${enc(it)}" } ?: ""))
            val items = page.getJSONArray("items")
            for (i in 0 until items.length()) result.add(items.getJSONObject(i))
            cursor = if (page.isNull("nextCursor")) null else page.optString("nextCursor").takeIf { it.isNotEmpty() }
        } while (cursor != null)
        return result
    }
    private fun chooseScope() = launchAction {
        val items = api.request("/scopes").getJSONArray("items")
        AlertDialog.Builder(this).setTitle("Chọn vườn")
            .setItems(Array(items.length()) { items.getJSONObject(it).getString("name") }) { _, index ->
                screenJob?.cancel(); snapshot = null; nodes = emptyList(); cards.removeAllViews()
                scope = items.getJSONObject(index); device = null; selectedNodeId = null; startScreen()
            }.show()
    }
    private fun chooseDevice() = launchAction {
        val s = scope ?: return@launchAction
        val all = pages("/devices?scope=${s.getString("scope")}&scopeId=${enc(s.getString("scopeId"))}")
        if (all.isEmpty()) { notice.text = "Vườn này chưa có thiết bị."; cards.removeAllViews(); return@launchAction }
        AlertDialog.Builder(this).setTitle("Chọn thiết bị").setItems(all.map { it.getString("name") }.toTypedArray()) { _, index ->
            device = all[index]; startScreen()
        }.show()
    }
    private fun startScreen(background: Boolean = false) {
        screenJob?.cancel()
        if (!background) {
            snapshot = null; loading = true; lastPickerSignature = null
            nodes = emptyList(); choices = emptyList(); cards.removeAllViews()
            notice.text = "Đang tải thiết bị…"
        }
        screenJob = lifecycleScope.launch {
            try {
                if (uid.isEmpty()) { IotPickerCache.clear(); hasPickerCache = false; cards.removeAllViews(); choices = emptyList(); notice.text = "Hãy đăng nhập để sử dụng thiết bị."; loading = false; return@launch }
                if (background && device != null && selectedNodeId != null && nodes.isNotEmpty()) {
                    pollSelectedDevice(); return@launch
                }
                val scopes = api.request("/scopes").getJSONArray("items")
                val accessible = (0 until scopes.length()).map { scopes.getJSONObject(it) }
                if (targetPlant != null) scope = targetPlant
                scope = accessible.firstOrNull { it.optString("scopeId") == scope?.optString("scopeId") && it.optString("scope") == scope?.optString("scope") } ?: accessible.firstOrNull()
                if (scope == null || (targetPlant != null && (scope!!.optString("scopeId") != targetPlant!!.optString("scopeId") || scope!!.optString("scope") != targetPlant!!.optString("scope")))) {
                    cards.removeAllViews(); choices = emptyList()
                    IotPickerCache.clear(); hasPickerCache = false
                    notice.text = "Bạn không có quyền truy cập vườn này."; loading = false; return@launch
                }
                val s = scope!!
                val all = pages("/devices?scope=${s.getString("scope")}&scopeId=${enc(s.getString("scopeId"))}")
                deviceCount = all.size
                val candidates = mutableListOf<Pair<JSONObject, JSONObject>>()
                for (d in all) {
                    val list = api.request("/devices/${d.getString("deviceId")}/nodes").getJSONArray("items")
                    for (i in 0 until list.length()) candidates.add(d to list.getJSONObject(i))
                }
                val refreshedPlantNames = pages("/plants?scope=${s.getString("scope")}&scopeId=${enc(s.getString("scopeId"))}")
                    .associate { plantKey(it) to it.optString("nickname").ifBlank { "Cây của bạn" } }
                choices = candidates
                plantNames = refreshedPlantNames
                rememberPicker()
                val selected = if (targetPlant != null) choices.firstOrNull { nodeMatchesPlant(it.second) }
                    else choices.firstOrNull { it.first.optString("deviceId") == device?.optString("deviceId") && it.second.optString("nodeId") == selectedNodeId }
                loading = false
                if (selected == null) {
                    device = null; selectedNodeId = null
                    notice.text = s.getString("name")
                    render()
                    delay(8000)
                    while (isActive && (busy || transferring)) delay(500)
                    if (device == null) startScreen(background = true)
                    return@launch
                }
                device = selected.first; selectedNodeId = selected.second.getString("nodeId")
                nodes = listOf(selected.second)
                pollSelectedDevice()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                coroutineContext.cancelChildren(); loading = false; snapshot = null
                if (background && device == null && hasPickerCache && (e as? IotError)?.code !in listOf("UNAUTHENTICATED", "NOT_FOUND")) {
                    render()
                    notice.text = "Kết nối gián đoạn. Dữ liệu có thể đã cũ."
                    delay(8000)
                    while (isActive && (busy || transferring)) delay(500)
                    if (device == null) startScreen(background = true)
                    return@launch
                }
                if ((e as? IotError)?.code in listOf("UNAUTHENTICATED", "NOT_FOUND")) {
                    IotPickerCache.clear(); hasPickerCache = false
                    choices = emptyList(); nodes = emptyList(); lastPickerSignature = null
                }
                render()
                notice.text = error(e)
                button(cards, "Thử tải lại") { startScreen() }
            }
        }
    }
    private suspend fun pollSelectedDevice() {
        val selectedDeviceId = device!!.getString("deviceId")
        notice.text = ""
        render()
        // Read through the authenticated API even if RTDB lease/listener is unavailable.
        // Device timestamps remain authoritative: polling must never make old data fresh.
        while (currentCoroutineContext().isActive) {
            val list = api.request("/devices/$selectedDeviceId/nodes").getJSONArray("items")
            val allNodes = (0 until list.length()).map { list.getJSONObject(it) }
            nodes = allNodes.filter { it.getString("nodeId") == selectedNodeId }
            if (targetPlant != null && nodes.none { nodeMatchesPlant(it) }) { startScreen(); return }
            if (nodes.isEmpty()) throw IotError("NOT_FOUND", 404)
            val current = api.request("/devices/$selectedDeviceId/nodes/$selectedNodeId/status")
            snapshot = JSONObject().put("status", JSONObject().put("online", current.optBoolean("online")))
                .put("nodes", JSONObject().put(selectedNodeId!!, current))
            notice.text = ""
            render()
            for (n in nodes) for (op in listOf("STOP", "CONFIG", "LINK", "START")) {
                if (pending(n, op) != null && recovered.add(pendingKey(n, op))) recover(n, op)
            }
            delay(8000)
        }
    }
    private fun surface(): LinearLayout = column().apply {
        setPadding(dp(18), dp(16), dp(18), dp(18)); setBackgroundResource(R.drawable.bg_leafy_card)
        cards.addView(this, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(8) })
    }
    private fun render() {
        if (!::cards.isInitialized || loading) return
        if (device == null || nodes.isEmpty()) {
            val signature = choices.joinToString { (d, n) ->
                val seen = n.optJSONObject("observedStatus")?.optLong("receivedAtMs") ?: 0L
                d.toString() + n.toString() + (System.currentTimeMillis() - seen in 0..45000)
            } + plantNames.toString() + scope.toString() + busy + transferring
            if (signature == lastPickerSignature) return
            lastPickerSignature = signature
            cards.removeAllViews(); renderPicker(); return
        }
        lastPickerSignature = null
        cards.removeAllViews()
        heading.text = "Tưới cây"
        for (n in nodes) {
            val id = n.getString("nodeId")
            val card = surface()
            val snap = snapshot?.optJSONObject("nodes")?.optJSONObject(id)
            val tele = snap?.optJSONObject("telemetry")
            val state = snap?.optJSONObject("state")
            val cfg = n.getJSONObject("desiredConfig")
            val ref = n.optJSONObject("plantRef")
            val received = tele?.optLong("receivedAtMs") ?: 0L
            val age = System.currentTimeMillis() - received
            val online = snapshot?.optJSONObject("status")?.optBoolean("online") == true && age in 0..45000
            val pump = if (state == null || state.isNull("pumpOn")) null else state.optBoolean("pumpOn")
            val fault = state?.optString("faultCode")?.takeUnless { it.isBlank() || it == "null" }
            val versionsMatch = n.optInt("appliedConfigVersion") == cfg.getInt("version") && snap?.optInt("desiredConfigVersion") == cfg.getInt("version") && state?.optInt("linkVersion") == n.optInt("linkVersion")
            val pendingOps = listOf("START", "CONFIG", "STOP", "LINK").filter { pending(n, it) != null }
            val canStart = versionsMatch && fault == null && IotPolicy.canStart(online, age, cfg.getBoolean("enabled"), cfg.getString("wateringMode"), cfg.getInt("version"), snap?.optInt("appliedConfigVersion") ?: 0, state?.optString("phase").orEmpty(), pump, ref != null, busy || pendingOps.isNotEmpty())
            label(card, nodeName(n), 18f).setTypeface(null, android.graphics.Typeface.BOLD)
            label(card, deviceLabel(device!!), 13f).setTextColor(color(R.color.leafy_text_secondary))
            if (n.optString("hardwareMode") == "DISABLED") {
                label(card, "Chưa lắp phần cứng", 16f).setTypeface(null, android.graphics.Typeface.BOLD)
                label(card, "Đầu tưới này đang vô hiệu hóa. Sau khi lắp cảm biến và bơm, người cài đặt cần cấu hình lại thiết bị.", 14f)
                label(card, if (online) "Thiết bị đang kết nối" else "Chưa nhận được dữ liệu kết nối mới", 13f)
                continue
            }
            if (ref != null) label(card, "Tưới theo cây chuẩn: ${plantNames[plantKey(ref)] ?: "Cây đã chọn"}", 13f)
            val companionCount = n.optJSONArray("companionPlantRefs")?.length() ?: 0
            if (companionCount > 0) label(card, "$companionCount cây khác cùng theo dõi và nhận nước từ đầu tưới này.", 13f)
            label(card, if (online) "● Đã kết nối" else "○ Mất kết nối", 13f).setTextColor(color(if (online) R.color.leafy_primary else R.color.leafy_warning))
            val soil = if (tele?.optBoolean("soilValid") == true && !tele.isNull("soilMoisturePct")) "${String.format("%.0f", tele.optDouble("soilMoisturePct"))}%" else "—"
            label(card, soil, 48f).apply { gravity = android.view.Gravity.CENTER; setTypeface(null, android.graphics.Typeface.BOLD) }
            label(card, "Độ ẩm đất${if (!online) " · dữ liệu cũ" else ""}", 14f).gravity = android.view.Gravity.CENTER
            val climate = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(8), 0, dp(8)) }
            card.addView(climate)
            fun metric(title: String, key: String, valid: String, unit: String) {
                val tile = column().apply {
                    background = getDrawable(R.drawable.bg_leafy_card)
                    setPadding(dp(12), dp(8), dp(12), dp(8))
                }
                climate.addView(tile, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), 0, dp(3), 0) })
                label(tile, title, 13f).setTextColor(color(R.color.leafy_text_secondary))
                val value = tele?.optDouble(key) ?: Double.NaN
                val validValue = tele?.optBoolean(valid) == true && value.isFinite()
                label(tile, if (validValue) String.format("%.1f %s", value, unit) else "—", 24f)
                    .setTypeface(null, android.graphics.Typeface.BOLD)
                if (!validValue) label(tile, "Chưa có dữ liệu", 12f)
                else if (!online) label(tile, "Dữ liệu cũ", 12f)
            }
            metric("Nhiệt độ", "temperatureC", "temperatureValid", "°C")
            metric("Độ ẩm không khí", "airHumidityPct", "airHumidityValid", "%")
            label(card, IotPolicy.statusText(online, age, pump, fault != null, ref != null,
                versionsMatch, pendingOps.isNotEmpty(), cfg.getBoolean("enabled"),
                cfg.getString("wateringMode"), state?.optString("phase").orEmpty()), 14f)
            if (scope?.optBoolean("canManage") == true && ref == null)
                button(card, "Chọn cây chuẩn", !busy) { link(n) }
            else if (scope?.optBoolean("canManage") == true && ref != null && !cfg.getBoolean("enabled") && versionsMatch && pendingOps.isEmpty())
                button(card, "Thiết lập tưới", !busy) { configure(n) }
            else button(card, "Tưới ngay", canStart) { watering(n) }
            button(card, "Dừng và khóa tưới") { mutate(n, "STOP", JSONObject()) }
            prefs.getString("last:$uid:${nodePath(n)}", null)?.takeUnless { it.contains("CONFIG:") || it.contains("SUCCEEDED") || (versionsMatch && pendingOps.isEmpty() && it.contains("đang đồng bộ khóa tưới")) }?.let { label(cards, it, 13f) }
            label(cards, "Cập nhật ${time(received)}", 12f).setTextColor(color(R.color.leafy_text_secondary))
        }
    }
    private fun renderPicker() {
        heading.text = if (targetPlant == null) "Tưới cây" else "Chọn đầu tưới"
        if (targetPlant != null) label(cards, "Chọn đầu tưới để chăm sóc cây này.", 15f)
        else {
            val overview = surface().apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(Color.rgb(231, 242, 234)); cornerRadius = dp(24).toFloat()
                }
            }
            label(overview, "Chăm cây, dễ dàng hơn", 22f).setTypeface(null, android.graphics.Typeface.BOLD)
            label(overview, "$deviceCount thiết bị · ${choices.size} đầu tưới", 14f)
            label(overview, "Chọn đầu tưới để xem trạng thái và điều khiển.", 13f)
            if (scope?.optBoolean("canManage") == true)
                button(overview, "+ Thêm thiết bị", !busy) { addDevice() }
        }
        if (choices.isEmpty()) {
            val empty = surface()
            label(empty, "Chưa có thiết bị tưới", 21f).setTypeface(null, android.graphics.Typeface.BOLD)
            label(empty, "Thêm thiết bị vào vườn, sau đó chọn đầu tưới để gắn với cây.", 14f)
        }
        var previousDevice: String? = null
        for ((d, n) in choices.sortedBy { it.first.optString("deviceId") + ":" + it.second.optString("nodeId") }) {
            if (previousDevice != d.optString("deviceId")) {
                previousDevice = d.optString("deviceId")
                val deviceNodes = choices.filter { it.first.optString("deviceId") == d.optString("deviceId") }.map { it.second }
                val header = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding(dp(14), dp(12), dp(14), dp(12)); minimumHeight = dp(64)
                    background = panelBackground(Color.rgb(231, 241, 231), 16)
                    isClickable = true; isFocusable = true
                    contentDescription = "Quản lý thiết bị ${deviceLabel(d)}, ${deviceNodes.size} đầu tưới"
                }
                cards.addView(header, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(24); bottomMargin = dp(4) })
                val title = column(); header.addView(title, LinearLayout.LayoutParams(0, -2, 1f))
                label(title, deviceLabel(d), 17f).setTypeface(null, android.graphics.Typeface.BOLD)
                label(title, "Thiết bị ESP32 · ${deviceNodes.size} đầu tưới", 12f).setTextColor(color(R.color.leafy_text_secondary))
                label(header, "Quản lý ›", 13f).setTextColor(color(R.color.leafy_primary))
                header.setOnClickListener { if (!busy && !transferring) deviceOptions(d, deviceNodes.size) }
            }
            val ref = n.optJSONObject("plantRef")
            val unavailable = ref != null && targetPlant != null && !matchesPlant(ref)
            val card = surface()
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            card.addView(row)
            val text = column(); row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
            label(text, nodeName(n), 18f).setTypeface(null, android.graphics.Typeface.BOLD)
            label(text, if (ref == null) "Chưa chọn cây chăm sóc" else plantNames[plantKey(ref)] ?: "Cây trong vườn", 14f)
                .setTextColor(color(R.color.leafy_text_secondary))
            val companions = n.optJSONArray("companionPlantRefs")
            if (companions != null && companions.length() > 0) label(text, "Cùng theo dõi: " +
                (0 until companions.length()).joinToString(", ") { plantNames[plantKey(companions.getJSONObject(it))] ?: "Cây" }, 12f)
            val observed = n.optJSONObject("observedStatus")
            val lastSeen = observed?.optLong("receivedAtMs") ?: 0L
            val fresh = observed?.optBoolean("online") == true && System.currentTimeMillis() - lastSeen in 0..45000
            val config = n.getJSONObject("desiredConfig")
            val pump = if (observed == null || observed.isNull("pumpOn")) null else observed.optBoolean("pumpOn")
            val synced = observed?.optInt("appliedConfigVersion", -1) == config.getInt("version") &&
                observed?.optInt("linkVersion", -1) == n.getInt("linkVersion")
            val fault = observed?.optString("faultCode")?.takeUnless { it.isBlank() || it == "null" }
            val summary = IotPickerStatus.describe(n.optString("hardwareMode"), fresh, pump, fault != null,
                ref != null, synced, config.getBoolean("enabled"), observed?.optString("phase").orEmpty())
            label(text, summary.title, 12f).apply {
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(if (summary.attention) Color.rgb(137, 80, 28) else color(R.color.leafy_primary))
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (summary.attention) Color.rgb(255, 244, 222) else Color.rgb(232, 244, 235))
                    cornerRadius = dp(12).toFloat()
                }
                layoutParams = LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(8); bottomMargin = dp(6) }
            }
            label(text, summary.description, 13f).setTextColor(color(R.color.leafy_text_secondary))
            if (ref != null && ref.optString("plantCollection", "LEGACY") == "LEGACY" && targetPlant?.optString("plantCollection") == "V2")
                label(text, "Liên kết từ dữ liệu cũ · có thể chuyển sang cây này", 12f)
            label(row, if (unavailable) "Đổi ›" else "›", if (unavailable) 14f else 30f)
            card.alpha = 1f
            card.isClickable = true
            card.contentDescription = nodeName(n) + ", " + deviceLabel(d) + ", " + summary.title + if (unavailable) ", đã gắn cây khác" else ", xem chi tiết"
            card.setOnClickListener {
                if (busy || transferring) return@setOnClickListener
                if (unavailable) {
                    if (scope?.optBoolean("canManage") != true) { notice.text = "Nhờ chủ vườn đổi cây cho đầu tưới."; return@setOnClickListener }
                    confirm("Chuyển ${nodeName(n)}?", "Từ ${plantNames[plantKey(ref!!)] ?: "cây cũ"} sang ${intent.getStringExtra("plantName") ?: "cây hiện tại"}. Đầu tưới sẽ dừng và khóa trước khi chuyển. Lịch sử cây cũ được giữ; bạn cần thiết lập lại cho cây mới.") {
                        device = d; selectedNodeId = n.getString("nodeId")
                        if (pending(n, "STOP") != null) {
                            recover(n, "STOP")
                        } else {
                            transferring = true
                            val path = nodePath(n)
                            mutate(n, "STOP", JSONObject()) { finishUnlink(n, path, true) }
                        }
                    }
                    return@setOnClickListener
                }
                device = d; selectedNodeId = n.getString("nodeId")
                if (targetPlant != null) {
                    if (scope?.optBoolean("canManage") != true) { notice.text = "Nhờ chủ vườn gắn đầu tưới cho cây."; device = null; return@setOnClickListener }
                    link(n)
                } else {
                    nodes = listOf(n); snapshot = null; loading = false
                    notice.text = ""; render(); startScreen(background = true)
                }
            }
        }
        if (scope?.optBoolean("canManage") == true && targetPlant != null) button(cards, "+ Thêm thiết bị vào vườn", !busy) { addDevice() }
        if (scope?.optBoolean("canManage") == true) button(cards, "Đổi Wi-Fi cho thiết bị", !busy) { openWifiSetup(thenRegister = false) }
        else if (scope?.optBoolean("canManage") != true) label(cards, "Chỉ chủ vườn có thể thêm thiết bị hoặc gán cây.", 13f)
    }
    private fun screenMenu() {
        if (transferring || busy) { notice.text = "Đang xử lý yêu cầu, vui lòng chờ."; return }
        val n = nodes.firstOrNull()
        val labels = mutableListOf<String>(); val actions = mutableListOf<() -> Unit>()
        fun item(title: String, action: () -> Unit) { labels.add(title); actions.add(action) }
        if (n != null && scope?.optBoolean("canManage") == true) item("Thiết lập tưới") { configure(n) }
        if (targetPlant != null) item("Lịch sử tưới của cây") { plantHistory() }
        if (n != null) {
            for (op in listOf("START", "CONFIG", "STOP", "LINK")) if (pending(n, op) != null) item("Kiểm tra yêu cầu đang chờ") { recover(n, op) }
            item("Cảm biến và cảnh báo") { history(n) }
            item("Thông tin đầu tưới") {
                val snap = snapshot?.optJSONObject("nodes")?.optJSONObject(n.getString("nodeId"))
                AlertDialog.Builder(this).setTitle(nodeName(n)).setMessage("${device?.optString("name")}\nCấu hình: ${n.optInt("appliedConfigVersion")}/${n.getJSONObject("desiredConfig").getInt("version")}\nTrạng thái: ${snap?.optJSONObject("state")?.optString("phase")}\n${snap?.optJSONObject("state")?.optString("faultCode").orEmpty()}").setPositiveButton("Đóng", null).show()
            }
            if (scope?.optBoolean("canManage") == true) {
                if (n.optJSONObject("plantRef") == null) item("Chọn cây chuẩn cho đầu tưới") { link(n) }
                if (BuildConfig.USE_DEV_BACKEND) item("Cây cùng theo dõi (ngưỡng theo cây chuẩn)") { manageCompanions(n) }
                item("Tháo / đổi đầu tưới") {
                    confirm("Tháo đầu tưới khỏi cây?", "Leafy sẽ dừng, chờ thiết bị xác nhận rồi tháo liên kết. Sau đó bạn chọn đầu tưới khác. Lịch sử vẫn được giữ.") {
                        val path = nodePath(n); mutate(n, "STOP", JSONObject()) { finishUnlink(n, path) }
                    }
                }
            }
        }
        if (targetPlant == null) item("Chọn đầu tưới khác") { device = null; selectedNodeId = null; startScreen() }
        item("Làm mới kết nối") { startScreen() }
        AlertDialog.Builder(this).setTitle("Tùy chọn").setItems(labels.toTypedArray()) { _, i -> actions[i]() }.setNegativeButton("Đóng", null).show()
    }
    private fun deviceOptions(selected: JSONObject, nodeCount: Int) {
        val id = selected.getString("deviceId")
        val pendingRelease = prefs.contains("release:$uid:$id") ||
            selected.optString("deviceOperationId").let { it.isNotBlank() && it != "null" }
        val builder = AlertDialog.Builder(this)
            .setTitle(deviceLabel(selected))
            .setMessage("Thiết bị ESP32 · $nodeCount đầu tưới\nMã thiết bị: $id\n\nGỡ thiết bị sẽ đưa toàn bộ ESP32 và các đầu tưới của nó ra khỏi vườn. Lịch sử chăm sóc vẫn được giữ.")
            .setNegativeButton("Đóng", null)
        if (scope?.optBoolean("canManage") == true) {
            builder.setPositiveButton(if (pendingRelease) "Kiểm tra yêu cầu gỡ" else "Gỡ khỏi vườn") { _, _ -> releaseDevice(selected) }
        }
        val dialog = builder.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(Color.rgb(172, 44, 44))
        }
        dialog.show()
    }

    private fun releaseDevice(selected: JSONObject) {
        val id = selected.getString("deviceId")
        val storage = "release:$uid:$id"
        var record = prefs.getString(storage, null)?.let { JSONObject(it) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Gỡ ${deviceLabel(selected)} khỏi vườn?")
            .setMessage("Gỡ toàn bộ ESP32 và các đầu tưới khỏi vườn, giữ lại lịch sử.\n\nNếu ESP32 ngoại tuyến, hệ thống gỡ ngay mà không chờ board phản hồi. Việc này không tự dừng bơm đang mất mạng. Khi kết nối lại, thiết bị phải đồng bộ khóa tưới trước khi ghép lại.\n\nNếu đang trực tuyến, hệ thống gửi lệnh dừng và khóa trước khi gỡ.")
            .setNegativeButton("Đóng", null)
            .setPositiveButton(if (record == null) "Gỡ thiết bị" else "Kiểm tra / thử lại", null).create()
        var polling: Job? = null
        dialog.setOnDismissListener { polling?.cancel() }
        dialog.setOnShowListener {
            val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            submit.setOnClickListener {
                if (polling?.isActive == true) return@setOnClickListener
                if (record == null) {
                    record = JSONObject().put("key", UUID.randomUUID().toString())
                    if (!prefs.edit().putString(storage, record.toString()).commit()) {
                        dialog.setMessage("Không lưu được yêu cầu. Chưa gửi lệnh gỡ thiết bị.")
                        return@setOnClickListener
                    }
                }
                submit.isEnabled = false
                dialog.setMessage("Đang gỡ thiết bị khỏi vườn…")
                polling = lifecycleScope.launch {
                    try {
                        val result = api.request("/devices/$id/release", "POST", JSONObject(), record!!.getString("key"))
                        val operationId = result.getString("operationId")
                        record!!.put("operationId", operationId)
                        prefs.edit().putString(storage, record.toString()).apply()
                        repeat(20) {
                            val current = api.request("/devices/$id/operations/$operationId")
                            if (current.optString("state") == "COMPLETED") {
                                prefs.edit().remove(storage).apply()
                                IotPickerCache.clear(); hasPickerCache = false
                                device = null; selectedNodeId = null; nodes = emptyList(); snapshot = null
                                choices = emptyList(); lastPickerSignature = null
                                dialog.setMessage(if (current.optString("releaseMode") == "OFFLINE")
                                    "Đã gỡ thiết bị khỏi vườn, lịch sử được giữ. ESP32 đang ngoại tuyến nên chưa xác nhận bơm đã dừng. Khi kết nối lại, thiết bị sẽ đồng bộ khóa tưới trước khi cho ghép lại."
                                    else "Đã gỡ thiết bị khỏi vườn. Lịch sử được giữ. Bạn có thể nhờ admin cấp mã ghép nối mới khi muốn thêm lại.")
                                submit.visibility = android.view.View.GONE
                                startScreen()
                                return@launch
                            }
                            dialog.setMessage(if (current.optString("state") == "RETRY_REQUIRED")
                                "Chưa hoàn tất yêu cầu. Kiểm tra kết nối ESP32 rồi chọn Kiểm tra / thử lại. Thiết bị vẫn bị khóa tưới."
                                else "Đang chờ ESP32 xác nhận tất cả bơm đã dừng và khóa tưới. Giữ ESP32 bật và kết nối Wi-Fi. Bạn có thể đóng cửa sổ; máy chủ vẫn tiếp tục xử lý.")
                            if (current.optString("state") == "RETRY_REQUIRED") return@launch
                            delay(3000)
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { dialog.setMessage(error(e) + "\nChưa xác nhận đã gỡ. Bạn có thể kiểm tra lại cùng yêu cầu.") }
                    finally { submit.isEnabled = true; submit.text = "Kiểm tra / thử lại" }
                }
            }
        }
        dialog.show()
    }

    private fun manageCompanions(n: JSONObject) = launchAction {
        val primary = n.optJSONObject("plantRef") ?: throw IotError("NOT_LINKED", 409)
        val current = api.request(nodePath(n) + "/companions")
        val refs = current.getJSONArray("plantRefs")
        val currentKeys = (0 until refs.length()).map { plantKey(refs.getJSONObject(it)) }.toSet()
        val choices = pages("/plants?scope=${primary.getString("scope")}&scopeId=${enc(primary.getString("scopeId"))}")
            .filter { plantKey(it) != plantKey(primary) && (!it.optBoolean("linked") || plantKey(it) in currentKeys) }
        val checked = BooleanArray(choices.size) { plantKey(choices[it]) in currentKeys }
        val labels = choices.map { it.optString("nickname", "Cây") }.toTypedArray()
        val key = UUID.randomUUID().toString()
        AlertDialog.Builder(this@IotActivity)
            .setTitle("Cùng theo dõi cây chuẩn")
            .setMultiChoiceItems(labels, checked) { _, index, value -> checked[index] = value }
            .setNegativeButton("Hủy", null)
            .setPositiveButton("Lưu nhóm cây") { _, _ ->
                launchAction {
                    val selected = org.json.JSONArray()
                    choices.forEachIndexed { i, plant -> if (checked[i]) selected.put(JSONObject()
                        .put("scope", primary.getString("scope")).put("scopeId", primary.getString("scopeId"))
                        .put("userPlantId", plant.getString("userPlantId"))
                        .put("plantCollection", plant.optString("plantCollection", "LEGACY"))) }
                    if (selected.length() > 20) throw IotError("Tối đa 20 cây theo dõi cùng node", 422)
                    confirm("Giữ ngưỡng theo cây chuẩn?", "Các cây được chọn dùng chung cảm biến và tưới theo cây chuẩn. Cần tắt node, chờ đồng bộ và bơm dừng trước khi lưu.") {
                        launchAction {
                            api.request(nodePath(n) + "/companions", "PUT", JSONObject()
                                .put("expectedLinkVersion", current.getInt("linkVersion")).put("plantRefs", selected), key)
                            startScreen()
                        }
                    }
                }
            }.show()
    }

    /** New device: Wi-Fi first (BLE), then the pairing code. Already online devices skip to the code. */
    private fun addDevice() {
        AlertDialog.Builder(this).setTitle("Thêm thiết bị")
            .setMessage("Thiết bị mới cần được cài Wi-Fi qua Bluetooth trước, sau đó nhập mã ghép nối.")
            .setPositiveButton("Cài Wi-Fi") { _, _ -> openWifiSetup(thenRegister = true) }
            .setNeutralButton("Đã có Wi-Fi") { _, _ -> registerDevice() }
            .setNegativeButton("Để sau", null).show()
    }
    private fun registerDevice() {
        val s = scope ?: return
        val form = column().apply { setPadding(dp(24), dp(12), dp(24), dp(16)) }
        label(form, "Thêm vào ${s.getString("name")}", 18f)
        label(form, "Nhập mã ghép nối được cấp cùng thiết bị. Sau khi đăng ký, bạn chọn đầu tưới để gắn với cây.", 14f)
        val input = com.google.android.material.textfield.TextInputLayout(this).apply { hint = "Mã ghép nối" }
        val code = com.google.android.material.textfield.TextInputEditText(input.context).apply { isSingleLine = true; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS }
        input.addView(code); form.addView(input)
        val status = label(form, "Chưa có mã? Liên hệ người cài đặt để nhận mã ghép nối của thiết bị.", 13f)
        val dialog = AlertDialog.Builder(this).setTitle("Đăng ký thiết bị").setView(form).setNegativeButton("Để sau", null).setPositiveButton("Đăng ký", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = code.text.toString().replace(" ", "").replace("-", "").uppercase()
            if (!value.matches(Regex("[0-9A-F]{24}"))) { input.error = "Mã gồm 24 ký tự, kiểm tra mã được cấp."; return@setOnClickListener }
            input.error = null; dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            launchAction {
                try {
                    val result = api.request("/devices/register", "POST", JSONObject().put("pairingCode", value).put("scope", s.getString("scope")).put("scopeId", s.getString("scopeId")))
                    dialog.dismiss(); device = null; selectedNodeId = null
                    startScreen()
                    AlertDialog.Builder(this@IotActivity).setTitle("Đã thêm ${result.getString("name")}")
                        .setMessage("Thiết bị đã thuộc vườn. Giữ thiết bị bật nguồn trong vùng Wi-Fi đã cài, sau đó chọn đầu tưới để gắn với cây. Bơm vẫn khóa.")
                        .setPositiveButton("Chọn đầu tưới", null).show()
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { status.text = error(e) }
                finally { if (dialog.isShowing) dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = true }
            }
        } }; dialog.show()
    }
    private fun confirm(title: String, message: String, action: () -> Unit) {
        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val content = column().apply {
            setPadding(dp(24), dp(24), dp(24), dp(20))
            background = panelBackground(color(R.color.leafy_background), 24)
        }
        label(content, title, 23f).setTypeface(null, android.graphics.Typeface.BOLD)
        label(content, message, 15f).apply { setLineSpacing(dp(3).toFloat(), 1f) }
        customAction(content, "Xác nhận", true) { dialog.dismiss(); action() }
        customAction(content, "Quay lại") { dialog.dismiss() }
        dialog.setContentView(ScrollView(this).apply { addView(content) })
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setLayout(minOf((resources.displayMetrics.widthPixels * 0.9).toInt(), dp(480)), -2)
            setDimAmount(0.5f); addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }
    }
    private fun link(n: JSONObject) = launchAction {
        val s = scope!!
        val plants = pages("/plants?scope=${s.getString("scope")}&scopeId=${enc(s.getString("scopeId"))}")
            .filter { !it.getBoolean("linked") && (targetPlant == null || plantKey(it) == plantKey(targetPlant!!)) }
        if (plants.isEmpty()) { notice.text = "Không tìm thấy cây chưa liên kết. Hãy làm mới vườn."; return@launchAction }
        fun select(plant: JSONObject) {
            val ref = JSONObject().put("scope", s.getString("scope")).put("scopeId", s.getString("scopeId"))
                .put("userPlantId", plant.getString("userPlantId")).put("plantCollection", plant.optString("plantCollection", "LEGACY"))
            confirm("Gắn ${nodeName(n)}?", "Gắn cho ${plant.optString("nickname")}. Thiết bị giữ khóa tưới sau khi gắn; bạn thiết lập và cho phép hoạt động riêng.") {
                mutate(n, "LINK", JSONObject().put("plantRef", ref).put("expectedLinkVersion", n.getInt("linkVersion")))
            }
        }
        if (targetPlant != null) select(plants.first())
        else AlertDialog.Builder(this).setTitle("Chọn cây cho ${nodeName(n)}")
            .setItems(plants.map { it.optString("nickname").ifBlank { it.getString("userPlantId") } }.toTypedArray()) { _, index -> select(plants[index]) }.show()
    }
    private fun field(parent: LinearLayout, name: String, value: String, decimal: Boolean = false): EditText {
        val box = com.google.android.material.textfield.TextInputLayout(this).apply {
            hint = name
            boxBackgroundMode = com.google.android.material.textfield.TextInputLayout.BOX_BACKGROUND_OUTLINE
            setBoxCornerRadii(dp(12).toFloat(), dp(12).toFloat(), dp(12).toFloat(), dp(12).toFloat())
            boxStrokeColor = color(R.color.leafy_primary)
        }
        val input = com.google.android.material.textfield.TextInputEditText(box.context).apply {
            setText(value); textSize = 16f; setTextColor(color(R.color.leafy_text)); setSingleLine(true)
            inputType = InputType.TYPE_CLASS_NUMBER or (if (decimal) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
            setPadding(dp(14), dp(16), dp(14), dp(16))
        }
        box.addView(input)
        parent.addView(box, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(4) })
        return input
    }
    private fun watering(n: JSONObject) {
        val form = column().apply { setPadding(dp(20), 0, dp(20), 0) }
        val max = n.getJSONObject("desiredConfig").getJSONObject("timing").getInt("maxContinuousSeconds")
        val seconds = field(form, "Thời lượng 1–$max giây", n.getJSONObject("desiredConfig").getJSONObject("timing").getInt("manualDefaultSeconds").coerceIn(1, minOf(15, max)).toString())
        label(form, if (n.getString("hardwareMode") == "REAL") "Bơm thật sẽ chạy khi bạn bấm Tưới. Hãy kiểm tra nước và đường xả." else "Đây là đầu tưới mô phỏng, không chạy bơm thật.")
        val dialog = AlertDialog.Builder(this).setTitle("Tưới · ${nodeName(n)}").setView(form)
            .setNegativeButton("Hủy", null).setPositiveButton("Tưới", null).create()
        dialog.setOnShowListener { dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val value = seconds.text.toString().toIntOrNull()
            if (value == null || value !in 1..minOf(15, max)) { seconds.error = "Nhập số giây hợp lệ"; return@setOnClickListener }
            dialog.dismiss()
            mutate(n, "START", JSONObject().put("durationSeconds", value))
        } }; dialog.show()
    }
    private fun panelBackground(fill: Int, radius: Int = 20, stroke: Int? = null) = android.graphics.drawable.GradientDrawable().apply {
        setColor(fill); cornerRadius = dp(radius).toFloat()
        stroke?.let { setStroke(dp(1), it) }
    }
    private class SettingChoice(var isChecked: Boolean) {
        var changed: (() -> Unit)? = null
    }
    private fun customAction(parent: LinearLayout, title: String, primary: Boolean = false, action: () -> Unit): TextView {
        return label(parent, title, 16f).apply {
            gravity = android.view.Gravity.CENTER; minHeight = dp(52)
            setTypeface(null, android.graphics.Typeface.BOLD)
            setTextColor(if (primary) Color.WHITE else color(R.color.leafy_primary))
            val bg = panelBackground(if (primary) color(R.color.leafy_primary) else color(R.color.leafy_surface_variant), 16)
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x22000000), bg, null)
            isFocusable = true; isClickable = true; setOnClickListener { action() }
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) }
        }
    }
    private fun configure(n: JSONObject) {
        val cfg = n.getJSONObject("desiredConfig")
        val form = column().apply { setPadding(dp(24), dp(4), dp(24), dp(16)) }
        fun option(title: String, subtitle: String, checked: Boolean, off: String, on: String): SettingChoice {
            val choice = SettingChoice(checked)
            label(form, title, 17f).setTypeface(null, android.graphics.Typeface.BOLD)
            label(form, subtitle, 13f).setTextColor(color(R.color.leafy_text_secondary))
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; setPadding(dp(4), dp(4), dp(4), dp(4))
                background = panelBackground(color(R.color.leafy_surface_variant), 16)
            }
            form.addView(row, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(16) })
            val buttons = listOf(off, on).map { title ->
                TextView(this).apply {
                    text = title; textSize = 14f; minHeight = dp(48); gravity = android.view.Gravity.CENTER
                    isFocusable = true; isClickable = true
                    row.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
                }
            }
            fun paint() { buttons.forEachIndexed { index, view ->
                val selected = choice.isChecked == (index == 1)
                view.isSelected = selected
                view.background = panelBackground(if (selected) color(R.color.leafy_primary) else Color.TRANSPARENT, 12)
                view.setTextColor(if (selected) Color.WHITE else color(R.color.leafy_text_secondary))
                view.setTypeface(null, if (selected) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
                androidx.core.view.ViewCompat.setStateDescription(view, if (selected) "Đã chọn" else "Chưa chọn")
                view.setOnClickListener { choice.isChecked = index == 1; paint(); choice.changed?.invoke() }
            } }
            paint(); return choice
        }
        val enabled = option("Hoạt động của đầu tưới", "Giữ khóa khi bạn chưa sẵn sàng sử dụng.", cfg.getBoolean("enabled"), "Khóa tưới", "Cho phép tưới")
        val auto = option("Cách tưới cây", "Tự động sẽ tưới khi đất khô dưới ngưỡng.", cfg.getString("wateringMode") == "AUTO", "Tự bấm tưới", "Tự động")
        val species = option("Ngưỡng độ ẩm", "Dùng ngưỡng đã duyệt hoặc thiết lập riêng cho cây.", cfg.optString("sourceType") != "CUSTOM", "Tự thiết lập", "Theo loài cây")
        label(form, "NGƯỠNG & GIỚI HẠN", 12f).setTextColor(color(R.color.leafy_text_secondary))
        val thresholdKeys = listOf("criticalLowPct", "waterBelowPct", "stopAtPct", "tooWetPct")
        val thresholdLabels = listOf("Rất khô (%)", "Bắt đầu tưới dưới (%)", "Dừng ở (%)", "Quá ướt (%)")
        val thresholdPanel = column().apply { visibility = android.view.View.GONE }
        val thresholdToggle = customAction(form, "Điều chỉnh ngưỡng độ ẩm  ›") {
            thresholdPanel.visibility = if (thresholdPanel.visibility == android.view.View.GONE) android.view.View.VISIBLE else android.view.View.GONE
        }
        form.addView(thresholdPanel)
        val thresholds = thresholdKeys.mapIndexed { i, key -> field(thresholdPanel, thresholdLabels[i], cfg.optJSONObject("thresholds")?.optString(key).orEmpty(), true) }
        fun toggleFields() {
            thresholds.forEach { it.isEnabled = !species.isChecked }
            thresholdToggle.isEnabled = !species.isChecked
            thresholdToggle.alpha = if (species.isChecked) 0.45f else 1f
            if (species.isChecked) thresholdPanel.visibility = android.view.View.GONE
        }
        species.changed = { toggleFields() }; toggleFields()
        val timingKeys = listOf("pulseSeconds", "soakSeconds", "maxContinuousSeconds", "maxCyclePumpSeconds", "cooldownSeconds", "maxPumpSecondsPerHour", "manualDefaultSeconds")
        val timingLabels = listOf("Mỗi xung (giây)", "Chờ thấm (giây)", "Tối đa liên tục (giây)", "Tổng bơm mỗi chu kỳ (giây)", "Nghỉ sau chu kỳ (giây)", "Tổng bơm mỗi giờ (giây)", "Manual mặc định (giây)")
        val timingPanel = column().apply { visibility = android.view.View.GONE }
        customAction(form, "Giới hạn tưới nâng cao  ›") { timingPanel.visibility = if (timingPanel.visibility == android.view.View.GONE) android.view.View.VISIBLE else android.view.View.GONE }
        form.addView(timingPanel)
        val timings = timingKeys.mapIndexed { i, key -> field(timingPanel, timingLabels[i], cfg.getJSONObject("timing").getInt(key).toString()) }
        val validation = label(form, "", 14f).apply { setTextColor(Color.rgb(172, 44, 44)) }
        val dialog = android.app.Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val sheet = column().apply {
            background = panelBackground(color(R.color.leafy_background), 28)
            clipToOutline = true
        }
        val header = column().apply {
            setPadding(dp(24), dp(20), dp(24), dp(16))
            setBackgroundColor(Color.rgb(231, 241, 231))
        }
        val headingRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
        header.addView(headingRow)
        label(headingRow, "CHĂM SÓC CÂY", 11f).apply {
            letterSpacing = 0.12f; setTextColor(color(R.color.leafy_primary))
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        label(headingRow, "×", 26f).apply {
            gravity = android.view.Gravity.CENTER; contentDescription = "Đóng thiết lập"
            layoutParams = LinearLayout.LayoutParams(dp(48), dp(48)); isFocusable = true
            setOnClickListener { dialog.dismiss() }
        }
        label(header, "Thiết lập tưới", 26f).setTypeface(null, android.graphics.Typeface.BOLD)
        label(header, nodeName(n), 13f).setTextColor(color(R.color.leafy_text_secondary))
        sheet.addView(header)
        val scroller = ScrollView(this).apply { isFillViewport = true; isVerticalScrollBarEnabled = false; addView(form) }
        sheet.addView(scroller, LinearLayout.LayoutParams(-1, 0, 1f))
        val footer = column().apply {
            setPadding(dp(24), dp(8), dp(24), dp(20)); setBackgroundColor(color(R.color.leafy_surface))
        }
        val save = customAction(footer, "Lưu thiết lập", true) { }
        label(footer, "Chỉ áp dụng sau bước xác nhận", 12f).apply {
            gravity = android.view.Gravity.CENTER; setTextColor(color(R.color.leafy_text_secondary))
        }
        sheet.addView(footer)
        dialog.setContentView(sheet)
        dialog.setOnShowListener {
            dialog.window?.apply {
                setBackgroundDrawableResource(android.R.color.transparent)
                setLayout(minOf((resources.displayMetrics.widthPixels * 0.94).toInt(), dp(560)), (resources.displayMetrics.heightPixels * 0.88).toInt())
                setDimAmount(0.5f)
                addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            }
        }
        save.setOnClickListener {
            val tv = timings.map { it.text.toString().toIntOrNull() ?: -1 }
            val th = thresholds.map { it.text.toString().replace(',', '.').toDoubleOrNull() ?: Double.NaN }
            if (!IotPolicy.validTiming(tv)) { timingPanel.visibility = android.view.View.VISIBLE; validation.text = "Giới hạn chưa hợp lệ: xung ≤ liên tục ≤ 15; xung ≤ chu kỳ ≤ ngân sách giờ ≤ 60; thấm ≥ 10; nghỉ ≥ 60; manual ≤ liên tục."; return@setOnClickListener }
            if (!species.isChecked && !IotPolicy.validThresholds(th)) { thresholdPanel.visibility = android.view.View.VISIBLE; validation.text = "Ngưỡng phải tăng dần từ 0 đến 100."; return@setOnClickListener }
            val timing = JSONObject(); timingKeys.forEachIndexed { i, key -> timing.put(key, tv[i]) }
            val custom = JSONObject(); if (!species.isChecked) thresholdKeys.forEachIndexed { i, key -> custom.put(key, th[i]) }
            val body = JSONObject().put("expectedConfigVersion", cfg.getInt("version")).put("enabled", enabled.isChecked)
                .put("wateringMode", if (auto.isChecked) "AUTO" else "MANUAL").put("useSpeciesThresholds", species.isChecked)
                .put("customThresholds", if (species.isChecked) JSONObject.NULL else custom).put("timing", timing)
            dialog.dismiss()
            confirm("Áp dụng cấu hình?", if (enabled.isChecked && auto.isChecked) "AUTO có thể bật bơm ngay khi đất dưới ngưỡng. Xác nhận ngưỡng và hệ thống nước đã sẵn sàng." else "Cấu hình chỉ được coi là áp dụng khi ESP32 xác nhận.") { mutate(n, "CONFIG", body) }
        }; dialog.show()
    }
    private fun mutate(n: JSONObject, operation: String, body: JSONObject, onSuccess: (() -> Unit)? = null) {
        if (pending(n, operation) != null) { recover(n, operation); return }
        if (operation != "STOP" && busy) return
        val key = UUID.randomUUID().toString()
        val record = JSONObject().put("key", key).put("createdAtMs", System.currentTimeMillis()).put("body", body)
        val storageKey = pendingKey(n, operation)
        if (!prefs.edit().putString(storageKey, record.toString()).commit()) { notice.text = "Không lưu được yêu cầu. Chưa gửi lệnh."; return }
        val path = nodePath(n)
        val suffix = mapOf("LINK" to "link", "CONFIG" to "config", "START" to "watering", "STOP" to "stop").getValue(operation)
        launchAction {
            busy = true; showCommand(path, "$operation: đang gửi…")
            var accepted = false
            var continued = false
            try {
                val result = api.request("$path/$suffix", if (operation == "CONFIG") "PUT" else "POST", body, key)
                accepted = true
                if (consume(n, operation, storageKey, record, result, path) && onSuccess != null) { continued = true; onSuccess.invoke() }
            } catch (e: IotError) {
                if (!accepted && e.status in 400..499) prefs.edit().remove(storageKey).commit()
                showCommand(path, "$operation: " + error(e))
                throw e
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                showCommand(path, "$operation: chưa xác định — dùng Kiểm tra lệnh; không tự tưới lại.")
                throw e
            } finally { busy = false; if (operation == "STOP" && !continued) transferring = false; render() }
        }
    }
    private fun recover(n: JSONObject, op: String) = launchAction {
        val record = pending(n, op) ?: return@launchAction
        val path = nodePath(n)
        val storageKey = pendingKey(n, op)
        val result = try {
            if (record.has("commandId")) api.request(devicePath() + "/commands/" + record.getString("commandId"))
            else api.request("$path/requests/${record.getString("key")}?operation=$op").getJSONObject("response")
        } catch (e: IotError) {
            if (e.status != 404 || record.has("commandId")) throw e
            if (op == "START") {
                notice.text = "Chưa tìm thấy lệnh tưới. Gửi STOP và chờ xác nhận trước khi thử chu kỳ mới."
            } else if (System.currentTimeMillis() - record.getLong("createdAtMs") < 6 * 86400000L) {
                confirm("Chưa tìm thấy yêu cầu $op", "Thử gửi lại đúng yêu cầu và mã cũ?") {
                    launchAction {
                        val suffix = mapOf("LINK" to "link", "CONFIG" to "config", "STOP" to "stop").getValue(op)
                        val response = try {
                            api.request("$path/$suffix", if (op == "CONFIG") "PUT" else "POST",
                                record.getJSONObject("body"), record.getString("key"))
                        } catch (failure: IotError) {
                            if (failure.status in 400..499) prefs.edit().remove(storageKey).commit()
                            throw failure
                        }
                        consume(n, op, storageKey, record, response, path)
                    }
                }
            } else notice.text = "Yêu cầu đã quá cũ để gửi lại. Hãy STOP và kiểm tra cấu hình trước khi xử lý tiếp."
            return@launchAction
        }
        consume(n, op, storageKey, record, result, path)
    }
    private suspend fun consume(n: JSONObject, op: String, storageKey: String, record: JSONObject, result: JSONObject, path: String): Boolean {
        if (op == "LINK") { prefs.edit().remove(storageKey).commit(); showCommand(path, "Đã liên kết. Đang đồng bộ thiết lập an toàn."); startScreen(); return true }
        var cmd = result.optJSONObject("command") ?: result
        val commandId = cmd.getString("commandId")
        record.put("commandId", commandId); prefs.edit().putString(storageKey, record.toString()).commit()
        val deviceBase = path.substringBefore("/nodes/")
        repeat(25) {
            val state = cmd.getString("state")
            val message = when (state) {
                "SUCCEEDED" -> if (op == "START") "Đã hoàn tất chu kỳ tưới" else if (op == "STOP") "Thiết bị đã dừng; đang đồng bộ khóa tưới" else "Đã áp dụng thiết lập"
                "RUNNING" -> "Đang tưới"
                "QUEUED", "SENT", "ACCEPTED" -> "Đang chờ thiết bị xác nhận"
                "STOPPED" -> "Chu kỳ tưới đã dừng"
                "REJECTED", "FAILED", "EXPIRED" -> "Chưa thực hiện: " + error(IotError(cmd.optString("reason")))
                else -> "Chưa xác định kết quả. Không tự gửi lại lệnh tưới."
            }
            showCommand(path, message)
            if (state in listOf("SUCCEEDED", "STOPPED", "FAILED", "REJECTED", "EXPIRED")) {
                prefs.edit().remove(storageKey).commit()
                if (op == "STOP" && state == "SUCCEEDED") prefs.edit().remove(storageKey.removeSuffix("STOP") + "START").commit()
                return state == "SUCCEEDED"
            }
            if (state == "UNKNOWN") { showCommand(path, "$op: chưa xác định. Kiểm tra lại lệnh hoặc gửi STOP; không tưới lại."); return false }
            delay(1500)
            cmd = api.request("$deviceBase/commands/$commandId")
        }
        showCommand(path, "Yêu cầu đang chờ thiết bị. Chọn Kiểm tra để xem kết quả; không tự tưới lại.")
        return false
    }
    private fun finishUnlink(n: JSONObject, path: String, reassign: Boolean = false) = launchAction {
        try {
        val base = path.substringBefore("/nodes/")
        notice.text = "Đã gửi dừng · chờ thiết bị khóa tưới trước khi tháo…"
        repeat(30) {
            val fresh = api.request(base + "/nodes").getJSONArray("items")
            val current = (0 until fresh.length()).map { fresh.getJSONObject(it) }.first { it.getString("nodeId") == n.getString("nodeId") }
            val cfg = current.getJSONObject("desiredConfig")
            val status = api.request(path + "/status")
            if (!cfg.getBoolean("enabled") && current.getInt("appliedConfigVersion") == cfg.getInt("version") &&
                status.optBoolean("online") && status.optJSONObject("state")?.optBoolean("pumpOn", true) == false) {
                if (current.getInt("linkVersion") != n.getInt("linkVersion")) throw IotError("VERSION_CONFLICT", 409)
                try {
                    val detached = api.request(path + "/link?expectedLinkVersion=${n.getInt("linkVersion")}", "DELETE")
                    if (reassign) { attachAfterTransfer(detached, path); return@launchAction }
                    notice.text = "Đã tháo đầu tưới. Lịch sử của cây được giữ nguyên."
                    selectedNodeId = null; device = null
                    startScreen(); return@launchAction
                } catch (e: IotError) {
                    // CONFIG ACK can arrive before its fresh telemetry snapshot. Keep waiting;
                    // never skip the server's OFF/version checks or follow a different link.
                    if (e.status != 409 || e.code !in listOf("CONFIG_OUT_OF_SYNC", "NODE_BUSY", "NODE_OFFLINE")) throw e
                }
            }
            delay(2000)
        }
        notice.text = "Chưa xác nhận khóa tưới. Liên kết vẫn được giữ; hãy kiểm tra kết nối rồi thử lại."
        } finally { transferring = false }
    }
    private suspend fun attachAfterTransfer(detached: JSONObject, path: String) {
        notice.text = "Đã tháo cây cũ · đang chuẩn bị gắn cây hiện tại…"
        repeat(30) {
            delay(2000)
            val list = api.request(path.substringBefore("/nodes/") + "/nodes").getJSONArray("items")
            val n = (0 until list.length()).map { list.getJSONObject(it) }.first { it.getString("nodeId") == detached.getString("nodeId") }
            if (n.getInt("linkVersion") != detached.getInt("linkVersion") || n.optJSONObject("plantRef") != null) throw IotError("VERSION_CONFLICT", 409)
            val status = api.request(path + "/status")
            val cfg = n.getJSONObject("desiredConfig")
            if (!cfg.getBoolean("enabled") && n.getInt("appliedConfigVersion") == cfg.getInt("version") &&
                status.optInt("appliedConfigVersion") == cfg.getInt("version") && status.optBoolean("online") &&
                status.optJSONObject("state")?.optInt("linkVersion") == n.getInt("linkVersion") &&
                status.optJSONObject("state")?.optString("phase") in listOf("IDLE", "DISABLED") &&
                status.optJSONObject("state")?.optBoolean("pumpOn", true) == false) {
                busy = false
                mutate(n, "LINK", JSONObject().put("plantRef", JSONObject(targetPlant!!.toString())).put("expectedLinkVersion", n.getInt("linkVersion")))
                return
            }
        }
        startScreen()
        notice.text = "Đã tháo cây cũ, nhưng thiết bị chưa đồng bộ. Chọn lại đầu tưới để gắn cây này khi có kết nối."
    }
    private fun plantHistory() = launchAction {
        val ref = targetPlant ?: return@launchAction
        val path = "/plants/${enc(ref.getString("userPlantId"))}/watering-history?scope=${ref.getString("scope")}&scopeId=${enc(ref.getString("scopeId"))}&plantCollection=${ref.optString("plantCollection", "LEGACY") }"
        val form = column().apply { setPadding(dp(20), dp(12), dp(20), dp(12)) }
        label(form, "Chỉ các chu kỳ IoT của cây này, kể cả đầu tưới đã tháo. Nhật ký chăm sóc thủ công được giữ riêng.")
        var cursor: String? = null
        val more = button(form, "Tải thêm") { }
        suspend fun load() {
            more.isEnabled = false
            try {
                val page = api.request(path + "&limit=20" + (cursor?.let { "&cursor=${enc(it)}" } ?: ""))
                form.removeView(more)
                val items = page.getJSONArray("items")
                if (items.length() == 0 && cursor == null) label(form, "Chưa có lần tưới bằng thiết bị.")
                for (i in 0 until items.length()) {
                    val item = items.getJSONObject(i)
                    label(form, "${time(item.optLong("sortAtMs"))} · ${if (item.optString("hardwareMode") == "SIMULATED") "Mô phỏng" else "Bơm thật"}\n${when (item.optString("result")) { "SUCCEEDED" -> "Hoàn tất"; "STOPPED" -> "Đã dừng"; else -> "Chưa hoàn tất" }} · ${item.optLong("durationMs") / 1000.0} giây")
                }
                cursor = if (page.isNull("nextCursor")) null else page.getString("nextCursor")
                if (cursor != null) form.addView(more)
            } finally { more.isEnabled = true }
        }
        more.setOnClickListener { launchAction { load() } }
        AlertDialog.Builder(this).setTitle("Lịch sử tưới của cây").setView(ScrollView(this).apply { addView(form) }).setPositiveButton("Đóng", null).show()
        load()
    }
    private fun history(n: JSONObject) {
        AlertDialog.Builder(this).setTitle("Dữ liệu 7 ngày gần nhất")
            .setItems(arrayOf("Lịch sử tưới", "Lịch sử cảm biến", "Cảnh báo")) { _, choice ->
                val end = System.currentTimeMillis(); val start = end - 7 * 86400000L
                val path = nodePath(n) + if (choice == 2) "/alerts?fromMs=$start&toMs=$end" else
                    "/history?kind=${if (choice == 0) "WATERING" else "SENSOR"}&fromMs=$start&toMs=$end"
                val form = column().apply { setPadding(dp(16), 0, dp(16), 0) }
                val chartRows = mutableListOf<JSONObject>()
                val chart = if (choice == 1) SensorHistoryChart(this) else null
                if (chart != null) {
                    label(form, "Biểu đồ các mẫu đã tải · thời gian nhận. Tải thêm để mở rộng; khoảng trống không được nội suy.")
                    val selector = Spinner(this).apply {
                        adapter = ArrayAdapter(this@IotActivity, android.R.layout.simple_spinner_dropdown_item,
                            listOf("Độ ẩm đất", "Nhiệt độ", "Độ ẩm không khí", "Ánh sáng"))
                        onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                            override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: android.view.View?, position: Int, id: Long) { chart.sensor = position }
                            override fun onNothingSelected(parent: android.widget.AdapterView<*>?) { }
                        }
                    }
                    form.addView(selector); form.addView(chart, LinearLayout.LayoutParams(-1, dp(230)))
                }
                val scroll = ScrollView(this).apply { addView(form) }
                val modeLabel = if (n.getString("hardwareMode") == "SIMULATED") "Mô phỏng" else "Thật"
                val dialog = AlertDialog.Builder(this).setTitle("${n.getString("nodeId")} · $modeLabel · 7 ngày").setView(scroll).setPositiveButton("Đóng", null).create()
                var cursor: String? = null
                lateinit var load: () -> Unit
                val more = com.google.android.material.button.MaterialButton(this).apply { text = "Tải thêm" }
                load = {
                    launchAction {
                        more.isEnabled = false
                        try {
                            val page = api.request(path + "&limit=20" + (cursor?.let { "&cursor=${enc(it)}" } ?: ""))
                            form.removeView(more)
                            val rows = page.getJSONArray("items")
                            if (rows.length() == 0 && cursor == null) label(form, "Chưa có dữ liệu trong khoảng này.")
                            for (i in 0 until rows.length()) {
                                val row = rows.getJSONObject(i)
                                if (chart != null) chartRows.add(row)
                                val stamp = row.optLong(if (choice == 0) "sortAtMs" else if (choice == 1) "receivedAtMs" else "openedAtMs")
                                val text = when(choice) {
                                    0 -> "${row.optString("hardwareMode")} · ${row.optString("reason")} · ${row.optString("result")} · ${row.optString("durationMs")} ms\nBắt đầu: ${time(row.optLong("startedAtMs"))}\nCây lúc tưới: ${row.optJSONObject("plantRef")?.optString("userPlantId") ?: "Chưa xác định"}"
                                    1 -> "${row.optString("hardwareMode")} · Đất: ${if (row.isNull("soilMoisturePct")) "Chưa có" else row.optString("soilMoisturePct") + "%"}"
                                    else -> "${row.optString("type")} · ${if (row.isNull("resolvedAtMs")) "Đang mở" else "Đã xử lý"}"
                                }
                                label(form, time(stamp) + "\n" + text)
                            }
                            cursor = if (page.isNull("nextCursor")) null else page.optString("nextCursor")
                            if (chart != null) chart.rows = chartRows.toList()
                            if (cursor != null) form.addView(more)
                        } finally { more.isEnabled = true }
                    }
                }
                more.setOnClickListener { load() }; dialog.show(); load()
            }.show()
    }
}
