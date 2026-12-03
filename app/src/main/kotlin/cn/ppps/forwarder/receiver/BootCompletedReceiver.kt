package cn.ppps.forwarder.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cn.ppps.forwarder.App
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.root.RootKeepAliveManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@Suppress("PrivatePropertyName")
class BootCompletedReceiver : BroadcastReceiver() {

    private val TAG: String = BootCompletedReceiver::class.java.simpleName

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_LOCKED_BOOT_COMPLETED) return

        val appContext = context.applicationContext ?: context
        val rootConfig = SettingUtils.buildRootKeepAliveConfig()
        if (rootConfig.enabled) {
            val pendingResult = goAsync()
            val scope = (appContext as? App)?.applicationScope ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
            // 在应用级作用域中独立运行开机保活脚本，避免 goAsync 8s 窗口结束时强杀正在执行的 12s su 脚本
            val applyJob = scope.launch(Dispatchers.IO) {
                try {
                    RootKeepAliveManager.onBootCompleted(appContext, rootConfig)
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.e(TAG, "Root后台保活开机启动失败: ${t.message}")
                }
            }
            scope.launch(Dispatchers.IO) {
                try {
                    withTimeoutOrNull(8_000L) {
                        applyJob.join()
                    }
                } finally {
                    pendingResult.finish()
                }
            }
        }
    }
}
