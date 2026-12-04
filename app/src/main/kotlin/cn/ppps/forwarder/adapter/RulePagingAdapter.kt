package cn.ppps.forwarder.adapter

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.ContextCompat
import androidx.paging.PagingDataAdapter
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import cn.ppps.forwarder.R
import cn.ppps.forwarder.adapter.RulePagingAdapter.MyViewHolder
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.databinding.AdapterRulesCardViewListItemBinding
import cn.ppps.forwarder.utils.CHECK_SIM_SLOT_1
import cn.ppps.forwarder.utils.CHECK_SIM_SLOT_2
import cn.ppps.forwarder.utils.SENDER_LOGIC_UNTIL_FAIL
import cn.ppps.forwarder.utils.SENDER_LOGIC_UNTIL_SUCCESS
import cn.ppps.forwarder.utils.STATUS_OFF

@Suppress("EmptyMethod")
class RulePagingAdapter(private val itemClickListener: OnItemClickListener) :
    PagingDataAdapter<Rule, MyViewHolder>(diffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MyViewHolder {
        val binding = AdapterRulesCardViewListItemBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return MyViewHolder(binding)
    }

    override fun onBindViewHolder(holder: MyViewHolder, position: Int) {
        val item = getItem(position) ?: return
        val ctx = holder.itemView.context

        // Category icon container tint
        val (iconBgRes, iconFgRes) = when (item.type) {
            "call" -> R.color.cat_call_container to R.color.cat_call_on
            "app" -> R.color.cat_app_container to R.color.cat_app_on
            else -> R.color.cat_sms_container to R.color.cat_sms_on
        }
        holder.binding.flRuleIcon.backgroundTintList =
            ColorStateList.valueOf(ContextCompat.getColor(ctx, iconBgRes))
        holder.binding.ivRuleImage.setImageResource(item.imageId)
        holder.binding.ivRuleImage.imageTintList =
            ColorStateList.valueOf(ContextCompat.getColor(ctx, iconFgRes))

        // Headline & IF match condition (hide duplicate IF row when custom title is empty)
        val customTitle = item.title.trim()
        val autoMatch = item.getName(false).trim()
        val density = ctx.resources.displayMetrics.density
        val thenParams = holder.binding.llRuleThenRow.layoutParams as? ViewGroup.MarginLayoutParams
        if (customTitle.isNotEmpty()) {
            holder.binding.tvRuleTitle.text = customTitle
            holder.binding.llRuleIfRow.visibility = View.VISIBLE
            holder.binding.tvRuleMatch.text = autoMatch
            if (thenParams != null && thenParams.topMargin != (6 * density).toInt()) {
                thenParams.topMargin = (6 * density).toInt()
                holder.binding.llRuleThenRow.layoutParams = thenParams
            }
        } else {
            holder.binding.tvRuleTitle.text = autoMatch
            holder.binding.llRuleIfRow.visibility = View.GONE
            if (thenParams != null && thenParams.topMargin != 0) {
                thenParams.topMargin = 0
                holder.binding.llRuleThenRow.layoutParams = thenParams
            }
        }

        // Metadata badges
        val simText = if (item.type != "app") {
            when (item.simSlot) {
                CHECK_SIM_SLOT_1 -> "SIM1"
                CHECK_SIM_SLOT_2 -> "SIM2"
                else -> ""
            }
        } else ""
        val hasTemplate = item.smsTemplate.isNotBlank()
        val hasRegex = item.regexReplace.isNotBlank()
        val hasSilent = item.silentPeriodStart != item.silentPeriodEnd

        holder.binding.tvBadgeSim.visibility = if (simText.isNotEmpty()) View.VISIBLE else View.GONE
        if (simText.isNotEmpty()) holder.binding.tvBadgeSim.text = simText
        holder.binding.tvBadgeTemplate.visibility = if (hasTemplate) View.VISIBLE else View.GONE
        holder.binding.tvBadgeRegex.visibility = if (hasRegex) View.VISIBLE else View.GONE
        holder.binding.tvBadgeSilent.visibility = if (hasSilent) View.VISIBLE else View.GONE
        holder.binding.llRuleBadges.visibility =
            if (simText.isNotEmpty() || hasTemplate || hasRegex || hasSilent) View.VISIBLE else View.GONE

        // Direct MaterialSwitch (clear listener before setting checked to avoid recycled triggers)
        holder.binding.switchRuleEnabled.setOnCheckedChangeListener(null)
        holder.binding.switchRuleEnabled.isChecked = item.statusChecked
        holder.binding.switchRuleEnabled.setOnCheckedChangeListener { _, isChecked ->
            itemClickListener.onToggleStatus(item, isChecked)
        }

        // Visual dimming when disabled
        val contentAlpha = if (item.statusChecked) 1f else 0.6f
        holder.binding.flRuleIcon.alpha = contentAlpha
        holder.binding.tvRuleTitle.alpha = contentAlpha
        holder.binding.layoutFlowBox.alpha = contentAlpha

        // THEN target channel pills (inflated from Activity context, never App.context!)
        holder.binding.layoutSenders.removeAllViews()
        val inflater = LayoutInflater.from(ctx)
        if (item.senderList.isEmpty()) {
            val emptyTv = TextView(ctx).apply {
                text = ctx.getString(R.string.ui_rules_then_empty)
                textSize = 11.5f
                setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface_variant))
            }
            holder.binding.layoutSenders.addView(emptyTv)
        } else {
            for (sender in item.senderList) {
                val pillView = inflater.inflate(R.layout.item_sender, holder.binding.layoutSenders, false) as LinearLayout
                val ivSenderImage = pillView.findViewById<ImageView>(R.id.iv_sender_image)
                val tvSenderName = pillView.findViewById<TextView>(R.id.tv_sender_name)
                ivSenderImage.setImageResource(sender.imageId)
                tvSenderName.text = sender.name
                if (sender.status == STATUS_OFF) {
                    pillView.alpha = 0.55f
                    tvSenderName.setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface_variant))
                }
                holder.binding.layoutSenders.addView(pillView)
            }

            if (item.senderList.size > 1 && item.senderLogic != "ALL") {
                val logicRes = when (item.senderLogic) {
                    SENDER_LOGIC_UNTIL_FAIL -> R.string.ui_rules_logic_until_fail
                    SENDER_LOGIC_UNTIL_SUCCESS -> R.string.ui_rules_logic_until_success
                    else -> 0
                }
                if (logicRes != 0) {
                    val badge = TextView(ctx).apply {
                        background = ContextCompat.getDrawable(ctx, R.drawable.bg_pill_badge)
                        backgroundTintList = ColorStateList.valueOf(
                            ContextCompat.getColor(ctx, R.color.md_secondary_container)
                        )
                        setTextColor(ContextCompat.getColor(ctx, R.color.md_on_secondary_container))
                        textSize = 10.5f
                        setPadding((6 * density).toInt(), (2 * density).toInt(), (6 * density).toInt(), (2 * density).toInt())
                        setText(logicRes)
                    }
                    holder.binding.layoutSenders.addView(badge)
                }
            }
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

    class MyViewHolder(val binding: AdapterRulesCardViewListItemBinding) : RecyclerView.ViewHolder(binding.root)

    interface OnItemClickListener {
        fun onEditClicked(item: Rule)
        fun onCloneClicked(item: Rule)
        fun onDeleteClicked(item: Rule)
        fun onToggleStatus(item: Rule, enabled: Boolean)
        fun onItemRemove(view: View?, id: Int) {}
    }

    companion object {
        private const val MENU_EDIT = 1
        private const val MENU_CLONE = 2
        private const val MENU_DELETE = 3

        var diffCallback: DiffUtil.ItemCallback<Rule> = object : DiffUtil.ItemCallback<Rule>() {
            override fun areItemsTheSame(oldItem: Rule, newItem: Rule): Boolean {
                return oldItem.id == newItem.id
            }

            @SuppressLint("DiffUtilEquals")
            override fun areContentsTheSame(oldItem: Rule, newItem: Rule): Boolean {
                return oldItem == newItem
            }
        }
    }
}
