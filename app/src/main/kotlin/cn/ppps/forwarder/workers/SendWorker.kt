package cn.ppps.forwarder.workers

import android.annotation.SuppressLint
import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.utils.DispatchOutcome
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendDispatcher
import cn.ppps.forwarder.utils.Worker
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Suppress("PrivatePropertyName", "DEPRECATION")
class SendWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    private val TAG: String = SendWorker::class.java.simpleName

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return SendDispatcher.createExpeditedForegroundInfo(applicationContext)
    }

    @SuppressLint("SimpleDateFormat")
    override suspend fun doWork(): Result {
        return withContext(Dispatchers.IO) {
            try {
                val msgInfoJson = inputData.getString(Worker.SEND_MSG_INFO)
                if (msgInfoJson.isNullOrBlank()) {
                    return@withContext Result.failure(workDataOf("send" to "msgInfoJson is null"))
                }

                val msgInfo = Gson().fromJson(msgInfoJson, MsgInfo::class.java)
                    ?: return@withContext Result.failure(workDataOf("send" to "msgInfo is null"))

                when (SendDispatcher.processMessageDirect(applicationContext, msgInfo)) {
                    is DispatchOutcome.Dispatched -> Result.success()
                    is DispatchOutcome.Skipped -> Result.failure(workDataOf("send" to "failed"))
                }
            } catch (e: Exception) {
                e.printStackTrace()
                Log.e(TAG, "SendWorker error: ${e.message}")
                Result.failure(workDataOf("send" to e.message.toString()))
            }
        }
    }

}