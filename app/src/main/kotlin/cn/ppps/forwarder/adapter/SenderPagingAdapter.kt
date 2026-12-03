package cn.ppps.forwarder.adapter

import android.annotation.SuppressLint
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.widget.PopupMenu
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import cn.ppps.forwarder.R
import cn.ppps.forwarder.adapter.SenderPagingAdapter.MyViewHolder
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.databinding.AdapterSendersCardViewListItemBinding
import cn.ppps.forwarder.utils.STATUS_OFF
import cn.ppps.forwarder.utils.TYPE_BARK
import cn.ppps.forwarder.utils.TYPE_DINGTALK_GROUP_ROBOT
import cn.ppps.forwarder.utils.TYPE_DINGTALK_INNER_ROBOT
import cn.ppps.forwarder.utils.TYPE_EMAIL
import cn.ppps.forwarder.utils.TYPE_FEISHU
import cn.ppps.forwarder.utils.TYPE_FEISHU_APP
import cn.ppps.forwarder.utils.TYPE_GOTIFY
import cn.ppps.forwarder.utils.TYPE_PUSHPLUS
import cn.ppps.forwarder.utils.TYPE_SERVERCHAN
import cn.ppps.forwarder.utils.TYPE_SMS
import cn.ppps.forwarder.utils.TYPE_SOCKET
import cn.ppps.forwarder.utils.TYPE_TELEGRAM
import cn.ppps.forwarder.utils.TYPE_URL_SCHEME
import cn.ppps.forwarder.utils.TYPE_WEBHOOK
import cn.ppps.forwarder.utils.TYPE_WEWORK_AGENT
import cn.ppps.forwarder.utils.TYPE_WEWORK_ROBOT

@Suppress("EmptyMethod")
class SenderPagingAdapter(private val itemClickListener: OnItemClickListener) :
    PagingDataAdapter<Sender, MyViewHolder>(diffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MyViewHolder {
        val binding = AdapterSendersCardViewListItemBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return MyViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MyViewHolder, position: Int) {
        val item = getItem(position) ?: return
        val ctx = holder.itemView.context

        holder.binding.ivImage.setImageResource(item.imageId)
        holder.binding.tvName.text = item.name
        holder.binding.tvTypeBadge.setText(resolveTypeLabelRes(item.type))

        val isEnabled = item.status != STATUS_OFF
        val contentAlpha = if (isEnabled) 1f else 0.58f
        holder.binding.flSenderIcon.alpha = contentAlpha
        holder.binding.llSenderInfo.alpha = contentAlpha

        // Direct MaterialSwitch (clear listener before updating checked state)
        holder.binding.switchSenderEnabled.setOnCheckedChangeListener(null)
        holder.binding.switchSenderEnabled.isChecked = isEnabled
        holder.binding.switchSenderEnabled.setOnCheckedChangeListener { _, checked ->
            itemClickListener.onToggleStatus(item, checked)
        }

        // Card tap -> Edit
        holder.binding.cardView.setOnClickListener {
            itemClickListener.onEditClicked(item)
        }

        // Overflow menu (Edit / Copy / Delete)
        holder.binding.btnMore.setOnClickListener { anchor ->
            val popup = PopupMenu(ctx, anchor)
            popup.menu.add(0, MENU_EDIT, 0, R.string.ui_action_edit)
            popup.menu.add(0, MENU_CLONE, 1, R.string.ui_action_clone)
            popup.menu.add(0, MENU_DELETE, 2, R.string.ui_action_delete)
            popup.setOnMenuItemClickListener { menuItem ->
                when (menuItem.itemId) {
                    MENU_EDIT -> {
                        itemClickListener.onEditClicked(item)
                        true
                    }

                    MENU_CLONE -> {
                        itemClickListener.onCloneClicked(item)
                        true
                    }

                    MENU_DELETE -> {
                        itemClickListener.onDeleteClicked(item)
                        true
                    }

                    else -> false
                }
            }
            popup.show()
        }
    }

    class MyViewHolder(val binding: AdapterSendersCardViewListItemBinding) : RecyclerView.ViewHolder(binding.root)

    interface OnItemClickListener {
        fun onEditClicked(item: Sender)
        fun onCloneClicked(item: Sender)
        fun onDeleteClicked(item: Sender)
        fun onToggleStatus(item: Sender, enabled: Boolean)
        fun onItemRemove(view: View?, id: Int) {}
    }

    companion object {
        private const val MENU_EDIT = 1
        private const val MENU_CLONE = 2
        private const val MENU_DELETE = 3

        fun resolveTypeLabelRes(type: Int): Int = when (type) {
            TYPE_DINGTALK_GROUP_ROBOT -> R.string.dingtalk_robot
            TYPE_EMAIL -> R.string.email
            TYPE_BARK -> R.string.bark
            TYPE_WEBHOOK -> R.string.webhook
            TYPE_WEWORK_ROBOT -> R.string.wework_robot
            TYPE_WEWORK_AGENT -> R.string.wework_agent
            TYPE_SERVERCHAN -> R.string.server_chan
            TYPE_TELEGRAM -> R.string.telegram
            TYPE_SMS -> R.string.sms_menu
            TYPE_FEISHU -> R.string.feishu
            TYPE_PUSHPLUS -> R.string.pushplus
            TYPE_GOTIFY -> R.string.gotify
            TYPE_DINGTALK_INNER_ROBOT -> R.string.dingtalk_inner_robot
            TYPE_FEISHU_APP -> R.string.feishu_app
            TYPE_URL_SCHEME -> R.string.url_scheme
            TYPE_SOCKET -> R.string.socket
            else -> R.string.menu_senders
        }

        var diffCallback: DiffUtil.ItemCallback<Sender> = object : DiffUtil.ItemCallback<Sender>() {
            override fun areItemsTheSame(oldItem: Sender, newItem: Sender): Boolean {
                return oldItem.id == newItem.id
            }

            @SuppressLint("DiffUtilEquals")
            override fun areContentsTheSame(oldItem: Sender, newItem: Sender): Boolean {
                return oldItem == newItem
            }
        }
    }
}
