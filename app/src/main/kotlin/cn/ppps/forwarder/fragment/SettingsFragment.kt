package cn.ppps.forwarder.fragment

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.RequiresApi
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.Observer
import androidx.lifecycle.lifecycleScope
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import cn.ppps.forwarder.App
import cn.ppps.forwarder.BuildConfig
import cn.ppps.forwarder.R
import cn.ppps.forwarder.activity.MainActivity
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.databinding.FragmentSettingsBinding
import cn.ppps.forwarder.entity.SimInfo
import cn.ppps.forwarder.fragment.client.CloneFragment
import cn.ppps.forwarder.receiver.BootCompletedReceiver
import cn.ppps.forwarder.service.ForegroundService
import cn.ppps.forwarder.service.NotificationService
import cn.ppps.forwarder.utils.ACTION_UPDATE_NOTIFICATION
import cn.ppps.forwarder.utils.AppInfo
import cn.ppps.forwarder.utils.AppUtils
import cn.ppps.forwarder.utils.AppUtils.getAppPackageName
import cn.ppps.forwarder.utils.CacheUtils
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.DataProvider
import cn.ppps.forwarder.utils.EVENT_LOAD_APP_LIST
import cn.ppps.forwarder.utils.EXTRA_UPDATE_NOTIFICATION
import cn.ppps.forwarder.utils.HistoryUtils
import cn.ppps.forwarder.utils.KeepAliveUtils
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.PhoneUtils
import cn.ppps.forwarder.utils.ProximitySensorScreenHelper
import cn.ppps.forwarder.utils.SampleType
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.THEME_MODE_DARK
import cn.ppps.forwarder.utils.THEME_MODE_LIGHT
import cn.ppps.forwarder.utils.THEME_MODE_SYSTEM
import cn.ppps.forwarder.utils.TemplatePresets
import cn.ppps.forwarder.utils.XToastUtils
import cn.ppps.forwarder.utils.root.FreezeState
import cn.ppps.forwarder.utils.root.RootKeepAliveConstants
import cn.ppps.forwarder.utils.root.RootKeepAliveManager
import cn.ppps.forwarder.utils.root.RootKeepAliveStatus
import cn.ppps.forwarder.widget.PickerBottomSheet
import cn.ppps.forwarder.widget.PickerOption
import cn.ppps.forwarder.widget.QuietHoursBottomSheet
import cn.ppps.forwarder.workers.LoadAppListWorker
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.hjq.language.LocaleContract
import com.hjq.language.MultiLanguages
import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.XXPermissions
import com.hjq.permissions.permission.PermissionLists
import com.hjq.permissions.permission.base.IPermission
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xaop.annotation.SingleClick
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xui.widget.actionbar.TitleBar
import com.xuexiang.xutil.XUtil
import com.xuexiang.xutil.XUtil.getPackageManager
import com.xuexiang.xutil.file.FileUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@Suppress("SpellCheckingInspection", "PrivatePropertyName")
@Page(name = "通用设置")
class SettingsFragment : BaseFragment<FragmentSettingsBinding?>(), View.OnClickListener {

    private val TAG: String = SettingsFragment::class.java.simpleName
    private val mTimeOption = DataProvider.timePeriodOption

    private var initViewsFinished = false
    private var isUpdatingRootSwitch = false
    private var isUpdatingBatterySwitch = false
    private var isUpdatingTemplateUi = false
    private var isKeepAliveDetailsExpanded = false
    private var isNonRootSectionExpanded = false
    private var isPreviewExpanded = false

    private var currentPresetId: String = TemplatePresets.PRESET_CUSTOM
    private var currentSampleType: SampleType = SampleType.SMS_OTP
    private val presetChipIdByPresetId = LinkedHashMap<String, Int>()
    private val presetIdByChipId = HashMap<Int, String>()

    private val rootOpSeq = AtomicInteger(0)
    private var rootActionJob: Job? = null
    private var rootStatusJob: Job? = null
    private var rootSeekBarDebounceJob: Job? = null
    private var notifyUpdateDebounceJob: Job? = null
    private var activeDialog: AlertDialog? = null
    private var activeBottomSheet: BottomSheetDialog? = null

    // 已安装 App 信息列表
    private val installedAppPickerList = ArrayList<AppInfo>()
    private val appListObserver = Observer { it: String ->
        Log.d(TAG, "EVENT_LOAD_APP_LIST: $it")
        initAppPicker(allowEnqueue = false)
    }

    override fun viewBindingInflate(
        inflater: LayoutInflater,
        container: ViewGroup,
    ): FragmentSettingsBinding {
        return FragmentSettingsBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? = null

    @SuppressLint("NewApi", "SetTextI18n")
    override fun initViews() {
        initViewsFinished = false
        val b = binding ?: return

        // Card 1: Keep-Alive Hero & Details
        initKeepAliveCard(b)

        // Card 2: Forwarding Sources
        switchEnableSms(b.sbEnableSms)
        switchEnablePhone(
            b.sbEnablePhone,
            b.chipCallType1,
            b.chipCallType2,
            b.chipCallType3,
            b.chipCallType4,
            b.chipCallType5,
            b.chipCallType6
        )
        switchEnableAppNotify(b.sbEnableAppNotify, b.scbCancelAppNotify, b.scbNotUserPresent)
        editAppNotifyBlacklist(b.etAppNotifyBlacklist)
        editExtraAppList(b.etAppList)

        // Card 3: Message Templates & Live Bark Preview
        initTemplateCard(b)

        // Card 4: Policy & Quiet Hours
        updateDuplicateSummary()
        updateSilentPeriodSummary()
        b.scbSilentPeriodLogs.isChecked = SettingUtils.enableSilentPeriodLogs
        b.scbSilentPeriodLogs.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableSilentPeriodLogs = isChecked
        }
        updateRetrySummary()
        switchEnableCloseToEarpieceTurnOffScreen(
            b.layoutEnableCloseToEarpieceTurnOffScreen,
            b.sbEnableCloseToEarpieceTurnOffScreen
        )

        // Card 5: Device & SIM Identity
        editAddExtraDeviceMark(b.etExtraDeviceMark)
        editAddSubidSim1(b.etSubidSim1)
        editAddExtraSim1(b.etExtraSim1)
        if (PhoneUtils.getSimSlotCount() != 1) {
            editAddSubidSim2(b.etSubidSim2)
            editAddExtraSim2(b.etExtraSim2)
        } else {
            b.layoutSim2.visibility = View.GONE
        }
        editNotifyContent(b.etNotifyContent)

        // Card 6: Tools, Appearance & About
        switchEnableLoadAppList(b.sbEnableLoadAppList, b.chipLoadUserApp, b.chipLoadSystemApp)
        initThemeSelector(b)
        initLanguageSelector(b)
        switchDebugMode(b.sbDebugMode)
        updateAboutSummary()

        initViewsFinished = true
    }

