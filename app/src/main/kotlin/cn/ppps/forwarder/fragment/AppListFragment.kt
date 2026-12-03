package cn.ppps.forwarder.fragment

import android.content.ClipData
import android.content.ClipboardManager
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Observer
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.adapter.AppListAdapter
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.databinding.FragmentAppListBinding
import cn.ppps.forwarder.utils.AppInfo
import cn.ppps.forwarder.utils.EVENT_LOAD_APP_LIST
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.XToastUtils
import cn.ppps.forwarder.workers.LoadAppListWorker
import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.XXPermissions
import com.hjq.permissions.permission.PermissionLists
import com.hjq.permissions.permission.base.IPermission
import com.jeremyliao.liveeventbus.LiveEventBus
import com.scwang.smartrefresh.layout.api.RefreshLayout
import com.xuexiang.xaop.annotation.SingleClick
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xui.XUI
import com.xuexiang.xui.widget.actionbar.TitleBar

@Suppress("PrivatePropertyName", "DEPRECATION")
@Page(name = "应用列表")
class AppListFragment : BaseFragment<FragmentAppListBinding?>() {

    private val TAG: String = AppListFragment::class.java.simpleName
    private var appListAdapter: AppListAdapter? = null
    private val appListObserver = Observer { it: String ->
        Log.d(TAG, "EVENT_LOAD_APP_LIST: $it")
        refreshVisibleApps(false)
    }
    private var currentType: String = "user"

    override fun viewBindingInflate(
        inflater: LayoutInflater,
        container: ViewGroup,
    ): FragmentAppListBinding {
        return FragmentAppListBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar {
        val titleBar = super.initTitle()!!.setImmersive(false)
        titleBar.setTitle(R.string.menu_apps)
        titleBar.addAction(object : TitleBar.ImageAction(R.drawable.ic_refresh) {
            @SingleClick
            override fun performAction(view: View) {
                binding?.refreshLayout?.autoRefresh()
            }
        })
        return titleBar
    }

    override fun initViews() {
        val b = binding ?: return
        b.recyclerView.layoutManager = LinearLayoutManager(requireContext())
        b.recyclerView.adapter = AppListAdapter(true).also { appListAdapter = it }

        b.cgAppType.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val nextType = if (checkedId == R.id.chip_app_system) "system" else "user"
            if (nextType != currentType) {
                currentType = nextType
                refreshVisibleApps(false)
                b.refreshLayout.finishRefresh()
                b.recyclerView.scrollToPosition(0)
            }
        }
    }

    override fun initListeners() {
        val b = binding ?: return
        b.refreshLayout.setOnRefreshListener { refreshLayout: RefreshLayout ->
            refreshVisibleApps(true)
            refreshLayout.finishRefresh(600)
        }

        appListAdapter?.setOnItemClickListener { _, item, _ ->
            val cm = requireContext().getSystemService(AppCompatActivity.CLIPBOARD_SERVICE) as ClipboardManager
            val mClipData = ClipData.newPlainText("pkgName", item?.packageName)
            cm.setPrimaryClip(mClipData)
            XToastUtils.toast(getString(R.string.package_name_copied) + item?.packageName, 2000)
        }

        b.refreshLayout.setDisableContentWhenRefresh(true)
        refreshVisibleApps(false)
        b.refreshLayout.finishRefresh()
        LiveEventBus.get(EVENT_LOAD_APP_LIST, String::class.java).observeStickyForever(appListObserver)
    }

    override fun onDestroyView() {
        LiveEventBus.get(EVENT_LOAD_APP_LIST, String::class.java).removeObserver(appListObserver)
        appListAdapter?.recycle()
        super.onDestroyView()
    }

    private fun refreshVisibleApps(forceRefresh: Boolean) {
        val list = getAppsList(forceRefresh)
        appListAdapter?.refresh(list)
        binding?.layoutEmpty?.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun getAppsList(refresh: Boolean): MutableList<AppInfo> {
        if (refresh || (currentType == "user" && App.UserAppList.isEmpty()) || (currentType == "system" && App.SystemAppList.isEmpty())) {
            XXPermissions.with(this)
                .permission(PermissionLists.getGetInstalledAppsPermission())
                .request(object : OnPermissionCallback {
                    override fun onResult(grantedList: MutableList<IPermission>, deniedList: MutableList<IPermission>) {
                        val allGranted = deniedList.isEmpty()
                        if (!allGranted) {
                            val doNotAskAgain = XXPermissions.isDoNotAskAgainPermissions(requireActivity(), deniedList)
                            if (doNotAskAgain) {
                                XXPermissions.startPermissionActivity(XUI.getContext(), deniedList)
                            }
                            XToastUtils.error(R.string.tips_get_installed_apps)
                            return
                        }
                        XToastUtils.info(getString(R.string.loading_app_list))
                        val request = OneTimeWorkRequestBuilder<LoadAppListWorker>().build()
                        WorkManager.getInstance(XUI.getContext()).enqueue(request)
                    }
                })
        }

        return if (currentType == "system") App.SystemAppList else App.UserAppList
    }
}
