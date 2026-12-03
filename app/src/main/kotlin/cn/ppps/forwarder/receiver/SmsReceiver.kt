package cn.ppps.forwarder.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import cn.ppps.forwarder.App
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.utils.BroadcastPendingResultGuard
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.PhoneUtils
import cn.ppps.forwarder.utils.SendDispatcher
import cn.ppps.forwarder.utils.SettingUtils
import java.util.Date

//短信广播
@Suppress("PrivatePropertyName", "UNUSED_PARAMETER")
class SmsReceiver : BroadcastReceiver() {

    private var TAG = SmsReceiver::class.java.simpleName
    private var from = ""
    private var msg = ""

    companion object {
        private const val ACTION_OPPO_SPEECH_ASSIST_SMS_RECEIVED =
            "android.provider.OppoSpeechAssist.SMS_RECEIVED"

        internal fun isSupportedSmsAction(action: String?): Boolean {
            return action == Telephony.Sms.Intents.SMS_RECEIVED_ACTION
                || action == Telephony.Sms.Intents.SMS_DELIVER_ACTION
                || action == Telephony.Sms.Intents.WAP_PUSH_RECEIVED_ACTION
                || action == Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION
                || action == ACTION_OPPO_SPEECH_ASSIST_SMS_RECEIVED
        }

        internal fun resolveCustomSimSlot(subscription: Int, subidSim1: Int, subidSim2: Int): Int {
            return when {
                subscription > 0 && subidSim1 > 0 && subscription == subidSim1 -> 0
                subscription > 0 && subidSim2 > 0 && subscription == subidSim2 -> 1
                else -> -1
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        try {
            //过滤广播（含 ColorOS/OPlus OppoSpeechAssist.SMS_RECEIVED）
            if (!isSupportedSmsAction(intent.action)) return

            from = ""
            msg = ""

            if (intent.action == Telephony.Sms.Intents.WAP_PUSH_RECEIVED_ACTION || intent.action == Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION) {
                val contentType = intent.type
                if (contentType == "application/vnd.wap.mms-message") {
                    val pduType = intent.getStringExtra("transactionId")
                    if ("mms" == pduType) {
                        val data = intent.getByteArrayExtra("data")
                        if (data != null) {
                            // 处理收到的 MMS 数据
                            handleMmsData(context, data)
                        }
                    }
                }

                from = intent.getStringExtra("address") ?: ""
                Log.d(TAG, "WAP/MMS received: from=$from, length=${msg.length}")
            } else {
                val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent) ?: emptyArray()
                val msgBuilder = StringBuilder()
                for (smsMessage in messages) {
                    if (smsMessage == null) continue
                    val address = smsMessage.displayOriginatingAddress
                    if (!address.isNullOrEmpty()) {
                        from = address
                    }
                    msgBuilder.append(smsMessage.messageBody ?: "")
                }
                msg = msgBuilder.toString()
            }
            Log.d(TAG, "SMS received: from=$from, length=${msg.length}")

            //总开关
            if (!SettingUtils.enableSms) return

            //TODO：准确获取卡槽信息，目前测试结果只有 subscription 相对靠谱
            val slot = intent.extras?.getInt("slot", -1) ?: -1
            val simId = intent.extras?.getInt("simId", slot) ?: slot
            val subscription = intent.extras?.getInt("subscription", simId) ?: simId
            Log.d(TAG, "slot = $slot, simId = $simId, subscription = $subscription")

            //卡槽id：-1=获取失败、0=卡槽1、1=卡槽2
            var simSlot = -1
            //以自定义卡槽信息优先
            if (SettingUtils.subidSim1 > 0 || SettingUtils.subidSim2 > 0) {
                simSlot = resolveCustomSimSlot(subscription, SettingUtils.subidSim1, SettingUtils.subidSim2)
            } else {
                //获取卡槽信息
                if (App.SimInfoList.isEmpty()) {
                    App.SimInfoList = PhoneUtils.getSimMultiInfo()
                }
                Log.d(TAG, "SimInfoList size = ${App.SimInfoList.size}")

                if (App.SimInfoList.isNotEmpty()) {
                    for (simInfo in App.SimInfoList.values) {
                        if (simInfo.mSubscriptionId == subscription) {
                            simSlot = simInfo.mSimSlotIndex
                            break
                        }
                    }
                }
            }

            //获取卡槽信息
            val simInfo = when (simSlot) {
                0 -> "SIM1_" + SettingUtils.extraSim1
                1 -> "SIM2_" + SettingUtils.extraSim2
                else -> ""
            }

            val msgInfo = MsgInfo("sms", from, msg, Date(), simInfo, simSlot, subscription)
            Log.d(TAG, "Dispatching SMS: from=$from, simSlot=$simSlot, subId=$subscription, length=${msg.length}")

            val pendingResult = BroadcastPendingResultGuard.from(this)
            SendDispatcher.dispatchMessage(context.applicationContext, msgInfo, pendingResult = pendingResult)

        } catch (e: Exception) {
            Log.e(TAG, "Parsing SMS failed: " + e.message.toString())
        }
    }

    private fun handleMmsData(context: Context, data: ByteArray) {
        try {
            val mmsClass = Class.forName("android.telephony.gsm.SmsMessage")
            val method = mmsClass.getDeclaredMethod("createFromPdu", ByteArray::class.java)
            val pdus = arrayOf(data)
            val messages = mutableListOf<Any>()

            for (pdu in pdus) {
                val message = method.invoke(null, pdu)
                message?.let { messages.add(it) }
            }

            // 处理 MMS 中的各个部分
            for (message in messages) {
                // 获取 MMS 的各个部分
                val parts = message.javaClass.getMethod("getParts").invoke(message) as? Array<*>

                // 遍历 MMS 的各个部分
                parts?.forEach { part ->
                    // 获取部分的内容类型
                    val contentType = part?.javaClass?.getMethod("getContentType")?.invoke(part) as? String

                    // 处理文本部分
                    if (contentType?.startsWith("text/plain") == true) {
                        val text = part.javaClass.getMethod("getData").invoke(part) as? String
                        // 处理文本信息
                        if (text != null) {
                            Log.d(TAG, "Text: $text")
                            msg += text
                        }
                    }

                    // 处理图像部分
                    if (contentType?.startsWith("image/") == true) {
                        val imageData = part.javaClass.getMethod("getData").invoke(part) as? ByteArray
                        // 处理图像信息
                        if (imageData != null) {
                            // 在这里你可以保存图像数据或进行其他处理
                            Log.d(TAG, "Image data received")
                        }
                    }

                    // 其他部分的处理可以根据需要继续扩展
                }
            }

        } catch (e: Exception) {
            e.printStackTrace()
            Log.e(TAG, "handleMmsData: $e")
        }
    }

}