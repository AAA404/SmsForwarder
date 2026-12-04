package cn.ppps.forwarder.fragment

import android.annotation.SuppressLint
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.EditText
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.viewModels
import androidx.lifecycle.Observer
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import cn.ppps.forwarder.App
import cn.ppps.forwarder.App.Companion.CALL_TYPE_MAP
import cn.ppps.forwarder.R
import cn.ppps.forwarder.adapter.SenderPagingAdapter
import cn.ppps.forwarder.adapter.SenderRecyclerAdapter
import cn.ppps.forwarder.adapter.base.ItemMoveCallback
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.database.viewmodel.BaseViewModelFactory
import cn.ppps.forwarder.database.viewmodel.RuleViewModel
import cn.ppps.forwarder.databinding.FragmentRulesEditBinding
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.utils.AppInfo
import cn.ppps.forwarder.utils.CHECK_CONTAIN
import cn.ppps.forwarder.utils.CHECK_END_WITH
import cn.ppps.forwarder.utils.CHECK_IS
import cn.ppps.forwarder.utils.CHECK_NOT_CONTAIN
import cn.ppps.forwarder.utils.CHECK_REGEX
import cn.ppps.forwarder.utils.CHECK_SIM_SLOT_1
import cn.ppps.forwarder.utils.CHECK_SIM_SLOT_2
import cn.ppps.forwarder.utils.CHECK_SIM_SLOT_ALL
import cn.ppps.forwarder.utils.CHECK_START_WITH
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.DataProvider
import cn.ppps.forwarder.utils.EVENT_LOAD_APP_LIST
import cn.ppps.forwarder.utils.EVENT_TOAST_ERROR
import cn.ppps.forwarder.utils.FILED_CALL_TYPE
import cn.ppps.forwarder.utils.FILED_INFORM_CONTENT
import cn.ppps.forwarder.utils.FILED_MSG_CONTENT
import cn.ppps.forwarder.utils.FILED_MULTI_MATCH
import cn.ppps.forwarder.utils.FILED_PACKAGE_NAME
import cn.ppps.forwarder.utils.FILED_PHONE_NUM
import cn.ppps.forwarder.utils.FILED_TRANSPOND_ALL
import cn.ppps.forwarder.utils.FILED_UID
import cn.ppps.forwarder.utils.KEY_RULE_CLONE
import cn.ppps.forwarder.utils.KEY_RULE_ID
import cn.ppps.forwarder.utils.KEY_RULE_TYPE
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.PhoneUtils
import cn.ppps.forwarder.utils.SENDER_LOGIC_ALL
import cn.ppps.forwarder.utils.SENDER_LOGIC_UNTIL_FAIL
import cn.ppps.forwarder.utils.SENDER_LOGIC_UNTIL_SUCCESS
import cn.ppps.forwarder.utils.SP_RULE_TEST_CALL_TYPE
import cn.ppps.forwarder.utils.SP_RULE_TEST_CONTENT
import cn.ppps.forwarder.utils.SP_RULE_TEST_FROM
import cn.ppps.forwarder.utils.SP_RULE_TEST_SIM_SLOT
import cn.ppps.forwarder.utils.SP_RULE_TEST_TITLE
import cn.ppps.forwarder.utils.STATUS_OFF
import cn.ppps.forwarder.utils.STATUS_ON
import cn.ppps.forwarder.utils.SampleType
import cn.ppps.forwarder.utils.SendUtils
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.SharedPreference
import cn.ppps.forwarder.utils.TemplatePresets
import cn.ppps.forwarder.utils.XToastUtils
import cn.ppps.forwarder.widget.PickerBottomSheet
import cn.ppps.forwarder.widget.PickerOption
import cn.ppps.forwarder.widget.QuietHoursBottomSheet
import cn.ppps.forwarder.workers.LoadAppListWorker
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import com.hjq.language.MultiLanguages
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xaop.annotation.SingleClick
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xrouter.annotation.AutoWired
import com.xuexiang.xrouter.launcher.XRouter
import com.xuexiang.xrouter.utils.TextUtils
import com.xuexiang.xui.widget.actionbar.TitleBar
import com.xuexiang.xutil.XUtil
import io.reactivex.SingleObserver
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Page(name = "转发规则·编辑器")
@Suppress("PrivatePropertyName")
class RulesEditFragment : BaseFragment<FragmentRulesEditBinding?>(), View.OnClickListener, CompoundButton.OnCheckedChangeListener {

    private val TAG: String = RulesEditFragment::class.java.simpleName
    private var titleBar: TitleBar? = null
    private val viewModel by viewModels<RuleViewModel> { BaseViewModelFactory(context) }

    private var callType = 1

    // 免打扰(禁用转发)时间段
    private val mTimeOption = DataProvider.timePeriodOption
    private var silentPeriodStart = 0
    private var silentPeriodEnd = 0

    // 所有发送通道列表
    private var senderListAll = mutableListOf<Sender>()

    // 已选发送通道列表
    private var senderId = 0L
    private var senderListSelected = mutableListOf<Sender>()
    private lateinit var senderRecyclerView: RecyclerView
    private lateinit var senderRecyclerAdapter: SenderRecyclerAdapter

    // 模板预览状态
    private var isPreviewExpanded = false
    private var isSyncingPresetChip = false
    private val presetChipMap = mutableMapOf<Int, String>()

    // 已安装App信息列表
    private val installedApps = ArrayList<AppInfo>()
    private var hasEnqueuedAppListLoad = false
    private val appListObserver = Observer { it: String ->
        Log.d(TAG, "EVENT_LOAD_APP_LIST: $it")
        initAppSpinner(allowEnqueue = false)
    }

