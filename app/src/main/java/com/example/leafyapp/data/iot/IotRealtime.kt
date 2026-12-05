package com.example.leafyapp.data.iot

import com.google.firebase.database.*
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.coroutines.coroutineContext

/** One lease per device; detach immediately on renew failure, cancellation or expiry. */
class IotRealtime(private val api: IotApi, private val url: String) {
    suspend fun watch(device: String, onValue: (JSONObject?) -> Unit, onError: (String) -> Unit) = coroutineScope {
        val reference = FirebaseDatabase.getInstance(url).getReference("iot/v1/devices/$device")
        var attached = false
        val listener = object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val value = snapshot.value as? Map<*, *>
                onValue(value?.let { JSONObject(it) })
            }
            override fun onCancelled(error: DatabaseError) { onValue(null); onError("Realtime: quyền đọc đã hết hoặc kết nối lỗi.") }
        }
        try {
            while (coroutineContext.isActive) {
                // Timeout + renewal period stays below the server's 60 second lease.
                withTimeout(15000) { api.request("/devices/$device/realtime-access", "POST", JSONObject()) }
                if (attached) reference.removeEventListener(listener)
                reference.addValueEventListener(listener)
                attached = true
                delay(30000)
            }
        } catch (e: TimeoutCancellationException) { onError("Hết thời gian gia hạn realtime. Bấm Làm mới để kết nối lại.") }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { onError("Không gia hạn được quyền realtime. Bấm Làm mới để kết nối lại.") }
        finally { if (attached) reference.removeEventListener(listener); onValue(null) }
    }
}
