package cn.ppps.forwarder.utils.sender

import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.EmailSetting
import cn.ppps.forwarder.utils.Base64
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendUtils
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.mail.EmailSender
import cn.ppps.forwarder.utils.mail.OpenKeychainHelper
import com.xuexiang.xutil.resource.ResUtils.getString
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.bouncycastle.openpgp.PGPPublicKeyRing
import org.bouncycastle.openpgp.PGPSecretKeyRing
import org.pgpainless.PGPainless
import org.pgpainless.key.info.KeyRingInfo
import java.io.ByteArrayInputStream
import java.io.FileInputStream
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate

class EmailUtils {
    companion object {

        private val TAG: String = EmailUtils::class.java.simpleName

        fun sendMsg(
            setting: EmailSetting,
            msgInfo: MsgInfo,
            rule: Rule? = null,
            senderIndex: Int = 0,
            logId: Long = 0L,
            msgId: Long = 0L
        ) {
            val title: String = if (rule != null) {
                msgInfo.getTitleForSend(setting.title, rule.regexReplace, rule.title)
            } else {
                msgInfo.getTitleForSend(setting.title)
            }
            val message: String = if (rule != null) {
                msgInfo.getContentForSend(rule.smsTemplate, rule.regexReplace, rule.title)
            } else {
                msgInfo.getContentForSend(SettingUtils.smsTemplate)
            }

            //常用邮箱类型的转换（不原地修改 setting，避免重复调用叠加后缀）
            var host = setting.host
            var port = setting.port
            var openSSL = setting.ssl
            var startTls = setting.startTls
            var fromEmail = setting.fromEmail
            when (setting.mailType) {
                "@qq.com", "@foxmail.com" -> {
                    host = "smtp.qq.com"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@exmail.qq.com" -> {
                    host = "smtp.exmail.qq.com"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@gmail.com" -> {
                    host = "smtp.gmail.com"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@yeah.net" -> {
                    host = "smtp.yeah.net"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@163.com" -> {
                    host = "smtp.163.com"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@126.com" -> {
                    host = "smtp.126.com"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@sina.com" -> {
                    host = "smtp.sina.com"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@sina.cn" -> {
                    host = "smtp.sina.cn"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@139.com" -> {
                    host = "smtp.139.com"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@189.cn" -> {
                    host = "smtp.189.cn"
                    port = "465"
                    openSSL = true
                    fromEmail += setting.mailType
                }

                "@icloud.com" -> {
                    host = "smtp.mail.me.com"
                    port = "587"
                    openSSL = false
                    startTls = true
                    fromEmail += setting.mailType
                }

                else -> {}
            }

            runBlocking {
                val job = launch(Dispatchers.IO) {
                    try {
                        // 设置邮件参数
                        val from = fromEmail
                        val password = setting.pwd
                        val fromAlias = setting.fromEmailAlias.ifEmpty { from }
                        val nickname = msgInfo.getTitleForSend(
                            setting.nickname,
                            "",
                            rule?.title ?: "",
                            useGlobalFallback = false
                        )
                        val recipientsMap = LinkedHashMap<String, Pair<String, String>>()
                        if (setting.recipients.isNotEmpty()) {
                            setting.recipients.forEach { (email, cert) ->
                                val trimmedEmail = email.trim()
                                if (trimmedEmail.isNotEmpty()) {
                                    recipientsMap[trimmedEmail] = cert
                                }
                            }
                        } else {
                            //兼容旧的设置
                            val emails = setting.toEmail
                                .replace("[,，;；]".toRegex(), ",")
                                .trim(',')
                                .split(',')
                                .map { it.trim() }
                                .filter { it.isNotEmpty() }
                            emails.forEach {
                                recipientsMap[it] = Pair("", "")
                            }
                        }
                        if (recipientsMap.isEmpty()) {
                            SendUtils.updateLogs(logId, 0, "No valid email recipients configured")
                            SendUtils.senderLogic(0, msgInfo, rule, senderIndex, msgId)
                            return@launch
                        }

                        val content = formatHtmlBody(message)
                        val smtpTimeoutMs = SettingUtils.requestTimeout.coerceAtLeast(5) * 1000

                        //发件人S/MIME私钥（用于签名）
                        var signingPrivateKey: PrivateKey? = null
                        var signingCertificate: X509Certificate? = null
                        //发件人OpenPGP私钥（用于签名）
                        var senderPGPSecretKeyRing: PGPSecretKeyRing? = null
                        var senderPGPSecretKeyPassword = ""

                        if (setting.keystore.isNotEmpty() && setting.password.isNotEmpty()) {
                            try {
                                val keystoreStream = if (setting.keystore.startsWith("/")) {
                                    FileInputStream(setting.keystore)
                                } else {
                                    val decodedBytes = Base64.decode(setting.keystore)
                                    ByteArrayInputStream(decodedBytes)
                                }
                                keystoreStream.use { stream ->
                                    when (setting.encryptionProtocol) {
                                        "S/MIME" -> {
                                            val keystorePassword = setting.password
                                            val keyStore = KeyStore.getInstance("PKCS12")
                                            keyStore.load(stream, keystorePassword.toCharArray())
                                            val privateKeyAlias = keyStore.aliases().toList().first { keyStore.isKeyEntry(it) }
                                            signingPrivateKey = keyStore.getKey(privateKeyAlias, keystorePassword.toCharArray()) as PrivateKey
                                            signingCertificate = keyStore.getCertificate(privateKeyAlias) as X509Certificate
                                        }

                                        "OpenPGP" -> {
                                            senderPGPSecretKeyRing = PGPainless.readKeyRing().secretKeyRing(stream)
                                            senderPGPSecretKeyPassword = setting.password
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                e.printStackTrace()
                                Log.w(TAG, "Failed to load sender keystore: ${e.message}")
                            }
                        }

                        //失败重试次数及间隔（复用请求接口失败重试的设置）
                        val retryTimes = SettingUtils.requestRetryTimes
                        val delayTime = SettingUtils.requestDelayTime

                        //带失败重试的发送：返回单批次发送结果，由外层汇总后统一上报一次 updateLogs + senderLogic
                        suspend fun sendWithRetry(build: (EmailSender.EmailTaskListener) -> EmailSender): Pair<Boolean, String> {
                            var attempt = 0
                            var sentSuccess = false
                            var resultMessage = ""
                            while (true) {
                                val innerListener = object : EmailSender.EmailTaskListener {
                                    override fun onEmailSent(success: Boolean, message: String) {
                                        sentSuccess = success
                                        resultMessage = message
                                    }
                                }
                                build(innerListener).sendEmail()
                                if (sentSuccess || attempt >= retryTimes) break
                                attempt++
                                Log.w(TAG, "发送邮件失败，准备第 $attempt/$retryTimes 次重试，延迟 ${delayTime}s，原因：$resultMessage")
                                if (delayTime > 0) delay(delayTime * 1000L)
                            }
                            return sentSuccess to resultMessage
                        }

                        if (setting.encryptionProtocol == "OpenKeychain") {
                            //OpenKeychain：公钥按收件人邮箱由OpenKeychain自动匹配，一次加密发送给全部收件人
                            val openKeychainHelper = OpenKeychainHelper(App.context)
                            val (ok, msg) = try {
                                sendWithRetry { emailListener ->
                                    EmailSender(
                                        host,
                                        port,
                                        from,
                                        password,
                                        fromAlias,
                                        nickname,
                                        title,
                                        content,
                                        toAddress = recipientsMap.keys.toMutableList(),
                                        listener = emailListener,
                                        openSSL = openSSL,
                                        startTls = startTls,
                                        encryptionProtocol = setting.encryptionProtocol,
                                        openKeychainHelper = openKeychainHelper,
                                        openKeychainSignKeyId = setting.openKeychainSignKeyId,
                                        timeoutMs = smtpTimeoutMs,
                                    )
                                }
                            } finally {
                                openKeychainHelper.unbind()
                            }
                            reportFinalResult(ok, msg, msgInfo, rule, senderIndex, logId, msgId)
                            return@launch
                        }

                        val isCertEncryptionProtocol =
                            setting.encryptionProtocol == "S/MIME" || setting.encryptionProtocol == "OpenPGP"
                        val recipientsWithoutCert = mutableListOf<String>()
                        val batchResults = mutableListOf<Pair<Boolean, String>>()

                        recipientsMap.forEach { (email, cert) ->
                            val keystoreBase64 = cert.first
                            val keystorePassword = cert.second
                            if (!isCertEncryptionProtocol || keystoreBase64.isEmpty()) {
                                recipientsWithoutCert.add(email)
                                return@forEach
                            }

                            var recipientX509Cert: X509Certificate? = null
                            var recipientPGPPublicKeyRing: PGPPublicKeyRing? = null
                            try {
                                val keystoreStream = if (keystoreBase64.startsWith("/")) {
                                    FileInputStream(keystoreBase64)
                                } else {
                                    val decodedBytes = Base64.decode(keystoreBase64)
                                    ByteArrayInputStream(decodedBytes)
                                }
                                keystoreStream.use { stream ->
                                    when {
                                        //从私钥证书文件提取公钥
                                        keystorePassword.isNotEmpty() -> {
                                            when (setting.encryptionProtocol) {
                                                "S/MIME" -> {
                                                    val keyStore = KeyStore.getInstance("PKCS12")
                                                    keyStore.load(stream, keystorePassword.toCharArray())
                                                    val alias = keyStore.aliases().nextElement()
                                                    recipientX509Cert = keyStore.getCertificate(alias) as X509Certificate
                                                }

                                                "OpenPGP" -> {
                                                    val recipientPGPSecretKeyRing = PGPainless.readKeyRing().secretKeyRing(stream)
                                                    val extractedPubRing = recipientPGPSecretKeyRing?.let { PGPainless.extractCertificate(it) }
                                                    recipientPGPPublicKeyRing = extractedPubRing
                                                    if (extractedPubRing != null) {
                                                        val keyInfo = KeyRingInfo(extractedPubRing)
                                                        Log.d(TAG, "Recipient key loaded: fingerprint=${keyInfo.fingerprint}")
                                                    }
                                                }
                                            }
                                        }

                                        //从证书文件提取公钥（修复 Base64 证书误用 FileInputStream(keystoreBase64) 导致必抛 FileNotFoundException）
                                        else -> {
                                            when (setting.encryptionProtocol) {
                                                "S/MIME" -> {
                                                    val certFactory = CertificateFactory.getInstance("X.509")
                                                    recipientX509Cert = certFactory.generateCertificate(stream) as X509Certificate
                                                }

                                                "OpenPGP" -> {
                                                    val loadedPubRing = PGPainless.readKeyRing().publicKeyRing(stream)
                                                    recipientPGPPublicKeyRing = loadedPubRing
                                                    if (loadedPubRing != null) {
                                                        val keyInfo = KeyRingInfo(loadedPubRing)
                                                        Log.d(TAG, "Recipient key loaded: fingerprint=${keyInfo.fingerprint}")
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            } catch (e: Exception) {
                                e.printStackTrace()
                                Log.e(TAG, "Failed to load recipient($email) encryption certificate: ${e.message}")
                                // Fail closed: 已配置加密证书但加载失败时拒绝静默降级为明文发送
                                batchResults.add(false to "Failed to load ${setting.encryptionProtocol} cert for $email: ${e.message}")
                                return@forEach
                            }

                            if (recipientX509Cert != null || recipientPGPPublicKeyRing != null) {
                                val res = sendWithRetry { emailListener ->
                                    EmailSender(
                                        host,
                                        port,
                                        from,
                                        password,
                                        fromAlias,
                                        nickname,
                                        title,
                                        content,
                                        toAddress = mutableListOf(email),
                                        listener = emailListener,
                                        openSSL = openSSL,
                                        startTls = startTls,
                                        encryptionProtocol = setting.encryptionProtocol,
                                        recipientX509Cert = recipientX509Cert,
                                        senderPrivateKey = signingPrivateKey,
                                        senderX509Cert = signingCertificate,
                                        recipientPGPPublicKeyRing = recipientPGPPublicKeyRing,
                                        senderPGPSecretKeyRing = senderPGPSecretKeyRing,
                                        senderPGPSecretKeyPassword = senderPGPSecretKeyPassword,
                                        timeoutMs = smtpTimeoutMs,
                                    )
                                }
                                batchResults.add(res)
                            } else {
                                // Fail closed: 解析结果为空时同样拒绝静默降级为明文
                                batchResults.add(false to "Empty ${setting.encryptionProtocol} cert for $email")
                            }
                        }

                        //批量发送明文邮件（仅针对未配置加密证书或明文协议的收件人）
                        if (recipientsWithoutCert.isNotEmpty()) {
                            val res = sendWithRetry { emailListener ->
                                EmailSender(
                                    host,
                                    port,
                                    from,
                                    password,
                                    fromAlias,
                                    nickname,
                                    title,
                                    content,
                                    toAddress = recipientsWithoutCert,
                                    listener = emailListener,
                                    openSSL = openSSL,
                                    startTls = startTls,
                                    encryptionProtocol = setting.encryptionProtocol,
                                    senderPrivateKey = signingPrivateKey,
                                    senderX509Cert = signingCertificate,
                                    //TODO: OpenPGP 只签名不加密时，提示无效的数字签名，暂未解决
                                    senderPGPSecretKeyRing = senderPGPSecretKeyRing,
                                    senderPGPSecretKeyPassword = senderPGPSecretKeyPassword,
                                    timeoutMs = smtpTimeoutMs,
                                )
                            }
                            batchResults.add(res)
                        }

                        //汇总全部收件人批次结果，仅触发一次 updateLogs 与 senderLogic，防止多收件人重复链路转发和提前释放 WakeLock
                        val allSuccess = batchResults.isNotEmpty() && batchResults.all { it.first }
                        val combinedMessage = if (batchResults.isEmpty()) {
                            "No email sent"
                        } else {
                            batchResults.joinToString("\n") { it.second }
                        }
                        reportFinalResult(allSuccess, combinedMessage, msgInfo, rule, senderIndex, logId, msgId)

                    } catch (e: Exception) {
                        e.printStackTrace()
                        Log.e(TAG, e.message.toString())
                        val status = 0
                        SendUtils.updateLogs(logId, status, e.message.toString())
                        SendUtils.senderLogic(status, msgInfo, rule, senderIndex, msgId)
                    }
                }
                job.join() // 等待协程完成
            }

        }

        private fun reportFinalResult(
            success: Boolean,
            message: String,
            msgInfo: MsgInfo,
            rule: Rule?,
            senderIndex: Int,
            logId: Long,
            msgId: Long
        ) {
            if (success) {
                SendUtils.updateLogs(logId, 2, getString(R.string.request_succeeded) + ": " + message)
                SendUtils.senderLogic(2, msgInfo, rule, senderIndex, msgId)
            } else {
                SendUtils.updateLogs(logId, 0, message)
                SendUtils.senderLogic(0, msgInfo, rule, senderIndex, msgId)
            }
        }

        internal fun formatHtmlBody(message: String): String {
            val sb = StringBuilder(message.length + 16)
            for (ch in message) {
                when (ch) {
                    '&' -> sb.append("&amp;")
                    '<' -> sb.append("&lt;")
                    '>' -> sb.append("&gt;")
                    '"' -> sb.append("&quot;")
                    '\n' -> sb.append("<br>")
                    '\r' -> {}
                    else -> sb.append(ch)
                }
            }
            return sb.toString()
        }

    }
}
