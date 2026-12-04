package cn.ppps.forwarder.fragment.senders

import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.viewModels
import cn.ppps.forwarder.App
import cn.ppps.forwarder.App.Companion.BARK_ENCRYPTION_ALGORITHM_MAP
import cn.ppps.forwarder.App.Companion.BARK_LEVEL_MAP
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.database.viewmodel.BaseViewModelFactory
import cn.ppps.forwarder.database.viewmodel.SenderViewModel
import cn.ppps.forwarder.databinding.FragmentSendersBarkBinding
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.BarkSetting
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.EVENT_TOAST_ERROR
import cn.ppps.forwarder.utils.KEY_SENDER_CLONE
import cn.ppps.forwarder.utils.KEY_SENDER_ID
import cn.ppps.forwarder.utils.KEY_SENDER_TEST
import cn.ppps.forwarder.utils.KEY_SENDER_TYPE
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.TemplatePresets
import cn.ppps.forwarder.utils.XToastUtils
import cn.ppps.forwarder.utils.sender.BarkUtils
import cn.ppps.forwarder.widget.PickerBottomSheet
import cn.ppps.forwarder.widget.PickerOption
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.hjq.language.MultiLanguages
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xaop.annotation.SingleClick
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xrouter.annotation.AutoWired
import com.xuexiang.xrouter.launcher.XRouter
import com.xuexiang.xui.utils.CountDownButtonHelper
import com.xuexiang.xui.utils.CountDownButtonHelper.OnCountDownListener
import com.xuexiang.xui.widget.actionbar.TitleBar
import io.reactivex.SingleObserver
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import java.util.Date

@Page(name = "Bark")
@Suppress("PrivatePropertyName")
class BarkFragment : BaseFragment<FragmentSendersBarkBinding?>(), View.OnClickListener {

    private val TAG: String = BarkFragment::class.java.simpleName
    private var titleBar: TitleBar? = null
    private val viewModel by viewModels<SenderViewModel> { BaseViewModelFactory(context) }
    private var mCountDownHelper: CountDownButtonHelper? = null
    private val disposables = CompositeDisposable()
    private var activeDialog: AlertDialog? = null
    private var activeBottomSheet: BottomSheetDialog? = null
    private var barkLevel: String = "active" //通知级别
    private var transformation: String = "none" //加密算法
    private var isUpdatingTitlePresetChip: Boolean = false

    @JvmField
    @AutoWired(name = KEY_SENDER_ID)
    var senderId: Long = 0

    @JvmField
    @AutoWired(name = KEY_SENDER_TYPE)
    var senderType: Int = 0

    @JvmField
    @AutoWired(name = KEY_SENDER_CLONE)
    var isClone: Boolean = false

    override fun initArgs() {
        XRouter.getInstance().inject(this)
    }

    override fun viewBindingInflate(
        inflater: LayoutInflater,
        container: ViewGroup,
    ): FragmentSendersBarkBinding {
        return FragmentSendersBarkBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? {
        titleBar = super.initTitle()!!.setImmersive(false).setTitle(R.string.bark)
        return titleBar
    }

    /**
     * 初始化控件
     */
    override fun initViews() {
        val b = binding ?: return

        //测试按钮增加倒计时，避免重复点击
        mCountDownHelper = CountDownButtonHelper(b.btnTest, SettingUtils.requestTimeout)
        mCountDownHelper?.setOnCountDownListener(object : OnCountDownListener {
            override fun onCountDown(time: Int) {
                val cur = binding ?: return
                if (!isAdded) return
                cur.btnTest.text = String.format(getString(R.string.seconds_n), time)
            }

            override fun onFinished() {
                val cur = binding ?: return
                if (!isAdded) return
                cur.btnTest.text = getString(R.string.test)
            }
        })

        barkLevel = "active"
        b.tvLevelValue.text = BARK_LEVEL_MAP[barkLevel] ?: barkLevel
        b.spLevel.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val options = BARK_LEVEL_MAP.map { (key, label) ->
                PickerOption(id = key, title = label, selected = key == barkLevel)
            }
            activeBottomSheet?.dismiss()
            activeBottomSheet = PickerBottomSheet.show(
                context = ctx,
                title = getString(R.string.bark_level),
                options = options,
                showSearch = false
            ) { picked ->
                barkLevel = picked.id
                binding?.tvLevelValue?.text = picked.title
            }
        }

        transformation = "none"
        b.tvEncryptionAlgorithmValue.text = BARK_ENCRYPTION_ALGORITHM_MAP[transformation]
            ?: BARK_ENCRYPTION_ALGORITHM_MAP.values.firstOrNull().orEmpty()
        b.spEncryptionAlgorithm.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val options = BARK_ENCRYPTION_ALGORITHM_MAP.map { (key, label) ->
                PickerOption(id = key, title = label, selected = key == transformation)
            }
            activeBottomSheet?.dismiss()
            activeBottomSheet = PickerBottomSheet.show(
                context = ctx,
                title = getString(R.string.bark_encryption_algorithm),
                options = options,
                showSearch = false
            ) { picked ->
                transformation = picked.id
                binding?.tvEncryptionAlgorithmValue?.text = picked.title
            }
        }