    override fun onResume() {
        super.onResume()
        if (!isHidden) {
            refreshVisibleState()
        }
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            refreshVisibleState()
        }
    }

    private fun refreshVisibleState() {
        if (!isAdded || binding == null) return
        initAppPicker(allowEnqueue = true)
        refreshBatteryOptimizationSwitch()
        updateRootExcludeRecentsHint()
        updateAboutSummary()
        if (rootActionJob?.isActive != true) {
            if (SettingUtils.enableRootKeepAlive) {
                refreshRootKeepAliveStatus(useRoot = true, showLoading = false)
            } else {
                renderKeepAliveHeroStandard()
            }
        }
    }

    override fun onDestroyView() {
        initViewsFinished = false
        notifyUpdateDebounceJob?.cancel()
        notifyUpdateDebounceJob = null
        rootSeekBarDebounceJob?.cancel()
        rootSeekBarDebounceJob = null
        rootStatusJob?.cancel()
        rootStatusJob = null
        // Do NOT cancel rootActionJob: in-flight root apply / disableAndClean must finish cleanly
        activeDialog?.dismiss()
        activeDialog = null
        activeBottomSheet?.dismiss()
        activeBottomSheet = null
        super.onDestroyView()
    }

    override fun initListeners() {
        val b = binding ?: return

        b.btnRootApplyNow.setOnClickListener(this)
        b.btnRootRefreshStatus.setOnClickListener(this)
        b.btnRootToggleDetails.setOnClickListener(this)
        b.rowNonRootKeepAlive.setOnClickListener(this)
        b.rowPickApp.setOnClickListener(this)
        b.btnPreviewExpandToggle.setOnClickListener(this)
        b.btnCustomizeFromPreset.setOnClickListener(this)
        b.rowDuplicateFilter.setOnClickListener(this)
        b.rowSilentPeriod.setOnClickListener(this)
        b.rowRetryPolicy.setOnClickListener(this)
        b.btnExtraDeviceMark.setOnClickListener(this)
        b.btnExtraSim1.setOnClickListener(this)
        b.btnExtraSim2.setOnClickListener(this)
        b.rowAppList.setOnClickListener(this)
        b.rowBackupRestore.setOnClickListener(this)
        b.btnExportLog.setOnClickListener(this)
        b.rowAbout.setOnClickListener(this)

        // 监听已安装 App 信息列表加载完成事件
        LiveEventBus.get(EVENT_LOAD_APP_LIST, String::class.java)
            .observeSticky(viewLifecycleOwner, appListObserver)

        // 监听日志页顶部保活胶囊跳转事件，平滑滚动至保活 Hero 卡片并刷新状态
        LiveEventBus.get(MainActivity.EVENT_SCROLL_TO_KEEP_ALIVE, Boolean::class.java)
            .observe(viewLifecycleOwner) { shouldScroll ->
                if (shouldScroll == true) {
                    binding?.scrollView?.post {
                        binding?.scrollView?.smoothScrollTo(0, 0)
                    }
                    if (SettingUtils.enableRootKeepAlive) {
                        refreshRootKeepAliveStatus(useRoot = true, showLoading = false)
                    }
                }
            }
    }

    @SuppressLint("SetTextI18n")
    @SingleClick
    override fun onClick(v: View) {
        when (v.id) {
            R.id.btn_root_apply_now -> {
                applyRootKeepAliveNow(showToast = true, revertOnDenied = true)
            }

            R.id.btn_root_refresh_status -> {
                refreshRootKeepAliveStatus(useRoot = SettingUtils.enableRootKeepAlive, showLoading = true)
            }

            R.id.btn_root_toggle_details -> {
                toggleKeepAliveDetails()
            }

            R.id.row_non_root_keep_alive -> {
                toggleNonRootSection()
            }

            R.id.row_pick_app -> {
                showInstalledAppPicker()
            }

            R.id.btn_preview_expand_toggle -> {
                isPreviewExpanded = !isPreviewExpanded
                updatePreviewExpandState()
            }

            R.id.btn_customize_from_preset -> {
                customizeFromActivePreset()
            }

            R.id.row_duplicate_filter -> {
                showDuplicateFilterDialog()
            }

            R.id.row_silent_period -> {
                val ctx = requireContext()
                activeBottomSheet?.dismiss()
                activeBottomSheet = QuietHoursBottomSheet.show(
                    context = ctx,
                    startIndex = SettingUtils.silentPeriodStart,
                    endIndex = SettingUtils.silentPeriodEnd,
                    timeOptions = mTimeOption
                ) { startIdx, endIdx ->
                    SettingUtils.silentPeriodStart = startIdx
                    SettingUtils.silentPeriodEnd = endIdx
                    updateSilentPeriodSummary()
                    val summary = binding?.tvSilentPeriod?.text?.toString().orEmpty()
                    if (summary.isNotEmpty()) XToastUtils.toast(summary)
                }
            }

            R.id.row_retry_policy -> {
                showRetryPolicyDialog()
            }

            R.id.btn_extra_device_mark -> {
                binding?.etExtraDeviceMark?.setText(PhoneUtils.getDeviceName())
            }

            R.id.btn_extra_sim1 -> {
                fillSimInfo(slotIndex = 0, simDisplayIndex = 1)
            }

            R.id.btn_extra_sim2 -> {
                fillSimInfo(slotIndex = 1, simDisplayIndex = 2)
            }

            R.id.row_app_list -> {
                openNewPage(AppListFragment::class.java)
            }

            R.id.row_backup_restore -> {
                openNewPage(CloneFragment::class.java)
            }

            R.id.btn_export_log -> {
                exportLogs()
            }

            R.id.row_about -> {
                showMinimalAboutDialog()
            }
        }
    }

    // ==================== Card 1: Keep-Alive Hero & Details ====================

    @SuppressLint("NewApi")
    private fun initKeepAliveCard(b: FragmentSettingsBinding) {
        isKeepAliveDetailsExpanded = false
        isNonRootSectionExpanded = false
        b.layoutKeepAliveDetails.visibility = View.GONE
        b.btnRootToggleDetails.text = getString(R.string.root_toggle_details_expand)
        b.layoutNonRootKeepAlive.visibility = View.GONE
        b.ivNonRootChevron.rotation = 0f

        // Non-root keep-alive controls
        checkWithReboot(b.sbWithReboot, b.tvAutoStartup)
        batterySetting(b.layoutBatterySetting, b.sbBatterySetting)
        switchExcludeFromRecents(b.layoutExcludeFromRecents, b.sbExcludeFromRecents)
        switchEnableCactus(
            b.sbEnableCactus,
            b.scbPlaySilenceMusic,
            b.scbOnePixelActivity,
            b.layoutMusicInterval,
            b.tvMusicIntervalValue,
            b.sliderMusicInterval
        )

        // Root keep-alive controls
        switchEnableRootKeepAlive(b)
    }

    private fun toggleKeepAliveDetails() {
        val b = binding ?: return
        isKeepAliveDetailsExpanded = !isKeepAliveDetailsExpanded
        b.layoutKeepAliveDetails.visibility = if (isKeepAliveDetailsExpanded) View.VISIBLE else View.GONE
        b.btnRootToggleDetails.text = getString(
            if (isKeepAliveDetailsExpanded) R.string.root_toggle_details_collapse
            else R.string.root_toggle_details_expand
        )
        // 非 Root 模式下展开保活详情时，直接展开通用保活列表减少一次点击
        if (isKeepAliveDetailsExpanded && !SettingUtils.enableRootKeepAlive && !isNonRootSectionExpanded) {
            isNonRootSectionExpanded = true
            b.layoutNonRootKeepAlive.visibility = View.VISIBLE
            b.ivNonRootChevron.rotation = 90f
        }
    }

    private fun toggleNonRootSection() {
        val b = binding ?: return
        isNonRootSectionExpanded = !isNonRootSectionExpanded
        b.layoutNonRootKeepAlive.visibility = if (isNonRootSectionExpanded) View.VISIBLE else View.GONE
        b.ivNonRootChevron.animate().rotation(if (isNonRootSectionExpanded) 90f else 0f).setDuration(150L).start()
    }

    private fun switchEnableRootKeepAlive(b: FragmentSettingsBinding) {
        b.scbRootDozeAppops.isChecked = SettingUtils.enableRootDozeAppOps
        b.scbRootOomAdj.isChecked = SettingUtils.enableRootOomAdj
        b.scbRootWatchdog.isChecked = SettingUtils.enableRootWatchdog
        b.scbRootNotifListener.isChecked = SettingUtils.enableRootNotifListener
        b.scbRootDisableOemDeepSleep.isChecked = SettingUtils.enableRootDisableOemDeepSleep
        b.layoutRootDisableOemDeepSleep.visibility =
            if (hasOplusBatteryPackage() || SettingUtils.enableRootDisableOemDeepSleep) View.VISIBLE else View.GONE

        // Material Slider requires value aligned with valueFrom + k * stepSize (10..300, step=5)
        val rawInterval = SettingUtils.rootWatchdogInterval.coerceIn(
            RootKeepAliveConstants.MIN_WATCHDOG_INTERVAL_SECONDS,
            RootKeepAliveConstants.MAX_WATCHDOG_INTERVAL_SECONDS
        )
        val snappedInterval = (((rawInterval - 10 + 2) / 5) * 5 + 10).coerceIn(10, 300)
        b.sliderRootWatchdogInterval.value = snappedInterval.toFloat()
        b.tvRootWatchdogIntervalValue.text = String.format(
            getString(R.string.template_interval_seconds_value),
            snappedInterval
        )
        b.layoutRootWatchdogInterval.visibility = if (SettingUtils.enableRootWatchdog) View.VISIBLE else View.GONE

        val isEnable = SettingUtils.enableRootKeepAlive
        isUpdatingRootSwitch = true
        b.sbEnableRootKeepAlive.isChecked = isEnable
        isUpdatingRootSwitch = false
        b.layoutRootKeepAliveDetail.visibility = if (isEnable) View.VISIBLE else View.GONE
        updateRootExcludeRecentsHint()
        if (isEnable) {
            b.btnRootApplyNow.visibility = View.VISIBLE
            b.btnRootRefreshStatus.visibility = View.VISIBLE
            renderRootKeepAliveChecking()
        } else {
            renderKeepAliveHeroStandard()
        }

        b.sbEnableRootKeepAlive.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            if (isUpdatingRootSwitch) return@setOnCheckedChangeListener
            if (isChecked) {
                binding?.layoutRootKeepAliveDetail?.visibility = View.VISIBLE
                binding?.btnRootApplyNow?.visibility = View.VISIBLE
                binding?.btnRootRefreshStatus?.visibility = View.VISIBLE
                updateRootExcludeRecentsHint()
                applyRootKeepAliveNow(showToast = true, revertOnDenied = true)
            } else {
                disableRootKeepAlive()
            }
        }

        b.scbRootDozeAppops.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableRootDozeAppOps = isChecked
            if (initViewsFinished && SettingUtils.enableRootKeepAlive) {
                scheduleDebouncedRootApply(400L)
            }
        }

        b.scbRootOomAdj.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableRootOomAdj = isChecked
            if (initViewsFinished && SettingUtils.enableRootKeepAlive) {
                scheduleDebouncedRootApply(400L)
            }
        }

        b.scbRootWatchdog.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableRootWatchdog = isChecked
            binding?.layoutRootWatchdogInterval?.visibility = if (isChecked) View.VISIBLE else View.GONE
            if (initViewsFinished && SettingUtils.enableRootKeepAlive) {
                scheduleDebouncedRootApply(400L)
            }
        }

        b.scbRootNotifListener.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableRootNotifListener = isChecked
            if (initViewsFinished && SettingUtils.enableRootKeepAlive) {
                scheduleDebouncedRootApply(400L)
            }
        }

        b.scbRootDisableOemDeepSleep.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableRootDisableOemDeepSleep = isChecked
            if (initViewsFinished && SettingUtils.enableRootKeepAlive) {
                scheduleDebouncedRootApply(400L)
            }
        }

        b.sliderRootWatchdogInterval.addOnChangeListener { _, value, fromUser ->
            val newValue = value.toInt()
            binding?.tvRootWatchdogIntervalValue?.text = String.format(
                getString(R.string.template_interval_seconds_value),
                newValue
            )
            if (fromUser && newValue != SettingUtils.rootWatchdogInterval) {
                SettingUtils.rootWatchdogInterval = newValue
                if (initViewsFinished && SettingUtils.enableRootKeepAlive && SettingUtils.enableRootWatchdog) {
                    scheduleDebouncedRootApply(800L)
                }
            }
        }
    }

    private fun scheduleDebouncedRootApply(delayMs: Long) {
        rootSeekBarDebounceJob?.cancel()
        rootSeekBarDebounceJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(delayMs)
            if (binding == null || !isAdded || !SettingUtils.enableRootKeepAlive) return@launch
            applyRootKeepAliveNow(showToast = false, revertOnDenied = true)
        }
    }

    private fun applyRootKeepAliveNow(showToast: Boolean, revertOnDenied: Boolean) {
        val appContext = context?.applicationContext ?: return
        rootSeekBarDebounceJob?.cancel()
        rootStatusJob?.cancel()
        val opId = rootOpSeq.incrementAndGet()

        renderRootKeepAliveChecking()
        setRootActionButtonsEnabled(false)

        val config = SettingUtils.buildRootKeepAliveConfig(enabledOverride = true)
        val scope = (appContext as? App)?.applicationScope ?: viewLifecycleOwner.lifecycleScope
        rootActionJob = scope.launch(Dispatchers.Main) {
            val currentJob = coroutineContext[Job]
            try {
                val report = withContext(NonCancellable) {
                    val result = RootKeepAliveManager.requestRootAndApply(appContext, config)
                    if (rootOpSeq.get() == opId) {
                        if (result.rootGranted) {
                            SettingUtils.enableRootKeepAlive = true
                        } else if (revertOnDenied) {
                            SettingUtils.enableRootKeepAlive = false
                        }
                    }
                    result
                }
                if (binding == null || !isAdded || rootOpSeq.get() != opId) return@launch

                if (!report.rootGranted) {
                    if (revertOnDenied) {
                        setRootSwitchWithoutRecursion(false)
                        binding?.layoutRootKeepAliveDetail?.visibility = View.GONE
                    }
                    renderRootKeepAliveStatus(report.status)
                    val detail = conciseRootDetail(report.errorMessage ?: report.status.detailMessage)
                    val deniedMsg = if (detail != null) {
                        "${getString(R.string.root_permission_denied_toast)} ($detail)"
                    } else {
                        getString(R.string.root_permission_denied_toast)
                    }
                    XToastUtils.error(deniedMsg)
                    return@launch
                }

                setRootSwitchWithoutRecursion(true)
                binding?.layoutRootKeepAliveDetail?.visibility = View.VISIBLE
                renderRootKeepAliveStatus(report.status)
                val applyError = conciseRootDetail(report.errorMessage)
                if (applyError != null) {
                    XToastUtils.warning(
                        String.format(
                            getString(R.string.root_apply_partial_toast),
                            applyError
                        )
                    )
                } else if (showToast) {
                    XToastUtils.success(R.string.root_apply_success_toast)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, "applyRootKeepAliveNow failed: ${t.message}")
                if (binding == null || !isAdded || rootOpSeq.get() != opId) return@launch
                if (revertOnDenied && !SettingUtils.enableRootKeepAlive) {
                    setRootSwitchWithoutRecursion(false)
                    binding?.layoutRootKeepAliveDetail?.visibility = View.GONE
                    renderKeepAliveHeroStandard()
                }
                val errDetail = conciseRootDetail(t.message ?: t.javaClass.simpleName)
                if (errDetail != null) {
                    XToastUtils.error(
                        String.format(
                            getString(R.string.root_apply_partial_toast),
                            errDetail
                        )
                    )
                } else {
                    XToastUtils.error(R.string.root_permission_denied_toast)
                }
            } finally {
                if (rootActionJob == currentJob && binding != null && isAdded) {
                    setRootActionButtonsEnabled(true)
                }
            }
        }
    }

    private fun disableRootKeepAlive() {
        val appContext = context?.applicationContext ?: return
        rootSeekBarDebounceJob?.cancel()
        rootStatusJob?.cancel()
        val opId = rootOpSeq.incrementAndGet()

        SettingUtils.enableRootKeepAlive = false
        binding?.layoutRootKeepAliveDetail?.visibility = View.GONE
        setRootActionButtonsEnabled(true)
        renderKeepAliveHeroStandard()

        val scope = (appContext as? App)?.applicationScope ?: viewLifecycleOwner.lifecycleScope
        rootActionJob = scope.launch(Dispatchers.Main) {
            try {
                withContext(NonCancellable) {
                    RootKeepAliveManager.disableAndClean(appContext)
                }
                if (binding != null && isAdded && rootOpSeq.get() == opId) {
                    XToastUtils.info(R.string.root_watchdog_stopped_toast)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "disableRootKeepAlive disableAndClean failed: ${t.message}")
            }
        }
    }

    private fun refreshRootKeepAliveStatus(useRoot: Boolean, showLoading: Boolean) {
        val appContext = context?.applicationContext ?: return
        if (!showLoading && rootActionJob?.isActive == true) return

        rootStatusJob?.cancel()
        if (showLoading) {
            renderRootKeepAliveChecking()
            setRootActionButtonsEnabled(false)
        }

        rootStatusJob = viewLifecycleOwner.lifecycleScope.launch {
            val currentJob = coroutineContext[Job]
            try {
                val status = RootKeepAliveManager.queryStatus(appContext, useRoot = useRoot)
                if (binding == null || !isAdded) return@launch
                renderRootKeepAliveStatus(status)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "refreshRootKeepAliveStatus failed: ${t.message}")
            } finally {
                if (showLoading && rootStatusJob == currentJob && rootActionJob?.isActive != true && binding != null && isAdded) {
                    setRootActionButtonsEnabled(true)
                }
            }
        }
    }

    private fun setRootSwitchWithoutRecursion(checked: Boolean) {
        val sb = binding?.sbEnableRootKeepAlive ?: return
        isUpdatingRootSwitch = true
        sb.isChecked = checked
        isUpdatingRootSwitch = false
    }

    private fun setRootActionButtonsEnabled(enabled: Boolean) {
        val b = binding ?: return
        b.btnRootApplyNow.isEnabled = enabled
        b.btnRootRefreshStatus.isEnabled = enabled
        val alpha = if (enabled) 1.0f else 0.5f
        b.btnRootApplyNow.alpha = alpha
        b.btnRootRefreshStatus.alpha = alpha
    }

    private fun updateRootExcludeRecentsHint() {
        binding?.tvRootExcludeRecentsHint?.visibility =
            if (SettingUtils.enableExcludeFromRecents) View.VISIBLE else View.GONE
    }

    private fun hasOplusBatteryPackage(): Boolean {
        return try {
            requireContext().packageManager.getPackageInfo("com.oplus.battery", 0)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun renderKeepAliveHeroStandard() {
        val b = binding ?: return
        if (!isAdded) return
        val ctx = requireContext()

        b.cardKeepAliveHero.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.md_surface_container_high))
        b.badgeHeroIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_surface_card))
        b.ivHeroShield.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_on_surface))
        b.tvHeroTitle.text = getString(R.string.root_hero_title_standard)
        b.tvHeroTitle.setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface))
        b.tvHeroSubtitle.text = getString(R.string.root_hero_subtitle_standard)
        b.tvHeroSubtitle.setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface_variant))
        b.cgRootTelemetry.removeAllViews()
        b.cgRootTelemetry.visibility = View.GONE
        b.tvRootDetailWarning.visibility = View.GONE
        b.btnRootApplyNow.visibility = View.GONE
        b.btnRootRefreshStatus.visibility = View.GONE
        b.layoutRootKeepAliveDetail.visibility = View.GONE
    }

    private fun renderRootKeepAliveChecking() {
        val b = binding ?: return
        if (!isAdded) return
        val checking = getString(R.string.root_status_checking)

        b.tvHeroTitle.text = getString(R.string.root_hero_title_checking)
        b.btnRootApplyNow.visibility = View.VISIBLE
        b.btnRootRefreshStatus.visibility = View.VISIBLE

        b.tvRootStatusAccess.text = String.format(getString(R.string.root_status_access), checking)
        b.tvRootStatusWatchdog.text = String.format(getString(R.string.root_status_watchdog), checking)
        b.tvRootStatusOom.text = String.format(getString(R.string.root_status_oom), checking)
        b.tvRootStatusDoze.text = String.format(getString(R.string.root_status_doze), checking)
        if (b.tvRootStatusOem.visibility == View.VISIBLE) {
            b.tvRootStatusOem.text = String.format(getString(R.string.root_status_oem), checking)
        }
        if (b.tvRootStatusDeepsleep.visibility == View.VISIBLE) {
            b.tvRootStatusDeepsleep.text = String.format(getString(R.string.root_status_oem_deepsleep), checking)
        }
    }

    private fun renderRootKeepAliveStatus(status: RootKeepAliveStatus) {
        val b = binding ?: return
        if (!isAdded) return
        val ctx = requireContext()

        // 1. Update verbose diagnostics inside collapsible detail block
        val accessText = getString(
            if (status.rootGranted) R.string.root_status_granted else R.string.root_status_denied
        )
        b.tvRootStatusAccess.text = String.format(getString(R.string.root_status_access), accessText)

        val watchdogText = if (status.watchdogRunning && status.watchdogPid != null) {
            String.format(getString(R.string.root_status_watchdog_running), status.watchdogPid)
        } else {
            getString(R.string.root_status_watchdog_stopped)
        }
        b.tvRootStatusWatchdog.text = String.format(getString(R.string.root_status_watchdog), watchdogText)

        val oomText = when (val adj = status.oomScoreAdj) {
            null -> getString(R.string.root_status_unknown)
            else -> String.format(
                getString(
                    if (status.isOomProtected) R.string.root_status_oom_protected
                    else R.string.root_status_oom_unprotected
                ),
                adj
            )
        }
        b.tvRootStatusOom.text = String.format(getString(R.string.root_status_oom), oomText)

        val dozeText = when {
            status.inInvalidDozeWhitelist == true -> getString(R.string.root_status_doze_invalid_trap)
            status.dozeWhitelisted == true -> getString(R.string.root_status_doze_whitelisted)
            status.dozeWhitelisted == false -> getString(R.string.root_status_doze_restricted)
            else -> getString(R.string.root_status_unknown)
        }
        val freezeText = when (status.freezeState) {
            FreezeState.UNFROZEN -> getString(R.string.root_status_freeze_unfrozen)
            FreezeState.FROZEN -> getString(R.string.root_status_freeze_frozen)
            FreezeState.UNKNOWN -> getString(R.string.root_status_unknown)
        }
        b.tvRootStatusDoze.text = String.format(
            getString(R.string.root_status_doze),
            "$dozeText / $freezeText"
        )

        val hasOemTelemetry = status.oemWhitelistActive != null ||
            status.oemHansKeepAliveActive != null ||
            status.inInvalidDozeWhitelist != null
        if (!hasOemTelemetry) {
            b.tvRootStatusOem.visibility = View.GONE
        } else {
            val parts = mutableListOf<String>()
            when (status.oemWhitelistActive) {
                true -> parts.add(getString(R.string.root_status_oem_bg_allowed))
                false -> parts.add(getString(R.string.root_status_oem_bg_restricted))
                null -> Unit
            }
            when (status.oemHansKeepAliveActive) {
                true -> parts.add(getString(R.string.root_status_oem_hans_active))
                false -> parts.add(getString(R.string.root_status_oem_hans_inactive))
                null -> Unit
            }
            if (status.inInvalidDozeWhitelist == true) {
                parts.add(getString(R.string.root_status_oem_invalid_doze))
            }

            val needsReapply = status.oemWhitelistActive == false ||
                status.oemHansKeepAliveActive == false ||
                status.inInvalidDozeWhitelist == true
            val baseSummary = if (parts.isNotEmpty()) {
                parts.joinToString(" / ")
            } else {
                getString(R.string.root_status_unknown)
            }
            val fullSummary = if (needsReapply) {
                String.format(getString(R.string.root_status_oem_needs_fix), baseSummary)
            } else {
                baseSummary
            }
            b.tvRootStatusOem.visibility = View.VISIBLE
            b.tvRootStatusOem.text = String.format(getString(R.string.root_status_oem), fullSummary)
        }

        when (status.oemDeepSleepNetworkCut) {
            null -> {
                b.tvRootStatusDeepsleep.visibility = View.GONE
            }

            true -> {
                b.layoutRootDisableOemDeepSleep.visibility = View.VISIBLE
                b.tvRootStatusDeepsleep.visibility = View.VISIBLE
                b.tvRootStatusDeepsleep.text = String.format(
                    getString(R.string.root_status_oem_deepsleep),
                    getString(R.string.root_status_oem_deepsleep_cut_warn)
                )
            }

            false -> {
                b.layoutRootDisableOemDeepSleep.visibility = View.VISIBLE
                b.tvRootStatusDeepsleep.visibility = View.VISIBLE
                b.tvRootStatusDeepsleep.text = String.format(
                    getString(R.string.root_status_oem_deepsleep),
                    getString(R.string.root_status_oem_deepsleep_safe)
                )
            }
        }

        // 2. Render Hero Card visual state & compact telemetry pills
        val showActions = SettingUtils.enableRootKeepAlive
        b.btnRootApplyNow.visibility = if (showActions) View.VISIBLE else View.GONE
        b.btnRootRefreshStatus.visibility = if (showActions) View.VISIBLE else View.GONE
        b.cgRootTelemetry.removeAllViews()

        if (!status.rootGranted) {
            b.cardKeepAliveHero.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.status_error_container))
            b.badgeHeroIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_surface_card))
            b.ivHeroShield.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_error_solid))
            b.tvHeroTitle.text = getString(R.string.root_hero_title_error)
            b.tvHeroTitle.setTextColor(ContextCompat.getColor(ctx, R.color.status_error_on))
            val detail = conciseRootDetail(status.detailMessage)
            b.tvHeroSubtitle.text = if (detail != null) {
                "${getString(R.string.root_hero_subtitle_denied)}\n$detail"
            } else {
                getString(R.string.root_hero_subtitle_denied)
            }
            b.tvHeroSubtitle.setTextColor(ContextCompat.getColor(ctx, R.color.status_error_on))
            b.tvRootDetailWarning.visibility = View.GONE

            addTelemetryPill(b, getString(R.string.root_pill_root_denied), R.color.status_error_on)
            b.cgRootTelemetry.visibility = View.VISIBLE
            return
        }

        val watchdogWarning = SettingUtils.enableRootWatchdog && !status.watchdogRunning
        val frozenWarning = status.freezeState == FreezeState.FROZEN
        val invalidDozeWarning = status.inInvalidDozeWhitelist == true
        val dozeRestrictedWarning = SettingUtils.enableRootDozeAppOps && status.dozeWhitelisted == false
        val oemWhitelistWarning = status.oemWhitelistActive == false
        val oemHansWarning = status.oemHansKeepAliveActive == false
        val deepSleepWarning = status.oemDeepSleepNetworkCut == true
        val oomWarning = SettingUtils.enableRootOomAdj && status.oomScoreAdj != null && !status.isOomProtected

        val warnings = mutableListOf<String>()
        if (invalidDozeWarning) warnings.add(getString(R.string.root_status_doze_invalid_trap))
        if (oemWhitelistWarning) warnings.add(getString(R.string.root_status_oem_bg_restricted))
        if (oemHansWarning) warnings.add(getString(R.string.root_status_oem_hans_inactive))
        if (frozenWarning) warnings.add(getString(R.string.root_status_freeze_frozen))
        if (deepSleepWarning) warnings.add(getString(R.string.root_status_oem_deepsleep_cut_warn))
        if (watchdogWarning) warnings.add(getString(R.string.root_status_watchdog_stopped))
        if (dozeRestrictedWarning && !invalidDozeWarning) warnings.add(getString(R.string.root_status_doze_restricted))
        conciseRootDetail(status.detailMessage)?.let { warnings.add(it) }

        val hasWarning = warnings.isNotEmpty() || oomWarning

        if (hasWarning) {
            b.cardKeepAliveHero.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.status_warning_container))
            b.badgeHeroIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_surface_card))
            b.ivHeroShield.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_warning_solid))
            b.tvHeroTitle.text = getString(R.string.root_hero_title_warning)
            b.tvHeroTitle.setTextColor(ContextCompat.getColor(ctx, R.color.status_warning_on))
            b.tvHeroSubtitle.setTextColor(ContextCompat.getColor(ctx, R.color.status_warning_on))
            if (warnings.isNotEmpty()) {
                b.tvRootDetailWarning.visibility = View.VISIBLE
                b.tvRootDetailWarning.text = warnings.joinToString(" · ")
                b.tvRootDetailWarning.setTextColor(ContextCompat.getColor(ctx, R.color.status_warning_on))
            } else {
                b.tvRootDetailWarning.visibility = View.GONE
            }
        } else {
            b.cardKeepAliveHero.setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.status_success_container))
            b.badgeHeroIcon.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_surface_card))
            b.ivHeroShield.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.status_success_solid))
            b.tvHeroTitle.text = getString(R.string.root_hero_title_running)
            b.tvHeroTitle.setTextColor(ContextCompat.getColor(ctx, R.color.status_success_on))
            b.tvHeroSubtitle.setTextColor(ContextCompat.getColor(ctx, R.color.status_success_on))
            b.tvRootDetailWarning.visibility = View.GONE
        }

        b.tvHeroSubtitle.text = if (status.watchdogRunning && status.watchdogPid != null) {
            String.format(
                getString(R.string.root_hero_subtitle_running),
                status.watchdogPid,
                SettingUtils.rootWatchdogInterval
            )
        } else {
            getString(R.string.root_hero_subtitle_no_watchdog)
        }

        // Populate compact telemetry pills (crisp md_surface_card pill + semantic text for WCAG AAA in Day & Night)
        addTelemetryPill(b, getString(R.string.root_pill_root_ok), R.color.status_success_on)

        if (status.watchdogRunning) {
            addTelemetryPill(
                b,
                String.format(getString(R.string.root_pill_watchdog_on), SettingUtils.rootWatchdogInterval),
                R.color.status_success_on
            )
        } else {
            addTelemetryPill(
                b,
                getString(R.string.root_pill_watchdog_off),
                if (SettingUtils.enableRootWatchdog) R.color.status_warning_on else R.color.status_neutral_on
            )
        }

        if (status.oomScoreAdj != null) {
            addTelemetryPill(
                b,
                String.format(getString(R.string.root_pill_oom), status.oomScoreAdj),
                if (status.isOomProtected) R.color.status_success_on else R.color.status_warning_on
            )
        } else {
            addTelemetryPill(b, getString(R.string.root_pill_oom_unknown), R.color.status_neutral_on)
        }

        when {
            status.inInvalidDozeWhitelist == true || status.dozeWhitelisted == false ->
                addTelemetryPill(b, getString(R.string.root_pill_doze_warn), R.color.status_warning_on)

            status.dozeWhitelisted == true ->
                addTelemetryPill(b, getString(R.string.root_pill_doze_ok), R.color.status_success_on)
        }

        when (status.freezeState) {
            FreezeState.UNFROZEN ->
                addTelemetryPill(b, getString(R.string.root_pill_unfrozen), R.color.status_success_on)

            FreezeState.FROZEN ->
                addTelemetryPill(b, getString(R.string.root_pill_frozen), R.color.status_error_on)

            FreezeState.UNKNOWN -> Unit
        }

        if (hasOemTelemetry) {
            val hansNeedsFix = status.oemWhitelistActive == false ||
                status.oemHansKeepAliveActive == false ||
                status.inInvalidDozeWhitelist == true
            addTelemetryPill(
                b,
                getString(if (hansNeedsFix) R.string.root_pill_hans_warn else R.string.root_pill_hans_ok),
                if (hansNeedsFix) R.color.status_warning_on else R.color.status_success_on
            )
        }

        when (status.oemDeepSleepNetworkCut) {
            true -> addTelemetryPill(b, getString(R.string.root_pill_deepsleep_risk), R.color.status_warning_on)
            false -> addTelemetryPill(b, getString(R.string.root_pill_deepsleep_safe), R.color.status_success_on)
            null -> Unit
        }

        b.cgRootTelemetry.visibility = if (b.cgRootTelemetry.childCount > 0) View.VISIBLE else View.GONE
    }

    private fun addTelemetryPill(
        b: FragmentSettingsBinding,
        label: String,
        @ColorRes textColorRes: Int
    ) {
        val ctx = requireContext()
        val padH = dpToPx(8)
        val padV = dpToPx(3)
        val pill = TextView(ctx).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            setTextColor(ContextCompat.getColor(ctx, textColorRes))
            fontFeatureSettings = "tnum"
            setPadding(padH, padV, padH, padV)
            background = ContextCompat.getDrawable(ctx, R.drawable.bg_pill_badge)?.mutate()
            backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(ctx, R.color.md_surface_card))
            gravity = Gravity.CENTER
            includeFontPadding = false
        }
        b.cgRootTelemetry.addView(pill)
    }

    // ==================== Non-Root Keep-Alive Controls ====================

    private fun checkWithReboot(sbWithReboot: MaterialSwitch, tvAutoStartup: TextView) {
        tvAutoStartup.text = getAutoStartTips()

        val cm = ComponentName(getAppPackageName(), BootCompletedReceiver::class.java.name)
        val pm: PackageManager = getPackageManager()
        val state = pm.getComponentEnabledSetting(cm)
        sbWithReboot.isChecked = !(state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER)
        sbWithReboot.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            try {
                val newState = if (isChecked) {
                    PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                } else {
                    PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                }
                pm.setComponentEnabledSetting(cm, newState, PackageManager.DONT_KILL_APP)
                if (isChecked) startToAutoStartSetting(requireContext())
            } catch (e: Exception) {
                XToastUtils.error(e.message.toString())
            }
        }
    }

    @RequiresApi(api = Build.VERSION_CODES.M)
    @SuppressLint("ObsoleteSdkInt")
    private fun batterySetting(layoutBatterySetting: LinearLayout, sbBatterySetting: MaterialSwitch) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            layoutBatterySetting.visibility = View.GONE
            return
        }

        try {
            refreshBatteryOptimizationSwitch()
            sbBatterySetting.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
                if (isUpdatingBatterySwitch) return@setOnCheckedChangeListener
                val currentlyIgnored = KeepAliveUtils.isIgnoreBatteryOptimization(requireActivity())
                if (isChecked && !currentlyIgnored) {
                    KeepAliveUtils.ignoreBatteryOptimization(requireActivity())
                } else if (isChecked) {
                    XToastUtils.info(R.string.isIgnored)
                    setBatterySwitchSilently(true)
                } else {
                    XToastUtils.info(R.string.isIgnored2)
                    setBatterySwitchSilently(currentlyIgnored)
                }
            }
        } catch (ex: Exception) {
            ex.printStackTrace()
        }
    }

    private fun refreshBatteryOptimizationSwitch() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M || !isAdded) return
        try {
            val ignored = KeepAliveUtils.isIgnoreBatteryOptimization(requireActivity())
            setBatterySwitchSilently(ignored)
        } catch (ex: Exception) {
            Log.w(TAG, "refreshBatteryOptimizationSwitch failed: ${ex.message}")
        }
    }

    private fun setBatterySwitchSilently(checked: Boolean) {
        val sb = binding?.sbBatterySetting ?: return
        isUpdatingBatterySwitch = true
        sb.isChecked = checked
        isUpdatingBatterySwitch = false
    }

    @SuppressLint("ObsoleteSdkInt")
    private fun switchExcludeFromRecents(
        layoutExcludeFromRecents: LinearLayout,
        sbExcludeFromRecents: MaterialSwitch
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
            layoutExcludeFromRecents.visibility = View.GONE
            return
        }
        sbExcludeFromRecents.isChecked = SettingUtils.enableExcludeFromRecents
        sbExcludeFromRecents.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableExcludeFromRecents = isChecked
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val am = App.context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
                val tasks = am.appTasks
                if (!tasks.isNullOrEmpty()) {
                    tasks[0].setExcludeFromRecents(isChecked)
                }
            }
            updateRootExcludeRecentsHint()
        }
    }

    private fun switchEnableCactus(
        sbEnableCactus: MaterialSwitch,
        scbPlaySilenceMusic: MaterialSwitch,
        scbOnePixelActivity: MaterialSwitch,
        layoutMusicInterval: LinearLayout,
        tvMusicIntervalValue: TextView,
        sliderMusicInterval: Slider
    ) {
        val layoutCactusOptional = binding?.layoutCactusOptional ?: return
        val isEnable = SettingUtils.enableCactus
        sbEnableCactus.isChecked = isEnable
        layoutCactusOptional.visibility = if (isEnable) View.VISIBLE else View.GONE
        layoutMusicInterval.visibility = if (isEnable && SettingUtils.enablePlaySilenceMusic) View.VISIBLE else View.GONE

        sbEnableCactus.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            layoutCactusOptional.visibility = if (isChecked) View.VISIBLE else View.GONE
            layoutMusicInterval.visibility = if (isChecked && SettingUtils.enablePlaySilenceMusic) View.VISIBLE else View.GONE
            SettingUtils.enableCactus = isChecked
            XToastUtils.warning(getString(R.string.need_to_restart))
        }

        scbPlaySilenceMusic.isChecked = SettingUtils.enablePlaySilenceMusic
        scbPlaySilenceMusic.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enablePlaySilenceMusic = isChecked
            layoutMusicInterval.visibility = if (isChecked) View.VISIBLE else View.GONE
            XToastUtils.warning(getString(R.string.need_to_restart))
        }

        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            binding?.layoutOnePixelActivity?.visibility = View.VISIBLE
        }
        scbOnePixelActivity.isChecked = SettingUtils.enableOnePixelActivity
        scbOnePixelActivity.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableOnePixelActivity = isChecked
            XToastUtils.warning(getString(R.string.need_to_restart))
        }

        val initialInterval = SettingUtils.musicInterval.coerceIn(1, 300)
        sliderMusicInterval.value = initialInterval.toFloat()
        tvMusicIntervalValue.text = String.format(
            getString(R.string.template_interval_seconds_value),
            initialInterval
        )
        var intervalChangedDuringDrag = false
        sliderMusicInterval.addOnChangeListener { _, value, fromUser ->
            val newValue = value.toInt()
            tvMusicIntervalValue.text = String.format(
                getString(R.string.template_interval_seconds_value),
                newValue
            )
            if (fromUser && newValue != SettingUtils.musicInterval) {
                SettingUtils.musicInterval = newValue
                intervalChangedDuringDrag = true
            }
        }
        sliderMusicInterval.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {
                intervalChangedDuringDrag = false
            }

            override fun onStopTrackingTouch(slider: Slider) {
                if (intervalChangedDuringDrag) {
                    intervalChangedDuringDrag = false
                    XToastUtils.warning(getString(R.string.need_to_restart))
                }
            }
        })
    }

    // ==================== Card 2: Forwarding Sources ====================

    private fun switchEnableSms(sbEnableSms: MaterialSwitch) {
        sbEnableSms.isChecked = SettingUtils.enableSms
        sbEnableSms.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableSms = isChecked
            if (isChecked) {
                XXPermissions.with(this)
                    .permission(PermissionLists.getReceiveWapPushPermission())
                    .permission(PermissionLists.getReceiveMmsPermission())
                    .permission(PermissionLists.getReceiveSmsPermission())
                    .permission(PermissionLists.getReadSmsPermission())
                    .request(object : OnPermissionCallback {
                        override fun onResult(
                            grantedList: MutableList<IPermission>,
                            deniedList: MutableList<IPermission>
                        ) {
                            if (!isAdded || binding == null) return
                            if (deniedList.isNotEmpty()) {
                                val doNotAskAgain = XXPermissions.isDoNotAskAgainPermissions(
                                    requireActivity(),
                                    deniedList
                                )
                                if (doNotAskAgain) {
                                    XToastUtils.error(R.string.toast_denied_never)
                                    XXPermissions.startPermissionActivity(requireContext(), deniedList)
                                }
                                XToastUtils.warning(
                                    getString(R.string.forward_sms) + ": " + getString(R.string.toast_granted_part)
                                )
                                SettingUtils.enableSms = false
                                sbEnableSms.isChecked = false
                                return
                            }
                            XToastUtils.info(R.string.toast_granted_all)
                        }
                    })
            }
        }
    }

    private fun switchEnablePhone(
        sbEnablePhone: MaterialSwitch,
        chipCallType1: Chip,
        chipCallType2: Chip,
        chipCallType3: Chip,
        chipCallType4: Chip,
        chipCallType5: Chip,
        chipCallType6: Chip
    ) {
        chipCallType1.isChecked = SettingUtils.enableCallType1
        chipCallType2.isChecked = SettingUtils.enableCallType2
        chipCallType3.isChecked = SettingUtils.enableCallType3
        chipCallType4.isChecked = SettingUtils.enableCallType4
        chipCallType5.isChecked = SettingUtils.enableCallType5
        chipCallType6.isChecked = SettingUtils.enableCallType6
        sbEnablePhone.isChecked = SettingUtils.enablePhone

        fun hasAnyCallTypeEnabled(): Boolean =
            SettingUtils.enableCallType1 || SettingUtils.enableCallType2 ||
                SettingUtils.enableCallType3 || SettingUtils.enableCallType4 ||
                SettingUtils.enableCallType5 || SettingUtils.enableCallType6

        sbEnablePhone.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            if (isChecked && !hasAnyCallTypeEnabled()) {
                XToastUtils.info(R.string.enable_phone_fw_tips)
                SettingUtils.enablePhone = false
                sbEnablePhone.isChecked = false
                return@setOnCheckedChangeListener
            }
            SettingUtils.enablePhone = isChecked
            if (isChecked) {
                XXPermissions.with(this)
                    .permission(PermissionLists.getReadPhoneStatePermission())
                    .permission(PermissionLists.getReadPhoneNumbersPermission())
                    .permission(PermissionLists.getReadCallLogPermission())
                    .permission(PermissionLists.getReadContactsPermission())
                    .request(object : OnPermissionCallback {
                        override fun onResult(
                            grantedList: MutableList<IPermission>,
                            deniedList: MutableList<IPermission>
                        ) {
                            if (!isAdded || binding == null) return
                            if (deniedList.isNotEmpty()) {
                                val doNotAskAgain = XXPermissions.isDoNotAskAgainPermissions(
                                    requireActivity(),
                                    deniedList
                                )
                                if (doNotAskAgain) {
                                    XToastUtils.error(R.string.toast_denied_never)
                                    XXPermissions.startPermissionActivity(requireContext(), deniedList)
                                }
                                XToastUtils.error(
                                    getString(R.string.forward_calls) + ": " + getString(R.string.toast_denied)
                                )
                                SettingUtils.enablePhone = false
                                sbEnablePhone.isChecked = false
                            }
                        }
                    })
            }
        }

        fun bindCallTypeChip(chip: Chip, setter: (Boolean) -> Unit) {
            chip.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
                setter(isChecked)
                if (!isChecked && !hasAnyCallTypeEnabled()) {
                    XToastUtils.info(R.string.enable_phone_fw_tips)
                    SettingUtils.enablePhone = false
                    sbEnablePhone.isChecked = false
                }
            }
        }

        bindCallTypeChip(chipCallType1) { SettingUtils.enableCallType1 = it }
        bindCallTypeChip(chipCallType2) { SettingUtils.enableCallType2 = it }
        bindCallTypeChip(chipCallType3) { SettingUtils.enableCallType3 = it }
        bindCallTypeChip(chipCallType4) { SettingUtils.enableCallType4 = it }
        bindCallTypeChip(chipCallType5) { SettingUtils.enableCallType5 = it }
        bindCallTypeChip(chipCallType6) { SettingUtils.enableCallType6 = it }
    }

    private fun switchEnableAppNotify(
        sbEnableAppNotify: MaterialSwitch,
        scbCancelAppNotify: MaterialSwitch,
        scbNotUserPresent: MaterialSwitch
    ) {
        val isEnable = SettingUtils.enableAppNotify
        sbEnableAppNotify.isChecked = isEnable
        binding?.layoutOptionalAction?.visibility = if (isEnable) View.VISIBLE else View.GONE

        sbEnableAppNotify.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            binding?.layoutOptionalAction?.visibility = if (isChecked) View.VISIBLE else View.GONE
            SettingUtils.enableAppNotify = isChecked
            if (isChecked) {
                XXPermissions.with(this)
                    .permission(
                        PermissionLists.getBindNotificationListenerServicePermission(
                            NotificationService::class.java
                        )
                    )
                    .request(object : OnPermissionCallback {
                        override fun onResult(
                            grantedList: MutableList<IPermission>,
                            deniedList: MutableList<IPermission>
                        ) {
                            if (!isAdded || binding == null) return
                            if (deniedList.isNotEmpty()) {
                                Log.e(TAG, "onGranted: permissions=$deniedList, allGranted=false")
                                SettingUtils.enableAppNotify = false
                                sbEnableAppNotify.isChecked = false
                                XToastUtils.error(R.string.tips_notification_listener)
                                return
                            }
                            SettingUtils.enableAppNotify = true
                            sbEnableAppNotify.isChecked = true
                            CommonUtils.toggleNotificationListenerService(requireContext())
                            if (initViewsFinished && SettingUtils.enableRootKeepAlive && SettingUtils.enableRootNotifListener) {
                                scheduleDebouncedRootApply(400L)
                            }
                        }
                    })
            } else if (initViewsFinished && SettingUtils.enableRootKeepAlive && SettingUtils.enableRootNotifListener) {
                scheduleDebouncedRootApply(400L)
            }
        }

        scbCancelAppNotify.isChecked = SettingUtils.enableCancelAppNotify
        scbCancelAppNotify.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableCancelAppNotify = isChecked
        }

        scbNotUserPresent.isChecked = SettingUtils.enableNotUserPresent
        scbNotUserPresent.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableNotUserPresent = isChecked
        }
    }

    private fun editExtraAppList(textAppList: EditText) {
        textAppList.setText(SettingUtils.cancelExtraAppNotify)
        textAppList.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                SettingUtils.cancelExtraAppNotify = textAppList.text.toString()
                    .trim()
                    .replace("\r", "")
                    .replace(Regex("\\n+"), "\n")
                    .removeSuffix("\n")
            }
        })
    }

    private fun editAppNotifyBlacklist(textBlacklist: EditText) {
        textBlacklist.setText(SettingUtils.appNotifyBlacklist)
        textBlacklist.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                SettingUtils.appNotifyBlacklist = textBlacklist.text.toString()
                    .trim()
                    .replace("\r", "")
                    .replace(Regex("\\n+"), "\n")
                    .removeSuffix("\n")
            }
        })
    }

    // ==================== Card 3: Message Templates & Live Bark Preview ====================

    private fun initTemplateCard(b: FragmentSettingsBinding) {
        val locale = getCurrentAppLocale()
        isPreviewExpanded = false
        currentSampleType = SampleType.SMS_OTP

        // 1. Build Preset FilterChips
        b.cgTemplatePresets.removeAllViews()
        presetChipIdByPresetId.clear()
        presetIdByChipId.clear()
        for (preset in TemplatePresets.PRESETS) {
            val chip = createStyledFilterChip(preset.displayName(locale))
            chip.id = View.generateViewId()
            presetChipIdByPresetId[preset.id] = chip.id
            presetIdByChipId[chip.id] = preset.id
            b.cgTemplatePresets.addView(chip)
        }

        // 2. Build Curated Variable AssistChips (excludes removed LOCATION tags, includes 6 smart tags)
        b.cgTemplateTags.removeAllViews()
        for (tagItem in TemplatePresets.getTagsForScene("all")) {
            val chip = createStyledAssistChip(tagItem.displayLabel(locale))
            chip.setOnClickListener {
                val target: EditText = if (b.etTitleTemplate.hasFocus()) {
                    b.etTitleTemplate
                } else {
                    b.etSmsTemplate
                }
                CommonUtils.insertOrReplaceText2Cursor(target, tagItem.tag)
            }
            b.cgTemplateTags.addView(chip)
        }

        // 3. Detect initial preset WITHOUT ever overwriting user custom templates
        val isTemplateOn = SettingUtils.enableSmsTemplate
        currentPresetId = when {
            SettingUtils.templatePresetId == TemplatePresets.PRESET_CUSTOM -> TemplatePresets.PRESET_CUSTOM
            isTemplateOn -> TemplatePresets.detectPresetId(
                enableSmsTemplate = true,
                titleTemplate = SettingUtils.titleTemplate,
                bodyTemplate = SettingUtils.smsTemplate
            )
            else -> SettingUtils.templatePresetId.ifBlank { TemplatePresets.PRESET_MINIMAL_BARK }
        }

        isUpdatingTemplateUi = true
        b.sbSmsTemplate.isChecked = isTemplateOn
        b.layoutSmsTemplate.visibility = if (isTemplateOn) View.VISIBLE else View.GONE
        b.etTitleTemplate.setText(SettingUtils.titleTemplate)
        b.etSmsTemplate.setText(SettingUtils.smsTemplate)
        presetChipIdByPresetId[currentPresetId]?.let { b.cgTemplatePresets.check(it) }
        b.chipSampleSms.isChecked = true
        isUpdatingTemplateUi = false

        syncTemplatePresetUi(locale)
        updatePreviewExpandState()
        renderTemplatePreview()

        // 4. Master toggle — NEVER clears saved custom templates when toggled OFF
        b.sbSmsTemplate.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            if (isUpdatingTemplateUi) return@setOnCheckedChangeListener
            SettingUtils.enableSmsTemplate = isChecked
            b.layoutSmsTemplate.visibility = if (isChecked) View.VISIBLE else View.GONE
            if (isChecked) {
                if (SettingUtils.smsTemplate.isBlank() && SettingUtils.titleTemplate.isBlank()) {
                    applySelectedTemplatePreset(TemplatePresets.PRESET_MINIMAL_BARK)
                } else {
                    currentPresetId = if (SettingUtils.templatePresetId == TemplatePresets.PRESET_CUSTOM) {
                        TemplatePresets.PRESET_CUSTOM
                    } else {
                        TemplatePresets.detectPresetId(
                            enableSmsTemplate = true,
                            titleTemplate = SettingUtils.titleTemplate,
                            bodyTemplate = SettingUtils.smsTemplate
                        )
                    }
                    isUpdatingTemplateUi = true
                    presetChipIdByPresetId[currentPresetId]?.let { b.cgTemplatePresets.check(it) }
                    isUpdatingTemplateUi = false
                    syncTemplatePresetUi(getCurrentAppLocale())
                    renderTemplatePreview()
                }
            }
        }

        // 5. Preset selection listener
        b.cgTemplatePresets.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isUpdatingTemplateUi) return@setOnCheckedStateChangeListener
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val presetId = presetIdByChipId[checkedId] ?: return@setOnCheckedStateChangeListener
            applySelectedTemplatePreset(presetId)
        }

        // 6. Preview sample switcher
        b.cgPreviewSamples.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isUpdatingTemplateUi) return@setOnCheckedStateChangeListener
            currentSampleType = when (checkedIds.firstOrNull()) {
                R.id.chip_sample_call -> SampleType.MISSED_CALL
                R.id.chip_sample_app -> SampleType.APP_WECHAT
                else -> SampleType.SMS_OTP
            }
            renderTemplatePreview()
        }

        // 7. Live editors
        b.etTitleTemplate.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                if (isUpdatingTemplateUi) return
                SettingUtils.titleTemplate = s.toString().trim()
                markTemplateAsCustomIfNeeded()
                renderTemplatePreview()
            }
        })

        b.etSmsTemplate.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                if (isUpdatingTemplateUi) return
                SettingUtils.smsTemplate = s.toString().trim()
                markTemplateAsCustomIfNeeded()
                renderTemplatePreview()
            }
        })
    }

    private fun applySelectedTemplatePreset(presetId: String) {
        val b = binding ?: return
        currentPresetId = presetId
        val locale = getCurrentAppLocale()

        if (presetId == TemplatePresets.PRESET_CUSTOM) {
            TemplatePresets.applyPreset(TemplatePresets.PRESET_CUSTOM, locale)
            isUpdatingTemplateUi = true
            b.etTitleTemplate.setText(SettingUtils.titleTemplate)
            b.etSmsTemplate.setText(SettingUtils.smsTemplate)
            presetChipIdByPresetId[presetId]?.let { b.cgTemplatePresets.check(it) }
            isUpdatingTemplateUi = false
        } else {
            val applied = TemplatePresets.applyPreset(presetId, locale)
            isUpdatingTemplateUi = true
            b.etTitleTemplate.setText(applied?.titleTemplate.orEmpty())
            b.etSmsTemplate.setText(applied?.bodyTemplateForLocale(locale).orEmpty())
            presetChipIdByPresetId[presetId]?.let { b.cgTemplatePresets.check(it) }
            isUpdatingTemplateUi = false
        }

        syncTemplatePresetUi(locale)
        renderTemplatePreview()
    }

    private fun customizeFromActivePreset() {
        val b = binding ?: return
        val locale = getCurrentAppLocale()
        val activePreset = TemplatePresets.findById(currentPresetId)
        val seedTitle = SettingUtils.titleTemplate.ifBlank { activePreset?.titleTemplate.orEmpty() }
        val seedBody = SettingUtils.smsTemplate.ifBlank { activePreset?.bodyTemplateForLocale(locale).orEmpty() }

        SettingUtils.titleTemplate = seedTitle
        SettingUtils.smsTemplate = seedBody
        TemplatePresets.applyPreset(TemplatePresets.PRESET_CUSTOM, locale)
        currentPresetId = TemplatePresets.PRESET_CUSTOM

        isUpdatingTemplateUi = true
        b.etTitleTemplate.setText(seedTitle)
        b.etSmsTemplate.setText(seedBody)
        presetChipIdByPresetId[TemplatePresets.PRESET_CUSTOM]?.let { b.cgTemplatePresets.check(it) }
        isUpdatingTemplateUi = false

        syncTemplatePresetUi(locale)
        renderTemplatePreview()
        b.etSmsTemplate.requestFocus()
        b.etSmsTemplate.setSelection(b.etSmsTemplate.text?.length ?: 0)
    }

    private fun markTemplateAsCustomIfNeeded() {
        if (currentPresetId == TemplatePresets.PRESET_CUSTOM) return
        currentPresetId = TemplatePresets.PRESET_CUSTOM
        SettingUtils.templatePresetId = TemplatePresets.PRESET_CUSTOM
        val b = binding ?: return
        isUpdatingTemplateUi = true
        presetChipIdByPresetId[TemplatePresets.PRESET_CUSTOM]?.let { b.cgTemplatePresets.check(it) }
        isUpdatingTemplateUi = false
        syncTemplatePresetUi(getCurrentAppLocale())
    }

    private fun syncTemplatePresetUi(locale: Locale) {
        val b = binding ?: return
        val preset = TemplatePresets.findById(currentPresetId)
        b.tvTemplatePresetSubtitle.text = preset?.displaySubtitle(locale).orEmpty()
        val isCustom = currentPresetId == TemplatePresets.PRESET_CUSTOM
        b.layoutCustomTemplateEditors.visibility = if (isCustom) View.VISIBLE else View.GONE
        b.btnCustomizeFromPreset.visibility = if (isCustom) View.GONE else View.VISIBLE
    }

    private fun updatePreviewExpandState() {
        val b = binding ?: return
        if (isPreviewExpanded) {
            b.tvPreviewBody.maxLines = Int.MAX_VALUE
            b.btnPreviewExpandToggle.text = getString(R.string.template_preview_collapse)
        } else {
            b.tvPreviewBody.maxLines = 2
            b.btnPreviewExpandToggle.text = getString(R.string.template_preview_expand)
        }
    }

    private fun renderTemplatePreview() {
        val b = binding ?: return
        if (!isAdded) return

        val titleTpl = b.etTitleTemplate.text?.toString() ?: SettingUtils.titleTemplate
        val bodyTpl = b.etSmsTemplate.text?.toString() ?: SettingUtils.smsTemplate
        val deviceOverride = SettingUtils.extraDeviceMark.trim().ifBlank { null }

        val preview = TemplatePresets.renderPreview(
            titleTemplate = titleTpl,
            bodyTemplate = bodyTpl,
            sampleType = currentSampleType,
            deviceNameOverride = deviceOverride,
            locale = getCurrentAppLocale()
        )

        b.tvPreviewTitle.text = preview.title.ifBlank { getString(R.string.app_name) }
        b.tvPreviewBody.text = preview.body
        if (preview.verifyCode.isNotEmpty()) {
            b.tvPreviewOtpBadge.visibility = View.VISIBLE
            b.tvPreviewOtpBadge.text = String.format(
                getString(R.string.template_preview_otp_badge),
                preview.verifyCode
            )
        } else {
            b.tvPreviewOtpBadge.visibility = View.GONE
        }
    }

    // ==================== Card 4: Policy & Quiet Hours ====================

    private fun updateDuplicateSummary() {
        val b = binding ?: return
        val limit = SettingUtils.duplicateMessagesLimits
        b.tvDuplicateSummary.text = if (limit <= 0) {
            getString(R.string.settings_duplicate_summary_off)
        } else {
            String.format(getString(R.string.settings_duplicate_summary_on), limit)
        }
    }

    private fun showDuplicateFilterDialog() {
        val ctx = requireContext()
        val initial = SettingUtils.duplicateMessagesLimits.coerceIn(0, 120)

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dpToPx(24)
            val padV = dpToPx(16)
            setPadding(padH, padV, padH, dpToPx(8))
        }

        val tvTips = TextView(ctx).apply {
            text = getString(R.string.filtering_duplicate_messages_tips)
            setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface_variant))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }

        val tvValue = TextView(ctx).apply {
            setTextColor(ContextCompat.getColor(ctx, R.color.md_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            fontFeatureSettings = "tnum"
            setPadding(0, dpToPx(12), 0, dpToPx(4))
            text = formatDuplicateLabel(initial)
        }

        val slider = Slider(ctx).apply {
            valueFrom = 0f
            valueTo = 120f
            stepSize = 1f
            value = initial.toFloat()
            addOnChangeListener { _, value, _ ->
                tvValue.text = formatDuplicateLabel(value.toInt())
            }
        }

        container.addView(tvTips)
        container.addView(tvValue)
        container.addView(slider)

        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.filtering_duplicate_messages)
            .setView(container)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm) { _, _ ->
                SettingUtils.duplicateMessagesLimits = slider.value.toInt()
                updateDuplicateSummary()
            }
            .show()
    }

    private fun formatDuplicateLabel(seconds: Int): String = if (seconds <= 0) {
        getString(R.string.settings_duplicate_summary_off)
    } else {
        String.format(getString(R.string.settings_duplicate_summary_on), seconds)
    }

    @SuppressLint("SetTextI18n")
    private fun updateSilentPeriodSummary() {
        val b = binding ?: return
        val start = SettingUtils.silentPeriodStart.coerceIn(0, mTimeOption.lastIndex)
        val end = SettingUtils.silentPeriodEnd.coerceIn(0, mTimeOption.lastIndex)
        b.tvSilentPeriod.text = if (start == end) {
            getString(R.string.settings_silent_summary_off)
        } else {
            "${mTimeOption[start]} ~ ${mTimeOption[end]}"
        }
    }

    private fun updateRetrySummary() {
        val b = binding ?: return
        b.tvRetrySummary.text = String.format(
            getString(R.string.settings_retry_summary),
            SettingUtils.requestRetryTimes,
            SettingUtils.requestDelayTime,
            SettingUtils.requestTimeout
        )
    }

    private fun showRetryPolicyDialog() {
        val ctx = requireContext()
        val initRetry = SettingUtils.requestRetryTimes.coerceIn(0, 10)
        val initDelay = SettingUtils.requestDelayTime.coerceIn(1, 60)
        val initTimeout = SettingUtils.requestTimeout.coerceIn(1, 60)

        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            val padH = dpToPx(24)
            setPadding(padH, dpToPx(12), padH, dpToPx(8))
        }

        val tvTips = TextView(ctx).apply {
            text = getString(R.string.retry_interval_tips)
            setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface_variant))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, 0, dpToPx(8))
        }
        container.addView(tvTips)

        // 1. Retry times (0..10)
        val tvRetryVal = createDialogSliderHeader(container, getString(R.string.retry_label))
        tvRetryVal.text = String.format(getString(R.string.template_retry_times_value), initRetry)
        val sliderRetry = Slider(ctx).apply {
            valueFrom = 0f
            valueTo = 10f
            stepSize = 1f
            value = initRetry.toFloat()
        }
        container.addView(sliderRetry)

        // 2. Delay interval (1..60s, hidden when retry == 0)
        val delayBlock = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (initRetry > 0) View.VISIBLE else View.GONE
        }
        val tvDelayVal = createDialogSliderHeader(delayBlock, getString(R.string.interval_label))
        tvDelayVal.text = String.format(getString(R.string.template_interval_seconds_value), initDelay)
        val sliderDelay = Slider(ctx).apply {
            valueFrom = 1f
            valueTo = 60f
            stepSize = 1f
            value = initDelay.toFloat()
            addOnChangeListener { _, value, _ ->
                tvDelayVal.text = String.format(getString(R.string.template_interval_seconds_value), value.toInt())
            }
        }
        delayBlock.addView(sliderDelay)
        container.addView(delayBlock)

        sliderRetry.addOnChangeListener { _, value, _ ->
            val v = value.toInt()
            tvRetryVal.text = String.format(getString(R.string.template_retry_times_value), v)
            delayBlock.visibility = if (v > 0) View.VISIBLE else View.GONE
        }

        // 3. Request timeout (1..60s)
        val tvTimeoutVal = createDialogSliderHeader(container, getString(R.string.timeout_label))
        tvTimeoutVal.text = String.format(getString(R.string.template_interval_seconds_value), initTimeout)
        val sliderTimeout = Slider(ctx).apply {
            valueFrom = 1f
            valueTo = 60f
            stepSize = 1f
            value = initTimeout.toFloat()
            addOnChangeListener { _, value, _ ->
                tvTimeoutVal.text = String.format(getString(R.string.template_interval_seconds_value), value.toInt())
            }
        }
        container.addView(sliderTimeout)

        val scroll = ScrollView(ctx).apply { addView(container) }

        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.retry_interval)
            .setView(scroll)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.confirm) { _, _ ->
                SettingUtils.requestRetryTimes = sliderRetry.value.toInt()
                SettingUtils.requestDelayTime = sliderDelay.value.toInt()
                SettingUtils.requestTimeout = sliderTimeout.value.toInt()
                updateRetrySummary()
            }
            .show()
    }

    private fun createDialogSliderHeader(parent: LinearLayout, title: String): TextView {
        val ctx = requireContext()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dpToPx(8), 0, 0)
        }
        val tvTitle = TextView(ctx).apply {
            text = title
            setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val tvVal = TextView(ctx).apply {
            setTextColor(ContextCompat.getColor(ctx, R.color.md_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            fontFeatureSettings = "tnum"
        }
        row.addView(tvTitle)
        row.addView(tvVal)
        parent.addView(row)
        return tvVal
    }

    private fun switchEnableCloseToEarpieceTurnOffScreen(
        layoutEnableCloseToEarpieceTurnOffScreen: View,
        sbEnableCloseToEarpieceTurnOffScreen: MaterialSwitch
    ) {
        if (!ProximitySensorScreenHelper.isEnable()) {
            layoutEnableCloseToEarpieceTurnOffScreen.visibility = View.GONE
            return
        }
        sbEnableCloseToEarpieceTurnOffScreen.isChecked = SettingUtils.enableCloseToEarpieceTurnOffScreen
        sbEnableCloseToEarpieceTurnOffScreen.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableCloseToEarpieceTurnOffScreen = isChecked
            ProximitySensorScreenHelper.refresh(requireContext().applicationContext)
        }
    }

    // ==================== Card 5: Device & SIM Identity ====================

    private fun editAddExtraDeviceMark(etExtraDeviceMark: EditText) {
        etExtraDeviceMark.setText(SettingUtils.extraDeviceMark)
        etExtraDeviceMark.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                SettingUtils.extraDeviceMark = etExtraDeviceMark.text.toString().trim()
                if (initViewsFinished) {
                    renderTemplatePreview()
                }
            }
        })
    }

    private fun editAddSubidSim1(etSubidSim1: EditText) {
        etSubidSim1.setText("${SettingUtils.subidSim1}")
        etSubidSim1.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                SettingUtils.subidSim1 = etSubidSim1.text.toString().toIntOrNull() ?: 1
            }
        })
    }

    private fun editAddSubidSim2(etSubidSim2: EditText) {
        etSubidSim2.setText("${SettingUtils.subidSim2}")
        etSubidSim2.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                SettingUtils.subidSim2 = etSubidSim2.text.toString().toIntOrNull() ?: 2
            }
        })
    }

    private fun editAddExtraSim1(etExtraSim1: EditText) {
        etExtraSim1.setText(SettingUtils.extraSim1)
        etExtraSim1.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                SettingUtils.extraSim1 = etExtraSim1.text.toString().trim()
            }
        })
    }

    private fun editAddExtraSim2(etExtraSim2: EditText) {
        etExtraSim2.setText(SettingUtils.extraSim2)
        etExtraSim2.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                SettingUtils.extraSim2 = etExtraSim2.text.toString().trim()
            }
        })
    }

    @SuppressLint("SetTextI18n")
    private fun fillSimInfo(slotIndex: Int, simDisplayIndex: Int) {
        App.SimInfoList = PhoneUtils.getSimMultiInfo()
        if (App.SimInfoList.isEmpty()) {
            XToastUtils.error(R.string.tip_can_not_get_sim_infos)
            XXPermissions.startPermissionActivity(
                requireContext(),
                PermissionLists.getReadPhoneStatePermission()
            )
            return
        }
        Log.d(TAG, App.SimInfoList.toString())
        if (!App.SimInfoList.containsKey(slotIndex)) {
            XToastUtils.error(
                String.format(getString(R.string.tip_can_not_get_sim_info), simDisplayIndex)
            )
            return
        }
        val simInfo: SimInfo? = App.SimInfoList[slotIndex]
        val remark = simInfo?.mCarrierName.toString() + "_" + simInfo?.mNumber.toString()
        if (slotIndex == 0) {
            binding?.etSubidSim1?.setText(simInfo?.mSubscriptionId.toString())
            binding?.etExtraSim1?.setText(remark)
        } else {
            binding?.etSubidSim2?.setText(simInfo?.mSubscriptionId.toString())
            binding?.etExtraSim2?.setText(remark)
        }
    }

    private fun editNotifyContent(etNotifyContent: EditText) {
        etNotifyContent.setText(SettingUtils.notifyContent)
        etNotifyContent.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable) {
                val notifyContent = etNotifyContent.text.toString().trim()
                SettingUtils.notifyContent = notifyContent
                if (!initViewsFinished) return
                notifyUpdateDebounceJob?.cancel()
                notifyUpdateDebounceJob = viewLifecycleOwner.lifecycleScope.launch {
                    delay(300L)
                    val ctx = context ?: return@launch
                    if (!isAdded || !ForegroundService.isRunning) return@launch
                    try {
                        val updateIntent = Intent(ctx, ForegroundService::class.java).apply {
                            action = ACTION_UPDATE_NOTIFICATION
                            putExtra(EXTRA_UPDATE_NOTIFICATION, SettingUtils.notifyContent)
                        }
                        ctx.startService(updateIntent)
                    } catch (e: Exception) {
                        Log.w(TAG, "updateNotification startService skipped: ${e.message}")
                    }
                }
            }
        })
    }

    // ==================== Card 6: Tools, Appearance & About ====================

    private fun switchEnableLoadAppList(
        sbEnableLoadAppList: MaterialSwitch,
        chipLoadUserApp: Chip,
        chipLoadSystemApp: Chip
    ) {
        sbEnableLoadAppList.isChecked = SettingUtils.enableLoadAppList
        chipLoadUserApp.isChecked = SettingUtils.enableLoadUserAppList
        chipLoadSystemApp.isChecked = SettingUtils.enableLoadSystemAppList

        sbEnableLoadAppList.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            if (isChecked && !SettingUtils.enableLoadUserAppList && !SettingUtils.enableLoadSystemAppList) {
                sbEnableLoadAppList.isChecked = false
                SettingUtils.enableLoadAppList = false
                XToastUtils.error(getString(R.string.load_app_list_toast))
                return@setOnCheckedChangeListener
            }
            SettingUtils.enableLoadAppList = isChecked
            if (isChecked) {
                XToastUtils.info(getString(R.string.loading_app_list))
                val request = OneTimeWorkRequestBuilder<LoadAppListWorker>().build()
                WorkManager.getInstance(XUtil.getContext()).enqueue(request)
            }
            initAppPicker(allowEnqueue = false)
        }

        chipLoadUserApp.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableLoadUserAppList = isChecked
            if (SettingUtils.enableLoadAppList && !SettingUtils.enableLoadUserAppList && !SettingUtils.enableLoadSystemAppList) {
                sbEnableLoadAppList.isChecked = false
                SettingUtils.enableLoadAppList = false
                XToastUtils.error(getString(R.string.load_app_list_toast))
            }
            if (isChecked && SettingUtils.enableLoadAppList && App.UserAppList.isEmpty()) {
                XToastUtils.info(getString(R.string.loading_app_list))
                val request = OneTimeWorkRequestBuilder<LoadAppListWorker>().build()
                WorkManager.getInstance(XUtil.getContext()).enqueue(request)
            }
            initAppPicker(allowEnqueue = false)
        }

        chipLoadSystemApp.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableLoadSystemAppList = isChecked
            if (SettingUtils.enableLoadAppList && !SettingUtils.enableLoadUserAppList && !SettingUtils.enableLoadSystemAppList) {
                sbEnableLoadAppList.isChecked = false
                SettingUtils.enableLoadAppList = false
                XToastUtils.error(getString(R.string.load_app_list_toast))
            }
            if (isChecked && SettingUtils.enableLoadAppList && App.SystemAppList.isEmpty()) {
                XToastUtils.info(getString(R.string.loading_app_list))
                val request = OneTimeWorkRequestBuilder<LoadAppListWorker>().build()
                WorkManager.getInstance(XUtil.getContext()).enqueue(request)
            }
            initAppPicker(allowEnqueue = false)
        }
    }

    private fun initThemeSelector(b: FragmentSettingsBinding) {
        val initialBtnId = when (SettingUtils.themeMode) {
            THEME_MODE_LIGHT -> R.id.btn_theme_light
            THEME_MODE_DARK -> R.id.btn_theme_dark
            else -> R.id.btn_theme_system
        }
        b.toggleThemeMode.check(initialBtnId)

        b.toggleThemeMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || !initViewsFinished) return@addOnButtonCheckedListener
            val newMode = when (checkedId) {
                R.id.btn_theme_light -> THEME_MODE_LIGHT
                R.id.btn_theme_dark -> THEME_MODE_DARK
                else -> THEME_MODE_SYSTEM
            }
            if (newMode != SettingUtils.themeMode) {
                SettingUtils.themeMode = newMode
                App.applyThemeMode(newMode)
            }
        }
    }

    private fun initLanguageSelector(b: FragmentSettingsBinding) {
        val appContext = App.context
        val initialChipId = if (MultiLanguages.isSystemLanguage(appContext)) {
            R.id.chip_lang_auto
        } else {
            when (MultiLanguages.getAppLanguage(appContext)) {
                LocaleContract.getSimplifiedChineseLocale() -> R.id.chip_lang_cn
                LocaleContract.getTraditionalChineseLocale() -> R.id.chip_lang_tw
                LocaleContract.getEnglishLocale() -> R.id.chip_lang_en
                else -> R.id.chip_lang_auto
            }
        }
        b.cgLanguages.check(initialChipId)

        b.cgLanguages.setOnCheckedStateChangeListener { _, checkedIds ->
            if (!initViewsFinished) return@setOnCheckedStateChangeListener
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val oldLang = MultiLanguages.getAppLanguage(appContext)
            var newLang = MultiLanguages.getSystemLanguage(appContext)
            when (checkedId) {
                R.id.chip_lang_auto -> {
                    MultiLanguages.setAppLanguage(appContext, newLang)
                    MultiLanguages.clearAppLanguage(appContext)
                }

                R.id.chip_lang_cn -> {
                    newLang = LocaleContract.getSimplifiedChineseLocale()
                    MultiLanguages.setAppLanguage(appContext, newLang)
                }

                R.id.chip_lang_tw -> {
                    newLang = LocaleContract.getTraditionalChineseLocale()
                    MultiLanguages.setAppLanguage(appContext, newLang)
                }

                R.id.chip_lang_en -> {
                    newLang = LocaleContract.getEnglishLocale()
                    MultiLanguages.setAppLanguage(appContext, newLang)
                }
            }

            Log.d(TAG, "oldLang: $oldLang, newLang: $newLang")
            if (oldLang.toString() != newLang.toString()) {
                XToastUtils.toast(R.string.multi_languages_toast)
                viewLifecycleOwner.lifecycleScope.launch {
                    delay(180L)
                    if (!isAdded) return@launch
                    val intent = Intent(App.context, MainActivity::class.java)
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    startActivity(intent)
                    requireActivity().finish()
                }
            }
        }
    }

    private fun switchDebugMode(sbDebugMode: MaterialSwitch) {
        sbDebugMode.isChecked = SettingUtils.enableDebugMode
        sbDebugMode.setOnCheckedChangeListener { _: CompoundButton?, isChecked: Boolean ->
            SettingUtils.enableDebugMode = isChecked
            App.isDebug = isChecked
        }
    }

    private fun exportLogs() {
        XXPermissions.with(this)
            .permission(PermissionLists.getManageExternalStoragePermission())
            .request(object : OnPermissionCallback {
                override fun onResult(
                    grantedList: MutableList<IPermission>,
                    deniedList: MutableList<IPermission>
                ) {
                    if (!isAdded) return
                    if (deniedList.isNotEmpty()) {
                        val doNotAskAgain = XXPermissions.isDoNotAskAgainPermissions(
                            requireActivity(),
                            deniedList
                        )
                        if (doNotAskAgain) {
                            XToastUtils.error(R.string.toast_denied_never)
                            XXPermissions.startPermissionActivity(requireContext(), deniedList)
                        }
                        XToastUtils.error(R.string.toast_denied)
                        return
                    }
                    try {
                        val srcDirPath = App.context.cacheDir.absolutePath + "/logs"
                        val destDirPath = Environment.getExternalStoragePublicDirectory(
                            Environment.DIRECTORY_DOWNLOADS
                        ).path + "/SmsForwarder"
                        if (FileUtils.copyDir(srcDirPath, destDirPath, null)) {
                            XToastUtils.success(getString(R.string.log_export_success) + destDirPath)
                        } else {
                            XToastUtils.error(getString(R.string.log_export_failed))
                        }
                    } catch (e: Exception) {
                        XToastUtils.error(getString(R.string.log_export_failed) + e.message)
                        e.printStackTrace()
                    }
                }
            })
    }

    private fun updateAboutSummary() {
        val b = binding ?: return
        if (!isAdded) return
        val versionName = AppUtils.getAppVersionName()
        val cacheSize = CacheUtils.getTotalCacheSize(requireContext())
        b.tvAboutSummary.text = String.format(
            getString(R.string.settings_about_row_summary),
            versionName,
            cacheSize
        )
    }

    private fun showMinimalAboutDialog() {
        val ctx = requireContext()
        val versionName = AppUtils.getAppVersionName()
        val versionCode = AppUtils.getAppVersionCode()
        val cacheSize = CacheUtils.getTotalCacheSize(ctx)
        val message = String.format(
            getString(R.string.settings_about_dialog_message),
            versionName,
            versionCode,
            BuildConfig.BUILD_TIME,
            BuildConfig.GIT_COMMIT_ID,
            cacheSize
        )
        activeDialog?.dismiss()
        activeDialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.app_name)
            .setMessage(message)
            .setNeutralButton(R.string.settings_clear_cache) { _, _ ->
                HistoryUtils.clearPreference()
                CacheUtils.clearAllCache(ctx)
                updateAboutSummary()
                XToastUtils.success(R.string.about_cache_purged)
            }
            .setPositiveButton(R.string.settings_close, null)
            .show()
    }

    // ==================== OEM Auto-Start Helpers (Active OEMs Only) ====================

    private fun getAutoStartTips(): String {
        return when (Build.BRAND.lowercase(Locale.ROOT)) {
            "huawei" -> getString(R.string.auto_start_huawei)
            "honor" -> getString(R.string.auto_start_honor)
            "xiaomi" -> getString(R.string.auto_start_xiaomi)
            "redmi" -> getString(R.string.auto_start_redmi)
            "oppo", "oneplus" -> getString(R.string.auto_start_oppo)
            "realme" -> getString(R.string.auto_start_realme)
            "vivo", "iqoo" -> getString(R.string.auto_start_vivo)
            "meizu" -> getString(R.string.auto_start_meizu)
            "samsung" -> getString(R.string.auto_start_samsung)
            else -> getString(R.string.auto_start_unknown)
        }
    }

    private val autoStartIntentMap: Map<String, List<String>> = mapOf(
        "Xiaomi" to listOf(
            "com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity",
            "com.miui.securitycenter"
        ),
        "Redmi" to listOf(
            "com.miui.securitycenter/com.miui.permcenter.autostart.AutoStartManagementActivity",
            "com.miui.securitycenter"
        ),
        "HUAWEI" to listOf(
            "com.huawei.systemmanager/.startupmgr.ui.StartupNormalAppListActivity",
            "com.huawei.systemmanager/.appcontrol.activity.StartupAppControlActivity",
            "com.huawei.systemmanager/.optimize.process.ProtectActivity",
            "com.huawei.systemmanager/.optimize.bootstart.BootStartActivity",
            "com.huawei.systemmanager"
        ),
        "HONOR" to listOf(
            "com.hihonor.systemmanager/.startupmgr.ui.StartupNormalAppListActivity",
            "com.huawei.systemmanager/.startupmgr.ui.StartupNormalAppListActivity",
            "com.hihonor.systemmanager",
            "com.huawei.systemmanager"
        ),
        "OPPO" to listOf(
            "com.coloros.safecenter/.startupapp.StartupAppListActivity",
            "com.coloros.safecenter/.permission.startup.StartupAppListActivity",
            "com.oppo.safe/.permission.startup.StartupAppListActivity",
            "com.coloros.oppoguardelf/com.coloros.powermanager.fuelgaue.PowerUsageModelActivity",
            "com.coloros.safecenter/com.coloros.privacypermissionsentry.PermissionTopActivity",
            "com.oplus.safecenter",
            "com.coloros.safecenter",
            "com.oppo.safe",
            "com.coloros.oppoguardelf"
        ),
        "realme" to listOf(
            "com.coloros.safecenter/.startupapp.StartupAppListActivity",
            "com.coloros.safecenter/.permission.startup.StartupAppListActivity",
            "com.coloros.oppoguardelf/com.coloros.powermanager.fuelgaue.PowerUsageModelActivity",
            "com.oplus.safecenter",
            "com.coloros.safecenter",
            "com.coloros.oppoguardelf"
        ),
        "OnePlus" to listOf(
            "com.coloros.safecenter/.startupapp.StartupAppListActivity",
            "com.oneplus.security/.chainlaunch.view.ChainLaunchAppListActivity",
            "com.oplus.safecenter",
            "com.coloros.safecenter",
            "com.oneplus.security"
        ),
        "vivo" to listOf(
            "com.iqoo.secure/.ui.phoneoptimize.BgStartUpManager",
            "com.iqoo.secure/.safeguard.PurviewTabActivity",
            "com.vivo.permissionmanager/.activity.BgStartUpManagerActivity",
            "com.iqoo.secure",
            "com.vivo.permissionmanager"
        ),
        "iQOO" to listOf(
            "com.iqoo.secure/.ui.phoneoptimize.BgStartUpManager",
            "com.vivo.permissionmanager/.activity.BgStartUpManagerActivity",
            "com.iqoo.secure",
            "com.vivo.permissionmanager"
        ),
        "samsung" to listOf(
            "com.samsung.android.sm_cn/com.samsung.android.sm.ui.ram.AutoRunActivity",
            "com.samsung.android.sm_cn/com.samsung.android.sm.ui.appmanagement.AppManagementActivity",
            "com.samsung.android.sm_cn/com.samsung.android.sm.ui.cstyleboard.SmartManagerDashBoardActivity",
            "com.samsung.android.sm_cn/.ui.ram.RamActivity",
            "com.samsung.android.sm_cn/.app.dashboard.SmartManagerDashBoardActivity",
            "com.samsung.android.sm/com.samsung.android.sm.ui.ram.AutoRunActivity",
            "com.samsung.android.sm/com.samsung.android.sm.ui.appmanagement.AppManagementActivity",
            "com.samsung.android.sm/com.samsung.android.sm.ui.cstyleboard.SmartManagerDashBoardActivity",
            "com.samsung.android.sm/.ui.ram.RamActivity",
            "com.samsung.android.sm/.app.dashboard.SmartManagerDashBoardActivity",
            "com.samsung.android.lool/com.samsung.android.sm.ui.battery.BatteryActivity",
            "com.samsung.android.sm_cn",
            "com.samsung.android.sm"
        ),
        "Meizu" to listOf(
            "com.meizu.safe/.permission.SmartBGActivity",
            "com.meizu.safe/.permission.PermissionMainActivity",
            "com.meizu.safe"
        ),
        "zte" to listOf(
            "com.zte.heartyservice/.autorun.AppAutoRunManager",
            "com.zte.heartyservice"
        ),
        "lenovo" to listOf(
            "com.lenovo.security/.purebackground.PureBackgroundActivity",
            "com.lenovo.security"
        ),
        "asus" to listOf(
            "com.asus.mobilemanager/.MainActivity",
            "com.asus.mobilemanager"
        )
    )

    private fun startToAutoStartSetting(context: Context) {
        Log.d(TAG, "AutoStart manufacturer=${Build.MANUFACTURER}, brand=${Build.BRAND}")
        var launched = false
        for ((vendor, actCompatList) in autoStartIntentMap) {
            if (Build.MANUFACTURER.equals(vendor, ignoreCase = true) ||
                Build.BRAND.equals(vendor, ignoreCase = true)
            ) {
                for (act in actCompatList) {
                    try {
                        val intent = if (act.contains("/")) {
                            Intent().apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                component = ComponentName.unflattenFromString(act)
                            }
                        } else {
                            context.packageManager.getLaunchIntentForPackage(act)
                        }
                        if (intent != null) {
                            context.startActivity(intent)
                            launched = true
                            break
                        }
                    } catch (e: Exception) {
                        Log.w(TAG, "startToAutoStartSetting skipped $act: ${e.message}")
                    }
                }
                if (launched) break
            }
        }
        if (!launched) {
            XToastUtils.info(R.string.tips_compatible_solution)
            try {
                val intent = Intent().apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                    data = Uri.fromParts("package", context.packageName, null)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                Log.w(TAG, "Fallback settings launch failed: ${e.message}")
                val intent = Intent(Settings.ACTION_SETTINGS).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }
    }

    // ==================== Installed App Picker & UI Helpers ====================

    private fun initAppPicker(allowEnqueue: Boolean = true) {
        val b = binding ?: return
        if (!SettingUtils.enableLoadAppList) {
            b.layoutSpApp.visibility = View.GONE
            return
        }

        if (App.UserAppList.isEmpty() && App.SystemAppList.isEmpty()) {
            b.layoutSpApp.visibility = View.GONE
            if (allowEnqueue) {
                val request = OneTimeWorkRequestBuilder<LoadAppListWorker>().build()
                WorkManager.getInstance(XUtil.getContext()).enqueue(request)
            }
            return
        }

        installedAppPickerList.clear()
        if (SettingUtils.enableLoadUserAppList) {
            for (appInfo in App.UserAppList) {
                if (TextUtils.isEmpty(appInfo.packageName)) continue
                installedAppPickerList.add(appInfo)
            }
        }
        if (SettingUtils.enableLoadSystemAppList) {
            for (appInfo in App.SystemAppList) {
                if (TextUtils.isEmpty(appInfo.packageName)) continue
                installedAppPickerList.add(appInfo)
            }
        }

        b.layoutSpApp.visibility = if (installedAppPickerList.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showInstalledAppPicker() {
        val b = binding ?: return
        val ctx = context ?: return
        if (installedAppPickerList.isEmpty()) {
            initAppPicker(allowEnqueue = false)
        }
        if (installedAppPickerList.isEmpty()) return

        val existingLines = b.etAppList.text?.toString()
            ?.lineSequence()
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toList()
            .orEmpty()
        val addedPackages = existingLines.toSet()

        val options = installedAppPickerList.map { appInfo ->
            PickerOption(
                id = appInfo.packageName,
                title = appInfo.name.ifBlank { appInfo.packageName },
                subtitle = appInfo.packageName,
                iconDrawable = appInfo.icon,
                selected = appInfo.packageName in addedPackages
            )
        }

        activeBottomSheet?.dismiss()
        activeBottomSheet = PickerBottomSheet.show(
            context = ctx,
            title = getString(R.string.choose_app),
            options = options,
            searchHint = getString(R.string.choose_app_hint),
            showSearch = true
        ) { picked ->
            val currentBinding = binding ?: return@show
            val pkg = picked.id.trim()
            if (pkg.isEmpty()) return@show
            val currentLines = currentBinding.etAppList.text?.toString()
                ?.lineSequence()
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() }
                ?.toMutableList()
                ?: mutableListOf()
            if (pkg !in currentLines) {
                currentLines.add(pkg)
                val updated = currentLines.joinToString("\n")
                currentBinding.etAppList.setText(updated)
                currentBinding.etAppList.setSelection(updated.length)
            }
        }
    }

    private fun createStyledFilterChip(label: String): Chip {
        val ctx = requireContext()
        val drawable = ChipDrawable.createFromAttributes(ctx, null, 0, R.style.Widget_SmsF_FilterChip)
        return Chip(ctx).apply {
            setChipDrawable(drawable)
            text = label
            isCheckable = true
            isClickable = true
            setEnsureMinTouchTargetSize(false)
            chipMinHeight = dpToPx(30).toFloat()
            setTextColor(ContextCompat.getColorStateList(ctx, R.color.selector_chip_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
    }

    private fun createStyledAssistChip(label: String): Chip {
        val ctx = requireContext()
        val drawable = ChipDrawable.createFromAttributes(ctx, null, 0, R.style.Widget_SmsF_AssistChip)
        return Chip(ctx).apply {
            setChipDrawable(drawable)
            text = label
            isCheckable = false
            isClickable = true
            setEnsureMinTouchTargetSize(false)
            chipMinHeight = dpToPx(30).toFloat()
            setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
    }

    private fun conciseRootDetail(raw: String?): String? {
        val normalized = raw?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
        if (normalized.isEmpty()) return null
        return if (normalized.length > 140) normalized.take(137) + "..." else normalized
    }

    private fun getCurrentAppLocale(): Locale {
        return MultiLanguages.getAppLanguage(App.context) ?: Locale.getDefault()
    }

    private fun dpToPx(dp: Int): Int {
        return TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            dp.toFloat(),
            resources.displayMetrics
        ).toInt()
    }
}
