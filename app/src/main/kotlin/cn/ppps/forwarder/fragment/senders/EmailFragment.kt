package cn.ppps.forwarder.fragment.senders

import android.app.Activity
import android.app.PendingIntent
import android.content.Intent
import android.os.Environment
import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.viewModels
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.BaseFragment
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.database.viewmodel.BaseViewModelFactory
import cn.ppps.forwarder.database.viewmodel.SenderViewModel
import cn.ppps.forwarder.databinding.FragmentSendersEmailBinding
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.EmailSetting
import cn.ppps.forwarder.utils.Base64
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.EVENT_TOAST_ERROR
import cn.ppps.forwarder.utils.KEY_SENDER_CLONE
import cn.ppps.forwarder.utils.KEY_SENDER_ID
import cn.ppps.forwarder.utils.KEY_SENDER_TEST
import cn.ppps.forwarder.utils.KEY_SENDER_TYPE
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.XToastUtils
import cn.ppps.forwarder.utils.mail.OpenKeychainHelper
import cn.ppps.forwarder.utils.sender.EmailUtils
import cn.ppps.forwarder.widget.PickerBottomSheet
import cn.ppps.forwarder.widget.PickerOption
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.Gson
import com.hjq.permissions.OnPermissionCallback
import com.hjq.permissions.XXPermissions
import com.hjq.permissions.permission.PermissionLists
import com.hjq.permissions.permission.base.IPermission
import com.jeremyliao.liveeventbus.LiveEventBus
import com.xuexiang.xaop.annotation.SingleClick
import com.xuexiang.xpage.annotation.Page
import com.xuexiang.xrouter.annotation.AutoWired
import com.xuexiang.xrouter.launcher.XRouter
import com.xuexiang.xui.utils.CountDownButtonHelper
import com.xuexiang.xui.widget.actionbar.TitleBar
import com.xuexiang.xutil.resource.ResUtils.getStringArray
import io.reactivex.SingleObserver
import io.reactivex.android.schedulers.AndroidSchedulers
import io.reactivex.disposables.CompositeDisposable
import io.reactivex.disposables.Disposable
import io.reactivex.schedulers.Schedulers
import org.openintents.openpgp.OpenPgpError
import org.openintents.openpgp.util.OpenPgpApi
import org.pgpainless.PGPainless
import org.pgpainless.key.info.KeyRingInfo
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Date

@Page(name = "Email")
@Suppress("PrivatePropertyName")
class EmailFragment : BaseFragment<FragmentSendersEmailBinding?>(), View.OnClickListener {

