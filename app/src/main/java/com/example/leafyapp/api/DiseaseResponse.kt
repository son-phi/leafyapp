package com.example.leafyapp.api

import com.google.gson.annotations.SerializedName

/** Phản hồi của POST /predict_disease: {success, filename, result{...}}. */
data class DiseaseResponse(
    @SerializedName("success") val success: Boolean = false,
    @SerializedName("result") val result: DiseaseResult? = null
)

/** Kết quả chẩn đoán lá (houseplant_api/disease_pipeline._result). */
data class DiseaseResult(
    /** Tên tiếng Việt do server đặt; app dùng tên trong Firestore `diseases`. */
    @SerializedName("disease") val disease: String? = null,
    /** = aiLabel: healthy | leaf_spot | … ; null khi không xác định được. */
    @SerializedName("disease_id") val diseaseId: String? = null,
    /** 0–100 */
    @SerializedName("confidence") val confidence: Double = 0.0,
    @SerializedName("severity") val severity: DiseaseSeverity? = null,
    /** Có khi ảnh kém hoặc kết quả chưa chắc chắn. */
    @SerializedName("note") val note: String? = null,
    /** healthy | diseased | uncertain | no_leaf | not_plant | invalid_image (null = server cũ chưa trả). */
    @SerializedName("status") val status: String? = null,
    /** blur, too_dark, too_bright, low_res (chỉ cảnh báo), ood, low_conf, close_top2, no_leaf, not_plant_like… */
    @SerializedName("reasons") val reasons: List<String>? = null
) {
    /** Nhóm kết quả quyết định app được làm gì (lưu, tích sẵn việc, thay kế hoạch cũ). */
    val verdict: DiagnosisVerdict
        get() {
            val r = reasons.orEmpty()
            return when {
                status in setOf("no_leaf", "not_plant", "invalid_image") -> DiagnosisVerdict.INVALID
                status == null && diseaseId.isNullOrBlank() -> DiagnosisVerdict.INVALID   // server cũ: không thấy lá
                r.any { it in QUALITY_REASONS } -> DiagnosisVerdict.LOW_QUALITY
                status == "uncertain" -> DiagnosisVerdict.UNCERTAIN
                status == null && (!note.isNullOrBlank() || confidence < com.example.leafyapp.data.model.RELIABLE_CONFIDENCE) ->
                    DiagnosisVerdict.UNCERTAIN
                else -> DiagnosisVerdict.RELIABLE
            }
        }
    val lowResolution: Boolean get() = reasons.orEmpty().contains("low_res")

    companion object {
        val QUALITY_REASONS = setOf("blur", "too_dark", "too_bright")
    }
}

/**
 * INVALID: ảnh không hợp lệ (không thấy lá, không phải cây, ảnh rác) → không lưu, chỉ chụp lại (2.5 ngoại lệ 8b).
 * LOW_QUALITY: ảnh mờ / quá tối / quá sáng → không lưu, yêu cầu chụp lại.
 * UNCERTAIN: chưa chắc chắn → chỉ lưu vào lịch sử; không tích sẵn việc, không tự thay kế hoạch điều trị cũ.
 * RELIABLE: đáng tin → tích sẵn việc điều trị, kế hoạch mới thay kế hoạch cũ.
 */
enum class DiagnosisVerdict { INVALID, LOW_QUALITY, UNCERTAIN, RELIABLE }

data class DiseaseSeverity(
    @SerializedName("percent_area") val percentArea: Double = 0.0,
    /** Không bệnh | Rất nhẹ | Nhẹ | Trung bình | Nặng | Rất nặng */
    @SerializedName("level") val level: String? = null,
    /** 0–5 theo thứ tự trên (null = server cũ). */
    @SerializedName("level_code") val levelCode: Int? = null
) {
    /** Khóa mức độ để gộp 6 → 3: ưu tiên mã số, server cũ thì dùng chữ. */
    val levelKey: String? get() = levelCode?.toString() ?: level
}

/** Phản hồi POST /analyze: loài (top_k, cùng dạng /predict) + bệnh. */
data class AnalyzeResponse(
    @SerializedName("success") val success: Boolean = false,
    @SerializedName("species") val species: PredictionResponse? = null,
    @SerializedName("disease") val disease: DiseaseResult? = null
)
