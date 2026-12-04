package cn.ppps.forwarder.fragment

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.paging.LoadState
import androidx.recyclerview.widget.LinearLayoutManager
import cn.ppps.forwarder.App.Companion.FORWARD_STATUS_MAP
import cn.ppps.forwarder.R
import cn.ppps.forwarder.activity.MainActivity
import cn.ppps.forwarder.adapter.MsgPagingAdapter
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.database.entity.LogsDetail
import cn.ppps.forwarder.database.entity.MsgAndLogs
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.viewmodel.BaseViewModelFactory
import cn.ppps.forwarder.database.viewmodel.MsgViewModel
import cn.ppps.forwarder.databinding.FragmentLogsBinding
import cn.ppps.forwarder.service.ForegroundService
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendUtils
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.XToastUtils
import cn.ppps.forwarder.utils.root.FreezeState
import cn.ppps.forwarder.utils.root.RootKeepAliveManager
import cn.ppps.forwarder.utils.root.RootKeepAliveStatus
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.datepicker.MaterialDatePicker
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.timepicker.MaterialTimePicker
import com.google.android.material.timepicker.TimeFormat
import com.scwang.smartrefresh.layout.api.RefreshLayout
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xui.widget.actionbar.TitleBar
import com.xuexiang.xutil.data.DateUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@Suppress("PrivatePropertyName")
@Page(name = "转发日志")
class LogsFragment : BaseFragment<FragmentLogsBinding?>(), MsgPagingAdapter.OnItemClickListener {

    private val TAG: String = LogsFragment::class.java.simpleName
    private var adapter = MsgPagingAdapter(this)
    private val viewModel by viewModels<MsgViewModel> { BaseViewModelFactory(context) }
    private var currentType: String = MsgViewModel.TYPE_ALL

    // 日志筛选状态
    private var currentFilter: MutableMap<String, Any> = mutableMapOf()
    private var keepAliveStatusJob: Job? = null
    private var detailSheet: BottomSheetDialog? = null
    private var activeDialog: AlertDialog? = null

    override fun viewBindingInflate(
        inflater: LayoutInflater,
        container: ViewGroup,
    ): FragmentLogsBinding {
        return FragmentLogsBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? = null

    override fun initViews() {
        val b = binding ?: return
        b.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerView.isFocusableInTouchMode = false
        b.recyclerView.adapter = adapter

        b.cgLogType.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val nextType = when (checkedId) {
                R.id.chip_type_sms -> "sms"
                R.id.chip_type_call -> "call"
                R.id.chip_type_app -> "app"
                else -> MsgViewModel.TYPE_ALL
            }
            if (nextType != currentType) {
                currentType = nextType
                currentFilter = mutableMapOf()
                updateFilterUi()
                reloadData()
            }
        }

        b.chipActiveFilter.setOnClickListener {
            clearActiveFilter()
        }

        b.btnEmptyClearFilter.setOnClickListener {
            clearActiveFilter()
        }

        b.btnFilter.setOnClickListener {
            showLogsFilterDialog()
        }

        b.btnClear.setOnClickListener {
            confirmClearLogs()
        }

        b.cardKeepAliveBanner.setOnClickListener {
            (activity as? MainActivity)?.openKeepAliveSettings()
        }

        updateFilterUi()
    }

