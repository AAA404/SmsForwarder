package cn.ppps.forwarder.fragment

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.paging.LoadState
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.ppps.forwarder.R
import cn.ppps.forwarder.adapter.RulePagingAdapter
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.viewmodel.BaseViewModelFactory
import cn.ppps.forwarder.database.viewmodel.RuleViewModel
import cn.ppps.forwarder.databinding.FragmentRulesBinding
import cn.ppps.forwarder.utils.KEY_RULE_CLONE
import cn.ppps.forwarder.utils.KEY_RULE_ID
import cn.ppps.forwarder.utils.KEY_RULE_TYPE
import cn.ppps.forwarder.utils.STATUS_OFF
import cn.ppps.forwarder.utils.STATUS_ON
import cn.ppps.forwarder.utils.XToastUtils
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.scwang.smartrefresh.layout.api.RefreshLayout
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xpage.core.PageOption
import com.xuexiang.xui.widget.actionbar.TitleBar
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

@Page(name = "转发规则")
class RulesFragment : BaseFragment<FragmentRulesBinding?>(), RulePagingAdapter.OnItemClickListener {

    private var adapter = RulePagingAdapter(this)
    private val viewModel by viewModels<RuleViewModel> { BaseViewModelFactory(context) }
    private var currentType: String = "sms"
    private var deleteDialog: AlertDialog? = null

    override fun viewBindingInflate(
        inflater: LayoutInflater,
        container: ViewGroup,
    ): FragmentRulesBinding {
        return FragmentRulesBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? = null

    override fun initViews() {
        val b = binding ?: return
        b.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerView.adapter = adapter

        b.cgRuleType.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val nextType = when (checkedId) {
                R.id.chip_rule_call -> "call"
                R.id.chip_rule_app -> "app"
                else -> "sms"
            }
            if (nextType != currentType) {
                currentType = nextType
                viewModel.setType(currentType)
                adapter.refresh()
                b.recyclerView.scrollToPosition(0)
            }
        }

        b.fabAddRule.setOnClickListener { openCreateRule() }
        b.btnEmptyNewRule.setOnClickListener { openCreateRule() }

        b.recyclerView.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val fab = binding?.fabAddRule ?: return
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
            viewModel.setType(currentType).allRules.collectLatest { adapter.submitData(it) }
        }

        b.refreshLayout.setOnRefreshListener { refreshLayout: RefreshLayout ->
            adapter.refresh()
            refreshLayout.finishRefresh(300)
        }
    }

    private fun openCreateRule() {
        PageOption.to(RulesEditFragment::class.java)
            .putString(KEY_RULE_TYPE, currentType)
            .setNewActivity(true)
            .open(this)
    }

    override fun onEditClicked(item: Rule) {
        PageOption.to(RulesEditFragment::class.java)
            .setNewActivity(true)
            .putLong(KEY_RULE_ID, item.id)
            .putString(KEY_RULE_TYPE, item.type)
            .open(this)
    }

    override fun onCloneClicked(item: Rule) {
        PageOption.to(RulesEditFragment::class.java)
            .setNewActivity(true)
            .putLong(KEY_RULE_ID, item.id)
            .putString(KEY_RULE_TYPE, item.type)
            .putBoolean(KEY_RULE_CLONE, true)
            .open(this)
    }

    override fun onDestroyView() {
        deleteDialog?.dismiss()
        deleteDialog = null
        super.onDestroyView()
    }

    override fun onDeleteClicked(item: Rule) {
        deleteDialog?.dismiss()
        deleteDialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.delete_rule_title)
            .setMessage(R.string.delete_rule_tips)
            .setPositiveButton(R.string.lab_yes) { _, _ ->
                viewModel.delete(item.id)
                XToastUtils.success(R.string.delete_rule_toast)
            }
            .setNegativeButton(R.string.lab_no, null)
            .show()
    }

    override fun onToggleStatus(item: Rule, enabled: Boolean) {
        val newStatus = if (enabled) STATUS_ON else STATUS_OFF
        if (item.status == newStatus) return
        viewModel.insertOrUpdate(item.copy(status = newStatus))
        XToastUtils.toast(if (enabled) R.string.ui_rules_enabled_toast else R.string.ui_rules_disabled_toast)
    }
}
