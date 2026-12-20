package com.example.leafyapp.ui.iot

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.floor

/** Plots only valid received samples; invalid readings and long outages break the line. */
class SensorHistoryChart(context: Context) : View(context) {
    var rows: List<JSONObject> = emptyList()
        set(value) { field = value.sortedBy { it.optLong("receivedAtMs") }; invalidate() }
    var sensor = 0
        set(value) { field = value; invalidate() }
    private val keys = listOf("soilMoisturePct", "temperatureC", "airHumidityPct", "lightLux")
    private val flags = listOf("soilValid", "temperatureValid", "airHumidityValid", "lightValid")
    private val units = listOf("%", "°C", "%", "lux")
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun dp(n: Float) = n * resources.displayMetrics.density
    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val valid: (JSONObject) -> Boolean = { it.optBoolean(flags[sensor]) && !it.isNull(keys[sensor]) && it.optLong("receivedAtMs") > 0 }
        val samples = rows.filter(valid)
        paint.textSize = dp(11f); paint.color = Color.DKGRAY
        if (samples.isEmpty()) { canvas.drawText("Chưa có mẫu hợp lệ", dp(12f), dp(42f), paint); return }
        val values = samples.map { it.getDouble(keys[sensor]) }
        val low = if (sensor == 0 || sensor == 2) 0.0 else floor(values.minOrNull()!!)
        val high = if (sensor == 0 || sensor == 2) 100.0 else maxOf(low + 1, ceil(values.maxOrNull()!!))
        val start = samples.first().getLong("receivedAtMs")
        val end = maxOf(start + 1, samples.last().getLong("receivedAtMs"))
        val left = dp(47f); val right = width - dp(12f); val top = dp(18f); val bottom = height - dp(45f)
        for (i in 0..4) {
            val y = top + (bottom - top) * i / 4
            paint.color = Color.rgb(225, 232, 227); paint.strokeWidth = dp(1f)
            canvas.drawLine(left, y, right, y, paint)
            paint.color = Color.DKGRAY
            canvas.drawText(String.format(Locale.getDefault(), "%.0f", high - (high - low) * i / 4), dp(3f), y + dp(4f), paint)
        }
        canvas.drawText(units[sensor], dp(3f), height - dp(24f), paint)
        val format = SimpleDateFormat("dd/MM HH:mm", Locale.getDefault())
        canvas.drawText(format.format(Date(start)), left, height - dp(8f), paint)
        paint.textAlign = Paint.Align.RIGHT
        canvas.drawText(format.format(Date(end)), right, height - dp(24f), paint)
        paint.textAlign = Paint.Align.LEFT
        var previous: Triple<Float, Float, Long>? = null
        for (row in rows) {
            if (!valid(row)) { previous = null; continue }
            val stamp = row.getLong("receivedAtMs")
            val x = left + ((stamp - start).toDouble() / (end - start) * (right - left)).toFloat()
            val y = bottom - ((row.getDouble(keys[sensor]) - low) / (high - low) * (bottom - top)).toFloat()
            paint.color = Color.rgb(35, 112, 72); paint.strokeWidth = dp(2f)
            previous?.takeIf { stamp - it.third <= 90000 }?.let { canvas.drawLine(it.first, it.second, x, y, paint) }
            canvas.drawCircle(x, y, dp(2.5f), paint)
            previous = Triple(x, y, stamp)
        }
        contentDescription = "Biểu đồ ${samples.size} mẫu hợp lệ, từ ${format.format(Date(start))} đến ${format.format(Date(end))}"
    }
}
