package cn.ppps.forwarder.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import cn.ppps.forwarder.App
import cn.ppps.forwarder.activity.SplashActivity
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
            scope.launch(Dispatchers.IO) {
                try {
                    withTimeoutOrNull(8_000L) {
                        RootKeepAliveManager.onBootCompleted(appContext, rootConfig)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.e(TAG, "Root后台保活开机启动失败: ${t.message}")
                } finally {
                    pendingResult.finish()
                }
            }
        }

        if (action == Intent.ACTION_BOOT_COMPLETED) {
            try {
                Log.d(TAG, "强制重启APP一次")
                val intent1 = Intent(context, SplashActivity::class.java)
                intent1.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                context.startActivity(intent1)
            } catch (e: Exception) {
                e.printStackTrace()
                Log.e(TAG, "强制重启APP失败:${e.message}")
            }
        }
    }
}
