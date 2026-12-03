package cn.ppps.forwarder.utils.interceptor

import cn.ppps.forwarder.utils.Log
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Response
import okhttp3.ResponseBody

@Suppress("PrivatePropertyName", "UNUSED_PARAMETER")
class NoContentInterceptor(private val logId: Long = 0L) : Interceptor {

    private val TAG: String = NoContentInterceptor::class.java.simpleName

    override fun intercept(chain: Interceptor.Chain): Response {
        val originalResponse = chain.proceed(chain.request())
        val code = originalResponse.code()

        // HTTP 204/205（或无响应体的 201..299）在拦截器内部规整为带状态说明文本的 HTTP 200，
        // 让 XHttp 正常走 onSuccess，避免异步延迟改写日志导致的 status/senderLogic 脑裂，同时不覆盖 201 等真实响应体。
        val shouldRewriteEmpty2xx = code == 204 || code == 205 || (
            code in 201..299 && (
                originalResponse.body() == null ||
                    runCatching { originalResponse.peekBody(1L).bytes().isEmpty() }.getOrDefault(false)
                )
            )

        if (shouldRewriteEmpty2xx) {
            val statusText = "HTTP Status $code ${originalResponse.message()}".trim()
            Log.d(TAG, statusText)
            runCatching { originalResponse.body()?.close() }
            return originalResponse.newBuilder()
                .code(200)
                .message("OK")
                .body(ResponseBody.create(MediaType.parse("text/plain; charset=utf-8"), statusText))
                .build()
        }

        return originalResponse
    }
}

