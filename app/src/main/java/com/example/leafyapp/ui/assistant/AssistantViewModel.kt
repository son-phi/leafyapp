package com.example.leafyapp.ui.assistant

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import com.example.leafyapp.api.AssistantClient
import com.example.leafyapp.api.ChatRequest
import com.example.leafyapp.api.ChatTurn
import com.example.leafyapp.data.model.CareSchedule
import com.example.leafyapp.data.model.CareTaskType
import com.example.leafyapp.data.repository.PlantDetailRepository
import com.example.leafyapp.ui.notifications.CareReminderScheduler
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import retrofit2.HttpException
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AssistantViewModel(app: Application) : AndroidViewModel(app) {

    private val _items = MutableLiveData<List<ChatItem>>(emptyList())
    val items: LiveData<List<ChatItem>> = _items

    private val _sending = MutableLiveData(false)
    val sending: LiveData<Boolean> = _sending

    /** Thông báo ngắn (Snackbar) sau khi thao tác với đề xuất. */
    private val _toast = MutableLiveData<String?>()
    val toast: LiveData<String?> = _toast

    private var nextId = 1L
    private val list get() = _items.value.orEmpty()

    fun send(raw: String) {
        val text = raw.trim()
        if (text.isEmpty() || _sending.value == true) return
        val history = buildHistory()
        _items.value = list.filterNot { it is ChatItem.Error } + ChatItem.User(nextId++, text) + ChatItem.Typing
        request(text, history)
    }

    fun retry(item: ChatItem.Error) {
        if (_sending.value == true) return
        val history = buildHistory()
        _items.value = list.filterNot { it.key == item.key } + ChatItem.Typing
        request(item.retryMessage, history)
    }

    fun newConversation() {
        if (_sending.value == true) return
        _items.value = emptyList()
    }

    fun consumeToast() { _toast.value = null }

    private fun request(text: String, history: List<ChatTurn>) {
        _sending.value = true
        viewModelScope.launch {
            val result = runCatching {
                val user = FirebaseAuth.getInstance().currentUser ?: error("NOT_LOGGED_IN")
                val token = user.getIdToken(false).await().token ?: error("NOT_LOGGED_IN")
                AssistantClient.service.chat("Bearer $token", ChatRequest(text, history))
            }
            val withoutTyping = list.filterNot { it is ChatItem.Typing }
            _items.value = result.fold(
                onSuccess = { r ->
                    withoutTyping + ChatItem.Bot(
                        id = nextId++,
                        text = r.answer?.takeIf { it.isNotBlank() } ?: "Mình chưa có câu trả lời, bạn thử hỏi lại nhé.",
                        proposals = r.proposals.orEmpty().map { ProposalUi(it) },
                        sources = r.toolTrace.orEmpty().filter { it.ok }.map { it.tool }.distinct(),
                        latencyMs = r.latencyMs ?: 0
                    )
                },
                onFailure = { e -> withoutTyping + ChatItem.Error(nextId++, errorMessage(e), text) }
            )
            _sending.value = false
        }
    }

    /** Các lượt hỏi–đáp trước đó (server không lưu trạng thái); bỏ qua lỗi và đề xuất. */
    private fun buildHistory(): List<ChatTurn> = list.mapNotNull {
        when (it) {
            is ChatItem.User -> ChatTurn("user", it.text)
            is ChatItem.Bot -> ChatTurn("assistant", it.text)
            else -> null
        }
    }.takeLast(12)

    private fun errorMessage(e: Throwable): String = when {
        e.message == "NOT_LOGGED_IN" -> "Bạn cần đăng nhập để trợ lý xem được vườn của bạn."
        e is HttpException && e.code() == 401 -> "Phiên đăng nhập đã hết hạn, hãy đăng nhập lại."
        e is HttpException && e.code() == 503 -> "Trợ lý chưa được cấu hình trên server (thiếu khóa OpenAI)."
        e is HttpException -> "Server trợ lý gặp lỗi (${e.code()}). Thử lại sau ít phút nhé."
        e is IOException -> "Không kết nối được tới trợ lý. Kiểm tra mạng hoặc server rồi thử lại."
        else -> "Có lỗi xảy ra: ${e.message ?: e.javaClass.simpleName}"
    }

    // ---------- đề xuất chăm sóc ----------

    fun acceptProposal(botId: Long, proposalId: String) {
        val p = findProposal(botId, proposalId) ?: return
        setProposalState(botId, proposalId, ProposalState.SAVING)
        viewModelScope.launch {
            val prop = p.proposal
            val type = CareTaskType.parse(prop.taskType)
            val ok = runCatching {
                val interval = prop.repeatIntervalDays
                if (interval != null && interval > 0) {
                    val due = Date(maxOf(prop.dueAtMs, System.currentTimeMillis() + 60_000))
                    val time = SimpleDateFormat("HH:mm", Locale.US).format(due)
                    val note = "Đề xuất bởi trợ lý Leafy: ${prop.reason}"
                    val id = PlantDetailRepository.saveSchedule(prop.plantId, null, type, prop.title, interval, time, due, note)
                    val ts = Timestamp(due)
                    CareReminderScheduler.schedule(getApplication(), CareSchedule(
                        id = id, plantId = prop.plantId, taskType = type.name, title = prop.title, startAt = ts,
                        repeatIntervalDays = interval, nextDueAt = ts, note = note, active = true
                    ), prop.plantName ?: "")
                    ProposalState.ADDED
                } else {
                    PlantDetailRepository.addLog(prop.plantId, type, prop.title, System.currentTimeMillis(),
                        "Thực hiện theo gợi ý của trợ lý Leafy")
                    ProposalState.DONE
                }
            }
            ok.onSuccess {
                setProposalState(botId, proposalId, it)
                _toast.value = if (it == ProposalState.ADDED) "Đã thêm \"${prop.title}\" vào lịch chăm sóc"
                               else "Đã ghi nhật ký chăm sóc cho ${prop.plantName ?: "cây"}"
            }.onFailure {
                setProposalState(botId, proposalId, ProposalState.FAILED)
                _toast.value = "Không lưu được: ${it.message}"
            }
        }
    }

    fun dismissProposal(botId: Long, proposalId: String) = setProposalState(botId, proposalId, ProposalState.DISMISSED)

    private fun findProposal(botId: Long, proposalId: String): ProposalUi? =
        (list.firstOrNull { it is ChatItem.Bot && it.id == botId } as? ChatItem.Bot)
            ?.proposals?.firstOrNull { it.proposal.proposalId == proposalId }

    private fun setProposalState(botId: Long, proposalId: String, state: ProposalState) {
        _items.value = list.map { item ->
            if (item is ChatItem.Bot && item.id == botId) item.copy(proposals = item.proposals.map {
                if (it.proposal.proposalId == proposalId) it.copy(state = state) else it
            }) else item
        }
    }
}
