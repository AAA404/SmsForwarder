@file:OptIn(ExperimentalCoroutinesApi::class)

package cn.ppps.forwarder.utils.sender

import android.annotation.SuppressLint
import android.text.TextUtils
import android.util.Base64
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.setting.SocketSetting
import cn.ppps.forwarder.utils.AppUtils
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendUtils
import cn.ppps.forwarder.utils.SettingUtils
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.eclipse.paho.client.mqttv3.IMqttDeliveryToken
import org.eclipse.paho.client.mqttv3.MqttCallbackExtended
import org.eclipse.paho.client.mqttv3.MqttClient
import org.eclipse.paho.client.mqttv3.MqttConnectOptions
import org.eclipse.paho.client.mqttv3.MqttMessage
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class SocketUtils {
    companion object {

        private val TAG: String = SocketUtils::class.java.simpleName

        private val socketScope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, throwable ->
                Log.e(TAG, "Uncaught socket coroutine error: ${throwable.message}")
            }
        )

        fun sendMsg(
            setting: SocketSetting, msgInfo: MsgInfo, rule: Rule? = null, senderIndex: Int = 0, logId: Long = 0L, msgId: Long = 0L
        ) {
            val from: String = msgInfo.from
            val content: String = if (rule != null) {
                msgInfo.getContentForSend(rule.smsTemplate, rule.regexReplace, rule.title)
            } else {
                msgInfo.getContentForSend(SettingUtils.smsTemplate)
            }

            val timestamp = System.currentTimeMillis()
            val orgContent: String = msgInfo.content
            val deviceMark: String = SettingUtils.extraDeviceMark
            val appVersion: String = AppUtils.getAppVersionName()
            val simInfo: String = msgInfo.simInfo
            @SuppressLint("SimpleDateFormat") val receiveTime =
                SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(msgInfo.date)
            var sign = ""
            if (!TextUtils.isEmpty(setting.secret)) {
                val stringToSign = "$timestamp\n" + setting.secret
                val mac = Mac.getInstance("HmacSHA256")
                mac.init(SecretKeySpec(setting.secret.toByteArray(StandardCharsets.UTF_8), "HmacSHA256"))
                val signData = mac.doFinal(stringToSign.toByteArray(StandardCharsets.UTF_8))
                sign = URLEncoder.encode(String(Base64.encode(signData, Base64.NO_WRAP)), "UTF-8")
            }

            var message = if (TextUtils.isEmpty(setting.msgTemplate)) "{\"msg\": \"[msg]\"}" else setting.msgTemplate
            message = if (message.startsWith("{")) {
                message.replace("[from]", escapeJson(from))
                    .replace("[content]", escapeJson(content))
                    .replace("[msg]", escapeJson(content))
                    .replace("[org_content]", escapeJson(orgContent))
                    .replace("[device_mark]", escapeJson(deviceMark))
                    .replace("[app_version]", escapeJson(appVersion))
                    .replace("[title]", escapeJson(simInfo))
                    .replace("[card_slot]", escapeJson(simInfo))
                    .replace("[receive_time]", escapeJson(receiveTime))
                    .replace("[timestamp]", timestamp.toString())
                    .replace("[sign]", escapeJson(sign))
            } else {
                message.replace("[from]", URLEncoder.encode(from, "UTF-8"))
                    .replace("[content]", URLEncoder.encode(content, "UTF-8"))
                    .replace("[msg]", URLEncoder.encode(content, "UTF-8"))
                    .replace("[org_content]", URLEncoder.encode(orgContent, "UTF-8"))
                    .replace("[device_mark]", URLEncoder.encode(deviceMark, "UTF-8"))
                    .replace("[app_version]", URLEncoder.encode(appVersion, "UTF-8"))
                    .replace("[title]", URLEncoder.encode(simInfo, "UTF-8"))
                    .replace("[card_slot]", URLEncoder.encode(simInfo, "UTF-8"))
                    .replace("[receive_time]", URLEncoder.encode(receiveTime, "UTF-8"))
                    .replace("\n", "%0A")
                    .replace("[timestamp]", timestamp.toString())
                    .replace("[sign]", sign)
            }

            socketScope.launch {
                try {
                    when (setting.method) {
                        "TCP" -> sendTcpSuspend(setting, message, msgInfo, rule, senderIndex, logId, msgId)
                        "UDP" -> sendUdpAckSuspend(setting, message, msgInfo, rule, senderIndex, logId, msgId)
                        "MQTT" -> sendMqttSuspend(setting, message, msgInfo, rule, senderIndex, logId, msgId)
                        else -> {
                            SendUtils.updateLogs(logId, 0, "Unsupported socket method: ${setting.method}")
                            SendUtils.senderLogic(0, msgInfo, rule, senderIndex, msgId)
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Socket send failed: ${e.message}")
                    SendUtils.updateLogs(logId, 0, e.message ?: e.toString())
                    SendUtils.senderLogic(0, msgInfo, rule, senderIndex, msgId)
                }
            }
        }

        //JSON需要转义的字符
        private fun escapeJson(str: String?): String {
            if (str == null) return "null"
            val jsonStr: String = Gson().toJson(str)
            return if (jsonStr.length >= 2) jsonStr.substring(1, jsonStr.length - 1) else jsonStr
        }

        private suspend fun sendTcpSuspend(
            setting: SocketSetting,
            message: String,
            msgInfo: MsgInfo,
            rule: Rule?,
            senderIndex: Int,
            logId: Long,
            msgId: Long
        ) = withContext(Dispatchers.IO) {
            val timeoutMs = (if (SettingUtils.requestTimeout > 0) SettingUtils.requestTimeout else 10) * 1000
            try {
                Socket().use { socket ->
                    socket.soTimeout = timeoutMs
                    socket.connect(InetSocketAddress(setting.address, setting.port), timeoutMs)

                    val input = BufferedReader(
                        InputStreamReader(socket.getInputStream(), Charset.forName(setting.inCharset))
                    )
                    val output = BufferedWriter(
                        OutputStreamWriter(socket.getOutputStream(), Charset.forName(setting.outCharset))
                    )

                    output.write(message)
                    output.newLine()
                    output.flush()

                    val response = if (setting.response.isEmpty()) "" else input.readLine() ?: ""
                    val status = if (setting.response.isEmpty() || response.contains(setting.response)) 2 else 0

                    SendUtils.updateLogs(logId, status, response)
                    SendUtils.senderLogic(status, msgInfo, rule, senderIndex, msgId)
                }
            } catch (e: Exception) {
                SendUtils.updateLogs(logId, 0, e.message ?: e.toString())
                SendUtils.senderLogic(0, msgInfo, rule, senderIndex, msgId)
            }
        }

        private suspend fun sendUdpAckSuspend(
            setting: SocketSetting,
            message: String,
            msgInfo: MsgInfo,
            rule: Rule?,
            senderIndex: Int,
            logId: Long,
            msgId: Long
        ) = withContext(Dispatchers.IO) {
            val retry = if (SettingUtils.requestRetryTimes > 0) SettingUtils.requestRetryTimes else 3
            val timeout = if (SettingUtils.requestTimeout > 0) SettingUtils.requestTimeout * 1000 else 3000

            try {
                val address = InetAddress.getByName(setting.address)
                val data = message.toByteArray(Charset.forName(setting.outCharset))
                val packet = DatagramPacket(data, data.size, address, setting.port)

                DatagramSocket().use { socket ->
                    socket.soTimeout = timeout

                    // 未配置期望回包时直接发包成功，避免阻塞等待不存在的 UDP ACK 导致必超时失败
                    if (setting.response.isEmpty()) {
                        socket.send(packet)
                        SendUtils.updateLogs(logId, 2, "UDP sent")
                        SendUtils.senderLogic(2, msgInfo, rule, senderIndex, msgId)
                        return@withContext
                    }

                    var lastError = "UDP ACK timeout"
                    repeat(retry) { index ->
                        try {
                            socket.send(packet)
                            Log.d(TAG, "UDP send ${index + 1}/$retry")

                            val buf = ByteArray(1024)
                            val ackPacket = DatagramPacket(buf, buf.size)
                            socket.receive(ackPacket)

                            val response = String(
                                ackPacket.data,
                                0,
                                ackPacket.length,
                                Charset.forName(setting.inCharset)
                            )
                            Log.d(TAG, "UDP received ACK from ${ackPacket.address}:${ackPacket.port}")

                            val status = if (response.contains(setting.response)) 2 else 0
                            SendUtils.updateLogs(logId, status, response)
                            SendUtils.senderLogic(status, msgInfo, rule, senderIndex, msgId)
                            return@withContext
                        } catch (e: SocketTimeoutException) {
                            lastError = e.message ?: "UDP ACK timeout"
                            Log.w(TAG, "UDP ACK timeout, retry...: ${e.message}")
                        } catch (e: Exception) {
                            lastError = e.message ?: e.toString()
                            Log.e(TAG, "UDP error: ${e.message}")
                        }
                    }

                    SendUtils.updateLogs(logId, 0, lastError)
                    SendUtils.senderLogic(0, msgInfo, rule, senderIndex, msgId)
                }
            } catch (e: Exception) {
                Log.e(TAG, "UDP setup/send error: ${e.message}")
                SendUtils.updateLogs(logId, 0, e.message ?: e.toString())
                SendUtils.senderLogic(0, msgInfo, rule, senderIndex, msgId)
            }
        }

        private suspend fun sendMqttSuspend(
            setting: SocketSetting,
            message: String,
            msgInfo: MsgInfo,
            rule: Rule?,
            senderIndex: Int,
            logId: Long,
            msgId: Long
        ) = withContext(Dispatchers.IO) {
            val timeoutMs = (if (SettingUtils.requestTimeout > 0) SettingUtils.requestTimeout else 10) * 1000L
            val uriType = if (TextUtils.isEmpty(setting.uriType)) "tcp" else setting.uriType
            var brokerUrl = "$uriType://${setting.address}:${setting.port}"
            if (!TextUtils.isEmpty(setting.path)) {
                brokerUrl += setting.path
            }

            val clientId =
                if (TextUtils.isEmpty(setting.clientId)) UUID.randomUUID().toString()
                else setting.clientId

            var mqttClient: MqttClient? = null
            try {
                mqttClient = MqttClient(brokerUrl, clientId, MemoryPersistence())
                val client = mqttClient
                val options = MqttConnectOptions().apply {
                    isCleanSession = true
                    connectionTimeout = (timeoutMs / 1000L).toInt().coerceAtLeast(5)
                    if (!TextUtils.isEmpty(setting.username)) {
                        userName = setting.username
                    }
                    if (!TextUtils.isEmpty(setting.password)) {
                        password = setting.password.toCharArray()
                    }
                }

                // 用带超时的挂起点等 MQTT 回调，并通过 AtomicBoolean 防止多回调重复 resume 崩溃
                val result = withTimeout(timeoutMs) {
                    kotlinx.coroutines.suspendCancellableCoroutine<Pair<Int, String>> { cont ->
                        val resumed = AtomicBoolean(false)
                        fun completeOnce(status: Int, detail: String) {
                            if (resumed.compareAndSet(false, true) && cont.isActive) {
                                cont.resume(status to detail, null)
                            }
                        }

                        client.setCallback(object : MqttCallbackExtended {

                            override fun connectComplete(reconnect: Boolean, serverURI: String?) {
                                try {
                                    if (!TextUtils.isEmpty(setting.inMessageTopic)) {
                                        client.subscribe(setting.inMessageTopic)
                                    }

                                    val payload = message.toByteArray(Charset.forName(setting.outCharset))
                                    client.publish(setting.outMessageTopic, payload, setting.qos, setting.retained)

                                    // 没有 response 期望，直接成功（AtomicBoolean 避免与 deliveryComplete 二次 resume）
                                    if (setting.response.isEmpty() || setting.retained) {
                                        completeOnce(2, "MQTT sent")
                                    }
                                } catch (e: Exception) {
                                    completeOnce(0, e.message ?: e.toString())
                                }
                            }

                            override fun messageArrived(topic: String?, msg: MqttMessage?) {
                                try {
                                    val text = msg?.payload?.toString(Charset.forName(setting.inCharset)).orEmpty()
                                    val status =
                                        if (setting.response.isNotEmpty() && !text.contains(setting.response)) 0
                                        else 2
                                    completeOnce(status, text)
                                } catch (e: Exception) {
                                    completeOnce(0, e.message ?: e.toString())
                                }
                            }

                            override fun deliveryComplete(token: IMqttDeliveryToken?) {
                                // 如果没有订阅回包，这里兜底
                                if (setting.response.isEmpty() || setting.retained) {
                                    completeOnce(2, "deliveryComplete")
                                }
                            }

                            override fun connectionLost(cause: Throwable?) {
                                completeOnce(0, cause?.message ?: "MQTT connection lost")
                            }
                        })

                        client.connect(options)
                    }
                }

                SendUtils.updateLogs(logId, result.first, result.second)
                SendUtils.senderLogic(result.first, msgInfo, rule, senderIndex, msgId)

            } catch (e: TimeoutCancellationException) {
                SendUtils.updateLogs(logId, 0, "MQTT timeout after ${timeoutMs}ms")
                SendUtils.senderLogic(0, msgInfo, rule, senderIndex, msgId)
            } catch (e: Exception) {
                SendUtils.updateLogs(logId, 0, e.message ?: e.toString())
                SendUtils.senderLogic(0, msgInfo, rule, senderIndex, msgId)
            } finally {
                runCatching {
                    if (mqttClient?.isConnected == true) {
                        mqttClient.disconnectForcibly(1000L, 1000L)
                    }
                }
                runCatching {
                    mqttClient?.close()
                }
            }
        }

    }
}