    override fun initListeners() {
        val b = binding ?: return

        adapter.addLoadStateListener { loadStates ->
            val currentBinding = binding ?: return@addLoadStateListener
            val isEmpty = loadStates.refresh is LoadState.NotLoading && adapter.itemCount == 0
            currentBinding.layoutEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
            if (isEmpty) {
                val filtered = hasActiveFilter()
                currentBinding.tvEmptySubtitle.setText(
                    if (filtered) R.string.ui_logs_empty_filtered_subtitle else R.string.ui_logs_empty_subtitle
                )
                currentBinding.btnEmptyClearFilter.visibility = if (filtered) View.VISIBLE else View.GONE
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.setType(currentType).setFilter(currentFilter).allMsg.collectLatest {
                adapter.submitData(it)
            }
        }

        b.refreshLayout.setOnRefreshListener { refreshLayout: RefreshLayout ->
            refreshKeepAliveBanner()
            adapter.refresh()
            refreshLayout.finishRefresh(300)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshKeepAliveBanner()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            refreshKeepAliveBanner()
        }
    }

    override fun onDestroyView() {
        keepAliveStatusJob?.cancel()
        keepAliveStatusJob = null
        activeDialog?.dismiss()
        activeDialog = null
        detailSheet?.dismiss()
        detailSheet = null
        dismissActiveDateTimePickers()
        super.onDestroyView()
    }

    private fun refreshKeepAliveBanner() {
        if (binding == null) return
        val ctx = context ?: return
        keepAliveStatusJob?.cancel()

        if (!SettingUtils.enableRootKeepAlive) {
            if (ForegroundService.isRunning) {
                applyKeepAliveBannerStyle(
                    bgColorRes = R.color.md_surface_container_low,
                    fgColorRes = R.color.md_on_surface_variant,
                    text = getString(R.string.ui_logs_keepalive_fgs)
                )
            } else {
                applyKeepAliveBannerStyle(
                    bgColorRes = R.color.status_warning_container,
                    fgColorRes = R.color.status_warning_on,
                    text = getString(R.string.ui_logs_keepalive_stopped)
                )
            }
            return
        }

        val appCtx = ctx.applicationContext
        keepAliveStatusJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val status: RootKeepAliveStatus = RootKeepAliveManager.queryStatus(appCtx, useRoot = true)
                if (!isAdded || binding == null) return@launch
                bindRootKeepAliveBanner(status)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "refreshKeepAliveBanner failed: ${t.message}")
            }
        }
    }

    private fun bindRootKeepAliveBanner(status: RootKeepAliveStatus) {
        when {
            !status.rootGranted -> {
                applyKeepAliveBannerStyle(
                    bgColorRes = R.color.status_error_container,
                    fgColorRes = R.color.status_error_on,
                    text = getString(R.string.ui_logs_keepalive_error_denied)
                )
            }

            status.freezeState == FreezeState.FROZEN -> {
                applyKeepAliveBannerStyle(
                    bgColorRes = R.color.status_warning_container,
                    fgColorRes = R.color.status_warning_on,
                    text = getString(R.string.ui_logs_keepalive_warn_frozen)
                )
            }

            SettingUtils.enableRootWatchdog && !status.watchdogRunning -> {
                applyKeepAliveBannerStyle(
                    bgColorRes = R.color.status_warning_container,
                    fgColorRes = R.color.status_warning_on,
                    text = getString(R.string.ui_logs_keepalive_warn_watchdog)
                )
            }

            status.oemDeepSleepNetworkCut == true -> {
                applyKeepAliveBannerStyle(
                    bgColorRes = R.color.status_warning_container,
                    fgColorRes = R.color.status_warning_on,
                    text = getString(R.string.ui_logs_keepalive_warn_deepsleep)
                )
            }

            else -> {
                val oom = status.oomScoreAdj
                val healthyText = when {
                    oom != null && status.oemHansKeepAliveActive == true ->
                        getString(R.string.ui_logs_keepalive_healthy_hans, oom)

                    oom != null ->
                        getString(R.string.ui_logs_keepalive_healthy, oom)

                    else ->
                        getString(R.string.ui_logs_keepalive_healthy_simple)
                }
                applyKeepAliveBannerStyle(
                    bgColorRes = R.color.status_success_container,
                    fgColorRes = R.color.status_success_on,
                    text = healthyText
                )
            }
        }
    }

    private fun applyKeepAliveBannerStyle(bgColorRes: Int, fgColorRes: Int, text: String) {
        val b = binding ?: return
        val ctx = context ?: return
        val bgColor = ContextCompat.getColor(ctx, bgColorRes)
        val fgColor = ContextCompat.getColor(ctx, fgColorRes)
        b.cardKeepAliveBanner.setCardBackgroundColor(bgColor)
        b.tvKeepAliveSummary.text = text
        b.tvKeepAliveSummary.setTextColor(fgColor)
        b.ivKeepAliveIcon.imageTintList = ColorStateList.valueOf(fgColor)
        b.ivKeepAliveArrow.imageTintList = ColorStateList.valueOf(fgColor)
    }

    private fun confirmClearLogs() {
        val hasFilter = hasActiveFilter()
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.ui_logs_action_clear)
            .setMessage(if (!hasFilter) R.string.delete_type_log_tips else R.string.delete_filter_log_tips)
            .setPositiveButton(R.string.lab_yes) { _, _ ->
                try {
                    Log.d(TAG, "deleteAll, currentType:$currentType, currentFilter:$currentFilter")
                    viewModel.setType(currentType).setFilter(currentFilter).deleteAll()
                    reloadData()
                    XToastUtils.success(
                        if (!hasFilter) R.string.delete_type_log_toast else R.string.delete_filter_log_toast
                    )
                } catch (e: Exception) {
                    e.message?.let { XToastUtils.error(it) }
                }
            }
            .setNegativeButton(R.string.lab_no, null)
            .show()
    }

    @SuppressLint("InflateParams")
    override fun onItemClicked(view: View?, item: MsgAndLogs) {
        Log.d(TAG, "item: $item")
        val ctx = requireContext()
        val sheet = BottomSheetDialog(ctx)
        val contentView = LayoutInflater.from(ctx).inflate(R.layout.dialog_log_detail_sheet, null)
        val msg = item.msg

        val tvCategory = contentView.findViewById<TextView>(R.id.tv_detail_category)
        val tvSim = contentView.findViewById<TextView>(R.id.tv_detail_sim)
        val tvTime = contentView.findViewById<TextView>(R.id.tv_detail_time)
        val tvTitle = contentView.findViewById<TextView>(R.id.tv_detail_title)
        val tvSubsource = contentView.findViewById<TextView>(R.id.tv_detail_subsource)
        val tvContent = contentView.findViewById<TextView>(R.id.tv_detail_content)
        val btnCopy = contentView.findViewById<MaterialButton>(R.id.btn_copy_content)
        val btnRematch = contentView.findViewById<MaterialButton>(R.id.btn_rematch)
        val tvDeliveryHeader = contentView.findViewById<TextView>(R.id.tv_delivery_header)
        val llDeliveryList = contentView.findViewById<LinearLayout>(R.id.ll_delivery_list)
        val tvNoDelivery = contentView.findViewById<TextView>(R.id.tv_no_delivery)
        val btnDelete = contentView.findViewById<MaterialButton>(R.id.btn_delete_log)

        val (catLabelRes, catBgRes, catTextRes) = when (msg.type) {
            "call" -> Triple(R.string.ui_logs_cat_call, R.color.cat_call_container, R.color.cat_call_on)
            "app" -> Triple(R.string.ui_logs_cat_app, R.color.cat_app_container, R.color.cat_app_on)
            else -> Triple(R.string.ui_logs_cat_sms, R.color.cat_sms_container, R.color.cat_sms_on)
        }
        tvCategory.setText(catLabelRes)
        tvCategory.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, catBgRes))
        tvCategory.setTextColor(ContextCompat.getColor(ctx, catTextRes))

        if (msg.type != "app" && msg.simInfo.isNotBlank()) {
            tvSim.visibility = View.VISIBLE
            tvSim.text = msg.simInfo
        } else {
            tvSim.visibility = View.GONE
        }

        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        tvTime.text = DateUtils.date2String(msg.time, formatter)

        val displayTitle = MsgPagingAdapter.resolveDisplayTitle(msg)
        tvTitle.text = displayTitle
        if (msg.type == "app" && msg.from.isNotBlank() && msg.from != displayTitle) {
            tvSubsource.visibility = View.VISIBLE
            tvSubsource.text = msg.from
        } else {
            tvSubsource.visibility = View.GONE
        }

        tvContent.text = msg.content

        btnCopy.setOnClickListener {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("smsf_log", msg.content))
            XToastUtils.success(R.string.ui_logs_copied)
        }

        btnRematch.setOnClickListener {
            XToastUtils.toast(R.string.rematch_toast)
            SendUtils.rematchSendMsg(item)
            sheet.dismiss()
        }

        tvDeliveryHeader.text = getString(R.string.ui_logs_delivery_section, item.logsList.size)
        llDeliveryList.removeAllViews()
        if (item.logsList.isEmpty()) {
            tvNoDelivery.visibility = View.VISIBLE
        } else {
            tvNoDelivery.visibility = View.GONE
            item.logsList.forEach { logs ->
                llDeliveryList.addView(buildDeliveryRecordCard(ctx, logs, formatter) {
                    sheet.dismiss()
                })
            }
        }

        btnDelete.setOnClickListener {
            viewModel.delete(msg.id)
            XToastUtils.success(R.string.delete_log_toast)
            sheet.dismiss()
        }

        sheet.setContentView(contentView)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }
        detailSheet?.dismiss()
        detailSheet = sheet
        sheet.show()
    }

    @SuppressLint("SetTextI18n")
    private fun buildDeliveryRecordCard(
        ctx: Context,
        logs: LogsDetail,
        formatter: SimpleDateFormat,
        onAfterResend: () -> Unit
    ): View {
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()

        val card = MaterialCardView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(6)
            }
            setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.md_surface_card))
            cardElevation = 0f
            radius = dp(10).toFloat()
            strokeWidth = dp(1)
            strokeColor = ContextCompat.getColor(ctx, R.color.md_outline_variant)
        }

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }

        // Top row: icon + sender name + status pill + Resend button
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }

        val ivIcon = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(18), dp(18))
            setImageResource(logs.senderImageId)
        }
        topRow.addView(ivIcon)

        val tvSender = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
            text = logs.senderName.ifBlank { "-" }
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface))
        }
        topRow.addView(tvSender)

        val (bgColorRes, textColorRes) = when (logs.forwardStatus) {
            2 -> R.color.status_success_container to R.color.status_success_on
            1 -> R.color.status_warning_container to R.color.status_warning_on
            else -> R.color.status_error_container to R.color.status_error_on
        }
        val tvStatus = TextView(ctx).apply {
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_pill_badge)
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, bgColorRes))
            setTextColor(ContextCompat.getColor(ctx, textColorRes))
            setPadding(dp(7), dp(2), dp(7), dp(2))
            text = FORWARD_STATUS_MAP[logs.forwardStatus] ?: ""
            textSize = 10.5f
            setTypeface(typeface, Typeface.BOLD)
        }
        topRow.addView(tvStatus)

        val btnResend = MaterialButton(ctx, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(6)
            }
            minWidth = 0
            minimumWidth = 0
            minHeight = dp(28)
            minimumHeight = dp(28)
            insetTop = 0
            insetBottom = 0
            setPadding(dp(8), dp(2), dp(8), dp(2))
            text = getString(R.string.ui_logs_resend)
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(ctx, R.color.md_primary))
            strokeColor = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_outline_variant))
            cornerRadius = dp(7)
            setOnClickListener {
                XToastUtils.toast(R.string.resend_toast)
                SendUtils.retrySendMsg(logs.id)
                onAfterResend()
            }
        }
        topRow.addView(btnResend)
        container.addView(topRow)

        // Rule + timestamp line
        val ruleSummary = Rule.getRuleMatch(
            logs.type,
            logs.ruleFiled,
            logs.ruleCheck,
            logs.ruleValue,
            logs.ruleSimSlot
        )
        val tvMeta = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(4)
            }
            text = "${ruleSummary}${logs.senderName} · ${DateUtils.date2String(logs.time, formatter)}"
            textSize = 11.5f
            setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface_variant))
        }
        container.addView(tvMeta)

        // Response snippet box
        val responseText = logs.forwardResponse.trim().ifEmpty { getString(R.string.ui_logs_response_empty) }
        val tvResp = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(5)
            }
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_inner_block)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            text = responseText
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            maxLines = 6
            setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface_variant))
        }
        container.addView(tvResp)

        card.addView(container)
        return card
    }

    override fun onLogsClicked(view: View?, item: LogsDetail) {
        Log.d(TAG, "logsDetail: $item")
        val ruleStr = Rule.getRuleMatch(
            item.type,
            item.ruleFiled,
            item.ruleCheck,
            item.ruleValue,
            item.ruleSimSlot
        ) + item.senderName
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val detailStr = buildString {
            append(getString(R.string.rule)).append(ruleStr).append("\n\n")
            append(getString(R.string.time)).append(DateUtils.date2String(item.time, formatter)).append("\n\n")
            append(getString(R.string.result)).append(FORWARD_STATUS_MAP[item.forwardStatus] ?: "")
            append("\n──────────\n")
            append(item.forwardResponse.ifBlank { getString(R.string.ui_logs_response_empty) })
        }

        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(item.senderName.ifBlank { getString(R.string.details) })
            .setMessage(detailStr)
            .setPositiveButton(R.string.ui_logs_resend) { _, _ ->
                XToastUtils.toast(R.string.resend_toast)
                SendUtils.retrySendMsg(item.id)
            }
            .setNegativeButton(R.string.bottom_sheet_close, null)
            .show()
    }

    override fun onItemRemove(view: View?, id: Int) {}

    private fun reloadData() {
        viewModel.setType(currentType).setFilter(currentFilter)
        adapter.refresh()
        binding?.recyclerView?.scrollToPosition(0)
    }

    private fun clearActiveFilter() {
        currentFilter = mutableMapOf()
        updateFilterUi()
        reloadData()
    }

    private fun hasActiveFilter(): Boolean {
        if (currentFilter.isEmpty()) return false
        val hasText = listOf("from", "content", "title", "start_time", "end_time").any {
            currentFilter[it]?.toString()?.isNotBlank() == true
        }
        if (hasText) return true
        val simSlot = (currentFilter["sim_slot"] as? Number)?.toInt() ?: -1
        if (simSlot != -1) return true
        val callTypes = currentFilter["call_type"] as? Collection<*>
        if (!callTypes.isNullOrEmpty()) return true
        val statuses = currentFilter["forward_status"] as? Collection<*>
        return !statuses.isNullOrEmpty()
    }

    private fun updateFilterUi() {
        val b = binding ?: return
        val active = hasActiveFilter()
        b.viewFilterDot.visibility = if (active) View.VISIBLE else View.GONE
        b.chipActiveFilter.visibility = if (active) View.VISIBLE else View.GONE
    }

    @SuppressLint("InflateParams")
    private fun showLogsFilterDialog() {
        val ctx = requireContext()
        val filterView = LayoutInflater.from(ctx).inflate(R.layout.dialog_logs_filter, null)

        val layoutTitle = filterView.findViewById<View>(R.id.layout_title)
        val layoutSimSlot = filterView.findViewById<View>(R.id.layout_sim_slot)
        val layoutCallType = filterView.findViewById<View>(R.id.layout_call_type)

        when (currentType) {
            "app" -> {
                layoutTitle.visibility = View.VISIBLE
                layoutSimSlot.visibility = View.GONE
                layoutCallType.visibility = View.GONE
            }

            "call" -> {
                layoutTitle.visibility = View.GONE
                layoutSimSlot.visibility = View.VISIBLE
                layoutCallType.visibility = View.VISIBLE
            }

            "sms" -> {
                layoutTitle.visibility = View.GONE
                layoutSimSlot.visibility = View.VISIBLE
                layoutCallType.visibility = View.GONE
            }

            else -> {
                // TYPE_ALL: show title, sim slot, and call types
                layoutTitle.visibility = View.VISIBLE
                layoutSimSlot.visibility = View.VISIBLE
                layoutCallType.visibility = View.VISIBLE
            }
        }

        val etFrom = filterView.findViewById<EditText>(R.id.et_from)
        val etTitle = filterView.findViewById<EditText>(R.id.et_title)
        val etContent = filterView.findViewById<EditText>(R.id.et_content)
        val etStartTime = filterView.findViewById<EditText>(R.id.et_start_time)
        val etEndTime = filterView.findViewById<EditText>(R.id.et_end_time)
        val cgSimSlot = filterView.findViewById<ChipGroup>(R.id.cg_sim_slot)

        val chipCallType1 = filterView.findViewById<Chip>(R.id.chip_call_type1)
        val chipCallType2 = filterView.findViewById<Chip>(R.id.chip_call_type2)
        val chipCallType3 = filterView.findViewById<Chip>(R.id.chip_call_type3)
        val chipCallType4 = filterView.findViewById<Chip>(R.id.chip_call_type4)
        val chipCallType5 = filterView.findViewById<Chip>(R.id.chip_call_type5)
        val chipCallType6 = filterView.findViewById<Chip>(R.id.chip_call_type6)

        val chipStatus0 = filterView.findViewById<Chip>(R.id.chip_forward_status_0)
        val chipStatus1 = filterView.findViewById<Chip>(R.id.chip_forward_status_1)
        val chipStatus2 = filterView.findViewById<Chip>(R.id.chip_forward_status_2)

        // Restore active filter values
        etFrom.setText(currentFilter["from"]?.toString().orEmpty())
        etTitle.setText(currentFilter["title"]?.toString().orEmpty())
        etContent.setText(currentFilter["content"]?.toString().orEmpty())
        etStartTime.setText(currentFilter["start_time"]?.toString().orEmpty())
        etEndTime.setText(currentFilter["end_time"]?.toString().orEmpty())

        when ((currentFilter["sim_slot"] as? Number)?.toInt() ?: -1) {
            0 -> cgSimSlot.check(R.id.chip_sim_slot_1)
            1 -> cgSimSlot.check(R.id.chip_sim_slot_2)
            else -> cgSimSlot.check(R.id.chip_sim_slot_0)
        }

        val savedCallTypes = (currentFilter["call_type"] as? Collection<*>)
            ?.mapNotNull { (it as? Number)?.toInt() }
            ?.toSet()
            .orEmpty()
        chipCallType1.isChecked = 1 in savedCallTypes
        chipCallType2.isChecked = 2 in savedCallTypes
        chipCallType3.isChecked = 3 in savedCallTypes
        chipCallType4.isChecked = 4 in savedCallTypes
        chipCallType5.isChecked = 5 in savedCallTypes
        chipCallType6.isChecked = 6 in savedCallTypes

        val savedStatuses = (currentFilter["forward_status"] as? Collection<*>)
            ?.mapNotNull { (it as? Number)?.toInt() }
            ?.toSet()
            .orEmpty()
        chipStatus0.isChecked = 0 in savedStatuses
        chipStatus1.isChecked = 1 in savedStatuses
        chipStatus2.isChecked = 2 in savedStatuses

        etStartTime.setOnClickListener {
            showTimePicker(etStartTime.text.toString().trim(), getString(R.string.start_time), etStartTime)
        }
        etEndTime.setOnClickListener {
            showTimePicker(etEndTime.text.toString().trim(), getString(R.string.end_time), etEndTime)
        }

        val scrollWrapper = androidx.core.widget.NestedScrollView(ctx).apply {
            val padH = (14 * resources.displayMetrics.density).toInt()
            val padTop = (6 * resources.displayMetrics.density).toInt()
            setPadding(padH, padTop, padH, 0)
            addView(filterView)
        }

        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.ui_logs_filter_title)
            .setView(scrollWrapper)
            .setNeutralButton(R.string.reset) { _, _ ->
                clearActiveFilter()
            }
            .setNegativeButton(R.string.bottom_sheet_close, null)
            .setPositiveButton(R.string.search) { _, _ ->
                val nextFilter = mutableMapOf<String, Any>()
                etFrom.text.toString().trim().takeIf { it.isNotEmpty() }?.let { nextFilter["from"] = it }
                etContent.text.toString().trim().takeIf { it.isNotEmpty() }?.let { nextFilter["content"] = it }
                if (currentType == "app" || MsgViewModel.isAllType(currentType)) {
                    etTitle.text.toString().trim().takeIf { it.isNotEmpty() }?.let { nextFilter["title"] = it }
                }
                etStartTime.text.toString().trim().takeIf { it.isNotEmpty() }?.let { nextFilter["start_time"] = it }
                etEndTime.text.toString().trim().takeIf { it.isNotEmpty() }?.let { nextFilter["end_time"] = it }
                if (currentType != "app") {
                    val slot = when (cgSimSlot.checkedChipId) {
                        R.id.chip_sim_slot_1 -> 0
                        R.id.chip_sim_slot_2 -> 1
                        else -> -1
                    }
                    if (slot != -1) nextFilter["sim_slot"] = slot
                }
                if (currentType == "call" || MsgViewModel.isAllType(currentType)) {
                    val callTypes = mutableListOf<Int>().apply {
                        if (chipCallType1.isChecked) add(1)
                        if (chipCallType2.isChecked) add(2)
                        if (chipCallType3.isChecked) add(3)
                        if (chipCallType4.isChecked) add(4)
                        if (chipCallType5.isChecked) add(5)
                        if (chipCallType6.isChecked) add(6)
                    }
                    if (callTypes.isNotEmpty()) nextFilter["call_type"] = callTypes
                }
                val statuses = mutableListOf<Int>().apply {
                    if (chipStatus0.isChecked) add(0)
                    if (chipStatus1.isChecked) add(1)
                    if (chipStatus2.isChecked) add(2)
                }
                if (statuses.isNotEmpty()) nextFilter["forward_status"] = statuses

                currentFilter = nextFilter
                updateFilterUi()
                reloadData()
            }
            .show()
    }

    private fun dismissActiveDateTimePickers() {
        if (!isAdded) return
        (childFragmentManager.findFragmentByTag(TAG_DATE_PICKER) as? MaterialDatePicker<*>)?.dismissAllowingStateLoss()
        (childFragmentManager.findFragmentByTag(TAG_TIME_PICKER) as? MaterialTimePicker)?.dismissAllowingStateLoss()
    }

    private fun showTimePicker(time: String, title: String, et: EditText) {
        if (!isAdded) return
        et.inputType = InputType.TYPE_NULL
        val localCal = Calendar.getInstance()
        localCal.time = try {
            if (time.isEmpty()) Date() else DateUtils.string2Date(time, DateUtils.yyyyMMddHHmmss.get())
        } catch (_: Exception) {
            Date()
        }

        val utcInitial = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(
                localCal.get(Calendar.YEAR),
                localCal.get(Calendar.MONTH),
                localCal.get(Calendar.DAY_OF_MONTH)
            )
        }
        val initialHour = localCal.get(Calendar.HOUR_OF_DAY)
        val initialMinute = localCal.get(Calendar.MINUTE)

        dismissActiveDateTimePickers()
        val datePicker = MaterialDatePicker.Builder.datePicker()
            .setTitleText("$title · ${getString(R.string.ui_logs_pick_date)}")
            .setSelection(utcInitial.timeInMillis)
            .build()

        datePicker.addOnPositiveButtonClickListener { utcMillis ->
            if (!isAdded || view == null) return@addOnPositiveButtonClickListener
            val pickedDateUtc = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
                timeInMillis = utcMillis
            }
            val year = pickedDateUtc.get(Calendar.YEAR)
            val month = pickedDateUtc.get(Calendar.MONTH)
            val day = pickedDateUtc.get(Calendar.DAY_OF_MONTH)

            val m3TimePicker = MaterialTimePicker.Builder()
                .setTimeFormat(TimeFormat.CLOCK_24H)
                .setHour(initialHour)
                .setMinute(initialMinute)
                .setTitleText("$title · ${getString(R.string.ui_logs_pick_time)}")
                .build()

            m3TimePicker.addOnPositiveButtonClickListener {
                if (isAdded && view != null) {
                    val resultCal = Calendar.getInstance().apply {
                        set(Calendar.YEAR, year)
                        set(Calendar.MONTH, month)
                        set(Calendar.DAY_OF_MONTH, day)
                        set(Calendar.HOUR_OF_DAY, m3TimePicker.hour)
                        set(Calendar.MINUTE, m3TimePicker.minute)
                        set(Calendar.SECOND, 0)
                        set(Calendar.MILLISECOND, 0)
                    }
                    et.setText(DateUtils.date2String(resultCal.time, DateUtils.yyyyMMddHHmmss.get()))
                }
            }

            m3TimePicker.show(childFragmentManager, TAG_TIME_PICKER)
        }

        datePicker.show(childFragmentManager, TAG_DATE_PICKER)
    }

    companion object {
        private const val TAG_DATE_PICKER = "logs_filter_date_picker"
        private const val TAG_TIME_PICKER = "logs_filter_time_picker"
    }
}
