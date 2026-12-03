package cn.ppps.forwarder.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.IBinder
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationCompat
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import cn.ppps.forwarder.App
import cn.ppps.forwarder.R
import cn.ppps.forwarder.activity.MainActivity
import cn.ppps.forwarder.utils.ACTION_START
import cn.ppps.forwarder.utils.ACTION_STOP
import cn.ppps.forwarder.utils.ACTION_UPDATE_NOTIFICATION
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.FRONT_CHANNEL_ID
import cn.ppps.forwarder.utils.FRONT_CHANNEL_NAME
import cn.ppps.forwarder.utils.FRONT_NOTIFY_ID
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.root.RootKeepAliveManager
import cn.ppps.forwarder.workers.LoadAppListWorker
import com.xuexiang.xutil.XUtil

@SuppressLint("SimpleDateFormat")
@Suppress("PrivatePropertyName", "DEPRECATION")
class ForegroundService : Service() {

    private val TAG: String = ForegroundService::class.java.simpleName
    private var notificationManager: NotificationManager? = null

    companion object {
        @Volatile
        var isRunning = false
    }

    override fun onCreate() {
        super.onCreate()
        //创建通知渠道
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START, null -> {
                startForegroundService()
            }

            ACTION_STOP -> {
                // 若通过 startForegroundService 发送 ACTION_STOP，先短暂 promote 再停止，避免 5s ANR/崩溃
                if (!isRunning) {
                    try {
                        startForeground(FRONT_NOTIFY_ID, createNotification(foregroundNotificationContent()))
                    } catch (e: Exception) {
                        Log.w(TAG, "Pre-stop startForeground skipped: ${e.message}")
                    }
                }
                stopForegroundService()
            }

            ACTION_UPDATE_NOTIFICATION -> {
                val content = foregroundNotificationContent()
                if (!isRunning) {
                    // 兜底：若调用方通过 startForegroundService 发送更新意图而服务尚未启动，必须先调用 startForeground
                    try {
                        val notification = createNotification(content)
                        startForeground(FRONT_NOTIFY_ID, notification)
                        isRunning = true
                    } catch (e: Exception) {
                        handleException(e, "updateNotification.startForeground", resetRunning = true)
                    }
                } else {
                    updateNotification(content)
                }
            }

            else -> {
                if (!isRunning) {
                    startForegroundService()
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        // 注意：此处不要停止 Root 守护进程，以便服务被系统回收后自动拉起
        stopForegroundService()
        super.onDestroy()
    }

    override fun onBind(intent: Intent): IBinder? {
        return null
    }

    private fun startForegroundService() {
        val wasRunning = isRunning
        try {
            val notification = createNotification(foregroundNotificationContent())
            startForeground(FRONT_NOTIFY_ID, notification)
            isRunning = true
        } catch (e: Exception) {
            handleException(e, "startForegroundService.startForeground", resetRunning = !wasRunning)
            return
        }

        if (wasRunning) return

        try {
            // 安全请求重绑通知监听服务（不使用 DISABLED/ENABLED 切换，避免杀进程间隙永久禁用组件）
            if (SettingUtils.enableAppNotify &&
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                CommonUtils.isNotificationListenerServiceEnabled(this)
            ) {
                NotificationListenerService.requestRebind(
                    ComponentName(this, NotificationService::class.java)
                )
            }

            //异步获取所有已安装 App 信息
            if (SettingUtils.enableLoadAppList) {
                val request = OneTimeWorkRequestBuilder<LoadAppListWorker>().build()
                WorkManager.getInstance(XUtil.getContext()).enqueue(request)
            }

            //Root 后台保活（防抖执行，服务重启后重钉 oom_score_adj 并确保守护进程存活）
            RootKeepAliveManager.applyAsyncIfEnabled(
                applicationContext,
                SettingUtils.buildRootKeepAliveConfig(),
                scope = (applicationContext as? App)?.applicationScope
            )
        } catch (e: Exception) {
            // startForeground 已成功，辅助初始化失败不应将 isRunning 错置为 false
            handleException(e, "startForegroundService", resetRunning = false)
        }
    }

    private fun stopForegroundService() {
        try {
            stopForeground(true)
            stopSelf()
        } catch (e: Exception) {
            handleException(e, "stopForegroundService", resetRunning = true)
        } finally {
            isRunning = false
        }
    }

    private fun createNotificationChannel() {
        notificationManager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val importance = NotificationManager.IMPORTANCE_HIGH
            val notificationChannel = NotificationChannel(FRONT_CHANNEL_ID, FRONT_CHANNEL_NAME, importance)
            notificationChannel.description = getString(R.string.notification_content)
            notificationChannel.enableLights(true)
            notificationChannel.lightColor = Color.GREEN
            notificationChannel.vibrationPattern = longArrayOf(0, 1000, 500, 1000)
            notificationChannel.enableVibration(true)
            notificationManager?.createNotificationChannel(notificationChannel)
        }
    }

    private fun foregroundNotificationContent(): String = SettingUtils.notifyContent

    private fun createNotification(content: String, largeIconResId: Int? = null): Notification {
        val notificationIntent = Intent(this, MainActivity::class.java)
        val flags = if (Build.VERSION.SDK_INT >= 30) PendingIntent.FLAG_IMMUTABLE else PendingIntent.FLAG_UPDATE_CURRENT
        val pendingIntent = PendingIntent.getActivity(this, 0, notificationIntent, flags)

        val builder = NotificationCompat.Builder(this, FRONT_CHANNEL_ID)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_forwarder)
            .setContentIntent(pendingIntent)
            .setWhen(System.currentTimeMillis())

        val iconResId = largeIconResId ?: R.mipmap.ic_launcher
        builder.setLargeIcon(BitmapFactory.decodeResource(resources, iconResId))

        return builder.build()
    }

    private fun updateNotification(updatedContent: String, largeIconResId: Int? = null) {
        try {
            val notification = createNotification(updatedContent, largeIconResId)
            // 使用 startForeground 刷新通知，兼容 startForegroundService() 调用路径并保持前台状态同步
            startForeground(FRONT_NOTIFY_ID, notification)
        } catch (e: Exception) {
            handleException(e, "updateNotification", resetRunning = false)
        }
    }

    private fun handleException(e: Exception, methodName: String, resetRunning: Boolean = false) {
        e.printStackTrace()
        Log.e(TAG, "$methodName: $e")
        if (resetRunning) {
            isRunning = false
        }
    }

}