        //创建标题预设快捷填充芯片与标签按钮
        initTitlePresetChips()
        CommonUtils.createTagButtons(requireContext(), b.glTitleTemplate, b.etTitleTemplate)
        CommonUtils.createTagButtons(requireContext(), b.glAutoCopyTemplate, b.etAutoCopyTemplate)

        //新增
        if (senderId <= 0) {
            titleBar?.setSubTitle(getString(R.string.add_sender))
            b.btnDel.setText(R.string.discard)
            syncTitlePresetChipSelection("")
            return
        }

        //编辑
        b.btnDel.setText(R.string.del)
        Core.sender.get(senderId).subscribeOn(Schedulers.io()).observeOn(AndroidSchedulers.mainThread()).subscribe(object : SingleObserver<Sender> {
            override fun onSubscribe(d: Disposable) {
                disposables.add(d)
            }

            override fun onError(e: Throwable) {
                e.printStackTrace()
                Log.e(TAG, "onError:$e")
            }

            override fun onSuccess(sender: Sender) {
                val cur = binding ?: return
                if (!isAdded) return
                if (isClone) {
                    titleBar?.setSubTitle(getString(R.string.clone_sender) + ": " + sender.name)
                    cur.btnDel.setText(R.string.discard)
                } else {
                    titleBar?.setSubTitle(getString(R.string.edit_sender) + ": " + sender.name)
                }
                cur.etName.setText(sender.name)
                cur.sbEnable.isChecked = sender.status == 1
                val settingVo = Gson().fromJson(sender.jsonSetting, BarkSetting::class.java)
                if (settingVo != null) {
                    cur.etServer.setText(settingVo.server)
                    cur.etGroup.setText(settingVo.group)
                    cur.etIcon.setText(settingVo.icon)
                    cur.sbCall.isChecked = settingVo.call == "1"
                    cur.etSound.setText(settingVo.sound)
                    cur.etBadge.setText(settingVo.badge)
                    cur.etUrl.setText(settingVo.url)
                    BARK_LEVEL_MAP.forEach {
                        if (it.key == settingVo.level) {
                            barkLevel = it.key
                            cur.tvLevelValue.text = it.value
                        }
                    }
                    cur.etTitleTemplate.setText(settingVo.title)
                    syncTitlePresetChipSelection(settingVo.title)
                    BARK_ENCRYPTION_ALGORITHM_MAP.forEach {
                        if (it.key == settingVo.transformation || it.value == settingVo.transformation) {
                            transformation = it.key
                            cur.tvEncryptionAlgorithmValue.text = it.value
                        }
                    }
                    cur.etEncryptionKey.setText(settingVo.key)
                    cur.etEncryptionIv.setText(settingVo.iv)
                    cur.etAutoCopyTemplate.setText(settingVo.autoCopy)
                }
            }
        })
    }

    override fun initListeners() {
        val b = binding ?: return
        b.btnTest.setOnClickListener(this)
        b.btnDel.setOnClickListener(this)
        b.btnSave.setOnClickListener(this)
        LiveEventBus.get(KEY_SENDER_TEST, String::class.java).observe(viewLifecycleOwner) { mCountDownHelper?.finish() }
    }

    @SingleClick
    override fun onClick(v: View) {
        val b = binding ?: return
        try {
            when (v.id) {

                R.id.btn_test -> {
                    val settingVo = checkSetting()
                    val name = b.etName.text.toString().trim().takeIf { it.isNotEmpty() } ?: getString(R.string.test_sender_name)
                    val msgInfo = MsgInfo("sms", getString(R.string.test_phone_num), String.format(getString(R.string.test_sender_sms), name), Date(), getString(R.string.test_sim_info))
                    mCountDownHelper?.start()
                    Thread {
                        try {
                            BarkUtils.sendMsg(settingVo, msgInfo)
                        } catch (e: Exception) {
                            e.printStackTrace()
                            Log.e(TAG, "onClick error:$e")
                            LiveEventBus.get(EVENT_TOAST_ERROR, String::class.java).post(e.message.toString())
                        }
                        LiveEventBus.get(KEY_SENDER_TEST, String::class.java).post("finish")
                    }.start()
                    return
                }

                R.id.btn_del -> {
                    if (senderId <= 0 || isClone) {
                        popToBack()
                        return
                    }

                    activeDialog?.dismiss()
                    activeDialog = MaterialAlertDialogBuilder(requireContext())
                        .setTitle(R.string.delete_sender_title)
                        .setMessage(R.string.delete_sender_tips)
                        .setPositiveButton(R.string.lab_yes) { _, _ ->
                            viewModel.delete(senderId)
                            XToastUtils.success(R.string.delete_sender_toast)
                            popToBack()
                        }
                        .setNegativeButton(R.string.lab_no, null)
                        .show()
                    return
                }

                R.id.btn_save -> {
                    val name = b.etName.text.toString().trim()
                    if (TextUtils.isEmpty(name)) {
                        throw Exception(getString(R.string.invalid_name))
                    }

                    val status = if (b.sbEnable.isChecked) 1 else 0
                    val settingVo = checkSetting()
                    if (isClone) senderId = 0
                    val senderNew = Sender(senderId, senderType, name, Gson().toJson(settingVo), status)

                    viewModel.insertOrUpdate(senderNew)
                    XToastUtils.success(R.string.tipSaveSuccess)
                    popToBack()
                    return
                }
            }
        } catch (e: Exception) {
            XToastUtils.error(e.message.toString())
            e.printStackTrace()
            Log.e(TAG, "onClick error:$e")
        }
    }

    private fun checkSetting(): BarkSetting {
        val b = binding ?: throw IllegalStateException("View binding is null")
        val server = b.etServer.text.toString().trim()
        if (!CommonUtils.checkUrl(server, false)) {
            throw Exception(getString(R.string.invalid_bark_server))
        }
        val group = b.etGroup.text.toString().trim()
        val icon = b.etIcon.text.toString().trim()
        if (!CommonUtils.checkUrl(icon, true)) {
            throw Exception(getString(R.string.invalid_bark_icon))
        }
        val call = if (b.sbCall.isChecked) "1" else "0"
        val sound = b.etSound.text.toString().trim()
        val badge = b.etBadge.text.toString().trim()
        val url = b.etUrl.text.toString().trim()
        if (!TextUtils.isEmpty(url) && !url.contains("\\w+://".toRegex())) {
            throw Exception(getString(R.string.invalid_bark_url))
        }
        val title = b.etTitleTemplate.text.toString().trim()
        val autoCopy = b.etAutoCopyTemplate.text.toString().trim()
        val key = b.etEncryptionKey.text.toString().trim()
        val iv = b.etEncryptionIv.text.toString().trim()
        if (transformation.startsWith("AES128") && key.length != 16) {
            throw Exception(getString(R.string.bark_encryption_key_error1))
        } else if (transformation.startsWith("AES192") && key.length != 24) {
            throw Exception(getString(R.string.bark_encryption_key_error2))
        } else if (transformation.startsWith("AES256") && key.length != 32) {
            throw Exception(getString(R.string.bark_encryption_key_error3))
        }
        if (transformation.contains("CBC") && iv.isNotEmpty() && iv.length != 16) {
            throw Exception(getString(R.string.bark_encryption_key_error4))
        } else if (transformation.contains("GCM") && iv.isNotEmpty() && iv.length != 12) {
            throw Exception(getString(R.string.bark_encryption_key_error5))
        }

        return BarkSetting(server, group, icon, sound, badge, url, barkLevel, title, transformation, key, iv, call, autoCopy)
    }

    private fun initTitlePresetChips() {
        val chipGroup = binding?.cgBarkTitlePresets ?: return
        val ctx = requireContext()
        val appLocale = MultiLanguages.getAppLanguage(App.context)
        val chipMinHeightPx = 30f * ctx.resources.displayMetrics.density
        chipGroup.removeAllViews()
        for (preset in TemplatePresets.BARK_TITLE_PRESETS) {
            val drawable = ChipDrawable.createFromAttributes(ctx, null, 0, R.style.Widget_SmsF_FilterChip)
            val chip = Chip(ctx).apply {
                setChipDrawable(drawable)
                id = View.generateViewId()
                text = preset.displayLabel(appLocale)
                tag = preset.titleTemplate
                isCheckable = true
                isClickable = true
                setEnsureMinTouchTargetSize(false)
                chipMinHeight = chipMinHeightPx
                setOnClickListener {
                    isUpdatingTitlePresetChip = true
                    binding?.etTitleTemplate?.setText(preset.titleTemplate)
                    binding?.etTitleTemplate?.setSelection(preset.titleTemplate.length)
                    chipGroup.check(id)
                    isUpdatingTitlePresetChip = false
                }
            }
            chipGroup.addView(chip)
        }

        binding?.etTitleTemplate?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!isUpdatingTitlePresetChip) {
                    syncTitlePresetChipSelection(s?.toString().orEmpty())
                }
            }
        })
    }

    private fun syncTitlePresetChipSelection(currentTitle: String) {
        val chipGroup = binding?.cgBarkTitlePresets ?: return
        val normalized = currentTitle.trim()
        var matchedChipId = View.NO_ID
        for (i in 0 until chipGroup.childCount) {
            val chip = chipGroup.getChildAt(i) as? Chip ?: continue
            val template = (chip.tag as? String)?.trim().orEmpty()
            if (template == normalized) {
                matchedChipId = chip.id
                break
            }
        }
        isUpdatingTitlePresetChip = true
        if (matchedChipId != View.NO_ID) {
            chipGroup.check(matchedChipId)
        } else {
            chipGroup.clearCheck()
        }
        isUpdatingTitlePresetChip = false
    }

    override fun onDestroyView() {
        disposables.clear()
        activeDialog?.dismiss()
        activeDialog = null
        activeBottomSheet?.dismiss()
        activeBottomSheet = null
        mCountDownHelper?.recycle()
        mCountDownHelper = null
        super.onDestroyView()
    }

}
