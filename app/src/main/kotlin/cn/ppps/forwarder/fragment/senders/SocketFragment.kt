package cn.ppps.forwarder.fragment.senders

import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.viewModels
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.database.viewmodel.BaseViewModelFactory
import cn.ppps.forwarder.database.viewmodel.SenderViewModel
import cn.ppps.forwarder.databinding.FragmentSendersSocketBinding
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.SocketSetting
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.EVENT_TOAST_ERROR
import cn.ppps.forwarder.utils.KEY_SENDER_CLONE
import cn.ppps.forwarder.utils.KEY_SENDER_ID
import cn.ppps.forwarder.utils.KEY_SENDER_TEST
import cn.ppps.forwarder.utils.KEY_SENDER_TYPE
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.XToastUtils
import cn.ppps.forwarder.utils.sender.SocketUtils
import cn.ppps.forwarder.widget.PickerBottomSheet
import cn.ppps.forwarder.widget.PickerOption
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xaop.annotation.SingleClick
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xrouter.annotation.AutoWired
import com.xuexiang.xrouter.launcher.XRouter
import com.xuexiang.xui.utils.CountDownButtonHelper
import com.xuexiang.xui.widget.actionbar.TitleBar
import io.reactivex.SingleObserver
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import java.util.Date

@Page(name = "Socket")
@Suppress("PrivatePropertyName")
class SocketFragment : BaseFragment<FragmentSendersSocketBinding?>(), View.OnClickListener {

