package com.example.leafyapp.ui.assistant

import com.example.leafyapp.api.CareProposal

/** Các dòng hiển thị trong màn hình chat. */
sealed class ChatItem(val key: String) {
    data class User(val id: Long, val text: String) : ChatItem("u$id")

    data class Bot(
        val id: Long,
        val text: String,
        val proposals: List<ProposalUi> = emptyList(),
        /** Nguồn dữ liệu trợ lý đã tra (tên tool) để hiển thị "Đã tra cứu: ...". */
        val sources: List<String> = emptyList(),
        val latencyMs: Long = 0
    ) : ChatItem("b$id")

    data class Error(val id: Long, val text: String, val retryMessage: String) : ChatItem("e$id")

    object Typing : ChatItem("typing")
}

enum class ProposalState { PENDING, SAVING, ADDED, DONE, DISMISSED, FAILED }

data class ProposalUi(val proposal: CareProposal, val state: ProposalState = ProposalState.PENDING)
