package cn.ppps.forwarder.receiver

import android.content.Context
import cn.ppps.forwarder.App.Companion.CALL_TYPE_MAP
import cn.ppps.forwarder.R
import cn.ppps.forwarder.entity.CallInfo
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.utils.BroadcastPendingResultGuard
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.PhoneUtils
import cn.ppps.forwarder.utils.SendDispatcher
import cn.ppps.forwarder.utils.SettingUtils
import com.xuexiang.xrouter.utils.TextUtils
import com.xuexiang.xutil.resource.ResUtils.getString
import kotlinx.coroutines.delay
import java.util.Date

open class CallReceiver : PhoneStateReceiver() {

    companion object {
        private val TAG = CallReceiver::class.java.simpleName

        //const val ACTION_IN = "android.intent.action.PHONE_STATE"
        const val ACTION_OUT = "android.intent.action.NEW_OUTGOING_CALL"
        const val EXTRA_PHONE_NUMBER = "android.intent.extra.PHONE_NUMBER"
    }

    //来电提醒
    override fun onIncomingCallReceived(context: Context, number: String?, start: Date) {
        Log.d(TAG, "onIncomingCallReceived：$number")
        sendNotice(context, 4, number)
    }

    //来电接通
    override fun onIncomingCallAnswered(context: Context, number: String?, start: Date) {
        Log.d(TAG, "onIncomingCallAnswered：$number")
        sendNotice(context, 5, number)
    }

    //来电挂机
    override fun onIncomingCallEnded(context: Context, number: String?, start: Date, end: Date) {
        Log.d(TAG, "onIncomingCallEnded：$number")
        sendCallMsg(context, 1, number)
    }

    //去电拨出
    override fun onOutgoingCallStarted(context: Context, number: String?, start: Date) {
        Log.d(TAG, "onOutgoingCallStarted：$number")
        sendNotice(context, 6, number)
    }

    //去电挂机
    override fun onOutgoingCallEnded(context: Context, number: String?, start: Date, end: Date) {
        Log.d(TAG, "onOutgoingCallEnded：$number")
        sendCallMsg(context, 2, number)
    }

    //未接来电
    override fun onMissedCall(context: Context, number: String?, start: Date) {
        Log.d(TAG, "onMissedCall：$number")
        sendCallMsg(context, 3, number)
    }

    private fun isCallTypeEnabled(callType: Int): Boolean {
        return when (callType) {
            1 -> SettingUtils.enableCallType1
            2 -> SettingUtils.enableCallType2
            3 -> SettingUtils.enableCallType3
            4 -> SettingUtils.enableCallType4
            5 -> SettingUtils.enableCallType5
            6 -> SettingUtils.enableCallType6
            else -> false
        }
    }

    //转发通话提醒
    private fun sendNotice(context: Context, callType: Int, phoneNumber: String?) {
        if (TextUtils.isEmpty(phoneNumber)) return

        //判断是否开启该类型转发
        if (!isCallTypeEnabled(callType)) {
            Log.w(TAG, "未开启该类型转发，type=$callType")
            return
        }

        val appContext = context.applicationContext
        val pendingResult = BroadcastPendingResultGuard.from(this)
        SendDispatcher.dispatchReceiverTask(
            context = appContext,
            reason = "call-notice:$callType",
            pendingResult = pendingResult
        ) {
            buildAndDispatchNotice(appContext, callType, phoneNumber)
        }
    }

    private suspend fun buildAndDispatchNotice(appContext: Context, callType: Int, phoneNumber: String?) {
        if (TextUtils.isEmpty(phoneNumber)) return

        //判断是否开启该类型转发（覆盖 1~6 全部类型，避免通话记录降级绕过 1/2/3 开关）
        if (!isCallTypeEnabled(callType)) {
            Log.w(TAG, "未开启该类型转发，type=$callType")
            return
        }

        val contacts = PhoneUtils.getContactByNumber(phoneNumber)
        val contactName = if (contacts.isNotEmpty()) contacts[0].name else getString(R.string.unknown_number)

        val msg = StringBuilder()
        msg.append(getString(R.string.contact)).append(contactName).append("\n")
        msg.append(getString(R.string.mandatory_type))
        msg.append(CALL_TYPE_MAP[callType.toString()] ?: getString(R.string.unknown_call))

        val msgInfo = MsgInfo("call", phoneNumber.toString(), msg.toString(), Date(), "", -1, 0, callType)
        SendDispatcher.executeMessageWithFallback(appContext, msgInfo)
    }

    //转发通话记录
    private fun sendCallMsg(context: Context, callType: Int, phoneNumber: String?) {
        //提前判断 1/2/3 类型开关，关闭时避免无谓占用 WakeLock / goAsync / 1s 延迟
        if (!isCallTypeEnabled(callType)) {
            Log.w(TAG, "未开启该类型转发，type=$callType")
            return
        }

        val appContext = context.applicationContext
        val pendingResult = BroadcastPendingResultGuard.from(this)
        SendDispatcher.dispatchReceiverTask(
            context = appContext,
            reason = "call-msg:$callType",
            pendingResult = pendingResult
        ) {
            //必须延迟获取来电记录，否则可能获取到上一次通话的（使用协程 delay 避免阻塞主广播线程）
            delay(1000L)

            //获取后一条通话记录
            Log.d(TAG, "callType = $callType")
            val callInfo: CallInfo? = PhoneUtils.getLastCallInfo(callType, phoneNumber)
            Log.d(TAG, "callInfo found = ${callInfo != null}")
            if (callInfo?.number == null) {
                Log.w(TAG, "查不到通话记录直接发通知")
                buildAndDispatchNotice(appContext, callType, phoneNumber)
                return@dispatchReceiverTask
            }

            //判断是否开启该类型转发
            if (!isCallTypeEnabled(callInfo.type)) {
                Log.w(TAG, "未开启该类型转发，type=" + callInfo.type)
                return@dispatchReceiverTask
            }

            //卡槽id：-1=获取失败、0=卡槽1、1=卡槽2
            val simSlot = callInfo.simId
            //获取卡槽信息
            val simInfo = when (simSlot) {
                0 -> "SIM1_" + SettingUtils.extraSim1
                1 -> "SIM2_" + SettingUtils.extraSim2
                else -> ""
            }

            //获取联系人姓名
            if (TextUtils.isEmpty(callInfo.name)) {
                val contacts = PhoneUtils.getContactByNumber(phoneNumber)
                callInfo.name = if (contacts.isNotEmpty()) contacts[0].name else getString(R.string.unknown_number)
            }

            val msgInfo = MsgInfo("call", callInfo.number, PhoneUtils.getCallMsg(callInfo), Date(), simInfo, simSlot, callInfo.subId, callType)
            SendDispatcher.executeMessageWithFallback(appContext, msgInfo)
        }
    }

}