package cn.ppps.forwarder.activity

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import androidx.fragment.app.Fragment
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
import cn.ppps.forwarder.utils.Log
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
                    if (isFinishing || isDestroyed) return
                    val allGranted = deniedList.isEmpty()
                    if (!allGranted) {
                        XToastUtils.error(R.string.tips_notification)
                        return
                    }
                    // 启动前台服务
                    if (!ForegroundService.isRunning) {
                        val serviceIntent = Intent(this@MainActivity, ForegroundService::class.java)
                        serviceIntent.action = ACTION_START
                        try {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                startForegroundService(serviceIntent)
                            } else {
                                startService(serviceIntent)
                            }
                        } catch (e: Exception) {
                            Log.e("MainActivity", "Failed to start ForegroundService: ${e.message}")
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
            // 配置变更/切换日夜间模式后复用已恢复的 Fragment，避免重复叠加
            bottomNav.menu.findItem(initialItemId)?.isChecked = true
            switchFragmentForTab(currentTabIndex)
        }
    }

    private fun switchFragmentForTab(index: Int) {
        val fm = supportFragmentManager
        val targetIndex = if (index in TAB_LOGS..TAB_SETTINGS) index else TAB_LOGS
        val transaction = fm.beginTransaction()

        for (tabIndex in TAB_LOGS..TAB_SETTINGS) {
            val tag = tabTag(tabIndex)
            val existing = fm.findFragmentByTag(tag)
            if (tabIndex == targetIndex) {
                if (existing == null) {
                    transaction.add(R.id.fragment_container, createTabFragment(tabIndex), tag)
                } else {
                    transaction.show(existing)
                }
            } else if (existing != null && !existing.isHidden) {
                transaction.hide(existing)
            }
        }

        if (fm.isStateSaved) {
            transaction.commitAllowingStateLoss()
        } else {
            transaction.commit()
        }
    }

    private fun createTabFragment(index: Int): Fragment = when (index) {
        TAB_RULES -> RulesFragment()
        TAB_SENDERS -> SendersFragment()
        TAB_SETTINGS -> SettingsFragment()
        else -> LogsFragment()
    }

    private fun tabTag(index: Int): String = when (index) {
        TAB_RULES -> TAG_TAB_RULES
        TAB_SENDERS -> TAG_TAB_SENDERS
        TAB_SETTINGS -> TAG_TAB_SETTINGS
        else -> TAG_TAB_LOGS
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

        private const val TAG_TAB_LOGS = "tab_logs"
        private const val TAG_TAB_RULES = "tab_rules"
        private const val TAG_TAB_SENDERS = "tab_senders"
        private const val TAG_TAB_SETTINGS = "tab_settings"
    }
}
