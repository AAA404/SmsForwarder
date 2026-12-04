package cn.ppps.forwarder.utils

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.service.notification.NotificationListenerService
import android.text.TextUtils
import android.util.TypedValue
import android.widget.EditText
import android.widget.GridLayout
import android.widget.TextView
import androidx.annotation.ColorInt
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import cn.ppps.forwarder.App
import cn.ppps.forwarder.App.Companion.APP_TAG_MAP
import cn.ppps.forwarder.App.Companion.BATTERY_TAG_MAP
import cn.ppps.forwarder.App.Companion.CALL_TAG_MAP
import cn.ppps.forwarder.App.Companion.COMMON_TAG_MAP
import cn.ppps.forwarder.App.Companion.NETWORK_TAG_MAP
import cn.ppps.forwarder.App.Companion.SMS_TAG_MAP
import cn.ppps.forwarder.R
import cn.ppps.forwarder.service.NotificationService
import com.xuexiang.xui.utils.ColorUtils
import com.xuexiang.xutil.XUtil
import com.xuexiang.xutil.resource.ResUtils.getString
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.NetworkInterface
import java.util.regex.Pattern

/**
 * 常用工具类
 */
@Suppress("RegExpRedundantEscape", "unused", "RegExpUnnecessaryNonCapturingGroup")
class CommonUtils private constructor() {
    companion object {

        /**
         * 使用系统浏览器打开外部链接
         *
         * @param url 外部链接
         */
        @JvmStatic
        fun goWeb(context: Context, url: String?) {
            if (url.isNullOrBlank()) return
            try {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                if (context !is Activity) {
                    intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            } catch (e: Exception) {
                Log.e("CommonUtils", "goWeb failed: ${e.message}")
            }
        }

        /**
         * 是否是深色的颜色
         *
         * @param color
         * @return
         */
        @JvmStatic
        fun isColorDark(@ColorInt color: Int): Boolean {
            return ColorUtils.isColorDark(color, 0.382)
        }

        //焦点位置插入文本
        fun insertOrReplaceText2Cursor(editText: EditText, str: String) {
            if (TextUtils.isEmpty(str)) return

            editText.requestFocus()

            val editable = editText.text ?: return
            val textLength = editable.length
            var cursor = editText.selectionStart
            if (cursor < 0 || cursor > textLength) {
                cursor = textLength
            }

            editable.insert(cursor, str)
            val newCursor = (cursor + str.length).coerceAtMost(editable.length)
            editText.setSelection(newCursor)
        }

        //检查自定义模板中的标签是否合法
        fun checkTemplateTag(template: String): String {
            val tagRegex = "\\{\\{[^#]+###([^=]+)===(.*?)\\}\\}".toRegex()
            tagRegex.findAll(template).forEach {
                try {
                    it.groupValues[1].toRegex()
                    //TODO:怎么测试反向引用是否正确？
                    /*val replacement = it.groupValues[2]
                    if (replacement.isNotEmpty()) {
                        "pppscn/SmsForwarder".replace(regex, replacement)
                    }*/
                } catch (e: Exception) {
                    return String.format(getString(R.string.invalid_tag), it.value, e.message)
                }
            }
            return ""
        }

        //是否合法的url
        fun checkUrl(url: String?, emptyResult: Boolean = false): Boolean {
            if (url.isNullOrEmpty()) return emptyResult

            val regex = Regex("^https?://\\S+\$")
            return regex.matches(url)
        }

        //是否合法的URL Scheme
        fun checkUrlScheme(url: String?, emptyResult: Boolean = false): Boolean {
            if (url.isNullOrEmpty()) return emptyResult

            val regex = Regex("^[a-zA-Z\\d]+://\\S+\$")
            return regex.matches(url)
        }

        //是否合法的IP地址
        fun checkIP(ip: String): String {
            if (TextUtils.isEmpty(ip)) return "Neither"

            if (ip.contains(".")) {
                val chunkIPv4 = "([\\d]|[1-9][\\d]|1[\\d][\\d]|2[0-4][\\d]|25[0-5])"
                val pattenIPv4 = Pattern.compile("^($chunkIPv4\\.){3}$chunkIPv4$")
                return if (pattenIPv4.matcher(ip).matches()) "IPv4" else "Neither"
            } else if (ip.contains(":")) {
                val chunkIPv6 = "([\\da-fA-F]{1,4})"
                val pattenIPv6 = Pattern.compile("^($chunkIPv6\\:){7}$chunkIPv6$")
                return if (pattenIPv6.matcher(ip).matches()) "IPv6" else "Neither"
            }
            return "Neither"
        }

        //是否合法的域名
        fun checkDomain(domain: String): Boolean {
            val pattenDomain = Pattern.compile("^(?=^.{3,255}$)(?:(?:(?:[a-zA-Z\\d]|[a-zA-Z\\d][a-zA-Z\\d\\-]*[a-zA-Z\\d])\\.){1,126}(?:[A-Za-z\\d]|[A-Za-z\\d][A-Za-z\\d\\-]*[A-Za-z\\d]))$")
            return pattenDomain.matcher(domain).matches()
        }

        //是否合法的端口号
        fun checkPort(port: String): Boolean {
            if (TextUtils.isEmpty(port)) return false
            val pattenPort = Pattern.compile("^((6[0-4]\\d{3}|65[0-4]\\d{2}|655[0-2]\\d|6553[0-5])|[0-5]?\\d{0,4})$")
            return pattenPort.matcher(port).matches()
        }

        fun checkEmail(email: String): Boolean {
            val emailRegex = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Z|a-z]{2,}\$")
            return emailRegex.matches(email)
        }

        //是否启用通知监听服务
        fun isNotificationListenerServiceEnabled(context: Context): Boolean {
            val packageNames = NotificationManagerCompat.getEnabledListenerPackages(context)
            return packageNames.contains(context.packageName)
        }

        //重绑通知监听服务（Android N+ 使用官方 requestRebind，避免 DISABLED->ENABLED 切换在杀进程间隙导致组件永久禁用）
        fun toggleNotificationListenerService(context: Context) {
            val appContext = context.applicationContext
            val componentName = ComponentName(appContext, NotificationService::class.java)
            val pm = appContext.packageManager
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                    if (pm.getComponentEnabledSetting(componentName) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED) {
                        pm.setComponentEnabledSetting(
                            componentName,
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                            PackageManager.DONT_KILL_APP
                        )
                    }
                    if (isNotificationListenerServiceEnabled(appContext)) {
                        NotificationListenerService.requestRebind(componentName)
                    }
                } else {
                    pm.setComponentEnabledSetting(
                        componentName,
                        PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                        PackageManager.DONT_KILL_APP
                    )
                    pm.setComponentEnabledSetting(
                        componentName,
                        PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        PackageManager.DONT_KILL_APP
                    )
                }
            } catch (e: Exception) {
                Log.w("CommonUtils", "toggleNotificationListenerService failed: ${e.message}")
            }
        }

        //获取本机IP地址
        fun getIPAddresses(): List<String> {
            val ipAddresses = mutableListOf<String>()

            try {
                val networkInterfaces = NetworkInterface.getNetworkInterfaces()

                while (networkInterfaces.hasMoreElements()) {
                    val networkInterface = networkInterfaces.nextElement()
                    val addresses = networkInterface.inetAddresses

                    while (addresses.hasMoreElements()) {
                        val address = addresses.nextElement()

                        if (address is Inet4Address || address is Inet6Address) {
                            address.hostAddress?.let { ipAddresses.add(it) }
                        }
                    }
                }
            } catch (e: Exception) {
                e.printStackTrace()
                Log.e("CommonUtils", "getIPAddresses: ${e.message}")
            }

            return ipAddresses
        }

        fun removeInterfaceFromIP(ipAddress: String): String {
            val index = ipAddress.indexOf("%")
            return if (index != -1) {
                ipAddress.substring(0, index)
            } else {
                ipAddress
            }
        }

        fun restartApplication() {
            val context = App.context
            val packageManager = context.packageManager
            val intent = packageManager.getLaunchIntentForPackage(context.packageName)
            val componentName = intent?.component
            val mainIntent = Intent.makeRestartActivityTask(componentName)
            context.startActivity(mainIntent)
            XUtil.exitApp()
        }

        // 动态创建标签按钮并设置点击事件(将标签插入指定输入框)
        fun createTagButtons(context: Context, gridLayout: GridLayout, editText: EditText, scene: String = "basic", excludeButtons: Array<String> = emptyArray()) {
            // 将排除的按钮转换成一个集合，方便查找
            val excludeSet = excludeButtons.toSet()

            // 清空GridLayout中的所有视图
            gridLayout.removeAllViews()

            // 根据场景动态拼接所有按钮数据
            val allButtons = when (scene) {
                "sms" -> SMS_TAG_MAP
                "call" -> CALL_TAG_MAP
                "app" -> APP_TAG_MAP
                else -> CALL_TAG_MAP + SMS_TAG_MAP + APP_TAG_MAP
            }.toMutableMap()

            if (scene == "all") {
                allButtons += BATTERY_TAG_MAP
                allButtons += NETWORK_TAG_MAP
            }
            allButtons += COMMON_TAG_MAP

            val btnTextColor = ContextCompat.getColor(context, R.color.md_on_primary_container)
            val density = context.resources.displayMetrics.density
            val padH = (8 * density).toInt()
            val padV = (5 * density).toInt()
            val marginPx = (3 * density).toInt()

            // 遍历所有按钮数据，过滤掉需要排除的按钮
            allButtons.forEach { (tag, lable) ->
                if (excludeSet.isNotEmpty() && excludeSet.contains(tag)) {
                    return@forEach
                }

                val button = TextView(context).apply {
                    text = lable
                    setOnClickListener {
                        insertOrReplaceText2Cursor(editText, tag)
                    }

                    // 设置紧凑样式（使用 dp 换算，避免高分屏偏小）
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    includeFontPadding = false
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(padH, padV, padH, padV)
                    gravity = android.view.Gravity.CENTER
                    background = ContextCompat.getDrawable(context, R.drawable.rounded_button)
                    setTextColor(btnTextColor)

                    // 布局参数
                    layoutParams = GridLayout.LayoutParams().apply {
                        height = GridLayout.LayoutParams.WRAP_CONTENT
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                            width = 0
                            columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f)
                        } else {
                            width = GridLayout.LayoutParams.WRAP_CONTENT
                        }
                        setMargins(marginPx, marginPx, marginPx, marginPx)
                    }
                }

                gridLayout.addView(button)
            }

        }

    }

    init {
        throw UnsupportedOperationException("u can't instantiate me...")
    }
}
