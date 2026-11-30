package cn.ppps.forwarder.utils.interceptor

import cn.ppps.forwarder.entity.result.SendResponse
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SendDispatcher
import com.xuexiang.xutil.XUtil
import okhttp3.Interceptor
import okhttp3.Response

@Suppress("PrivatePropertyName")
class NoContentInterceptor(private val logId: Long) : Interceptor {

    private val TAG: String = NoContentInterceptor::class.java.simpleName

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalResponse = chain.proceed(chain.request())

        //HTTP Status 201-299 都算成功
        if (originalResponse.code() in 201..299) {
            val response = "HTTP Status " + originalResponse.code() + " " + originalResponse.message()
            Log.d(TAG, response)
            if (logId > 0L) {
                val sendResponse = SendResponse(logId, 2, response)
                SendDispatcher.dispatchLogUpdate(XUtil.getContext(), sendResponse, delayMillis = 200L)
            }
        }

        return originalResponse
    }
}

