package cn.ppps.forwarder.utils.sender

import android.text.TextUtils
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.result.TelegramResult
import cn.ppps.forwarder.entity.setting.TelegramSetting
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendUtils
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.interceptor.LoggingInterceptor
import com.google.gson.Gson
import com.xuexiang.xhttp2.XHttp
import com.xuexiang.xhttp2.callback.SimpleCallBack
import com.xuexiang.xhttp2.exception.ApiException
import okhttp3.Credentials
import okhttp3.Response
import okhttp3.Route
import java.net.Authenticator
import java.net.InetSocketAddress
import java.net.PasswordAuthentication
import java.net.Proxy
import java.net.URLEncoder

class TelegramUtils private constructor() {
    companion object {

        private val TAG: String = TelegramUtils::class.java.simpleName

        fun sendMsg(
            setting: TelegramSetting,
            msgInfo: MsgInfo,
            rule: Rule? = null,
            senderIndex: Int = 0,
            logId: Long = 0L,
            msgId: Long = 0L
        ) {
            // 严禁原地修改共享 msgInfo，且仅在 POST + HTML 模式对局部副本做 HTML 转义
            val renderMsgInfo = if (setting.method == "POST" && setting.parseMode == "HTML") {
                msgInfo.copy(
                    content = htmlEncode(msgInfo.content),
                    simInfo = htmlEncode(msgInfo.simInfo)
                )
            } else {
                msgInfo
            }

            val content: String = if (rule != null) {
                renderMsgInfo.getContentForSend(rule.smsTemplate, rule.regexReplace, rule.title)
            } else {
                renderMsgInfo.getContentForSend(SettingUtils.smsTemplate)
            }

            var requestUrl = if (setting.apiToken.startsWith("http")) {
                setting.apiToken
            } else {
                "https://api.telegram.org/bot" + setting.apiToken + "/sendMessage"
            }

            val request = if (setting.method == "GET") {
                val sep = if (requestUrl.contains("?")) "&" else "?"
                requestUrl += "${sep}chat_id=" + URLEncoder.encode(setting.chatId, "UTF-8") +
                    "&text=" + URLEncoder.encode(content, "UTF-8")
                if (setting.parseMode.isNotEmpty() && setting.parseMode != "TEXT") {
                    requestUrl += "&parse_mode=" + URLEncoder.encode(setting.parseMode, "UTF-8")
                }
                if (setting.messageThreadId.isNotEmpty()) {
                    requestUrl += "&message_thread_id=" + URLEncoder.encode(setting.messageThreadId, "UTF-8")
                }
                XHttp.get(requestUrl)
            } else {
                val bodyMap: MutableMap<String, Any> = mutableMapOf()
                bodyMap["chat_id"] = setting.chatId
                if (setting.messageThreadId.isNotEmpty()) {
                    bodyMap["message_thread_id"] = setting.messageThreadId
                }
                when (setting.parseMode) {
                    "MarkdownV2" -> {
                        bodyMap["parse_mode"] = "MarkdownV2"
                        bodyMap["text"] = escapeMarkdownV2(content)
                    }

                    "HTML" -> {
                        bodyMap["parse_mode"] = "HTML"
                        bodyMap["text"] = content
                    }

                    else -> {
                        bodyMap["text"] = content
                    }
                }
                bodyMap["disable_web_page_preview"] = "true"
                val requestMsg: String = Gson().toJson(bodyMap)
                XHttp.post(requestUrl).upJson(requestMsg)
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

            request.keepJson(true)
                //.ignoreHttpsCert()
                .retryCount(SettingUtils.requestRetryTimes) //超时重试的次数
                .retryDelay(SettingUtils.requestDelayTime * 1000) //超时重试的延迟时间
                .retryIncreaseDelay(SettingUtils.requestDelayTime * 1000) //超时重试叠加延时
                .timeStamp(true) //url自动追加时间戳，避免缓存
                .addInterceptor(LoggingInterceptor(logId)) //增加一个log拦截器, 记录请求日志
                .execute(object : SimpleCallBack<String>() {

                    override fun onError(e: ApiException) {
                        Log.e(TAG, e.detailMessage)
                        val status = 0
                        SendUtils.updateLogs(logId, status, e.displayMessage)
                        SendUtils.senderLogic(status, msgInfo, rule, senderIndex, msgId)
                    }

                    override fun onSuccess(response: String) {
                        Log.i(TAG, response)

                        val resp = runCatching { Gson().fromJson(response, TelegramResult::class.java) }.getOrNull()
                        val status = if (resp?.ok == true) 2 else 0
                        SendUtils.updateLogs(logId, status, response)
                        SendUtils.senderLogic(status, msgInfo, rule, senderIndex, msgId)
                    }

                })

        }

        internal fun htmlEncode(source: String?): String {
            if (source == null) {
                return ""
            }
            val buffer = StringBuilder(source.length + 16)
            for (element in source) {
                when (element) {
                    '<' -> buffer.append("&lt;")
                    '>' -> buffer.append("&gt;")
                    '&' -> buffer.append("&amp;")
                    '"' -> buffer.append("&quot;")
                    else -> buffer.append(element)
                }
            }
            return buffer.toString()
        }

        // 转义 Telegram Bot API MarkdownV2 全部 18 个保留字符（以及反斜杠）
        internal fun escapeMarkdownV2(text: String): String {
            val sb = StringBuilder(text.length + 16)
            for (ch in text) {
                if (ch in MARKDOWN_V2_SPECIAL_CHARS) {
                    sb.append('\\')
                }
                sb.append(ch)
            }
            return sb.toString()
        }

        private val MARKDOWN_V2_SPECIAL_CHARS: Set<Char> = setOf(
            '\\', '_', '*', '[', ']', '(', ')', '~', '`', '>', '#', '+', '-', '=', '|', '{', '}', '.', '!'
        )
    }
}
