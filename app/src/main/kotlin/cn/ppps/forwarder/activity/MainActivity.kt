package cn.ppps.forwarder.activity

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.BaseActivity
import cn.ppps.forwarder.databinding.ActivityMainBinding
import cn.ppps.forwarder.fragment.LogsFragment
import cn.ppps.forwarder.fragment.RulesFragment
import cn.ppps.forwarder.fragment.SendersFragment
import cn.ppps.forwarder.fragment.SettingsFragment
import cn.ppps.forwarder.service.ForegroundService
import cn.ppps.forwarder.utils.ACTION_START
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.XToastUtils
import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.XXPermissions
import com.hjq.permissions.permission.PermissionLists
import com.hjq.permissions.permission.base.IPermission
import com.jeremyliao.liveeventbus.LiveEventBus

@Suppress("PrivatePropertyName", "unused", "DEPRECATION")
class MainActivity : BaseActivity<ActivityMainBinding?>() {

    private var currentTabIndex: Int = TAB_LOGS

    override val navigationBarColorRes: Int
        get() = R.color.md_surface_container

    override val isSupportSlideBack: Boolean
        get() = false

    override fun viewBindingInflate(inflater: LayoutInflater?): ActivityMainBinding {
        return ActivityMainBinding.inflate(inflater!!)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        currentTabIndex = savedInstanceState?.getInt(KEY_CURRENT_TAB, TAB_LOGS) ?: TAB_LOGS
        initBottomNav(savedInstanceState)

        // 不在最近任务列表中显示
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && SettingUtils.enableExcludeFromRecents) {
            val am = App.context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val tasks = am.appTasks
            if (!tasks.isNullOrEmpty()) {
                tasks[0].setExcludeFromRecents(true)
            }
        }

        // 检查通知权限是否获取
        XXPermissions.with(this)
            .permission(PermissionLists.getNotificationServicePermission())
            .permission(PermissionLists.getPostNotificationsPermission())
            .request(object : OnPermissionCallback {
                override fun onResult(grantedList: MutableList<IPermission>, deniedList: MutableList<IPermission>) {
                    val allGranted = deniedList.isEmpty()
                    if (!allGranted) {
                        XToastUtils.error(R.string.tips_notification)
                        return
                    }
                    // 启动前台服务
                    if (!ForegroundService.isRunning) {
                        val serviceIntent = Intent(getTopActivity(), ForegroundService::class.java)
                        serviceIntent.action = ACTION_START
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                            startForegroundService(serviceIntent)
                        } else {
                            startService(serviceIntent)
                        }
                    }
                }
            })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_CURRENT_TAB, currentTabIndex)
    }

    private fun initBottomNav(savedInstanceState: Bundle?) {
        val bottomNav = binding?.bottomNav ?: return
        bottomNav.setOnItemSelectedListener { item ->
            val targetIndex = itemIdToTabIndex(item.itemId)
            currentTabIndex = targetIndex
            switchFragmentForTab(targetIndex)
            true
        }
        bottomNav.setOnItemReselectedListener {
            // 当前标签重复点击不做重建
        }

        val initialItemId = tabIndexToItemId(currentTabIndex)
        if (savedInstanceState == null) {
            bottomNav.selectedItemId = initialItemId
        } else {
            // 配置变更/切换日夜间模式后保持当前标签页
            bottomNav.menu.findItem(initialItemId)?.isChecked = true
            switchFragmentForTab(currentTabIndex)
        }
    }

    private fun switchFragmentForTab(index: Int) {
        when (index) {
            TAB_LOGS -> switchPage(LogsFragment::class.java)
            TAB_RULES -> switchPage(RulesFragment::class.java)
            TAB_SENDERS -> switchPage(SendersFragment::class.java)
            TAB_SETTINGS -> switchPage(SettingsFragment::class.java)
            else -> switchPage(LogsFragment::class.java)
        }
    }

    private fun tabIndexToItemId(index: Int): Int = when (index) {
        TAB_RULES -> R.id.nav_rules
        TAB_SENDERS -> R.id.nav_senders
        TAB_SETTINGS -> R.id.nav_settings
        else -> R.id.nav_logs
    }

    private fun itemIdToTabIndex(itemId: Int): Int = when (itemId) {
        R.id.nav_rules -> TAB_RULES
        R.id.nav_senders -> TAB_SENDERS
        R.id.nav_settings -> TAB_SETTINGS
        else -> TAB_LOGS
    }

    /**
     * 切换到指定底部导航标签（0=日志, 1=规则, 2=通道, 3=设置）
     */
    fun switchToTab(index: Int) {
        val itemId = tabIndexToItemId(index)
        val bottomNav = binding?.bottomNav ?: return
        if (bottomNav.selectedItemId != itemId) {
            bottomNav.selectedItemId = itemId
        } else {
            currentTabIndex = index
            switchFragmentForTab(index)
        }
    }

    /**
     * 跳转到设置页并定位到保活状态卡片（供日志页保活状态条调用）
     */
    fun openKeepAliveSettings() {
        switchToTab(TAB_SETTINGS)
        LiveEventBus.get(EVENT_SCROLL_TO_KEEP_ALIVE, Boolean::class.java).post(true)
    }

    // 按返回键不退出回到桌面
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        val intent = Intent(Intent.ACTION_MAIN)
        intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
        intent.addCategory(Intent.CATEGORY_HOME)
        startActivity(intent)
    }

    companion object {
        const val TAB_LOGS = 0
        const val TAB_RULES = 1
        const val TAB_SENDERS = 2
        const val TAB_SETTINGS = 3

        const val EVENT_SCROLL_TO_KEEP_ALIVE = "event_scroll_to_keep_alive"
        private const val KEY_CURRENT_TAB = "key_current_tab"
    }
}
