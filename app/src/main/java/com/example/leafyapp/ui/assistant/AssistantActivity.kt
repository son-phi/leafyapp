package com.example.leafyapp.ui.assistant

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import com.example.leafyapp.R
import com.example.leafyapp.databinding.ActivityAssistantBinding
import com.example.leafyapp.databinding.ItemChatSuggestionBinding
import com.google.android.material.snackbar.Snackbar

/** Màn hình trò chuyện với trợ lý chăm sóc cây (LLM, dữ liệu lấy từ Firebase qua backend). */
class AssistantActivity : AppCompatActivity() {

    private lateinit var b: ActivityAssistantBinding
    private val vm: AssistantViewModel by viewModels()
    private lateinit var adapter: ChatAdapter
    private var haloAnim: AnimatorSet? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityAssistantBinding.inflate(layoutInflater)
        setContentView(b.root)

        b.btnBack.setOnClickListener { finish() }
        b.btnNewChat.setOnClickListener {
            adapter.resetAnimation()
            vm.newConversation()
        }

        adapter = ChatAdapter(
            onRetry = vm::retry,
            onAccept = vm::acceptProposal,
            onDismiss = vm::dismissProposal
        )
        b.rvChat.layoutManager = LinearLayoutManager(this).apply { stackFromEnd = true }
        b.rvChat.adapter = adapter
        b.rvChat.itemAnimator?.changeDuration = 120
        // Bàn phím mở → danh sách co lại, giữ tin cuối trong tầm nhìn
        b.rvChat.addOnLayoutChangeListener { _, _, _, _, bottom, _, _, _, oldBottom ->
            if (bottom < oldBottom) scrollToEnd()
        }

        setupSuggestions()
        setupInput()

        vm.items.observe(this) { items ->
            val grew = items.size > adapter.itemCount
            adapter.submitList(items) { if (grew) scrollToEnd() }
            showWelcome(items.isEmpty())
            renderFollowUps(items)
        }
        vm.sending.observe(this) { sending ->
            b.tvStatus.setText(if (sending) R.string.as_subtitle_thinking else R.string.as_subtitle)
            updateSendEnabled()
        }
        vm.toast.observe(this) { msg ->
            if (msg != null) {
                Snackbar.make(b.root, msg, Snackbar.LENGTH_SHORT).setAnchorView(b.etMessage).show()
                vm.consumeToast()
            }
        }

        if (savedInstanceState == null) {
            intent.getStringExtra(EXTRA_PROMPT)?.let { prompt ->
                if (intent.getBooleanExtra(EXTRA_AUTO_SEND, false)) vm.send(prompt)
                else b.etMessage.setText(prompt).also { b.etMessage.setSelection(prompt.length) }
            }
        }
    }

    private fun setupSuggestions() {
        val items = listOf(
            Triple(b.sugg1, R.string.as_sugg_priority to R.string.as_sugg_priority_sub, R.drawable.list_check_solid_full),
            Triple(b.sugg2, R.string.as_sugg_sensor to R.string.as_sugg_sensor_sub, R.drawable.ic_water_drop),
            Triple(b.sugg3, R.string.as_sugg_alert to R.string.as_sugg_alert_sub, R.drawable.ic_warning_triangle),
            Triple(b.sugg4, R.string.as_sugg_water to R.string.as_sugg_water_sub, R.drawable.ic_fertilizer)
        )
        items.forEach { (view: ItemChatSuggestionBinding, texts, icon) ->
            view.tvTitle.setText(texts.first)
            view.tvSub.setText(texts.second)
            view.ivIcon.setImageResource(icon)
            view.root.setOnClickListener { vm.send(getString(texts.first)) }
        }
    }

    private fun setupInput() {
        b.etMessage.doAfterTextChanged { updateSendEnabled() }
        b.etMessage.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEND) { sendFromInput(); true } else false
        }
        b.btnSend.setOnClickListener {
            it.animate().scaleX(0.85f).scaleY(0.85f).setDuration(90).withEndAction {
                it.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
            }.start()
            sendFromInput()
        }
    }

    private fun sendFromInput() {
        val text = b.etMessage.text?.toString().orEmpty()
        if (text.isBlank() || vm.sending.value == true) return
        vm.send(text)
        b.etMessage.text?.clear()
    }

    private fun updateSendEnabled() {
        b.btnSend.isEnabled = !b.etMessage.text.isNullOrBlank() && vm.sending.value != true
    }

    private fun scrollToEnd() {
        val last = adapter.itemCount - 1
        if (last >= 0) b.rvChat.post { b.rvChat.smoothScrollToPosition(last) }
    }

    private fun showWelcome(show: Boolean) {
        if (b.welcome.isVisible == show) {
            if (show) startHalo()
            return
        }
        if (show) {
            b.welcome.alpha = 0f
            b.welcome.isVisible = true
            b.welcome.animate().alpha(1f).setDuration(250).start()
            startHalo()
        } else {
            haloAnim?.cancel()
            b.welcome.animate().alpha(0f).setDuration(180).withEndAction { b.welcome.isVisible = false }.start()
        }
    }

    /** Vầng sáng "thở" quanh avatar ở màn chào. */
    private fun startHalo() {
        if (haloAnim?.isRunning == true) return
        val halo = b.welcomeHalo
        haloAnim = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(halo, View.SCALE_X, 0.85f, 1.1f).apply { repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE },
                ObjectAnimator.ofFloat(halo, View.SCALE_Y, 0.85f, 1.1f).apply { repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE },
                ObjectAnimator.ofFloat(halo, View.ALPHA, 0.35f, 0.12f).apply { repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE }
            )
            duration = 1400
            start()
        }
    }

    /** Gợi ý hỏi tiếp, chỉ hiện khi tin cuối là câu trả lời của trợ lý. */
    private fun renderFollowUps(items: List<ChatItem>) {
        val show = items.lastOrNull() is ChatItem.Bot
        if (b.followUps.isVisible != show) b.followUps.isVisible = show
        if (!show || b.followUpContainer.childCount > 0) return
        listOf(R.string.as_follow_why, R.string.as_follow_plan, R.string.as_follow_priority).forEach { res ->
            val chip = LayoutInflater.from(this).inflate(R.layout.item_chat_chip, b.followUpContainer, false) as TextView
            chip.setText(res)
            chip.setOnClickListener { vm.send(getString(res)) }
            b.followUpContainer.addView(chip)
        }
    }

    override fun onDestroy() {
        haloAnim?.cancel()
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_PROMPT = "prompt"
        private const val EXTRA_AUTO_SEND = "auto_send"

        fun intent(context: Context, prompt: String? = null, autoSend: Boolean = false): Intent =
            Intent(context, AssistantActivity::class.java)
                .putExtra(EXTRA_PROMPT, prompt)
                .putExtra(EXTRA_AUTO_SEND, autoSend)
    }
}
