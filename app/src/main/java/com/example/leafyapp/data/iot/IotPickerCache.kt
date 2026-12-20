package com.example.leafyapp.data.iot

/** Process-memory only. Never caches authorization or makes telemetry fresh. */
object IotPickerCache {
    data class Entry(val uid: String, val scopeKey: String, val scopeJson: String,
                     val choicesJson: String, val namesJson: String, val deviceCount: Int)
    private var entry: Entry? = null
    @Synchronized fun save(value: Entry) { entry = value }
    @Synchronized fun read(uid: String, scopeKey: String? = null): Entry? {
        if (uid.isBlank() || entry?.uid != uid) { entry = null; return null }
        return entry?.takeIf { scopeKey == null || it.scopeKey == scopeKey }
    }
    @Synchronized fun clear() { entry = null }
}