    private val TAG: String = EmailFragment::class.java.simpleName
    private var titleBar: TitleBar? = null
    private val viewModel by viewModels<SenderViewModel> { BaseViewModelFactory(context) }
    private var mCountDownHelper: CountDownButtonHelper? = null
    private val disposables = CompositeDisposable()
    private var activeDialog: AlertDialog? = null
    private var activeBottomSheet: BottomSheetDialog? = null
    private var mailType: String = "" //邮箱类型（在 initViews 中初始化，避免构造阶段调用 getString 崩溃）
    private var recipientItemMap: MutableMap<Int, LinearLayout> = mutableMapOf()
    private val downloadPath = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).path

    //加密协议: S/MIME、OpenPGP、OpenKeychain、Plain（不传证书）
    private var encryptionProtocol: String = "Plain"

    //OpenKeychain签名密钥（0=只加密不签名）
    private var openKeychainSignKeyId: Long = 0L
    private var openKeychainSignKeyDesc: String = ""
    private var openKeychainHelper: OpenKeychainHelper? = null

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
    ): FragmentSendersEmailBinding {
        return FragmentSendersEmailBinding.inflate(inflater, container, false)
    }

    override fun initTitle(): TitleBar? {
        titleBar = super.initTitle()!!.setImmersive(false).setTitle(R.string.email)
        return titleBar
    }

    /**
     * 初始化控件
     */
    override fun initViews() {
        val b = binding ?: return
        mailType = getString(R.string.other_mail_type)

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

        val mailTypeArray = getStringArray(R.array.MailType)
        val otherMailType = mailTypeArray.lastOrNull() ?: getString(R.string.other_mail_type)
        mailType = otherMailType
        b.tvMailTypeValue.text = mailType
        b.layoutServiceSetting.visibility = View.VISIBLE
        b.spMailType.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            val options = mailTypeArray.mapIndexed { idx, label ->
                PickerOption(id = idx.toString(), title = label, selected = label == mailType)
            }
            activeBottomSheet?.dismiss()
            activeBottomSheet = PickerBottomSheet.show(
                context = ctx,
                title = getString(R.string.email_account),
                options = options,
                showSearch = mailTypeArray.size > 6
            ) { picked ->
                mailType = picked.title
                binding?.tvMailTypeValue?.text = mailType
                val pos = picked.id.toIntOrNull() ?: (mailTypeArray.size - 1)
                binding?.layoutServiceSetting?.visibility = if (pos == mailTypeArray.size - 1) View.VISIBLE else View.GONE
            }
        }

        b.rgEncryptionProtocol.setOnCheckedChangeListener { _, checkedId ->
            val cur = binding ?: return@setOnCheckedChangeListener
            if (!isAdded) return@setOnCheckedChangeListener
            when (checkedId) {
                R.id.rb_encryption_protocol_smime -> {
                    encryptionProtocol = "S/MIME"
                    cur.layoutSenderKeystore.visibility = View.VISIBLE
                    cur.layoutOpenkeychainSignKey.visibility = View.GONE
                    cur.tvSenderKeystore.text = getString(R.string.sender_smime_keystore)
                    cur.tvEmailTo.text = getString(R.string.email_to_smime)
                    cur.tvEmailToTips.text = getString(R.string.email_to_smime_tips)
                }

                R.id.rb_encryption_protocol_openpgp -> {
                    encryptionProtocol = "OpenPGP"
                    cur.layoutSenderKeystore.visibility = View.VISIBLE
                    cur.layoutOpenkeychainSignKey.visibility = View.GONE
                    cur.tvSenderKeystore.text = getString(R.string.sender_openpgp_keystore)
                    cur.tvEmailTo.text = getString(R.string.email_to_openpgp)
                    cur.tvEmailToTips.text = getString(R.string.email_to_openpgp_tips)
                }

                R.id.rb_encryption_protocol_openkeychain -> {
                    encryptionProtocol = "OpenKeychain"
                    cur.layoutSenderKeystore.visibility = View.GONE
                    cur.layoutOpenkeychainSignKey.visibility = View.VISIBLE
                    cur.tvEmailTo.text = getString(R.string.email_to_openkeychain)
                    cur.tvEmailToTips.text = getString(R.string.email_to_openkeychain_tips)
                    if (!OpenKeychainHelper.isProviderInstalled(requireContext())) {
                        XToastUtils.warning(R.string.openkeychain_not_installed)
                    }
                }

                else -> {
                    encryptionProtocol = "Plain"
                    cur.layoutSenderKeystore.visibility = View.GONE
                    cur.layoutOpenkeychainSignKey.visibility = View.GONE
                    cur.tvEmailTo.text = getString(R.string.email_to)
                    cur.tvEmailToTips.text = getString(R.string.email_to_tips)
                }
            }

            //遍历 layout_recipients 子元素，设置 layout_recipient_keystore 可见性
            //Plain 无需证书；OpenKeychain 公钥由其按邮箱自动匹配，也无需证书
            for (recipientItem in recipientItemMap.values) {
                val layoutRecipientKeystore = recipientItem.findViewById<LinearLayout>(R.id.layout_recipient_keystore)
                layoutRecipientKeystore.visibility = if (encryptionProtocol == "Plain" || encryptionProtocol == "OpenKeychain") View.GONE else View.VISIBLE
            }
        }

        //创建标签按钮
        CommonUtils.createTagButtons(requireContext(), b.glTitleTemplate, b.etTitleTemplate)
        CommonUtils.createTagButtons(requireContext(), b.glNickname, b.etNickname)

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
                val settingVo = Gson().fromJson(sender.jsonSetting, EmailSetting::class.java)
                if (settingVo != null) {
                    if (!TextUtils.isEmpty(settingVo.mailType)) {
                        mailType = settingVo.mailType
                        //TODO: 替换mailType为当前语言，避免切换语言后失效，历史包袱怎么替换比较优雅？
                        if (mailType == "other" || mailType == "其他邮箱" || mailType == "其他郵箱") {
                            mailType = getString(R.string.other_mail_type)
                        }
                        cur.tvMailTypeValue.text = mailType
                        cur.layoutServiceSetting.visibility = if (mailType == getString(R.string.other_mail_type)) View.VISIBLE else View.GONE
                    }
                    cur.etFromEmail.setText(settingVo.fromEmail)
                    cur.etPwd.setText(settingVo.pwd)
                    cur.etFromEmailAlias.setText(settingVo.fromEmailAlias)
                    cur.etNickname.setText(settingVo.nickname)
                    cur.etHost.setText(settingVo.host)
                    cur.etPort.setText(settingVo.port)
                    cur.sbSsl.isChecked = settingVo.ssl == true
                    cur.sbStartTls.isChecked = settingVo.startTls == true
                    cur.etTitleTemplate.setText(settingVo.title)
                    encryptionProtocol = settingVo.encryptionProtocol
                    cur.rgEncryptionProtocol.check(settingVo.getEncryptionProtocolCheckId())
                    if (settingVo.recipients.isNotEmpty()) {
                        for ((email, cert) in settingVo.recipients) {
                            addRecipientItem(email, cert)
                        }
                    } else {
                        //兼容旧版本
                        val emails = settingVo.toEmail.split(",")
                        if (emails.isNotEmpty()) {
                            for (email in emails.toTypedArray()) {
                                addRecipientItem(email)
                            }
                        }
                    }
                    cur.etSenderKeystore.setText(settingVo.keystore)
                    cur.etSenderPassword.setText(settingVo.password)
                    openKeychainSignKeyId = settingVo.openKeychainSignKeyId
                    openKeychainSignKeyDesc = settingVo.openKeychainSignKeyDesc
                    updateOpenKeychainSignKeyText()
                }
            }
        })
    }

    override fun initListeners() {
        val b = binding ?: return
        b.btnTest.setOnClickListener(this)
        b.btnDel.setOnClickListener(this)
        b.btnSave.setOnClickListener(this)
        b.btnAddRecipient.setOnClickListener {
            addRecipientItem()
        }
        b.btnSenderKeystorePicker.setOnClickListener {
            binding?.etSenderKeystore?.let { pickCert(it) }
        }
        b.btnOpenkeychainSignKeyPicker.setOnClickListener {
            pickOpenKeychainSignKey()
        }
        b.btnOpenkeychainSignKeyClear.setOnClickListener {
            openKeychainSignKeyId = 0L
            openKeychainSignKeyDesc = ""
            updateOpenKeychainSignKeyText()
        }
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
                            EmailUtils.sendMsg(settingVo, msgInfo)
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

    private fun checkSetting(): EmailSetting {
        val b = binding ?: throw IllegalStateException("View binding is null")
        val fromEmail = b.etFromEmail.text.toString().trim()
        val pwd = b.etPwd.text.toString().trim()
        val recipients = getRecipientsFromRecipientItemMap()
        if (TextUtils.isEmpty(fromEmail) || TextUtils.isEmpty(pwd) || recipients.isEmpty()) {
            throw Exception(getString(R.string.invalid_email))
        }
        for ((email, cert) in recipients) {
            if (!CommonUtils.checkEmail(email)) {
                throw Exception(String.format(getString(R.string.invalid_recipient_email), email))
            }
            when (encryptionProtocol) {
                "OpenKeychain" -> {
                    if (!OpenKeychainHelper.isProviderInstalled(requireContext())) {
                        throw Exception(getString(R.string.openkeychain_not_installed))
                    }
                }

                "S/MIME" -> {
                    when {
                        cert.first.isNotEmpty() && cert.second.isNotEmpty() -> {
                            try {
                                // 判断是否有效的PKCS12私钥证书
                                val keyStore = KeyStore.getInstance("PKCS12")
                                (if (cert.first.startsWith("/")) {
                                    FileInputStream(cert.first)
                                } else {
                                    ByteArrayInputStream(Base64.decode(cert.first))
                                }).use { stream ->
                                    keyStore.load(stream, cert.second.toCharArray())
                                }
                                val alias = keyStore.aliases().nextElement()
                                keyStore.getCertificate(alias) as X509Certificate
                            } catch (e: Exception) {
                                e.printStackTrace()
                                throw Exception(String.format(getString(R.string.invalid_pkcs12_certificate), email))
                            }
                        }

                        cert.first.isNotEmpty() && cert.second.isEmpty() -> {
                            try {
                                // 判断是否有效的X.509公钥证书
                                val certFactory = CertificateFactory.getInstance("X.509")
                                (if (cert.first.startsWith("/")) {
                                    FileInputStream(cert.first)
                                } else {
                                    ByteArrayInputStream(Base64.decode(cert.first))
                                }).use { stream ->
                                    certFactory.generateCertificate(stream) as X509Certificate
                                }
                            } catch (e: Exception) {
                                e.printStackTrace()
                                throw Exception(String.format(getString(R.string.invalid_x509_certificate), email))
                            }
                        }
                    }
                }

                "OpenPGP" -> {
                    when {
                        cert.first.isNotEmpty() && cert.second.isNotEmpty() -> {
                            try {
                                //从私钥证书文件提取公钥
                                (if (cert.first.startsWith("/")) {
                                    FileInputStream(cert.first)
                                } else {
                                    ByteArrayInputStream(Base64.decode(cert.first))
                                }).use { stream ->
                                    val recipientPGPSecretKeyRing = PGPainless.readKeyRing().secretKeyRing(stream)
                                    val recipientPGPPublicKeyRing = PGPainless.extractCertificate(recipientPGPSecretKeyRing!!)
                                    KeyRingInfo(recipientPGPPublicKeyRing)
                                }
                            } catch (e: Exception) {
                                e.printStackTrace()
                                throw Exception(String.format(getString(R.string.invalid_x509_certificate), email))
                            }
                        }

                        cert.first.isNotEmpty() && cert.second.isEmpty() -> {
                            try {
                                //从证书文件提取公钥
                                (if (cert.first.startsWith("/")) {
                                    FileInputStream(cert.first)
                                } else {
                                    ByteArrayInputStream(Base64.decode(cert.first))
                                }).use { stream ->
                                    val recipientPGPPublicKeyRing = PGPainless.readKeyRing().publicKeyRing(stream)
                                    KeyRingInfo(recipientPGPPublicKeyRing!!)
                                }
                            } catch (e: Exception) {
                                e.printStackTrace()
                                throw Exception(String.format(getString(R.string.invalid_x509_certificate), email))
                            }
                        }
                    }
                }
            }
        }
        val host = b.etHost.text.toString().trim()
        val port = b.etPort.text.toString().trim()
        if (mailType == getString(R.string.other_mail_type) && (TextUtils.isEmpty(host) || TextUtils.isEmpty(port))) {
            throw Exception(getString(R.string.invalid_email_server))
        }

        val fromEmailAlias = b.etFromEmailAlias.text.toString().trim()
        val nickname = b.etNickname.text.toString().trim()
        val ssl = b.sbSsl.isChecked
        val startTls = b.sbStartTls.isChecked
        val title = b.etTitleTemplate.text.toString().trim()
        val keystore = b.etSenderKeystore.text.toString().trim()
        val password = b.etSenderPassword.text.toString().trim()
        if (keystore.isNotEmpty()) {
            (if (keystore.startsWith("/")) {
                FileInputStream(keystore)
            } else {
                ByteArrayInputStream(Base64.decode(keystore))
            }).use { senderPrivateKeyStream ->
                if (senderPrivateKeyStream.available() <= 0) {
                    throw Exception(getString(R.string.invalid_sender_keystore))
                }
                when (encryptionProtocol) {
                    "S/MIME" -> {
                        try {
                            // 判断是否有效的PKCS12私钥证书
                            val keyStore = KeyStore.getInstance("PKCS12")
                            keyStore.load(senderPrivateKeyStream, password.toCharArray())
                            val alias = keyStore.aliases().nextElement()
                            keyStore.getCertificate(alias) as X509Certificate
                        } catch (e: Exception) {
                            e.printStackTrace()
                            throw Exception(getString(R.string.invalid_sender_keystore))
                        }
                    }

                    "OpenPGP" -> {
                        try {
                            val senderPGPSecretKeyRing = PGPainless.readKeyRing().secretKeyRing(senderPrivateKeyStream)
                            KeyRingInfo(senderPGPSecretKeyRing!!)
                        } catch (e: Exception) {
                            e.printStackTrace()
                            throw Exception(getString(R.string.invalid_sender_keystore))
                        }
                    }

                    else -> Unit
                }
            }
        }

        return EmailSetting(mailType, fromEmail, pwd, nickname, host, port, ssl, startTls, title, recipients, "", keystore, password, encryptionProtocol, fromEmailAlias, openKeychainSignKeyId, openKeychainSignKeyDesc)
    }

    //recipient序号
    private var recipientItemId = 0

    /**
     * 动态增删recipient
     *
     * @param email            recipient的email
     * @param cert             recipient的cert，为空则不设置
     */
    private fun addRecipientItem(email: String = "", cert: Any? = null) {
        val b = binding ?: return
        val itemAddRecipient = View.inflate(requireContext(), R.layout.item_add_recipient, null) as LinearLayout
        val etRecipientEmail = itemAddRecipient.findViewById<EditText>(R.id.et_recipient_email)
        val etRecipientKeystore = itemAddRecipient.findViewById<EditText>(R.id.et_recipient_keystore)
        val etRecipientPassword = itemAddRecipient.findViewById<EditText>(R.id.et_recipient_password)
        etRecipientEmail.setText(email)
        when (cert) {
            is String -> etRecipientKeystore.setText(cert)
            is Pair<*, *> -> {
                etRecipientKeystore.setText(cert.first.toString())
                etRecipientPassword.setText(cert.second.toString())
            }
        }

        val ivDel = itemAddRecipient.findViewById<ImageView>(R.id.iv_del)
        ivDel.tag = recipientItemId
        ivDel.setOnClickListener {
            val itemId = it.tag as Int
            binding?.layoutRecipients?.removeView(recipientItemMap[itemId])
            recipientItemMap.remove(itemId)
        }

        val btnFilePicker = itemAddRecipient.findViewById<Button>(R.id.btn_file_picker)
        btnFilePicker.tag = recipientItemId
        btnFilePicker.setOnClickListener {
            val itemId = it.tag as Int
            val etKeyStore = recipientItemMap[itemId]?.findViewById<EditText>(R.id.et_recipient_keystore) ?: return@setOnClickListener
            pickCert(etKeyStore)
        }

        val layoutRecipientKeystore = itemAddRecipient.findViewById<LinearLayout>(R.id.layout_recipient_keystore)
        layoutRecipientKeystore.visibility = if (encryptionProtocol == "Plain" || encryptionProtocol == "OpenKeychain") View.GONE else View.VISIBLE

        b.layoutRecipients.addView(itemAddRecipient)
        recipientItemMap[recipientItemId] = itemAddRecipient
        recipientItemId++
    }

    /**
     * 从EditText控件中获取全部recipients
     *
     * @return 全部recipients
     */
    private fun getRecipientsFromRecipientItemMap(): MutableMap<String, Pair<String, String>> {
        val recipients: MutableMap<String, Pair<String, String>> = mutableMapOf()
        for (recipientItem in recipientItemMap.values) {
            val etRecipientEmail = recipientItem.findViewById<EditText>(R.id.et_recipient_email)
            val etRecipientKeystore = recipientItem.findViewById<EditText>(R.id.et_recipient_keystore)
            val etRecipientPassword = recipientItem.findViewById<EditText>(R.id.et_recipient_password)
            val email = etRecipientEmail.text.toString().trim()
            val keystore = etRecipientKeystore.text.toString().trim()
            val password = etRecipientPassword.text.toString().trim()
            recipients[email] = Pair(keystore, password)
        }
        return recipients
    }

    //选择证书文件
    private fun pickCert(etKeyStore: EditText) {
        XXPermissions.with(this)
            .permission(PermissionLists.getManageExternalStoragePermission())
            .request(object : OnPermissionCallback {
                override fun onResult(grantedList: MutableList<IPermission>, deniedList: MutableList<IPermission>) {
                    if (!isAdded || binding == null) return
                    val act = activity ?: return
                    val allGranted = deniedList.isEmpty()
                    if (!allGranted) {
                        // 判断请求失败的权限是否被用户勾选了不再询问的选项
                        val doNotAskAgain = XXPermissions.isDoNotAskAgainPermissions(act, deniedList)
                        if (doNotAskAgain) {
                            XToastUtils.error(R.string.toast_denied_never)
                            // 如果是被永久拒绝就跳转到应用权限系统设置页面
                            XXPermissions.startPermissionActivity(act, deniedList)
                        }
                        // 处理权限请求失败的逻辑
                        XToastUtils.error(R.string.toast_denied)
                        return
                    }

                    // 处理权限请求成功的逻辑
                    val fileList = findSupportedFiles(downloadPath)
                    if (fileList.isEmpty()) {
                        XToastUtils.error(String.format(getString(R.string.download_certificate_first), downloadPath))
                        return
                    }
                    activeDialog?.dismiss()
                    var selectedIndex = 0
                    val items = fileList.toTypedArray()
                    activeDialog = MaterialAlertDialogBuilder(act)
                        .setTitle("${getString(R.string.keystore_base64)} (${File(downloadPath).name})")
                        .setSingleChoiceItems(items, 0) { _, which ->
                            selectedIndex = which
                        }
                        .setPositiveButton(R.string.select) { _, _ ->
                            val pickedName = items.getOrNull(selectedIndex) ?: return@setPositiveButton
                            val webPath = "$downloadPath/$pickedName"
                            etKeyStore.setText(convertCertToBase64String(webPath))
                        }
                        .setNegativeButton(R.string.cancel, null)
                        .show()
                }
            })
    }

    private fun findSupportedFiles(directoryPath: String): List<String> {
        val certFiles = mutableListOf<String>()
        val directory = File(directoryPath)

        if (directory.exists() && directory.isDirectory) {
            directory.listFiles()?.let { files ->
                files.filter { it.isFile && isSupportedFile(it) }.forEach { certFiles.add(it.name) }
            }
        }

        return certFiles
    }

    private fun isSupportedFile(file: File): Boolean {
        val supportedExtensions = if (encryptionProtocol == "OpenPGP") {
            listOf("asc", "pgp")
        } else {
            listOf("pfx", "p12", "pem", "cer", "crt", "der")
        }
        return supportedExtensions.any { it.equals(file.extension, ignoreCase = true) }
    }

    private fun convertCertToBase64String(pfxFilePath: String): String {
        val pfxBytes = FileInputStream(pfxFilePath).use { it.readBytes() }
        return Base64.encode(pfxBytes)
    }

    //刷新OpenKeychain签名密钥显示
    private fun updateOpenKeychainSignKeyText() {
        if (!isAdded) return
        binding?.tvOpenkeychainSignKey?.text = if (openKeychainSignKeyId == 0L) {
            getString(R.string.openkeychain_sign_key_none)
        } else {
            String.format(getString(R.string.openkeychain_sign_key_selected), openKeychainSignKeyDesc.ifEmpty { openKeychainSignKeyId.toString() })
        }
    }

    /**
     * 选择OpenKeychain签名密钥：
     * 首次调用返回 USER_INTERACTION_REQUIRED + PendingIntent（OpenKeychain的密钥选择界面），
     * 用户选择后经 onActivityResult 携带结果Intent重新执行，返回 EXTRA_SIGN_KEY_ID
     */
    private fun pickOpenKeychainSignKey(data: Intent = Intent().apply { action = OpenPgpApi.ACTION_GET_SIGN_KEY_ID }) {
        val ctx = context ?: return
        if (!OpenKeychainHelper.isProviderInstalled(ctx)) {
            XToastUtils.error(R.string.openkeychain_not_installed)
            return
        }
        val appContext = ctx.applicationContext
        Thread {
            try {
                val helper = openKeychainHelper ?: OpenKeychainHelper(appContext).also { openKeychainHelper = it }
                val result = helper.executeApi(data, null, null)
                when (result.getIntExtra(OpenPgpApi.RESULT_CODE, OpenPgpApi.RESULT_CODE_ERROR)) {
                    OpenPgpApi.RESULT_CODE_SUCCESS -> {
                        val signKeyId = result.getLongExtra(OpenPgpApi.EXTRA_SIGN_KEY_ID, 0L)
                        //以十六进制KeyId作为描述（openpgp-api 10.0 不返回主用户ID）
                        val keyDesc = "0x" + java.lang.Long.toHexString(signKeyId).uppercase()
                        activity?.takeIf { isAdded }?.runOnUiThread {
                            if (!isAdded || binding == null) return@runOnUiThread
                            openKeychainSignKeyId = signKeyId
                            openKeychainSignKeyDesc = keyDesc
                            updateOpenKeychainSignKeyText()
                        }
                    }

                    OpenPgpApi.RESULT_CODE_USER_INTERACTION_REQUIRED -> {
                        val pi: PendingIntent? = result.getParcelableExtra(OpenPgpApi.RESULT_INTENT)
                        if (pi != null) {
                            activity?.takeIf { isAdded }?.runOnUiThread {
                                if (!isAdded || binding == null) return@runOnUiThread
                                try {
                                    startIntentSenderForResult(pi.intentSender, REQUEST_CODE_OPENKEYCHAIN_SIGN_KEY, null, 0, 0, 0, null)
                                } catch (e: Exception) {
                                    e.printStackTrace()
                                    XToastUtils.error(String.format(getString(R.string.openkeychain_check_failed), e.message))
                                }
                            }
                        }
                    }

                    else -> {
                        val error: OpenPgpError? = result.getParcelableExtra(OpenPgpApi.RESULT_ERROR)
                        activity?.takeIf { isAdded }?.runOnUiThread {
                            if (!isAdded) return@runOnUiThread
                            XToastUtils.error(String.format(getString(R.string.openkeychain_check_failed), error?.message ?: "unknown error"))
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                Log.e(TAG, "pickOpenKeychainSignKey error: $e")
                activity?.takeIf { isAdded }?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    XToastUtils.error(String.format(getString(R.string.openkeychain_check_failed), e.message))
                }
            }
        }.start()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CODE_OPENKEYCHAIN_SIGN_KEY && resultCode == Activity.RESULT_OK) {
            //用户在OpenKeychain完成选择/授权后，携带结果Intent重新执行（需补上action）
            val retryData = (data ?: Intent()).apply { action = OpenPgpApi.ACTION_GET_SIGN_KEY_ID }
            pickOpenKeychainSignKey(retryData)
        }
    }

    override fun onDestroyView() {
        disposables.clear()
        activeDialog?.dismiss()
        activeDialog = null
        activeBottomSheet?.dismiss()
        activeBottomSheet = null
        recipientItemMap.clear()
        mCountDownHelper?.recycle()
        mCountDownHelper = null
        openKeychainHelper?.unbind()
        openKeychainHelper = null
        super.onDestroyView()
    }

    companion object {
        private const val REQUEST_CODE_OPENKEYCHAIN_SIGN_KEY = 9716
    }

}
