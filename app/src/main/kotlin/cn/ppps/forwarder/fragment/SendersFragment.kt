package cn.ppps.forwarder.fragment

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.paging.LoadState
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.ppps.forwarder.R
import cn.ppps.forwarder.adapter.SenderChannelItem
import cn.ppps.forwarder.adapter.SenderPagingAdapter
import cn.ppps.forwarder.adapter.WidgetItemAdapter
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.database.viewmodel.BaseViewModelFactory
import cn.ppps.forwarder.database.viewmodel.SenderViewModel
import cn.ppps.forwarder.databinding.FragmentSendersBinding
import cn.ppps.forwarder.fragment.senders.BarkFragment
import cn.ppps.forwarder.fragment.senders.DingtalkGroupRobotFragment
import cn.ppps.forwarder.fragment.senders.DingtalkInnerRobotFragment
import cn.ppps.forwarder.fragment.senders.EmailFragment
import cn.ppps.forwarder.fragment.senders.FeishuAppFragment
import cn.ppps.forwarder.fragment.senders.FeishuFragment
import cn.ppps.forwarder.fragment.senders.GotifyFragment
import cn.ppps.forwarder.fragment.senders.PushplusFragment
import cn.ppps.forwarder.fragment.senders.ServerchanFragment
import cn.ppps.forwarder.fragment.senders.SmsFragment
import cn.ppps.forwarder.fragment.senders.SocketFragment
import cn.ppps.forwarder.fragment.senders.TelegramFragment
import cn.ppps.forwarder.fragment.senders.UrlSchemeFragment
import cn.ppps.forwarder.fragment.senders.WebhookFragment
import cn.ppps.forwarder.fragment.senders.WeworkAgentFragment
import cn.ppps.forwarder.fragment.senders.WeworkRobotFragment
import cn.ppps.forwarder.utils.KEY_SENDER_CLONE
import cn.ppps.forwarder.utils.KEY_SENDER_ID
import cn.ppps.forwarder.utils.KEY_SENDER_TYPE
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.STATUS_OFF
import cn.ppps.forwarder.utils.STATUS_ON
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
import cn.ppps.forwarder.utils.XToastUtils
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.scwang.smartrefresh.layout.api.RefreshLayout
import com.xuexiang.xaop.annotation.SingleClick
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xpage.base.XPageFragment
import com.xuexiang.xpage.core.PageOption
import com.xuexiang.xui.adapter.recyclerview.RecyclerViewHolder
import com.xuexiang.xui.widget.actionbar.TitleBar
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Suppress("PrivatePropertyName")
@Page(name = "发送通道")
class SendersFragment : BaseFragment<FragmentSendersBinding?>(),
    SenderPagingAdapter.OnItemClickListener,
    RecyclerViewHolder.OnItemClickListener<SenderChannelItem> {

    private val TAG: String = SendersFragment::class.java.simpleName
    private var adapter = SenderPagingAdapter(this)
    private val viewModel by viewModels<SenderViewModel> { BaseViewModelFactory(context) }
    private var addChannelSheet: BottomSheetDialog? = null
    private var deleteDialog: AlertDialog? = null
    private var currentStatus: Int = SenderViewModel.STATUS_ALL

    // High-frequency channels ordered first, each bound to its explicit TYPE_* constant
    private fun buildChannelOptions(): List<SenderChannelItem> = listOf(
        SenderChannelItem(TYPE_BARK, getString(R.string.bark), BarkFragment::class.java, R.drawable.icon_bark),
        SenderChannelItem(TYPE_TELEGRAM, getString(R.string.telegram), TelegramFragment::class.java, R.drawable.icon_telegram),
        SenderChannelItem(TYPE_EMAIL, getString(R.string.email), EmailFragment::class.java, R.drawable.icon_email),
        SenderChannelItem(TYPE_WEBHOOK, getString(R.string.webhook), WebhookFragment::class.java, R.drawable.icon_webhook),
        SenderChannelItem(TYPE_WEWORK_ROBOT, getString(R.string.wework_robot), WeworkRobotFragment::class.java, R.drawable.icon_wework_robot),
        SenderChannelItem(TYPE_DINGTALK_GROUP_ROBOT, getString(R.string.dingtalk_robot), DingtalkGroupRobotFragment::class.java, R.drawable.icon_dingtalk),
        SenderChannelItem(TYPE_FEISHU, getString(R.string.feishu), FeishuFragment::class.java, R.drawable.icon_feishu),
        SenderChannelItem(TYPE_SERVERCHAN, getString(R.string.server_chan), ServerchanFragment::class.java, R.drawable.icon_serverchan),
        SenderChannelItem(TYPE_PUSHPLUS, getString(R.string.pushplus), PushplusFragment::class.java, R.drawable.icon_pushplus),
        SenderChannelItem(TYPE_GOTIFY, getString(R.string.gotify), GotifyFragment::class.java, R.drawable.icon_gotify),
        SenderChannelItem(TYPE_SMS, getString(R.string.sms_menu), SmsFragment::class.java, R.drawable.icon_sms),
        SenderChannelItem(TYPE_WEWORK_AGENT, getString(R.string.wework_agent), WeworkAgentFragment::class.java, R.drawable.icon_wework_agent),
        SenderChannelItem(TYPE_DINGTALK_INNER_ROBOT, getString(R.string.dingtalk_inner_robot), DingtalkInnerRobotFragment::class.java, R.drawable.icon_dingtalk_inner),
        SenderChannelItem(TYPE_FEISHU_APP, getString(R.string.feishu_app), FeishuAppFragment::class.java, R.drawable.icon_feishu_app),
        SenderChannelItem(TYPE_URL_SCHEME, getString(R.string.url_scheme), UrlSchemeFragment::class.java, R.drawable.icon_url_scheme),
        SenderChannelItem(TYPE_SOCKET, getString(R.string.socket), SocketFragment::class.java, R.drawable.icon_socket),
    )

    override fun viewBindingInflate(
        inflater: LayoutInflater,
        container: ViewGroup,
    ): FragmentSendersBinding {
        return FragmentSendersBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? = null

    override fun initViews() {
        val b = binding ?: return
        b.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerView.adapter = adapter

        b.cgSenderStatus.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val nextStatus = when (checkedId) {
                R.id.chip_sender_enabled -> STATUS_ON
                R.id.chip_sender_disabled -> STATUS_OFF
                else -> SenderViewModel.STATUS_ALL
            }
            if (nextStatus != currentStatus) {
                currentStatus = nextStatus
                viewModel.setStatus(currentStatus)
                adapter.refresh()
                b.recyclerView.scrollToPosition(0)
            }
        }

        b.fabAddSender.setOnClickListener { showAddChannelSheet() }
        b.btnEmptyAddSender.setOnClickListener { showAddChannelSheet() }

        b.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val fab = binding?.fabAddSender ?: return
                if (dy > 6 && fab.isExtended) {
                    fab.shrink()
                } else if (dy < -6 && !fab.isExtended) {
                    fab.extend()
                }
            }
        })
    }

    override fun initListeners() {
        val b = binding ?: return

        adapter.addLoadStateListener { loadStates ->
            val currentBinding = binding ?: return@addLoadStateListener
            val isEmpty = loadStates.refresh is LoadState.NotLoading && adapter.itemCount == 0
            currentBinding.layoutEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.setStatus(currentStatus).allSenders.collectLatest { adapter.submitData(it) }
        }

        b.refreshLayout.setOnRefreshListener { refreshLayout: RefreshLayout ->
            adapter.refresh()
            refreshLayout.finishRefresh(300)
        }
    }

    override fun onDestroyView() {
        addChannelSheet?.dismiss()
        addChannelSheet = null
        deleteDialog?.dismiss()
        deleteDialog = null
        super.onDestroyView()
    }

    @SuppressLint("InflateParams")
    @SingleClick
    private fun showAddChannelSheet() {
        val ctx = requireContext()
        val sheet = BottomSheetDialog(ctx)
        val sheetView = LayoutInflater.from(ctx).inflate(R.layout.dialog_sender_bottom_sheet, null)
        val recyclerView: RecyclerView = sheetView.findViewById(R.id.recyclerView)
        recyclerView.layoutManager = GridLayoutManager(ctx, 4)

        val widgetItemAdapter = WidgetItemAdapter(buildChannelOptions())
        widgetItemAdapter.setOnItemClickListener(this)
        recyclerView.adapter = widgetItemAdapter

        val closeButton: MaterialButton = sheetView.findViewById(R.id.bottom_sheet_close_button)
        closeButton.setOnClickListener { sheet.dismiss() }

        sheet.setContentView(sheetView)
        sheet.setCancelable(true)
        sheet.setCanceledOnTouchOutside(true)
        sheet.setOnShowListener {
            sheet.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                ?.setBackgroundColor(Color.TRANSPARENT)
        }
        addChannelSheet?.dismiss()
        addChannelSheet = sheet
        sheet.show()
    }

    override fun onEditClicked(item: Sender) {
        PageOption.to(getFragment(item.type))
            .setNewActivity(true)
            .putLong(KEY_SENDER_ID, item.id)
            .putInt(KEY_SENDER_TYPE, item.type)
            .open(this)
    }

    override fun onCloneClicked(item: Sender) {
        PageOption.to(getFragment(item.type))
            .setNewActivity(true)
            .putLong(KEY_SENDER_ID, item.id)
            .putInt(KEY_SENDER_TYPE, item.type)
            .putBoolean(KEY_SENDER_CLONE, true)
            .open(this)
    }

    override fun onDeleteClicked(item: Sender) {
        deleteDialog?.dismiss()
        deleteDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.delete_sender_title)
            .setMessage(R.string.delete_sender_tips)
            .setPositiveButton(R.string.lab_yes) { _, _ ->
                viewModel.delete(item.id)
                XToastUtils.success(R.string.delete_sender_toast)
            }
            .setNegativeButton(R.string.lab_no, null)
            .show()
    }

    override fun onToggleStatus(item: Sender, enabled: Boolean) {
        val newStatus = if (enabled) STATUS_ON else STATUS_OFF
        if (item.status == newStatus) return
        viewModel.updateStatus(item.id, newStatus)
        XToastUtils.toast(if (enabled) R.string.ui_senders_enabled_toast else R.string.ui_senders_disabled_toast)
    }

    @SingleClick
    override fun onItemClick(itemView: View, item: SenderChannelItem, pos: Int) {
        try {
            PageOption.to(item.fragmentClass)
                .setNewActivity(true)
                .putInt(KEY_SENDER_TYPE, item.type)
                .open(this)
            addChannelSheet?.dismiss()
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e(TAG, "onItemClick error: ${e.message}")
            XToastUtils.error(e.message.toString())
        }
    }

    private fun getFragment(type: Int): Class<out XPageFragment> {
        return when (type) {
            TYPE_DINGTALK_GROUP_ROBOT -> DingtalkGroupRobotFragment::class.java
            TYPE_EMAIL -> EmailFragment::class.java
            TYPE_BARK -> BarkFragment::class.java
            TYPE_WEBHOOK -> WebhookFragment::class.java
            TYPE_WEWORK_ROBOT -> WeworkRobotFragment::class.java
            TYPE_WEWORK_AGENT -> WeworkAgentFragment::class.java
            TYPE_SERVERCHAN -> ServerchanFragment::class.java
            TYPE_TELEGRAM -> TelegramFragment::class.java
            TYPE_SMS -> SmsFragment::class.java
            TYPE_FEISHU -> FeishuFragment::class.java
            TYPE_PUSHPLUS -> PushplusFragment::class.java
            TYPE_GOTIFY -> GotifyFragment::class.java
            TYPE_DINGTALK_INNER_ROBOT -> DingtalkInnerRobotFragment::class.java
            TYPE_FEISHU_APP -> FeishuAppFragment::class.java
            TYPE_URL_SCHEME -> UrlSchemeFragment::class.java
            TYPE_SOCKET -> SocketFragment::class.java
            else -> DingtalkGroupRobotFragment::class.java
        }
    }
}