    private val TAG: String = SocketFragment::class.java.simpleName
    private var titleBar: TitleBar? = null
    private val viewModel by viewModels<SenderViewModel> { BaseViewModelFactory(context) }
    private var mCountDownHelper: CountDownButtonHelper? = null
    private val disposables = CompositeDisposable()
    private var activeDialog: AlertDialog? = null
    private var activeSheet: BottomSheetDialog? = null
    private var inCharset: String = "UTF-8"
    private var outCharset: String = "UTF-8"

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
    ): FragmentSendersSocketBinding {
        return FragmentSendersSocketBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? {
        titleBar = super.initTitle()!!.setImmersive(false).setTitle(R.string.socket)
        return titleBar
    }

    /**
     * 初始化控件
     */
    override fun initViews() {
        val b = binding ?: return
        val defaultCharset = resources.getStringArray(R.array.charsets).firstOrNull() ?: "UTF-8"
        inCharset = defaultCharset
        outCharset = defaultCharset
        b.tvInCharset.text = inCharset
        b.tvOutCharset.text = outCharset

        //测试按钮增加倒计时，避免重复点击
        mCountDownHelper = CountDownButtonHelper(b.btnTest, SettingUtils.requestTimeout)
        mCountDownHelper?.setOnCountDownListener(object : CountDownButtonHelper.OnCountDownListener {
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

        //新增
        if (senderId <= 0) {
            titleBar?.setSubTitle(getString(R.string.add_sender))
            b.btnDel.setText(R.string.discard)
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
                val settingVo = Gson().fromJson(sender.jsonSetting, SocketSetting::class.java)
                if (settingVo != null) {
                    val checkedId = settingVo.getMethodCheckId()
                    cur.rgMethod.check(checkedId)
                    cur.etAddress.setText(settingVo.address)
                    cur.etPort.setText(settingVo.port.toString())
                    cur.etMsgTemplate.setText(settingVo.msgTemplate)
                    cur.etSecret.setText(settingVo.secret)
                    cur.etResponse.setText(settingVo.response)
                    cur.etUsername.setText(settingVo.username)
                    cur.etPassword.setText(settingVo.password)
                    inCharset = settingVo.inCharset.trim().ifEmpty { defaultCharset }
                    outCharset = settingVo.outCharset.trim().ifEmpty { defaultCharset }
                    cur.tvInCharset.text = inCharset
                    cur.tvOutCharset.text = outCharset
                    cur.etInMessageTopic.setText(settingVo.inMessageTopic)
                    cur.etOutMessageTopic.setText(settingVo.outMessageTopic)
                    cur.rgUriType.check(settingVo.getUriTypeCheckId())
                    cur.etPath.setText(settingVo.path)
                    cur.etClientId.setText(settingVo.clientId)
                    cur.layoutMqtt.visibility = if (checkedId == R.id.rb_method_mqtt) View.VISIBLE else View.GONE
                    cur.rgQos.check(settingVo.getQosCheckId())
                    cur.sbRetained.isChecked = settingVo.retained
                }
            }
        })
    }

    override fun initListeners() {
        val b = binding ?: return
        b.btnTest.setOnClickListener(this)
        b.btnDel.setOnClickListener(this)
        b.btnSave.setOnClickListener(this)
        b.btnInCharset.setOnClickListener {
            showCharsetPicker(R.string.in_charset, inCharset) { picked ->
                inCharset = picked
                binding?.tvInCharset?.text = picked
            }
        }
        b.btnOutCharset.setOnClickListener {
            showCharsetPicker(R.string.out_charset, outCharset) { picked ->
                outCharset = picked
                binding?.tvOutCharset?.text = picked
            }
        }
        b.rgMethod.setOnCheckedChangeListener { _: RadioGroup?, checkedId: Int ->
            binding?.layoutMqtt?.visibility = if (checkedId == R.id.rb_method_mqtt) View.VISIBLE else View.GONE
        }
        LiveEventBus.get(KEY_SENDER_TEST, String::class.java).observe(viewLifecycleOwner) { mCountDownHelper?.finish() }
    }

    @SingleClick
    override fun onClick(v: View) {
        try {
            val b = binding ?: return
            when (v.id) {
                R.id.btn_test -> {
                    val settingVo = checkSetting()
                    val name = b.etName.text.toString().trim().takeIf { it.isNotEmpty() } ?: getString(R.string.test_sender_name)
                    val msgInfo = MsgInfo("sms", getString(R.string.test_phone_num), String.format(getString(R.string.test_sender_sms), name), Date(), getString(R.string.test_sim_info))
                    mCountDownHelper?.start()
                    Thread {
                        try {
                            SocketUtils.sendMsg(settingVo, msgInfo)
                        } catch (e: Exception) {
                            e.printStackTrace()
                            Log.e(TAG, "onClick: $e")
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
            Log.e(TAG, "onClick: $e")
        }
    }

    private fun checkSetting(): SocketSetting {
        val b = binding ?: throw IllegalStateException("View binding is null")
        val address = b.etAddress.text.toString().trim()
        if (CommonUtils.checkIP(address) == "Neither" && !CommonUtils.checkDomain(address)) {
            throw Exception(getString(R.string.invalid_ip))
        }

        val port = b.etPort.text.toString().trim()
        if (!CommonUtils.checkPort(port)) {
            throw Exception(getString(R.string.invalid_port))
        }

        val method = when (b.rgMethod.checkedRadioButtonId) {
            R.id.rb_method_tcp -> "TCP"
            R.id.rb_method_udp -> "UDP"
            else -> "MQTT"
        }

        val msgTemplate = b.etMsgTemplate.text.toString().trim()
        val secret = b.etSecret.text.toString().trim()
        val response = b.etResponse.text.toString().trim()
        val username = b.etUsername.text.toString().trim()
        val password = b.etPassword.text.toString().trim()
        val selectedInCharset = inCharset.trim()
        val selectedOutCharset = outCharset.trim()
        val inMessageTopic = b.etInMessageTopic.text.toString().trim()
        val outMessageTopic = b.etOutMessageTopic.text.toString().trim()
        val uriType = when (b.rgUriType.checkedRadioButtonId) {
            R.id.rb_uriType_ssl -> "ssl"
            else -> "tcp"
        }
        val path = b.etPath.text.toString().trim()
        val clientId = b.etClientId.text.toString().trim()
        val qos = when (b.rgQos.checkedRadioButtonId) {
            R.id.rb_qos_1 -> 1
            R.id.rb_qos_2 -> 2
            else -> 0
        }
        val retained = b.sbRetained.isChecked

        if (method == "MQTT" && (TextUtils.isEmpty(inMessageTopic) || TextUtils.isEmpty(outMessageTopic))) {
            throw Exception(getString(R.string.invalid_mqtt_message_topic))
        }

        return SocketSetting(method, address, port.toInt(), msgTemplate, secret, response, username, password, selectedInCharset, selectedOutCharset, inMessageTopic, outMessageTopic, uriType, path, clientId, qos, retained)
    }

    private fun showCharsetPicker(titleRes: Int, current: String, onPicked: (String) -> Unit) {
        val ctx = context ?: return
        val baseCharsets = resources.getStringArray(R.array.charsets).toList()
        val charsets = if (current.isNotBlank() && baseCharsets.none { it.equals(current, ignoreCase = true) }) {
            listOf(current) + baseCharsets
        } else {
            baseCharsets
        }
        val options = charsets.map { charset ->
            PickerOption(
                id = charset,
                title = charset,
                selected = charset.equals(current, ignoreCase = true),
            )
        }
        activeSheet?.dismiss()
        activeSheet = PickerBottomSheet.show(
            context = ctx,
            title = getString(titleRes),
            options = options,
            onSelect = { picked ->
                if (!isAdded || binding == null) return@show
                onPicked(picked.id)
            },
        )
    }

    override fun onDestroyView() {
        disposables.clear()
        activeDialog?.dismiss()
        activeDialog = null
        activeSheet?.dismiss()
        activeSheet = null
        mCountDownHelper?.recycle()
        mCountDownHelper = null
        super.onDestroyView()
    }

}