    // 生命周期清理引用
    private val disposables = CompositeDisposable()
    private var activePickerSheet: BottomSheetDialog? = null
    private var silentPeriodSheet: BottomSheetDialog? = null
    private var deleteDialog: AlertDialog? = null
    private var testDialog: AlertDialog? = null

    @JvmField
    @AutoWired(name = KEY_RULE_ID)
    var ruleId: Long = 0

    @JvmField
    @AutoWired(name = KEY_RULE_TYPE)
    var ruleType: String = "sms"

    @JvmField
    @AutoWired(name = KEY_RULE_CLONE)
    var isClone: Boolean = false

    override fun initArgs() {
        XRouter.getInstance().inject(this)
    }

    override fun viewBindingInflate(
        inflater: LayoutInflater,
        container: ViewGroup,
    ): FragmentRulesEditBinding {
        return FragmentRulesEditBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? {
        titleBar = super.initTitle()!!.setImmersive(false)
        titleBar!!.setTitle(R.string.menu_rules)
        return titleBar
    }

    override fun initViews() {
        val b = binding ?: return
        when (ruleType) {
            "app" -> {
                titleBar?.setTitle(R.string.app_rule)
                b.layoutSimSlot.visibility = View.GONE
                b.rbPhone.visibility = View.GONE
                b.rbCallType.visibility = View.GONE
                b.rbContent.visibility = View.GONE
                b.tvMuRuleTips.setText(R.string.mu_rule_app_tips)
                initAppSpinner(allowEnqueue = true)
            }

            "call" -> {
                titleBar?.setTitle(R.string.call_rule)
                b.rbContent.visibility = View.GONE
                b.rbPackageName.visibility = View.GONE
                b.rbUid.visibility = View.GONE
                b.rbInformContent.visibility = View.GONE
                b.tvMuRuleTips.setText(R.string.mu_rule_call_tips)

                b.cgCallType.check(callTypeToChipId(callType))
                b.cgCallType.setOnCheckedStateChangeListener { _, checkedIds ->
                    val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
                    callType = chipIdToCallType(checkedId)
                }
            }

            else -> {
                titleBar?.setTitle(R.string.sms_rule)
                b.rbCallType.visibility = View.GONE
                b.rbPackageName.visibility = View.GONE
                b.rbUid.visibility = View.GONE
                b.rbInformContent.visibility = View.GONE
            }
        }

        setupTemplateSection()

        if (ruleId <= 0) {
            titleBar?.setSubTitle(getString(R.string.add_rule))
            b.btnDel.setText(R.string.discard)
            initSenderSpinner()
        } else {
            b.btnDel.setText(R.string.del)
            initForm()
        }
    }

    override fun initListeners() {
        val b = binding ?: return
        b.btnPickSender.setOnClickListener(this)
        b.btnPickApp.setOnClickListener(this)
        b.btnSilentPeriod.setOnClickListener(this)
        b.btnTest.setOnClickListener(this)
        b.btnDel.setOnClickListener(this)
        b.btnSave.setOnClickListener(this)

        b.sbStatus.setOnCheckedChangeListener(this)
        b.sbSmsTemplate.setOnCheckedChangeListener(this)
        b.sbRegexReplace.setOnCheckedChangeListener(this)

        b.cgFiled.setOnCheckedStateChangeListener { _, checkedIds ->
            val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            updateFieldVisibility(checkedId)
        }

        b.tvPreviewModeToggle.setOnClickListener {
            isPreviewExpanded = !isPreviewExpanded
            applyPreviewExpandMode()
        }

        val livePreviewWatcher = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                syncPresetChipFromBody()
                updateLiveTemplatePreview()
            }
        }
        b.etSmsTemplate.addTextChangedListener(livePreviewWatcher)
        b.etTitle.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (binding?.sbSmsTemplate?.isChecked == true) {
                    updateLiveTemplatePreview()
                }
            }
        })

        if (ruleType == "app") {
            LiveEventBus.get(EVENT_LOAD_APP_LIST, String::class.java)
                .observe(viewLifecycleOwner, appListObserver)
        }
    }

    override fun onDestroyView() {
        disposables.clear()
        activePickerSheet?.dismiss()
        activePickerSheet = null
        silentPeriodSheet?.dismiss()
        silentPeriodSheet = null
        deleteDialog?.dismiss()
        deleteDialog = null
        testDialog?.dismiss()
        testDialog = null
        super.onDestroyView()
    }

    private fun updateFieldVisibility(checkedId: Int) {
        val b = binding ?: return
        if (ruleType == "app" && installedApps.isNotEmpty()) {
            b.layoutAppList.visibility = if (checkedId == R.id.rb_inform_content) View.GONE else View.VISIBLE
        }
        when (checkedId) {
            R.id.rb_transpond_all -> {
                b.cgCheck.check(R.id.rb_is)
                b.cgCallType.visibility = View.GONE
                b.tvMuRuleTips.visibility = View.GONE
                b.layoutMatchType.visibility = View.GONE
                b.layoutMatchValue.visibility = View.GONE
            }

            R.id.rb_multi_match -> {
                b.cgCheck.check(R.id.rb_is)
                b.cgCallType.visibility = View.GONE
                b.tvMuRuleTips.visibility = View.VISIBLE
                b.layoutMatchType.visibility = View.GONE
                b.layoutMatchValue.visibility = View.VISIBLE
                b.tilValue.visibility = View.VISIBLE
            }

            R.id.rb_call_type -> {
                b.cgCheck.check(R.id.rb_is)
                b.tvMuRuleTips.visibility = View.GONE
                b.layoutMatchType.visibility = View.GONE
                b.layoutMatchValue.visibility = View.VISIBLE
                b.tilValue.visibility = View.GONE
                b.cgCallType.visibility = View.VISIBLE
            }

            else -> {
                b.cgCallType.visibility = View.GONE
                b.tvMuRuleTips.visibility = View.GONE
                b.layoutMatchType.visibility = View.VISIBLE
                b.layoutMatchValue.visibility = View.VISIBLE
                b.tilValue.visibility = View.VISIBLE
            }
        }
    }

    private fun getCurrentAppLocale(): Locale =
        MultiLanguages.getAppLanguage(App.context) ?: Locale.getDefault()

    private fun createCompactFilterChip(label: String): Chip {
        val ctx = requireContext()
        val drawable = ChipDrawable.createFromAttributes(ctx, null, 0, R.style.Widget_SmsF_FilterChip)
        return Chip(ctx).apply {
            id = View.generateViewId()
            setChipDrawable(drawable)
            setEnsureMinTouchTargetSize(false)
            text = label
            isCheckable = true
            isClickable = true
            setTextColor(ContextCompat.getColorStateList(ctx, R.color.selector_chip_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
    }

    private fun createCompactAssistChip(label: String): Chip {
        val ctx = requireContext()
        val drawable = ChipDrawable.createFromAttributes(ctx, null, 0, R.style.Widget_SmsF_AssistChip)
        return Chip(ctx).apply {
            setChipDrawable(drawable)
            setEnsureMinTouchTargetSize(false)
            text = label
            isCheckable = false
            isClickable = true
            setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        }
    }

    private fun setupTemplateSection() {
        val b = binding ?: return
        val appLocale = getCurrentAppLocale()

        // Global template hint when rule override is OFF
        val detectedGlobalId = TemplatePresets.detectPresetId(
            SettingUtils.enableSmsTemplate,
            SettingUtils.titleTemplate,
            SettingUtils.smsTemplate
        )
        val globalPresetName = TemplatePresets.findById(detectedGlobalId)?.displayName(appLocale)
            ?: TemplatePresets.defaultPreset().displayName(appLocale)
        b.tvGlobalTemplateHint.text = getString(R.string.ui_rules_template_follow_global, globalPresetName)

        // Populate quick preset chips (compact 30dp height, no 48dp touch-target inflation)
        b.cgRulePresets.removeAllViews()
        presetChipMap.clear()
        val builtInPresets = TemplatePresets.PRESETS.filter { it.id != TemplatePresets.PRESET_CUSTOM }
        for (preset in builtInPresets) {
            val chip = createCompactFilterChip(preset.displayName(appLocale))
            presetChipMap[chip.id] = preset.id
            b.cgRulePresets.addView(chip)
        }

        b.cgRulePresets.setOnCheckedStateChangeListener { _, checkedIds ->
            if (isSyncingPresetChip) return@setOnCheckedStateChangeListener
            val chipId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
            val presetId = presetChipMap[chipId] ?: return@setOnCheckedStateChangeListener
            val templateBody = TemplatePresets.getRuleBodyTemplate(presetId, ruleType, getCurrentAppLocale())
            if (templateBody.isNotEmpty()) {
                isSyncingPresetChip = true
                b.etSmsTemplate.setText(templateBody)
                b.etSmsTemplate.setSelection(templateBody.length)
                isSyncingPresetChip = false
                updateLiveTemplatePreview()
            }
        }

        // Populate active tag inserter chips (curated, excludes dead LOCATION tags, includes smart tags)
        b.cgRuleTags.removeAllViews()
        val scene = when (ruleType) {
            "call" -> "call"
            "app" -> "app"
            else -> "sms"
        }
        for (tagItem in TemplatePresets.getTagsForScene(scene)) {
            val chip = createCompactAssistChip(tagItem.displayLabel(appLocale)).apply {
                setOnClickListener {
                    CommonUtils.insertOrReplaceText2Cursor(b.etSmsTemplate, tagItem.tag)
                }
            }
            b.cgRuleTags.addView(chip)
        }

        applyPreviewExpandMode()
        updateLiveTemplatePreview()
    }

    private fun syncPresetChipFromBody() {
        val b = binding ?: return
        if (isSyncingPresetChip) return
        val currentText = b.etSmsTemplate.text?.toString()?.replace("\r\n", "\n")?.trim().orEmpty()
        val appLocale = getCurrentAppLocale()
        val matchedChipId = presetChipMap.entries.firstOrNull { (_, presetId) ->
            TemplatePresets.getRuleBodyTemplate(presetId, ruleType, appLocale).replace("\r\n", "\n").trim() == currentText ||
                TemplatePresets.getRuleBodyTemplate(presetId, ruleType, Locale.CHINA).replace("\r\n", "\n").trim() == currentText ||
                TemplatePresets.getRuleBodyTemplate(presetId, ruleType, Locale.ENGLISH).replace("\r\n", "\n").trim() == currentText
        }?.key

        isSyncingPresetChip = true
        if (matchedChipId != null) {
            b.cgRulePresets.check(matchedChipId)
        } else {
            b.cgRulePresets.clearCheck()
        }
        isSyncingPresetChip = false
    }

    private fun applyPreviewExpandMode() {
        val b = binding ?: return
        if (isPreviewExpanded) {
            b.tvPreviewBody.maxLines = Int.MAX_VALUE
            b.tvPreviewModeToggle.setText(R.string.ui_rules_preview_expanded)
        } else {
            b.tvPreviewBody.maxLines = 2
            b.tvPreviewModeToggle.setText(R.string.ui_rules_preview_collapsed)
        }
    }

    private fun updateLiveTemplatePreview() {
        val b = binding ?: return
        val appLocale = getCurrentAppLocale()
        val sampleType = when (ruleType) {
            "call" -> SampleType.MISSED_CALL
            "app" -> SampleType.APP_WECHAT
            else -> SampleType.SMS_OTP
        }
        val selectedPresetId = b.cgRulePresets.checkedChipId.let { presetChipMap[it] }
        val titleTemplate = selectedPresetId?.let { TemplatePresets.findById(it)?.titleTemplate }
            ?: SettingUtils.titleTemplate.takeIf { it.isNotBlank() }
            ?: TemplatePresets.defaultPreset().titleTemplate
        val bodyTemplate = b.etSmsTemplate.text?.toString().orEmpty()
        val deviceOverride = SettingUtils.extraDeviceMark.trim().ifEmpty { null }
        val preview = TemplatePresets.renderPreview(
            titleTemplate = titleTemplate,
            bodyTemplate = bodyTemplate,
            sampleType = sampleType,
            deviceNameOverride = deviceOverride,
            ruleTitle = b.etTitle.text?.toString()?.trim().orEmpty(),
            locale = appLocale
        )
        b.tvPreviewTitle.text = preview.title
        b.tvPreviewBody.text = preview.body
        if (preview.verifyCode.isNotEmpty()) {
            b.tvPreviewOtpBadge.visibility = View.VISIBLE
            b.tvPreviewOtpBadge.text = getString(R.string.ui_rules_preview_otp_badge, preview.verifyCode)
        } else {
            b.tvPreviewOtpBadge.visibility = View.GONE
        }
    }

    private fun formatSilentPeriodLabel(start: Int, end: Int): String {
        val safeStart = start.coerceIn(0, mTimeOption.lastIndex)
        val safeEnd = end.coerceIn(0, mTimeOption.lastIndex)
        return if (safeStart == safeEnd) {
            getString(R.string.ui_rules_silent_off)
        } else {
            "${mTimeOption[safeStart]} ~ ${mTimeOption[safeEnd]}"
        }
    }

    override fun onCheckedChanged(buttonView: CompoundButton?, isChecked: Boolean) {
        val b = binding ?: return
        when (buttonView?.id) {
            R.id.sb_status -> {
                b.layoutSilentPeriod.visibility = if (isChecked) View.VISIBLE else View.GONE
            }

            R.id.sb_sms_template -> {
                b.layoutSmsTemplate.visibility = if (isChecked) View.VISIBLE else View.GONE
                b.tvGlobalTemplateHint.visibility = if (isChecked) View.GONE else View.VISIBLE
                if (isChecked) {
                    if (b.etSmsTemplate.text.isNullOrBlank()) {
                        val defaultBody = TemplatePresets.getRuleBodyTemplate(
                            TemplatePresets.PRESET_MINIMAL_BARK,
                            ruleType,
                            getCurrentAppLocale()
                        )
                        b.etSmsTemplate.setText(defaultBody)
                    }
                    syncPresetChipFromBody()
                    updateLiveTemplatePreview()
                }
            }

            R.id.sb_regex_replace -> {
                b.layoutRegexReplace.visibility = if (isChecked) View.VISIBLE else View.GONE
            }

            else -> {}
        }
    }

    @SingleClick
    override fun onClick(v: View) {
        try {
            when (v.id) {
                R.id.btn_pick_sender -> {
                    showSenderPickerSheet()
                }

                R.id.btn_pick_app -> {
                    showAppPickerSheet()
                }

                R.id.btn_silent_period -> {
                    val ctx = context ?: return
                    silentPeriodSheet?.dismiss()
                    silentPeriodSheet = QuietHoursBottomSheet.show(
                        context = ctx,
                        startIndex = silentPeriodStart,
                        endIndex = silentPeriodEnd,
                        timeOptions = mTimeOption
                    ) { start, end ->
                        silentPeriodStart = start
                        silentPeriodEnd = end
                        val label = formatSilentPeriodLabel(start, end)
                        binding?.tvSilentPeriod?.text = label
                        XToastUtils.toast(label)
                    }
                }

                R.id.btn_test -> {
                    val ruleNew = checkForm()
                    testRule(ruleNew)
                    return
                }

                R.id.btn_del -> {
                    if (ruleId <= 0 || isClone) {
                        popToBack()
                        return
                    }

                    deleteDialog?.dismiss()
                    deleteDialog = MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.delete_rule_title)
                        .setMessage(R.string.delete_rule_tips)
                        .setPositiveButton(R.string.lab_yes) { _, _ ->
                            viewModel.delete(ruleId)
                            XToastUtils.success(R.string.delete_rule_toast)
                            popToBack()
                        }
                        .setNegativeButton(R.string.lab_no, null)
                        .show()
                    return
                }

                R.id.btn_save -> {
                    val ruleNew = checkForm()
                    if (isClone) ruleNew.id = 0
                    Log.d(TAG, ruleNew.toString())
                    viewModel.insertOrUpdate(ruleNew)
                    XToastUtils.success(R.string.tipSaveSuccess)
                    popToBack()
                    return
                }
            }
        } catch (e: Exception) {
            XToastUtils.error(e.message.toString())
            e.printStackTrace()
            Log.e(TAG, e.toString())
        }
    }

    @SuppressLint("NotifyDataSetChanged")
    private fun showSenderPickerSheet() {
        val ctx = context ?: return
        if (senderListAll.isEmpty()) {
            XToastUtils.error(R.string.add_sender_first)
            return
        }
        val selectedIds = senderListSelected.map { it.id }.toSet()
        val options = senderListAll.map { sender ->
            val isDisabled = sender.status == STATUS_OFF
            PickerOption(
                id = sender.id.toString(),
                title = sender.name,
                subtitle = getString(SenderPagingAdapter.resolveTypeLabelRes(sender.type)),
                iconRes = sender.imageId,
                badgeText = getString(if (isDisabled) R.string.ui_senders_disabled else R.string.ui_senders_enabled),
                badgeDisabled = isDisabled,
                selected = sender.id in selectedIds
            )
        }

        activePickerSheet?.dismiss()
        activePickerSheet = PickerBottomSheet.show(
            context = ctx,
            title = getString(R.string.ui_rules_pick_sender_title),
            options = options,
            searchHint = getString(R.string.ui_rules_pick_sender_search),
            showSearch = senderListAll.size > 4
        ) { picked ->
            val pickedId = picked.id.toLongOrNull() ?: return@show
            val matched = senderListAll.firstOrNull { it.id == pickedId } ?: return@show
            if (senderListSelected.any { it.id == pickedId }) {
                XToastUtils.warning(getString(R.string.sender_contains_tips))
                return@show
            }
            senderId = pickedId
            senderListSelected.add(matched)
            checkSenderLogicShow()
            senderRecyclerAdapter.notifyDataSetChanged()
            if (STATUS_OFF == matched.status) {
                XToastUtils.warning(getString(R.string.sender_disabled_tips))
            }
        }
    }

    @SuppressLint("SetTextI18n")
    private fun showAppPickerSheet() {
        val ctx = context ?: return
        val b = binding ?: return
        if (installedApps.isEmpty()) {
            XToastUtils.info(getString(R.string.loading_app_list))
            return
        }
        val currentValue = b.etValue.text?.toString().orEmpty()
        val options = installedApps.map { appInfo ->
            PickerOption(
                id = appInfo.packageName,
                title = appInfo.name,
                subtitle = appInfo.packageName,
                iconDrawable = appInfo.icon,
                selected = currentValue.contains(appInfo.packageName)
            )
        }

        activePickerSheet?.dismiss()
        activePickerSheet = PickerBottomSheet.show(
            context = ctx,
            title = getString(R.string.ui_rules_pick_app_title),
            options = options,
            searchHint = getString(R.string.ui_rules_pick_app_search),
            showSearch = true
        ) { picked ->
            val curBinding = binding ?: return@show
            CommonUtils.insertOrReplaceText2Cursor(curBinding.etValue, picked.id)
            curBinding.tvPickApp.text = "${picked.title} (${picked.id})"
            curBinding.tvPickApp.setTextColor(ContextCompat.getColor(ctx, R.color.md_on_surface))
        }
    }

    @SuppressLint("SetTextI18n", "NotifyDataSetChanged")
    private fun initSenderSpinner() {
        val b = binding ?: return
        b.tvSilentPeriod.text = formatSilentPeriodLabel(silentPeriodStart, silentPeriodEnd)

        senderRecyclerView = b.recyclerSenders
        senderRecyclerAdapter = SenderRecyclerAdapter(senderListSelected, { position ->
            senderListSelected.removeAt(position)
            senderRecyclerAdapter.notifyItemRemoved(position)
            senderRecyclerAdapter.notifyItemRangeChanged(position, senderListSelected.size)
            senderId = senderListSelected.firstOrNull()?.id ?: 0L
            checkSenderLogicShow()
        })
        senderRecyclerView.apply {
            layoutManager = LinearLayoutManager(requireContext())
            adapter = senderRecyclerAdapter
        }
        val senderMoveCallback = ItemMoveCallback(object : ItemMoveCallback.Listener {
            override fun onItemMove(fromPosition: Int, toPosition: Int) {
                Log.d(TAG, "onItemMove: $fromPosition $toPosition")
                senderRecyclerAdapter.onItemMove(fromPosition, toPosition)
                senderListSelected = senderRecyclerAdapter.itemList
            }

            override fun onDragFinished() {
                senderListSelected = senderRecyclerAdapter.itemList
                senderId = senderListSelected.firstOrNull()?.id ?: 0L
                Log.d(TAG, "onDragFinished: $senderListSelected")
            }
        })
        val senderTouchHelper = ItemTouchHelper(senderMoveCallback)
        senderTouchHelper.attachToRecyclerView(senderRecyclerView)
        senderRecyclerAdapter.setTouchHelper(senderTouchHelper)

        checkSenderLogicShow()
        getSenderList()
    }

    private fun getSenderList() {
        Core.sender.getAll().subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
            .subscribe(object : SingleObserver<List<Sender>> {
                override fun onSubscribe(d: Disposable) {
                    disposables.add(d)
                }

                override fun onError(e: Throwable) {
                    e.printStackTrace()
                    Log.e(TAG, "getSenderList error: ${e.message}")
                }

                @SuppressLint("NotifyDataSetChanged")
                override fun onSuccess(senderList: List<Sender>) {
                    if (binding == null) return
                    if (senderList.isEmpty()) {
                        XToastUtils.error(R.string.add_sender_first)
                        return
                    }

                    senderListAll = senderList.toMutableList()
                    senderListSelected.forEach { selected ->
                        senderListAll.forEach { sender ->
                            if (selected.id == sender.id) {
                                selected.name = sender.name
                                selected.status = sender.status
                            }
                        }
                    }
                    senderRecyclerAdapter.notifyDataSetChanged()
                }
            })
    }

    private fun initAppSpinner(allowEnqueue: Boolean = false) {
        if (!isAdded) return
        val b = binding ?: return
        if (ruleType != "app") return
        if (!SettingUtils.enableLoadUserAppList && !SettingUtils.enableLoadSystemAppList) return

        if (App.UserAppList.isEmpty() && App.SystemAppList.isEmpty()) {
            if (allowEnqueue && !hasEnqueuedAppListLoad) {
                hasEnqueuedAppListLoad = true
                XToastUtils.info(getString(R.string.loading_app_list))
                val request = OneTimeWorkRequestBuilder<LoadAppListWorker>().build()
                WorkManager.getInstance(XUtil.getContext()).enqueue(request)
            }
            return
        }

        installedApps.clear()
        if (SettingUtils.enableLoadUserAppList) {
            for (appInfo in App.UserAppList) {
                if (TextUtils.isEmpty(appInfo.packageName)) continue
                installedApps.add(appInfo)
            }
        }
        if (SettingUtils.enableLoadSystemAppList) {
            for (appInfo in App.SystemAppList) {
                if (TextUtils.isEmpty(appInfo.packageName)) continue
                installedApps.add(appInfo)
            }
        }

        if (installedApps.isEmpty()) return

        b.layoutAppList.visibility = if (b.cgFiled.checkedChipId == R.id.rb_inform_content) View.GONE else View.VISIBLE
    }

    private fun initForm() {
        Core.rule.get(ruleId).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread())
            .subscribe(object : SingleObserver<Rule> {
                override fun onSubscribe(d: Disposable) {
                    disposables.add(d)
                }

                override fun onError(e: Throwable) {
                    e.printStackTrace()
                    Log.e(TAG, e.toString())
                }

                override fun onSuccess(rule: Rule) {
                    val b = binding ?: return
                    senderListSelected.clear()
                    rule.senderList.forEach {
                        senderId = it.id
                        senderListSelected.add(it)
                    }

                    if (isClone) {
                        titleBar?.setSubTitle(getString(R.string.clone_rule))
                        b.btnDel.setText(R.string.discard)
                    } else {
                        titleBar?.setSubTitle(getString(R.string.edit_rule))
                    }

                    checkSenderLogicShow()
                    b.cgSenderLogic.check(rule.getSenderLogicCheckId())
                    b.cgSimSlot.check(rule.getSimSlotCheckId())
                    val filedId = rule.getFiledCheckId()
                    b.cgFiled.check(filedId)
                    updateFieldVisibility(filedId)
                    b.cgCheck.check(rule.getCheckCheckId())

                    b.etValue.setText(rule.value)
                    if (ruleType == "call" && rule.filed == FILED_CALL_TYPE) {
                        callType = (rule.value.toIntOrNull() ?: 1).coerceIn(1, 6)
                        b.cgCallType.check(callTypeToChipId(callType))
                    }

                    val hasRuleTemplate = !TextUtils.isEmpty(rule.smsTemplate.trim())
                    b.etSmsTemplate.setText(rule.smsTemplate.trim())
                    b.sbSmsTemplate.isChecked = hasRuleTemplate
                    b.layoutSmsTemplate.visibility = if (hasRuleTemplate) View.VISIBLE else View.GONE
                    b.tvGlobalTemplateHint.visibility = if (hasRuleTemplate) View.GONE else View.VISIBLE
                    syncPresetChipFromBody()
                    updateLiveTemplatePreview()

                    val hasRegexReplace = !TextUtils.isEmpty(rule.regexReplace.trim())
                    b.etRegexReplace.setText(rule.regexReplace.trim())
                    b.sbRegexReplace.isChecked = hasRegexReplace
                    b.layoutRegexReplace.visibility = if (hasRegexReplace) View.VISIBLE else View.GONE

                    b.sbStatus.isChecked = rule.statusChecked
                    b.layoutSilentPeriod.visibility = if (rule.statusChecked) View.VISIBLE else View.GONE
                    silentPeriodStart = rule.silentPeriodStart
                    silentPeriodEnd = rule.silentPeriodEnd
                    initSenderSpinner()

                    val silentPeriodDays = rule.silentDayOfWeek.split(",")
                        .filter { it.isNotEmpty() }
                        .mapNotNull { it.toIntOrNull() }
                    if (silentPeriodDays.isNotEmpty()) {
                        val map = mapOf(
                            Calendar.SUNDAY to b.sun,
                            Calendar.MONDAY to b.mon,
                            Calendar.TUESDAY to b.tue,
                            Calendar.WEDNESDAY to b.wed,
                            Calendar.THURSDAY to b.thu,
                            Calendar.FRIDAY to b.fri,
                            Calendar.SATURDAY to b.sat,
                        )
                        silentPeriodDays.forEach { map[it]?.isChecked = true }
                    }

                    b.etTitle.setText(rule.title.trim())
                }
            })
    }

    private fun checkSenderLogicShow() {
        val b = binding ?: return
        b.tvNoSenderHint.visibility = if (senderListSelected.isEmpty()) View.VISIBLE else View.GONE
        if (senderListSelected.size > 1) {
            b.layoutSenderLogic.visibility = View.VISIBLE
        } else {
            b.layoutSenderLogic.visibility = View.GONE
            b.cgSenderLogic.check(R.id.rb_sender_logic_all)
        }
    }

    private fun checkForm(): Rule {
        val b = binding!!
        if (senderListSelected.isEmpty()) {
            throw Exception(getString(R.string.new_sender_first))
        }
        if (senderId == 0L) {
            senderId = senderListSelected[0].id
        }
        val filed = when (b.cgFiled.checkedChipId) {
            R.id.rb_content -> FILED_MSG_CONTENT
            R.id.rb_phone -> FILED_PHONE_NUM
            R.id.rb_call_type -> FILED_CALL_TYPE
            R.id.rb_package_name -> FILED_PACKAGE_NAME
            R.id.rb_uid -> FILED_UID
            R.id.rb_inform_content -> FILED_INFORM_CONTENT
            R.id.rb_multi_match -> FILED_MULTI_MATCH
            else -> FILED_TRANSPOND_ALL
        }
        val check = when (b.cgCheck.checkedChipId) {
            R.id.rb_contain -> CHECK_CONTAIN
            R.id.rb_not_contain -> CHECK_NOT_CONTAIN
            R.id.rb_start_with -> CHECK_START_WITH
            R.id.rb_end_with -> CHECK_END_WITH
            R.id.rb_regex -> CHECK_REGEX
            else -> CHECK_IS
        }
        var value = b.etValue.text?.toString()?.trim().orEmpty()
        if (FILED_CALL_TYPE == filed) {
            value = callType.toString()
            if (callType !in 1..6) {
                throw Exception(getString(R.string.invalid_call_type))
            }
        } else if (FILED_TRANSPOND_ALL != filed && TextUtils.isEmpty(value)) {
            throw Exception(getString(R.string.invalid_match_value))
        }
        if (FILED_MULTI_MATCH == filed) {
            value = value.replace("\r", "").replace(Regex("\\n+"), "\n")
            val lineError = checkMultiMatch(value)
            if (lineError > 0) {
                throw Exception(String.format(getString(R.string.invalid_multi_match), lineError))
            }
        }

        val smsTemplate = if (b.sbSmsTemplate.isChecked) b.etSmsTemplate.text?.toString()?.trim().orEmpty() else ""
        val checkResult = CommonUtils.checkTemplateTag(smsTemplate)
        if (checkResult.isNotEmpty()) {
            throw Exception(checkResult)
        }
        val regexReplace = if (b.sbRegexReplace.isChecked) b.etRegexReplace.text?.toString()?.trim().orEmpty() else ""
        val lineNum = checkRegexReplace(regexReplace)
        if (lineNum > 0) {
            throw Exception(String.format(getString(R.string.invalid_regex_replace), lineNum))
        }

        val senderLogic = when (b.cgSenderLogic.checkedChipId) {
            R.id.rb_sender_logic_until_fail -> SENDER_LOGIC_UNTIL_FAIL
            R.id.rb_sender_logic_until_success -> SENDER_LOGIC_UNTIL_SUCCESS
            else -> SENDER_LOGIC_ALL
        }

        val simSlot = when (b.cgSimSlot.checkedChipId) {
            R.id.rb_sim_slot_1 -> CHECK_SIM_SLOT_1
            R.id.rb_sim_slot_2 -> CHECK_SIM_SLOT_2
            else -> CHECK_SIM_SLOT_ALL
        }
        val status = if (b.sbStatus.isChecked) STATUS_ON else STATUS_OFF

        val map = mapOf(
            Calendar.SUNDAY to b.sun,
            Calendar.MONDAY to b.mon,
            Calendar.TUESDAY to b.tue,
            Calendar.WEDNESDAY to b.wed,
            Calendar.THURSDAY to b.thu,
            Calendar.FRIDAY to b.fri,
            Calendar.SATURDAY to b.sat,
        )

        val silentDayOfWeek = map.filter { it.value.isChecked }
            .toList().map { it.first }.joinToString(",")

        val ruleTitle = b.etTitle.text?.toString()?.trim().orEmpty()
        return Rule(
            ruleId,
            ruleType,
            filed,
            check,
            value,
            senderId,
            smsTemplate,
            regexReplace,
            simSlot,
            status,
            Date(),
            senderListSelected,
            senderLogic,
            silentPeriodStart,
            silentPeriodEnd,
            silentDayOfWeek,
            ruleTitle
        )
    }

    private fun checkMultiMatch(ruleStr: String?): Int {
        if (TextUtils.isEmpty(ruleStr)) return 0
        val regex = Regex(pattern = getString(R.string.regex_multi_match))
        var lineNum = 1
        val lineArray = ruleStr?.split("\\n".toRegex())?.toTypedArray()
        for (line in lineArray!!) {
            Log.d(TAG, line)
            if (!line.matches(regex)) return lineNum
            lineNum++
        }
        return 0
    }

    private fun checkRegexReplace(regexReplace: String?): Int {
        if (TextUtils.isEmpty(regexReplace)) return 0
        var lineNum = 1
        val lineArray = regexReplace?.split("\\n".toRegex())?.toTypedArray()
        for (line in lineArray!!) {
            val position = line.indexOf("===")
            if (position < 1) return lineNum
            try {
                line.substring(0, position).toRegex()
            } catch (e: Exception) {
                return lineNum
            }
            lineNum++
        }
        return 0
    }

    private fun callTypeToChipId(type: Int): Int = when (type) {
        2 -> R.id.chip_call_type_2
        3 -> R.id.chip_call_type_3
        4 -> R.id.chip_call_type_4
        5 -> R.id.chip_call_type_5
        6 -> R.id.chip_call_type_6
        else -> R.id.chip_call_type_1
    }

    private fun chipIdToCallType(chipId: Int): Int = when (chipId) {
        R.id.chip_call_type_2 -> 2
        R.id.chip_call_type_3 -> 3
        R.id.chip_call_type_4 -> 4
        R.id.chip_call_type_5 -> 5
        R.id.chip_call_type_6 -> 6
        else -> 1
    }

    private fun testCallTypeToChipId(type: Int): Int = when (type) {
        2 -> R.id.chip_test_call_type_2
        3 -> R.id.chip_test_call_type_3
        4 -> R.id.chip_test_call_type_4
        5 -> R.id.chip_test_call_type_5
        6 -> R.id.chip_test_call_type_6
        else -> R.id.chip_test_call_type_1
    }

    private fun testChipIdToCallType(chipId: Int): Int = when (chipId) {
        R.id.chip_test_call_type_2 -> 2
        R.id.chip_test_call_type_3 -> 3
        R.id.chip_test_call_type_4 -> 4
        R.id.chip_test_call_type_5 -> 5
        R.id.chip_test_call_type_6 -> 6
        else -> 1
    }

    @SuppressLint("InflateParams")
    private fun testRule(rule: Rule) {
        val ctx = requireContext()
        val dialogTest = LayoutInflater.from(ctx).inflate(R.layout.dialog_rule_test, null)
        val layoutSimSlot = dialogTest.findViewById<View>(R.id.layout_sim_slot)
        val cgSimSlot = dialogTest.findViewById<ChipGroup>(R.id.cg_sim_slot)
        val tilFrom = dialogTest.findViewById<TextInputLayout>(R.id.til_from)
        val etFrom = dialogTest.findViewById<EditText>(R.id.et_from)
        val layoutCallType = dialogTest.findViewById<View>(R.id.layout_call_type)
        val cgCallTypeTest = dialogTest.findViewById<ChipGroup>(R.id.cg_call_type)
        val tilTitle = dialogTest.findViewById<TextInputLayout>(R.id.til_title)
        val etTitle = dialogTest.findViewById<EditText>(R.id.et_title)
        val tilContent = dialogTest.findViewById<TextInputLayout>(R.id.til_content)
        val etContent = dialogTest.findViewById<EditText>(R.id.et_content)

        var cacheSimSlot: Int by SharedPreference(SP_RULE_TEST_SIM_SLOT + ruleType, 0)
        var cacheFrom: String by SharedPreference(SP_RULE_TEST_FROM + ruleType, "")
        var cacheTitle: String by SharedPreference(SP_RULE_TEST_TITLE + ruleType, "")
        var cacheContent: String by SharedPreference(SP_RULE_TEST_CONTENT + ruleType, "")
        var cacheCallType: Int by SharedPreference(SP_RULE_TEST_CALL_TYPE + ruleType, callType)

        var callTypeTest = cacheCallType.coerceIn(1, 6)

        cgSimSlot.check(if (cacheSimSlot == 1) R.id.rb_sim_slot_2 else R.id.rb_sim_slot_1)
        etFrom.setText(cacheFrom)
        etTitle.setText(cacheTitle)
        etContent.setText(cacheContent)

        if ("app" == ruleType) {
            layoutSimSlot.visibility = View.GONE
            tilTitle.visibility = View.VISIBLE
            tilFrom.hint = getString(R.string.test_package_name)
            tilContent.hint = getString(R.string.test_inform_content)
            layoutCallType.visibility = View.GONE
        } else if ("call" == ruleType) {
            tilContent.visibility = View.GONE
            layoutCallType.visibility = View.VISIBLE
            cgCallTypeTest.check(testCallTypeToChipId(callTypeTest))
            cgCallTypeTest.setOnCheckedStateChangeListener { _, checkedIds ->
                val checkedId = checkedIds.firstOrNull() ?: return@setOnCheckedStateChangeListener
                callTypeTest = testChipIdToCallType(checkedId)
            }
        }

        val density = resources.displayMetrics.density
        val scrollWrapper = NestedScrollView(ctx).apply {
            setPadding((16 * density).toInt(), (8 * density).toInt(), (16 * density).toInt(), 0)
            addView(dialogTest)
        }

        testDialog?.dismiss()
        val dialog = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.rule_tester)
            .setView(scrollWrapper)
            .setCancelable(true)
            .setNegativeButton(R.string.action_back, null)
            .setPositiveButton(R.string.action_test, null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                try {
                    val simSlot = when (if (ruleType == "app") -1 else cgSimSlot.checkedChipId) {
                        R.id.rb_sim_slot_1 -> 0
                        R.id.rb_sim_slot_2 -> 1
                        else -> -1
                    }

                    cacheSimSlot = if (simSlot == 1) 1 else 0
                    cacheFrom = etFrom.text.toString()
                    cacheTitle = etTitle.text.toString()
                    cacheContent = etContent.text.toString()
                    cacheCallType = callTypeTest

                    val testSim = "SIM" + (simSlot + 1)
                    val ruleSim: String = rule.simSlot
                    if (ruleSim != "ALL" && ruleSim != testSim) {
                        throw Exception(getString(R.string.card_slot_does_not_match))
                    }

                    val simInfo = when (simSlot) {
                        0 -> "SIM1_" + SettingUtils.extraSim1
                        1 -> "SIM2_" + SettingUtils.extraSim2
                        else -> etTitle.text.toString()
                    }
                    val subId = when (simSlot) {
                        0 -> SettingUtils.subidSim1
                        1 -> SettingUtils.subidSim2
                        else -> 0
                    }

                    val msg = StringBuilder()
                    if (ruleType == "call") {
                        val phoneNumber = etFrom.text.toString()
                        val contacts = PhoneUtils.getContactByNumber(phoneNumber)
                        val contactName = if (contacts.isNotEmpty()) contacts[0].name else getString(R.string.unknown_number)
                        msg.append(getString(R.string.contact)).append(contactName).append("\n")
                        msg.append(getString(R.string.mandatory_type))
                        msg.append(CALL_TYPE_MAP[callTypeTest.toString()] ?: getString(R.string.unknown_call))
                    } else {
                        msg.append(etContent.text.toString())
                    }

                    val msgInfo = MsgInfo(ruleType, etFrom.text.toString(), msg.toString(), Date(), simInfo, simSlot, subId, callTypeTest)
                    if (!rule.checkMsg(msgInfo)) {
                        throw Exception(getString(R.string.unmatched_rule))
                    }

                    Thread {
                        try {
                            SendUtils.sendMsgSender(msgInfo, rule)
                        } catch (e: Exception) {
                            e.printStackTrace()
                            Log.e(TAG, e.toString())
                            LiveEventBus.get(EVENT_TOAST_ERROR, String::class.java).post(e.message.toString())
                        }
                    }.start()
                } catch (e: Exception) {
                    XToastUtils.error(e.message.toString())
                }
            }
        }

        testDialog = dialog
        dialog.show()
    }
}
