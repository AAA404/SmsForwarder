package cn.ppps.forwarder.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.utils.DispatchOutcome
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendDispatcher
import cn.ppps.forwarder.utils.Worker
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class SendLogicWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return SendDispatcher.createExpeditedForegroundInfo(applicationContext)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val msgInfoJson = inputData.getString(Worker.SEND_MSG_INFO)
            val msgInfo = Gson().fromJson(msgInfoJson, MsgInfo::class.java) ?: return@withContext Result.failure()
            val ruleJson = inputData.getString(Worker.RULE)
            val senderIndex = inputData.getInt(Worker.SENDER_INDEX, 0)
            val msgId = inputData.getLong(Worker.MSG_ID, 0L)
            Log.d("SendLogicWorker", "msgInfoJson: $msgInfoJson, ruleJson: $ruleJson, senderIndex: $senderIndex, msgId: $msgId")

            val rule = Gson().fromJson(ruleJson, Rule::class.java) ?: return@withContext Result.failure()
            when (SendDispatcher.processSenderStepDirect(applicationContext, msgInfo, rule, senderIndex, msgId)) {
                is DispatchOutcome.Dispatched -> Result.success()
                is DispatchOutcome.Skipped -> Result.failure()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e("SendLogicWorker", "SendLogicWorker error: ${e.message}")
            Result.failure()
        }
    }

}