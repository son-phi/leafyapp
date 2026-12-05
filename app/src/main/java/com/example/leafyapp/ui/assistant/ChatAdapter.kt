package com.example.leafyapp.ui.assistant

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.leafyapp.R
import com.example.leafyapp.data.model.CareTaskType
import com.example.leafyapp.databinding.ItemChatBotBinding
import com.example.leafyapp.databinding.ItemChatErrorBinding
import com.example.leafyapp.databinding.ItemChatProposalBinding
import com.example.leafyapp.databinding.ItemChatTypingBinding
import com.example.leafyapp.databinding.ItemChatUserBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ChatAdapter(
    private val onRetry: (ChatItem.Error) -> Unit,
    private val onAccept: (botId: Long, proposalId: String) -> Unit,
    private val onDismiss: (botId: Long, proposalId: String) -> Unit
) : ListAdapter<ChatItem, RecyclerView.ViewHolder>(Diff) {

    private var lastAnimated = -1

    override fun getItemViewType(position: Int) = when (getItem(position)) {
        is ChatItem.User -> TYPE_USER
        is ChatItem.Bot -> TYPE_BOT
        is ChatItem.Error -> TYPE_ERROR
        ChatItem.Typing -> TYPE_TYPING
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_USER -> UserVH(ItemChatUserBinding.inflate(inf, parent, false))
            TYPE_BOT -> BotVH(ItemChatBotBinding.inflate(inf, parent, false))
            TYPE_ERROR -> ErrorVH(ItemChatErrorBinding.inflate(inf, parent, false))
            else -> TypingVH(ItemChatTypingBinding.inflate(inf, parent, false))
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is ChatItem.User -> (holder as UserVH).bind(item)
            is ChatItem.Bot -> (holder as BotVH).bind(item)
            is ChatItem.Error -> (holder as ErrorVH).bind(item)
            ChatItem.Typing -> (holder as TypingVH).start()
        }
        if (position > lastAnimated) {
            lastAnimated = position
            holder.itemView.apply {
                alpha = 0f
                translationY = 24f * resources.displayMetrics.density
                animate().alpha(1f).translationY(0f).setDuration(280).setInterpolator(DecelerateInterpolator()).start()
            }
        }
    }

    override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
        (holder as? TypingVH)?.stop()
        super.onViewRecycled(holder)
    }

    override fun onViewDetachedFromWindow(holder: RecyclerView.ViewHolder) {
        (holder as? TypingVH)?.stop()
        super.onViewDetachedFromWindow(holder)
    }

    /** Gọi khi bắt đầu cuộc trò chuyện mới để hiệu ứng xuất hiện chạy lại từ đầu. */
    fun resetAnimation() { lastAnimated = -1 }

    // ---------- ViewHolders ----------

    class UserVH(private val b: ItemChatUserBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: ChatItem.User) { b.tvMessage.text = item.text }
    }

    inner class BotVH(private val b: ItemChatBotBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: ChatItem.Bot) {
            val ctx = b.root.context
            val accent = ContextCompat.getColor(ctx, R.color.leafy_primary)
            b.tvMessage.text = ChatMarkdown.render(item.text, accent, ctx.resources.displayMetrics.density)

            val labels = item.sources.mapNotNull { SOURCE_LABELS[it] }.distinct()
            b.tvSources.isVisible = labels.isNotEmpty()
            if (labels.isNotEmpty()) {
                val secs = if (item.latencyMs > 0) " · %.1fs".format(Locale.US, item.latencyMs / 1000f) else ""
                b.tvSources.text = ctx.getString(R.string.as_sources, labels.joinToString(", ")) + secs
            }

            b.proposalSection.isVisible = item.proposals.isNotEmpty()
            b.proposalContainer.removeAllViews()
            val inf = LayoutInflater.from(ctx)
            item.proposals.forEach { p ->
                val pb = ItemChatProposalBinding.inflate(inf, b.proposalContainer, false)
                bindProposal(pb, item.id, p)
                b.proposalContainer.addView(pb.root)
            }
        }
    }

    private fun bindProposal(pb: ItemChatProposalBinding, botId: Long, ui: ProposalUi) {
        val ctx = pb.root.context
        val p = ui.proposal
        val type = CareTaskType.parse(p.taskType)
        pb.ivType.setImageResource(TYPE_ICONS[type] ?: R.drawable.ic_heart)
        pb.tvTitle.text = p.title
        val repeat = p.repeatIntervalDays?.takeIf { it > 0 }
        val whenText = if (p.dueAtMs <= System.currentTimeMillis() + 15 * 60_000) ctx.getString(R.string.as_prop_now)
                       else SimpleDateFormat("HH:mm, dd/MM", Locale("vi")).format(Date(p.dueAtMs))
        pb.tvMeta.text = listOfNotNull(p.plantName, whenText, repeat?.let { ctx.getString(R.string.as_prop_repeat, it) })
            .joinToString("  ·  ")
        pb.tvReason.text = p.reason
        pb.tvReason.isVisible = p.reason.isNotBlank()
        pb.btnAccept.text = ctx.getString(if (repeat != null) R.string.as_prop_add else R.string.as_prop_done)

        val pending = ui.state == ProposalState.PENDING || ui.state == ProposalState.FAILED
        pb.actions.isVisible = pending || ui.state == ProposalState.SAVING
        pb.btnAccept.isEnabled = pending
        pb.btnDismiss.isEnabled = pending
        if (ui.state == ProposalState.SAVING) pb.btnAccept.text = ctx.getString(R.string.as_prop_saving)
        pb.btnAccept.setOnClickListener { onAccept(botId, p.proposalId) }
        pb.btnDismiss.setOnClickListener { onDismiss(botId, p.proposalId) }

        val (stateText, colorRes) = when (ui.state) {
            ProposalState.ADDED -> R.string.as_prop_added to R.color.leafy_primary
            ProposalState.DONE -> R.string.as_prop_logged to R.color.leafy_primary
            ProposalState.DISMISSED -> R.string.as_prop_dismissed to R.color.leafy_text_secondary
            ProposalState.FAILED -> R.string.as_prop_failed to R.color.leafy_danger
            else -> null to null
        }
        pb.tvState.isVisible = stateText != null
        if (stateText != null) {
            pb.tvState.setText(stateText)
            pb.tvState.setTextColor(ContextCompat.getColor(ctx, colorRes!!))
        }
        pb.root.alpha = if (ui.state == ProposalState.DISMISSED) 0.55f else 1f
    }

    inner class ErrorVH(private val b: ItemChatErrorBinding) : RecyclerView.ViewHolder(b.root) {
        fun bind(item: ChatItem.Error) {
            b.tvError.text = item.text
            b.btnRetry.setOnClickListener { onRetry(item) }
        }
    }

    class TypingVH(private val b: ItemChatTypingBinding) : RecyclerView.ViewHolder(b.root) {
        private val animators = mutableListOf<ValueAnimator>()
        private val handler = Handler(Looper.getMainLooper())
        private var step = 0
        private val rotate = object : Runnable {
            override fun run() {
                b.tvTyping.animate().alpha(0f).setDuration(150).withEndAction {
                    step = (step + 1) % TYPING_STEPS.size
                    b.tvTyping.text = TYPING_STEPS[step]
                    b.tvTyping.animate().alpha(1f).setDuration(150).start()
                }.start()
                handler.postDelayed(this, 2600)
            }
        }

        fun start() {
            stop()
            val lift = -6f * b.root.resources.displayMetrics.density
            listOf(b.dot1, b.dot2, b.dot3).forEachIndexed { i, dot ->
                animators += ObjectAnimator.ofFloat(dot, View.TRANSLATION_Y, 0f, lift, 0f).apply {
                    duration = 900
                    startDelay = i * 150L
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
            step = 0
            b.tvTyping.text = TYPING_STEPS[0]
            handler.postDelayed(rotate, 2600)
        }

        fun stop() {
            animators.forEach { it.cancel() }
            animators.clear()
            handler.removeCallbacks(rotate)
        }
    }

    private object Diff : DiffUtil.ItemCallback<ChatItem>() {
        override fun areItemsTheSame(a: ChatItem, b: ChatItem) = a.key == b.key
        override fun areContentsTheSame(a: ChatItem, b: ChatItem) = a == b
    }

    companion object {
        private const val TYPE_USER = 1
        private const val TYPE_BOT = 2
        private const val TYPE_ERROR = 3
        private const val TYPE_TYPING = 4

        private val TYPING_STEPS = listOf(
            "Leafy đang xem dữ liệu vườn", "Đang đọc số liệu cảm biến", "Đang đối chiếu ngưỡng của loài", "Đang soạn câu trả lời"
        )

        /** Tên tool phía server → nhãn dễ hiểu, để người dùng biết câu trả lời dựa trên dữ liệu nào. */
        private val SOURCE_LABELS = mapOf(
            "list_my_plants" to "danh sách cây",
            "get_plant_overview" to "hồ sơ cây",
            "get_sensor_summary" to "cảm biến IoT",
            "get_care_history" to "lịch sử chăm sóc",
            "assess_plant_health" to "đánh giá sức khỏe",
            "rank_plants_by_priority" to "xếp hạng ưu tiên",
            "get_species_care_guide" to "hướng dẫn loài",
            "get_disease_info" to "danh mục bệnh",
            "get_device_alerts" to "cảnh báo thiết bị"
        )

        private val TYPE_ICONS = mapOf(
            CareTaskType.WATERING to R.drawable.ic_water,
            CareTaskType.FERTILIZING to R.drawable.ic_fertilizer,
            CareTaskType.PRUNING to R.drawable.ic_cut,
            CareTaskType.SPRAYING to R.drawable.ic_mist,
            CareTaskType.HEALTH_CHECK to R.drawable.ic_heart,
            CareTaskType.OTHER to R.drawable.seedling_solid_full
        )
    }
}
