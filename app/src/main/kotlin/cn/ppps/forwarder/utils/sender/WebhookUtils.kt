package cn.ppps.forwarder.utils.sender

import android.annotation.SuppressLint
import android.text.TextUtils
import android.util.Base64
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.WebhookSetting
import cn.ppps.forwarder.utils.AppUtils
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendUtils
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.interceptor.BasicAuthInterceptor
import cn.ppps.forwarder.utils.interceptor.LoggingInterceptor
import cn.ppps.forwarder.utils.interceptor.NoContentInterceptor
import com.google.gson.Gson
import com.xuexiang.xhttp2.XHttp
import com.xuexiang.xhttp2.callback.SimpleCallBack
import com.xuexiang.xhttp2.exception.ApiException
import com.xuexiang.xutil.security.CipherUtils
import okhttp3.Credentials
import okhttp3.Response
import okhttp3.Route
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec


class WebhookUtils {
    companion object {

        private val TAG: String = WebhookUtils::class.java.simpleName

        fun sendMsg(
            setting: WebhookSetting,
            msgInfo: MsgInfo,
            rule: Rule? = null,
            senderIndex: Int = 0,
            logId: Long = 0L,
            msgId: Long = 0L
        ) {
            val from: String = msgInfo.from
            val content: String = if (rule != null) {
                msgInfo.getContentForSend(rule.smsTemplate, rule.regexReplace, rule.title)
            } else {
                msgInfo.getContentForSend(SettingUtils.smsTemplate)
            }

            var requestUrl: String = setting.webServer //推送地址

            val timestamp = System.currentTimeMillis()
            val orgContent: String = msgInfo.content
            val deviceMark: String = SettingUtils.extraDeviceMark
            val appVersion: String = AppUtils.getAppVersionName()
            val simInfo: String = msgInfo.simInfo
            val receiveTimeTag = Regex("\\[receive_time(:(.*?))?]")

            var rawSign = ""
            var encodedSign = ""
            if (!TextUtils.isEmpty(setting.secret)) {
                val stringToSign = "$timestamp\n" + setting.secret
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(
                    SecretKeySpec(
                        setting.secret.toByteArray(StandardCharsets.UTF_8),
                        "HmacSHA256"
                    )
                )
                val signData = mac.doFinal(stringToSign.toByteArray(StandardCharsets.UTF_8))
                rawSign = String(Base64.encode(signData, Base64.NO_WRAP))
                encodedSign = URLEncoder.encode(rawSign, "UTF-8")
            }

            var webParams = setting.webParams.trim()
            //提取 webParams 中 md5([变量名1]+[变量名2]+[变量名3]+'自定义内容') 替换为 md5 值
            webParams = replaceMd5Template(webParams, msgInfo, from, content, orgContent, deviceMark, appVersion, simInfo, receiveTimeTag, timestamp, encodedSign)

            //支持HTTP基本认证(Basic Authentication)
            val regex = "^(https?://)([^:]+):([^@]+)@(.+)"
            val matches = Regex(regex, RegexOption.IGNORE_CASE).findAll(requestUrl).toList()
                .flatMap(MatchResult::groupValues)
            if (matches.isNotEmpty()) {
                requestUrl = matches[1] + matches[4]
            }

            //通过`Content-Type=applicaton/json`指定请求体为`json`格式
            var isJson = false
            //通过`Content-Type=text/plain、text/html、text/css、text/javascript、text/xml`指定请求体为`文本`格式
            var isText = false
            var mediaType = "text/plain"
            for ((key, value) in setting.headers.entries) {
                if (key.equals("Content-Type", ignoreCase = true)) {
                    if (value.contains("application/json", ignoreCase = true)) {
                        isJson = true
                        break
                    } else if (value.startsWith("text/", ignoreCase = true)) {
                        isText = true
                        mediaType = value
                        break
                    }
                }
            }

            val request = if (setting.method == "GET" && TextUtils.isEmpty(webParams)) {
                requestUrl = buildDefaultGetUrl(requestUrl, from, content, timestamp, encodedSign)
                Log.d(TAG, "method = GET (default params)")
                XHttp.get(requestUrl).keepJson(true)
            } else if (setting.method == "GET" && !TextUtils.isEmpty(webParams)) {
                requestUrl = buildCustomGetUrl(
                    baseUrl = requestUrl,
                    webParams = webParams,
                    msgInfo = msgInfo,
                    ruleTitle = rule?.title ?: "",
                    from = from,
                    content = content,
                    orgContent = orgContent,
                    deviceMark = deviceMark,
                    appVersion = appVersion,
                    simInfo = simInfo,
                    receiveTimeTag = receiveTimeTag,
                    timestamp = timestamp,
                    encodedSign = encodedSign,
                    hasSecret = !TextUtils.isEmpty(setting.secret)
                )
                Log.d(TAG, "method = GET (custom params)")
                XHttp.get(requestUrl).keepJson(true)
            } else if (webParams.isNotEmpty() && (isJson || isText || webParams.startsWith("{"))) {
                val bodyMsg = buildBodyPayload(
                    webParams = webParams,
                    isText = isText,
                    msgInfo = msgInfo,
                    ruleTitle = rule?.title ?: "",
                    from = from,
                    content = content,
                    orgContent = orgContent,
                    deviceMark = deviceMark,
                    appVersion = appVersion,
                    simInfo = simInfo,
                    receiveTimeTag = receiveTimeTag,
                    timestamp = timestamp,
                    sign = encodedSign
                )
                Log.d(TAG, "method = ${setting.method}, isText = $isText")
                if (isText) {
                    when (setting.method) {
                        "PUT" -> XHttp.put(requestUrl).keepJson(true).upString(bodyMsg, mediaType)
                        "PATCH" -> XHttp.patch(requestUrl).keepJson(true).upString(bodyMsg, mediaType)
                        else -> XHttp.post(requestUrl).keepJson(true).upString(bodyMsg, mediaType)
                    }
                } else {
                    when (setting.method) {
                        "PUT" -> XHttp.put(requestUrl).keepJson(true).upJson(bodyMsg)
                        "PATCH" -> XHttp.patch(requestUrl).keepJson(true).upJson(bodyMsg)
                        else -> XHttp.post(requestUrl).keepJson(true).upJson(bodyMsg)
                    }
                }
            } else {
                if (webParams.isEmpty()) {
                    webParams = "from=[from]&content=[content]&timestamp=[timestamp]"
                    if (!TextUtils.isEmpty(rawSign)) webParams += "&sign=[sign]"
                }
                Log.d(TAG, "method = ${setting.method} (form)")
                val postRequest = when (setting.method) {
                    "PUT" -> XHttp.put(requestUrl).keepJson(true)
                    "PATCH" -> XHttp.patch(requestUrl).keepJson(true)
                    else -> XHttp.post(requestUrl).keepJson(true)
                }
                // 先按 & / = 拆分参数对，再分别展开模板与占位符，防止消息正文含 & 或 = 破坏表单字段
                val formPairs = buildFormParams(
                    webParams = webParams,
                    msgInfo = msgInfo,
                    ruleTitle = rule?.title ?: "",
                    from = from,
                    content = content,
                    orgContent = orgContent,
                    deviceMark = deviceMark,
                    appVersion = appVersion,
                    simInfo = simInfo,
                    receiveTimeTag = receiveTimeTag,
                    timestamp = timestamp,
                    rawSign = rawSign
                )
                for ((key, value) in formPairs) {
                    postRequest.params(key, value)
                }
                postRequest
            }

            //添加headers
            for ((key, value) in setting.headers.entries) {
                request.headers(key, value)
            }

            //支持HTTP基本认证(Basic Authentication)
            if (matches.isNotEmpty()) {
                request.addInterceptor(BasicAuthInterceptor(matches[2], matches[3]))
            }

            //设置代理
            if ((setting.proxyType == Proxy.Type.HTTP || setting.proxyType == Proxy.Type.SOCKS)
                && !TextUtils.isEmpty(setting.proxyHost) && !TextUtils.isEmpty(setting.proxyPort)
            ) {
                //代理服务器的IP和端口号
                val proxyPort = setting.proxyPort.toIntOrNull()
                    ?: throw IllegalArgumentException("Invalid proxy port")

                Log.d(TAG, "proxyHost = ${setting.proxyHost}, proxyPort = $proxyPort")
                request.okproxy(Proxy(setting.proxyType, InetSocketAddress(setting.proxyHost, proxyPort)))

                //代理的鉴权账号密码
                if (setting.proxyAuthenticator && (!TextUtils.isEmpty(setting.proxyUsername) || !TextUtils.isEmpty(setting.proxyPassword))
                ) {
                    if (setting.proxyType == Proxy.Type.HTTP) {
                        request.okproxyAuthenticator { _: Route?, response: Response ->
                            //设置代理服务器账号密码
                            val credential = Credentials.basic(setting.proxyUsername, setting.proxyPassword)
                            response.request().newBuilder()
                                .header("Proxy-Authorization", credential)
                                .build()
                        }
                    } else {
                        Authenticator.setDefault(object : Authenticator() {
                            override fun getPasswordAuthentication(): PasswordAuthentication {
                                return PasswordAuthentication(setting.proxyUsername, setting.proxyPassword.toCharArray())
                            }
                        })
                    }
                }
            }

            request.ignoreHttpsCert() //忽略https证书
                .retryCount(SettingUtils.requestRetryTimes) //超时重试的次数
                .retryDelay(SettingUtils.requestDelayTime * 1000) //超时重试的延迟时间
                .retryIncreaseDelay(SettingUtils.requestDelayTime * 1000) //超时重试叠加延时
                .timeStamp(true) //url自动追加时间戳，避免缓存
                .addInterceptor(LoggingInterceptor(logId)) //增加一个log拦截器, 记录请求日志
                .addInterceptor(NoContentInterceptor(logId)) //将 HTTP 204/空2xx 在拦截器内规整为 HTTP 200
                .execute(object : SimpleCallBack<String>() {

                    override fun onError(e: ApiException) {
                        //e.printStackTrace()
                        Log.e(TAG, e.detailMessage)
                        val status = if (setting.response.isNotEmpty() && e.detailMessage.contains(setting.response)) 2 else 0
                        SendUtils.updateLogs(logId, status, e.displayMessage)
                        SendUtils.senderLogic(status, msgInfo, rule, senderIndex, msgId)
                    }

                    override fun onSuccess(response: String) {
                        Log.i(TAG, response)
                        val status = if (setting.response.isNotEmpty() && !response.contains(setting.response)) 0 else 2
                        SendUtils.updateLogs(logId, status, response)
                        SendUtils.senderLogic(status, msgInfo, rule, senderIndex, msgId)
                    }

                })

        }

        internal fun buildDefaultGetUrl(
            baseUrl: String,
            from: String,
            content: String,
            timestamp: Long,
            encodedSign: String
        ): String {
            val sep = if (baseUrl.contains("?")) "&" else "?"
            val sb = StringBuilder(baseUrl)
            sb.append(sep).append("from=").append(URLEncoder.encode(from, "UTF-8"))
            sb.append("&content=").append(URLEncoder.encode(content, "UTF-8"))
            if (encodedSign.isNotEmpty()) {
                sb.append("&timestamp=").append(timestamp)
                sb.append("&sign=").append(encodedSign)
            }
            return sb.toString()
        }

        internal fun buildCustomGetUrl(
            baseUrl: String,
            webParams: String,
            msgInfo: MsgInfo,
            ruleTitle: String,
            from: String,
            content: String,
            orgContent: String,
            deviceMark: String,
            appVersion: String,
            simInfo: String,
            receiveTimeTag: Regex,
            timestamp: Long,
            encodedSign: String,
            hasSecret: Boolean
        ): String {
            var params = msgInfo.replaceTemplate(webParams, "", "URLEncoder", ruleTitle)
            params = params.replace("[from]", URLEncoder.encode(from, "UTF-8"))
                .replace("[content]", URLEncoder.encode(content, "UTF-8"))
                .replace("[msg]", URLEncoder.encode(content, "UTF-8"))
                .replace("[org_content]", URLEncoder.encode(orgContent, "UTF-8"))
                .replace("[device_mark]", URLEncoder.encode(deviceMark, "UTF-8"))
                .replace("[app_version]", URLEncoder.encode(appVersion, "UTF-8"))
                .replace("[title]", URLEncoder.encode(simInfo, "UTF-8"))
                .replace("[card_slot]", URLEncoder.encode(simInfo, "UTF-8"))
                .replace(receiveTimeTag) {
                    val format = it.groups[2]?.value
                    URLEncoder.encode(formatDateTime(msgInfo.date, format), "UTF-8")
                }
                .replace("\n", "%0A")
            if (hasSecret) {
                // encodedSign 已做过一次 URL 编码，避免重复编码破坏 HMAC 签名校验
                params = params.replace("[timestamp]", timestamp.toString())
                    .replace("[sign]", encodedSign)
            }
            return if (params.startsWith("/")) {
                baseUrl + params
            } else {
                baseUrl + (if (baseUrl.contains("?")) "&" else "?") + params
            }
        }

        internal fun buildBodyPayload(
            webParams: String,
            isText: Boolean,
            msgInfo: MsgInfo,
            ruleTitle: String,
            from: String,
            content: String,
            orgContent: String,
            deviceMark: String,
            appVersion: String,
            simInfo: String,
            receiveTimeTag: Regex,
            timestamp: Long,
            sign: String
        ): String {
            val encoder = if (isText) "" else "Gson"
            val expanded = msgInfo.replaceTemplate(webParams, "", encoder, ruleTitle)
            return if (isText) {
                expanded.replace("[from]", from)
                    .replace("[content]", content)
                    .replace("[msg]", content)
                    .replace("[org_content]", orgContent)
                    .replace("[device_mark]", deviceMark)
                    .replace("[app_version]", appVersion)
                    .replace("[title]", simInfo)
                    .replace("[card_slot]", simInfo)
                    .replace(receiveTimeTag) {
                        val format = it.groups[2]?.value
                        formatDateTime(msgInfo.date, format)
                    }
                    .replace("[timestamp]", timestamp.toString())
                    .replace("[sign]", sign)
            } else {
                expanded.replace("[from]", escapeJson(from))
                    .replace("[content]", escapeJson(content))
                    .replace("[msg]", escapeJson(content))
                    .replace("[org_content]", escapeJson(orgContent))
                    .replace("[device_mark]", escapeJson(deviceMark))
                    .replace("[app_version]", escapeJson(appVersion))
                    .replace("[title]", escapeJson(simInfo))
                    .replace("[card_slot]", escapeJson(simInfo))
                    .replace(receiveTimeTag) {
                        val format = it.groups[2]?.value
                        escapeJson(formatDateTime(msgInfo.date, format))
                    }
                    .replace("[timestamp]", timestamp.toString())
                    .replace("[sign]", escapeJson(sign))
            }
        }

        internal fun buildFormParams(
            webParams: String,
            msgInfo: MsgInfo,
            ruleTitle: String,
            from: String,
            content: String,
            orgContent: String,
            deviceMark: String,
            appVersion: String,
            simInfo: String,
            receiveTimeTag: Regex,
            timestamp: Long,
            rawSign: String
        ): List<Pair<String, String>> {
            val result = mutableListOf<Pair<String, String>>()
            webParams.trim('&').split("&").forEach { entry ->
                val sepIndex = entry.indexOf("=")
                if (sepIndex != -1) {
                    val key = entry.substring(0, sepIndex).trim()
                    val rawValue = entry.substring(sepIndex + 1).trim()
                    val expanded = msgInfo.replaceTemplate(rawValue, "", "", ruleTitle)
                        .replace("[from]", from)
                        .replace("[content]", content)
                        .replace("[msg]", content)
                        .replace("[org_content]", orgContent)
                        .replace("[device_mark]", deviceMark)
                        .replace("[app_version]", appVersion)
                        .replace("[title]", simInfo)
                        .replace("[card_slot]", simInfo)
                        .replace(receiveTimeTag) { t ->
                            val format = t.groups[2]?.value
                            formatDateTime(msgInfo.date, format)
                        }
                        .replace("[timestamp]", timestamp.toString())
                        .replace("[sign]", rawSign)
                    result.add(key to expanded)
                }
            }
            return result
        }

        //JSON需要转义的字符
        private fun escapeJson(str: String?): String {
            if (str == null) return "null"
            val jsonStr: String = Gson().toJson(str)
            return if (jsonStr.length >= 2) jsonStr.substring(1, jsonStr.length - 1) else jsonStr
        }

        @SuppressLint("SimpleDateFormat")
        fun formatDateTime(currentTime: Date, format: String?): String {
            val actualFormat = format?.removePrefix(":") ?: "yyyy-MM-dd HH:mm:ss"
            val dateFormat = SimpleDateFormat(actualFormat)
            return dateFormat.format(currentTime)
        }

        //提取 webParams 中 md5([变量名1]+[变量名2]+[变量名3]+'自定义内容') 替换为 md5 值
        fun replaceMd5Template(
            webParams: String, msgInfo: MsgInfo,
            from: String, content: String, orgContent: String, deviceMark: String, appVersion: String, simInfo: String,
            receiveTimeTag: Regex, timestamp: Long, sign: String
        ): String {
            val regex = Regex("md5\\((.*?)\\)")
            //去掉拼接符 + 并去掉自定义内容的单引号（引号内的 + 保留）
            val separatorRegex = Regex("'(.*?)'|\\+")
            return regex.replace(webParams) { matchResult ->
                val md5String = matchResult.groupValues[1].replace(separatorRegex) { it.groupValues[1] }
                var replacedContent = msgInfo.replaceTemplate(md5String, "", "", "")
                replacedContent = replacedContent
                    .replace("[from]", from)
                    .replace("[content]", content)
                    .replace("[msg]", content)
                    .replace("[org_content]", orgContent)
                    .replace("[device_mark]", deviceMark)
                    .replace("[app_version]", appVersion)
                    .replace("[title]", simInfo)
                    .replace("[card_slot]", simInfo)
                    .replace("[timestamp]", timestamp.toString())
                    .replace("[sign]", sign)
                    .replace(receiveTimeTag) {
                        val format = it.groups[2]?.value
                        formatDateTime(msgInfo.date, format)
                    }
                val md5Value = CipherUtils.md5(replacedContent)
                md5Value
            }
        }

    }
}