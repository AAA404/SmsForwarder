package cn.ppps.forwarder.adapter

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import cn.ppps.forwarder.App
import cn.ppps.forwarder.App.Companion.CALL_TYPE_MAP
import cn.ppps.forwarder.App.Companion.FORWARD_STATUS_MAP
import cn.ppps.forwarder.R
import cn.ppps.forwarder.adapter.MsgPagingAdapter.MyViewHolder
import cn.ppps.forwarder.database.entity.LogsDetail
import cn.ppps.forwarder.database.entity.Msg
import cn.ppps.forwarder.database.entity.MsgAndLogs
import cn.ppps.forwarder.databinding.AdapterLogsCardViewListItemBinding
import com.xuexiang.xutil.data.DateUtils

@Suppress("EmptyMethod")
class MsgPagingAdapter(private val itemClickListener: OnItemClickListener) :
    PagingDataAdapter<MsgAndLogs, MyViewHolder>(diffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MyViewHolder {
        val binding = AdapterLogsCardViewListItemBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return MyViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MyViewHolder, position: Int) {
        val item = getItem(position) ?: return
        val ctx = holder.itemView.context
        val msg = item.msg

        // Category pill styling (SMS / Call / App)
        val (catLabelRes, catBgRes, catTextRes) = when (msg.type) {
            "call" -> Triple(R.string.ui_logs_cat_call, R.color.cat_call_container, R.color.cat_call_on)
            "app" -> Triple(R.string.ui_logs_cat_app, R.color.cat_app_container, R.color.cat_app_on)
            else -> Triple(R.string.ui_logs_cat_sms, R.color.cat_sms_container, R.color.cat_sms_on)
        }
        holder.binding.tvCategoryBadge.setText(catLabelRes)
        holder.binding.tvCategoryBadge.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(ctx, catBgRes))
        holder.binding.tvCategoryBadge.setTextColor(ContextCompat.getColor(ctx, catTextRes))

        // Optional SIM badge for SMS / Call
        val simLabel = resolveSimBadgeLabel(msg)
        if (simLabel.isNotEmpty()) {
            holder.binding.tvSimBadge.visibility = View.VISIBLE
            holder.binding.tvSimBadge.text = simLabel
        } else {
            holder.binding.tvSimBadge.visibility = View.GONE
        }

        holder.binding.tvFrom.text = resolveDisplayTitle(msg)
        holder.binding.tvTime.text = DateUtils.getFriendlyTimeSpanByNow(msg.time)
        holder.binding.tvContent.text = msg.content.trim()

        // Delivery status chips inflated from Activity context (never App.context!)
        holder.binding.layoutLogs.removeAllViews()
        if (item.logsList.isEmpty()) {
            holder.binding.layoutLogsContainer.visibility = View.GONE
        } else {
            holder.binding.layoutLogsContainer.visibility = View.VISIBLE
            val inflater = LayoutInflater.from(ctx)
            for (logs in item.logsList) {
                val chipView = inflater.inflate(R.layout.item_logs, holder.binding.layoutLogs, false) as LinearLayout
                val ivSenderImage = chipView.findViewById<ImageView>(R.id.iv_sender_image)
                val tvSenderName = chipView.findViewById<TextView>(R.id.tv_sender_name)
                val tvSenderStatus = chipView.findViewById<TextView>(R.id.tv_sender_status)

                val (bgColorRes, textColorRes) = when (logs.forwardStatus) {
                    2 -> R.color.status_success_container to R.color.status_success_on
                    1 -> R.color.status_warning_container to R.color.status_warning_on
                    else -> R.color.status_error_container to R.color.status_error_on
                }
                val bgColor = ContextCompat.getColor(ctx, bgColorRes)
                val textColor = ContextCompat.getColor(ctx, textColorRes)

                chipView.backgroundTintList = ColorStateList.valueOf(bgColor)
                ivSenderImage.setImageResource(logs.senderImageId)
                tvSenderName.text = logs.senderName.ifBlank { "-" }
                tvSenderName.setTextColor(textColor)
                val statusLabel = FORWARD_STATUS_MAP[logs.forwardStatus] ?: ""
                tvSenderStatus.text = if (statusLabel.isNotEmpty()) "· $statusLabel" else ""
                tvSenderStatus.setTextColor(textColor)

                chipView.setOnClickListener { view: View? ->
                    itemClickListener.onLogsClicked(view, logs)
                }
                holder.binding.layoutLogs.addView(chipView)
            }
        }

        holder.binding.cardView.setOnClickListener { view: View? ->
            itemClickListener.onItemClicked(view, item)
        }
    }

    class MyViewHolder(val binding: AdapterLogsCardViewListItemBinding) : RecyclerView.ViewHolder(binding.root)

    interface OnItemClickListener {
        fun onItemClicked(view: View?, item: MsgAndLogs)
        fun onLogsClicked(view: View?, item: LogsDetail)
        fun onItemRemove(view: View?, id: Int)
    }

    companion object {
        fun resolveAppName(packageName: String): String {
            if (packageName.isBlank()) return ""
            App.UserAppList.firstOrNull { it.packageName == packageName }?.name?.let {
                if (it.isNotBlank()) return it
            }
            App.SystemAppList.firstOrNull { it.packageName == packageName }?.name?.let {
                if (it.isNotBlank()) return it
            }
            return ""
        }

        fun resolveDisplayTitle(msg: Msg): String {
            return when (msg.type) {
                "app" -> {
                    val appName = resolveAppName(msg.from)
                    val notifTitle = msg.simInfo.trim()
                    val parts = listOf(appName, notifTitle).filter { it.isNotBlank() }.distinct()
                    if (parts.isNotEmpty()) parts.joinToString(" · ") else msg.from
                }

                "call" -> {
                    val callLabel = CALL_TYPE_MAP[msg.callType.toString()].orEmpty().trim()
                    if (callLabel.isNotEmpty() && msg.from.isNotBlank()) {
                        "$callLabel · ${msg.from}"
                    } else {
                        msg.from.ifBlank { callLabel }
                    }
                }

                else -> msg.from
            }
        }

        fun resolveSimBadgeLabel(msg: Msg): String {
            if (msg.type == "app") return ""
            return when {
                msg.simSlot == 0 -> "SIM1"
                msg.simSlot == 1 -> "SIM2"
                msg.simInfo.replace("-", "").startsWith("SIM1", ignoreCase = true) -> "SIM1"
                msg.simInfo.replace("-", "").startsWith("SIM2", ignoreCase = true) -> "SIM2"
                else -> ""
            }
        }

        var diffCallback: DiffUtil.ItemCallback<MsgAndLogs> = object : DiffUtil.ItemCallback<MsgAndLogs>() {
            override fun areItemsTheSame(oldItem: MsgAndLogs, newItem: MsgAndLogs): Boolean {
                return oldItem.msg.id == newItem.msg.id
            }

            @SuppressLint("DiffUtilEquals")
            override fun areContentsTheSame(oldItem: MsgAndLogs, newItem: MsgAndLogs): Boolean {
                return oldItem.msg == newItem.msg && oldItem.logsList == newItem.logsList
            }
        }
    }
}
