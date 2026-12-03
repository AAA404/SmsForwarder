package cn.ppps.forwarder.fragment.senders

import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.viewModels
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.database.viewmodel.BaseViewModelFactory
import cn.ppps.forwarder.database.viewmodel.SenderViewModel
import cn.ppps.forwarder.databinding.FragmentSendersFeishuAppBinding
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.FeishuAppSetting
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.EVENT_TOAST_ERROR
import cn.ppps.forwarder.utils.KEY_SENDER_CLONE
import cn.ppps.forwarder.utils.KEY_SENDER_ID
import cn.ppps.forwarder.utils.KEY_SENDER_TEST
import cn.ppps.forwarder.utils.KEY_SENDER_TYPE
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.XToastUtils
import cn.ppps.forwarder.utils.sender.FeishuAppUtils
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xaop.annotation.SingleClick
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xrouter.annotation.AutoWired
import com.xuexiang.xrouter.launcher.XRouter
import com.xuexiang.xui.utils.CountDownButtonHelper
import com.xuexiang.xui.widget.actionbar.TitleBar
import com.xuexiang.xui.widget.dialog.materialdialog.DialogAction
import com.xuexiang.xui.widget.dialog.materialdialog.MaterialDialog
import io.reactivex.SingleObserver
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import java.util.Date

@Page(name = "飞书企业应用")
@Suppress("PrivatePropertyName")
class FeishuAppFragment : BaseFragment<FragmentSendersFeishuAppBinding?>(), View.OnClickListener {

    private val TAG: String = FeishuAppFragment::class.java.simpleName
    private var titleBar: TitleBar? = null
    private val viewModel by viewModels<SenderViewModel> { BaseViewModelFactory(context) }
    private var mCountDownHelper: CountDownButtonHelper? = null
    private val disposables = CompositeDisposable()
    private var activeDialog: MaterialDialog? = null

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
    ): FragmentSendersFeishuAppBinding {
        return FragmentSendersFeishuAppBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? {
        titleBar = super.initTitle()!!.setImmersive(false).setTitle(R.string.feishu_app)
        return titleBar
    }

    /**
     * 初始化控件
     */
    override fun initViews() {
        val b = binding ?: return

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

        b.rgMsgType.setOnCheckedChangeListener { _, checkedId ->
            val cur = binding ?: return@setOnCheckedChangeListener
            if (checkedId == R.id.rb_msg_type_interactive) {
                cur.layoutTitleTemplate.visibility = View.VISIBLE
                cur.layoutMessageCard.visibility = View.VISIBLE
            } else {
                cur.layoutTitleTemplate.visibility = View.GONE
                cur.layoutMessageCard.visibility = View.GONE
            }
        }

        //创建标签按钮
        CommonUtils.createTagButtons(requireContext(), b.glTitleTemplate, b.etTitleTemplate)
        CommonUtils.createTagButtons(requireContext(), b.glMessageCard, b.etMessageCard)

        //新增
        if (senderId <= 0) {
            titleBar?.setSubTitle(getString(R.string.add_sender))
            b.btnDel.setText(R.string.discard)
            return
        }

        //编辑
        b.btnDel.setText(R.string.del)
        Core.sender.get(senderId)
            .subscribeOn(Schedulers.io())
            .observeOn(AndroidSchedulers.mainThread())
            .subscribe(object : SingleObserver<Sender> {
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
                    val settingVo = Gson().fromJson(sender.jsonSetting, FeishuAppSetting::class.java)
                    if (settingVo != null) {
                        cur.etAppId.setText(settingVo.appId)
                        cur.etAppSecret.setText(settingVo.appSecret)
                        cur.rgReceiveIdType.check(settingVo.getReceiveIdTypeCheckId())
                        cur.etReceiveId.setText(settingVo.receiveId)
                        cur.rgMsgType.check(settingVo.getMsgTypeCheckId())
                        cur.etTitleTemplate.setText(settingVo.titleTemplate)
                        cur.etMessageCard.setText(settingVo.messageCard)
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
                            FeishuAppUtils.sendMsg(settingVo, msgInfo)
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
                    activeDialog = MaterialDialog.Builder(requireContext())
                        .title(R.string.delete_sender_title)
                        .content(R.string.delete_sender_tips)
                        .positiveText(R.string.lab_yes)
                        .negativeText(R.string.lab_no)
                        .onPositive { _: MaterialDialog?, _: DialogAction? ->
                            viewModel.delete(senderId)
                            XToastUtils.success(R.string.delete_sender_toast)
                            popToBack()
                        }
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

    private fun checkSetting(): FeishuAppSetting {
        val b = binding ?: throw IllegalStateException("View binding is null")
        val appId = b.etAppId.text.toString().trim()
        val appSecret = b.etAppSecret.text.toString().trim()
        val receiveId = b.etReceiveId.text.toString().trim()
        if (TextUtils.isEmpty(appId) || TextUtils.isEmpty(appSecret) || TextUtils.isEmpty(receiveId)) {
            throw Exception(getString(R.string.invalid_feishu_app_parameter))
        }

        val receiveIdType = when (b.rgReceiveIdType.checkedRadioButtonId) {
            R.id.rb_receive_id_type_open_id -> "open_id"
            R.id.rb_receive_id_type_user_id -> "user_id"
            R.id.rb_receive_id_type_union_id -> "union_id"
            R.id.rb_receive_id_type_email -> "email"
            R.id.rb_receive_id_type_chat_id -> "chat_id"
            else -> "user_id"
        }
        val msgType = if (b.rgMsgType.checkedRadioButtonId == R.id.rb_msg_type_interactive) "interactive" else "text"
        val title = b.etTitleTemplate.text.toString().trim()
        val messageCard = b.etMessageCard.text.toString().trim()

        try {
            JsonParser.parseString(messageCard)
        } catch (e: Exception) {
            Log.e(TAG, "checkSetting error:$e")
            throw Exception(getString(R.string.invalid_message_card))
        }

        return FeishuAppSetting(appId, appSecret, receiveId, msgType, title, receiveIdType, messageCard)
    }

    override fun onDestroyView() {
        disposables.clear()
        activeDialog?.dismiss()
        activeDialog = null
        mCountDownHelper?.recycle()
        mCountDownHelper = null
        super.onDestroyView()
    }

}
