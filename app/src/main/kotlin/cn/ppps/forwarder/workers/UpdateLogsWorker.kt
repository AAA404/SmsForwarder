package cn.ppps.forwarder.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkerParameters
import cn.ppps.forwarder.entity.result.SendResponse
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendDispatcher
import cn.ppps.forwarder.utils.Worker
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class UpdateLogsWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        return SendDispatcher.createExpeditedForegroundInfo(applicationContext)
    }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        try {
            val sendResponseJson = inputData.getString(Worker.UPDATE_LOGS)
            Log.d("UpdateLogsWorker", "UpdateLogsWorker sendResponseJson: $sendResponseJson")
            val sendResponse = Gson().fromJson(sendResponseJson, SendResponse::class.java)
                ?: return@withContext Result.failure()
            if (SendDispatcher.applyLogUpdateDirect(applicationContext, sendResponse)) {
                Result.success()
            } else {
                Result.failure()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e("UpdateLogsWorker", "UpdateLogsWorker error: ${e.message}")
            Result.failure()
        }
    }

}