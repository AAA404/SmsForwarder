package cn.ppps.forwarder.entity

import android.annotation.SuppressLint
import cn.ppps.forwarder.App
import cn.ppps.forwarder.App.Companion.CALL_TYPE_MAP
import cn.ppps.forwarder.R
import cn.ppps.forwarder.utils.AppUtils
import cn.ppps.forwarder.utils.BatteryUtils
import cn.ppps.forwarder.utils.CommonUtils
import cn.ppps.forwarder.utils.Log
import cn.ppps.forwarder.utils.PhoneUtils
import cn.ppps.forwarder.utils.SettingUtils
import cn.ppps.forwarder.utils.TemplatePresets
import cn.ppps.forwarder.utils.TemplateTags
import com.google.gson.Gson
import com.xuexiang.xutil.net.NetworkUtils
import com.xuexiang.xutil.resource.ResUtils.getString
import java.io.Serializable
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class BatterySnapshotValues(
    val pct: String = "",
    val status: String = "",
    val plugged: String = "",
    val info: String = "",
    val infoSimple: String = ""
)

/**
 * Lazy environment adapter decoupling [MsgInfo] template rendering from Android / SharedPreferences
 * singletons so [TemplatePresets.renderPreview] and pure-JVM unit tests run the exact production
 * template engine without mocks or Android framework calls.
 */
data class TemplateRenderContext(
    val globalTemplateEnabled: () -> Boolean = { SettingUtils.enableSmsTemplate },
    val globalBodyTemplate: () -> String = { SettingUtils.smsTemplate },
    val globalTitleTemplate: () -> String = { SettingUtils.titleTemplate },
    val deviceName: () -> String = { SettingUtils.extraDeviceMark.trim() },
    val appVersion: () -> String = { AppUtils.getAppVersionName() },
    val callTypeLabel: (Int) -> String = { callType ->
        CALL_TYPE_MAP[callType.toString()] ?: safeResString(R.string.unknown_call, "未知通话")
    },
    val contactName: (String) -> String = { phone ->
        val contacts = PhoneUtils.getContactByNumber(phone)
        if (contacts.isNotEmpty()) contacts[0].name else safeResString(R.string.unknown_number, "未知号码")
    },
    val unknownContactSentinel: () -> String = { safeResString(R.string.unknown_number, "未知号码") },
    val phoneArea: (String) -> String = { phone -> PhoneUtils.getPhoneArea(phone) },
    val appName: (String) -> String = { pkg -> resolveInstalledAppName(pkg) },
    val netType: () -> String = { resolveNetworkType() },
    val batterySnapshot: () -> BatterySnapshotValues = { resolveBatterySnapshot() },
    val ipAddresses: () -> List<String> = { resolveNonLocalIpAddresses() },
    val typeLabel: (String) -> String = { msgType -> TemplatePresets.defaultTypeLabel(msgType) },
    val verifyCodePrefixLabel: () -> String = { TemplatePresets.defaultVerifyCodePrefixLabel() },
    val nowProvider: () -> Date = { Date() }
) {
    companion object {
        private fun safeResString(resId: Int, fallback: String): String =
            runCatching { getString(resId) }.getOrNull().takeUnless { it.isNullOrEmpty() } ?: fallback

        private fun resolveInstalledAppName(packageName: String): String {
            var name = ""
            if (SettingUtils.enableLoadUserAppList && App.UserAppList.isNotEmpty()) {
                for (appInfo in App.UserAppList) {
                    if (appInfo.packageName == packageName) {
                        name = appInfo.name
                        break
                    }
                }
            }
            if (name.isEmpty() && SettingUtils.enableLoadSystemAppList && App.SystemAppList.isNotEmpty()) {
                for (appInfo in App.SystemAppList) {
                    if (appInfo.packageName == packageName) {
                        name = appInfo.name
                        break
                    }
                }
            }
            return name
        }

        private fun resolveNetworkType(): String {
            val state = NetworkUtils.getNetStateType()
            return state.name.removePrefix("NET_")
        }

        private fun resolveBatterySnapshot(): BatterySnapshotValues {
            val battery = BatteryUtils.getBatterySnapshot()
            val pluggedStr = BatteryUtils.getPlugged(battery.plugged)
            val unknownPlugged = safeResString(R.string.battery_unknown, "未知")
            val pctStr = "%.0f%%".format(battery.pct)
            val batteryInfoSimple = pctStr + if (pluggedStr == unknownPlugged) "" else " - $pluggedStr"
            return BatterySnapshotValues(
                pct = pctStr,
                status = BatteryUtils.getStatus(battery.status),
                plugged = pluggedStr,
                info = battery.info,
                infoSimple = batteryInfoSimple
            )
        }

        private fun resolveNonLocalIpAddresses(): List<String> {
            return CommonUtils.getIPAddresses()
                .map { CommonUtils.removeInterfaceFromIP(it) }
                .filter { ip ->
                    ip.isNotEmpty()
                        && ip != "127.0.0.1"
                        && ip != "::1"
                        && !ip.startsWith("fe80:", ignoreCase = true)
                        && !ip.startsWith("fec0:", ignoreCase = true)
                }
        }
    }
}

@Suppress("unused")
data class MsgInfo(
    var type: String = "sms",
    var from: String,
    var content: String,
    var date: Date,
    var simInfo: String,
    var simSlot: Int = -1, //卡槽id：-1=获取失败、0=卡槽1、1=卡槽2
    var subId: Int = 0, //卡槽主键
    var callType: Int = 0, //通话类型：1.来电挂机 2.去电挂机 3.未接来电 4.来电提醒 5.来电接通 6.去电拨出
    var uid: Int = 0, //APP通知的UID
) : Serializable {

    val titleForSend: String
        get() = getTitleForSend()

    val smsVoForSend: String
        get() = getContentForSend()

    fun getTitleForSend(
        titleTemplate: String = "",
        regexReplace: String = "",
        ruleTitle: String = "",
        useGlobalFallback: Boolean = true
    ): String = renderTitle(
        titleTemplate = titleTemplate,
        regexReplace = regexReplace,
        ruleTitle = ruleTitle,
        useGlobalFallback = useGlobalFallback,
        renderContext = DEFAULT_RENDER_CONTEXT
    )

    fun renderTitle(
        titleTemplate: String = "",
        regexReplace: String = "",
        ruleTitle: String = "",
        useGlobalFallback: Boolean = true,
        renderContext: TemplateRenderContext = DEFAULT_RENDER_CONTEXT
    ): String {
        var template = titleTemplate.replace("null", "").trim()
        if (template.isEmpty() && useGlobalFallback && renderContext.globalTemplateEnabled()) {
            val globalTitle = renderContext.globalTitleTemplate().replace("null", "").trim()
            if (globalTitle.isNotEmpty()) {
                template = globalTitle
            }
        }
        if (template.isEmpty()) template = TemplateTags.TAG_FROM
        return replaceTemplate(template, regexReplace, "", ruleTitle, renderContext)
    }

    fun getContentForSend(
        ruleSmsTemplate: String = "",
        regexReplace: String = "",
        ruleTitle: String = ""
    ): String = renderContent(
        ruleSmsTemplate = ruleSmsTemplate,
        regexReplace = regexReplace,
        ruleTitle = ruleTitle,
        renderContext = DEFAULT_RENDER_CONTEXT
    )

    fun renderContent(
        ruleSmsTemplate: String = "",
        regexReplace: String = "",
        ruleTitle: String = "",
        renderContext: TemplateRenderContext = DEFAULT_RENDER_CONTEXT
    ): String {
        var customSmsTemplate: String = TemplateTags.TAG_FROM + "\n" +
            TemplateTags.TAG_SMS + "\n" +
            TemplateTags.TAG_CARD_SLOT + "\n" +
            when (type) {
                "sms", "call" -> "SubId：${TemplateTags.TAG_CARD_SUBID}\n"
                "app" -> "UID：${TemplateTags.TAG_UID}\n"
                else -> ""
            } +
            TemplateTags.TAG_RECEIVE_TIME + "\n" +
            TemplateTags.TAG_DEVICE_NAME

        //优先取转发规则的自定义模板，留空则取全局设置
        if (ruleSmsTemplate.isNotEmpty()) {
            customSmsTemplate = ruleSmsTemplate.replace("null", "")
        } else {
            val switchSmsTemplate = renderContext.globalTemplateEnabled()
            val globalBody = renderContext.globalBodyTemplate().trim()
            if (switchSmsTemplate && globalBody.isNotEmpty()) {
                customSmsTemplate = globalBody.replace("null", "")
            }
        }

        return replaceTemplate(customSmsTemplate, regexReplace, "", ruleTitle, renderContext)
    }

    fun getContentFromJson(
        jsonTemplate: String,
        ruleTitle: String = "",
        renderContext: TemplateRenderContext = DEFAULT_RENDER_CONTEXT
    ): String {
        var template = jsonTemplate.replace("null", "")
        if (template.isEmpty()) template = TemplateTags.TAG_FROM
        return replaceTemplate(template, "", "Gson", ruleTitle, renderContext)
    }

    @SuppressLint("SimpleDateFormat")
    fun replaceTemplate(
        template: String,
        regexReplace: String = "",
        encoderName: String = "",
        ruleTitle: String = "",
        renderContext: TemplateRenderContext = DEFAULT_RENDER_CONTEXT
    ): String {
        val receiveTimeFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val shortTimeFormatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        val shortTime = shortTimeFormatter.format(date)

        var rendered = template
            .replaceSmartTags(shortTime, encoderName, renderContext)
            .replaceTag(TemplateTags.TAG_FROM, from, encoderName)
            .replaceTag(TemplateTags.TAG_PACKAGE_NAME, from, encoderName)
            .replaceTag(TemplateTags.TAG_SMS, content, encoderName)
            .replaceTag(TemplateTags.TAG_MSG, content, encoderName)
            .replaceTag(TemplateTags.TAG_CARD_SLOT, simInfo, encoderName)
            .replaceTag(TemplateTags.TAG_CARD_SUBID, subId.toString(), encoderName)
            .replaceTag(TemplateTags.TAG_TITLE, simInfo, encoderName)
            .replaceTag(TemplateTags.TAG_UID, uid.toString(), encoderName)
            .replaceTag(TemplateTags.TAG_RULE_TITLE, ruleTitle.replace("null", ""), encoderName)
            .replaceTag(TemplateTags.TAG_RECEIVE_TIME, receiveTimeFormatter.format(date), encoderName)
            .replaceTag(TemplateTags.TAG_CURRENT_TIME, receiveTimeFormatter.format(renderContext.nowProvider()), encoderName)
            .replaceLazyTag(TemplateTags.TAG_DEVICE_NAME, "{{DEVICE_NAME", encoderName) { renderContext.deviceName().trim() }
            .replaceLazyTag(TemplateTags.TAG_APP_VERSION, "{{APP_VERSION", encoderName) { renderContext.appVersion() }
            .replaceLazyTag(TemplateTags.TAG_CALL_TYPE, "{{CALL_TYPE", encoderName) { renderContext.callTypeLabel(callType) }
            .replaceIpTags(encoderName, renderContext)
            .replaceBatteryTags(encoderName, renderContext)
            .replaceLazyTag(TemplateTags.TAG_NET_TYPE, "{{NET_TYPE", encoderName) { renderContext.netType() }
            .replaceAppNameTag(from, encoderName, renderContext)
            .replaceLocationTag(encoderName)
            .replaceContactNameTag(encoderName, renderContext)
            .replacePhoneAreaTag(encoderName, renderContext)
            .regexReplace(regexReplace)

        if (encoderName.isEmpty()) {
            rendered = cleanDanglingSeparators(rendered)
        }
        return rendered.trim()
    }

    // 6 additive smart tags: {{SENDER_DISPLAY}}, {{VERIFY_CODE}}, {{VERIFY_CODE_PREFIX}},
    // {{SHORT_TIME}}, {{SOURCE_META}}, {{TYPE_LABEL}}
    private fun String.replaceSmartTags(
        shortTime: String,
        encoderName: String,
        renderContext: TemplateRenderContext
    ): String {
        if (this.isEmpty()) return this
        var result = this

        if (result.contains("{{SENDER_DISPLAY", ignoreCase = true)) {
            result = result.replaceTag(
                TemplateTags.TAG_SENDER_DISPLAY,
                computeSenderDisplay(renderContext),
                encoderName
            )
        }

        if (result.contains("{{VERIFY_CODE", ignoreCase = true)) {
            val verifyCode = TemplatePresets.extractVerifyCode(content)
            val prefix = if (verifyCode.isNotEmpty()) {
                "${renderContext.verifyCodePrefixLabel()} $verifyCode · "
            } else {
                ""
            }
            if (result.contains("{{VERIFY_CODE_PREFIX", ignoreCase = true)) {
                result = result.replaceTag(TemplateTags.TAG_VERIFY_CODE_PREFIX, prefix, encoderName)
            }
            if (result.contains("{{VERIFY_CODE", ignoreCase = true)) {
                result = result.replaceTag(TemplateTags.TAG_VERIFY_CODE, verifyCode, encoderName)
            }
        }

        if (result.contains("{{SHORT_TIME", ignoreCase = true)) {
            result = result.replaceTag(TemplateTags.TAG_SHORT_TIME, shortTime, encoderName)
        }

        if (result.contains("{{SOURCE_META", ignoreCase = true)) {
            result = result.replaceTag(
                TemplateTags.TAG_SOURCE_META,
                computeSourceMeta(shortTime, renderContext),
                encoderName
            )
        }

        if (result.contains("{{TYPE_LABEL", ignoreCase = true)) {
            result = result.replaceTag(
                TemplateTags.TAG_TYPE_LABEL,
                renderContext.typeLabel(type),
                encoderName
            )
        }

        return result
    }

    private fun computeSenderDisplay(renderContext: TemplateRenderContext): String {
        return when (type.lowercase(Locale.ROOT)) {
            "sms" -> resolveContactOrFrom(renderContext)
            "call" -> {
                val contactOrFrom = resolveContactOrFrom(renderContext)
                val callLabel = if (callType > 0) renderContext.callTypeLabel(callType).trim() else ""
                listOf(callLabel, contactOrFrom)
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .joinToString(" · ")
                    .ifEmpty { from }
            }

            "app" -> {
                val resolvedAppName = renderContext.appName(from).trim()
                val notifTitle = simInfo.trim()
                listOf(resolvedAppName, notifTitle)
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .joinToString(" · ")
                    .ifEmpty { from }
            }

            else -> from
        }
    }

    private fun resolveContactOrFrom(renderContext: TemplateRenderContext): String {
        val rawContact = runCatching { renderContext.contactName(from).trim() }.getOrDefault("")
        val unknownSentinel = runCatching { renderContext.unknownContactSentinel().trim() }.getOrDefault("")
        val isUnknown = rawContact.isEmpty()
            || (unknownSentinel.isNotEmpty() && rawContact.equals(unknownSentinel, ignoreCase = true))
            || rawContact == "未知号码"
            || rawContact == "未知號碼"
            || rawContact.equals("Unknown number", ignoreCase = true)
            || rawContact.equals("Unknown", ignoreCase = true)
        return if (isUnknown) from else rawContact
    }

    private fun computeSourceMeta(shortTime: String, renderContext: TemplateRenderContext): String {
        val device = runCatching { renderContext.deviceName().trim() }.getOrDefault("")
        return when (type.lowercase(Locale.ROOT)) {
            "sms", "call" -> listOf(simInfo.trim(), device, shortTime)
                .filter { it.isNotEmpty() }
                .joinToString(" · ")

            "app" -> listOf(device, shortTime)
                .filter { it.isNotEmpty() }
                .joinToString(" · ")

            else -> listOf(simInfo.trim(), device, shortTime)
                .filter { it.isNotEmpty() }
                .joinToString(" · ")
        }
    }

    private inline fun String.replaceLazyTag(
        tag: String,
        prefixCheck: String,
        encoderName: String,
        valueProvider: () -> String
    ): String {
        if (this.isEmpty() || !this.contains(prefixCheck, ignoreCase = true)) return this
        return this.replaceTag(tag, valueProvider(), encoderName)
    }

    //正则替换内容
    private fun String.regexReplace(regexReplace: String): String {
        return if (regexReplace.isEmpty()) this else try {
            var newContent = this
            val lineArray = regexReplace.split("\\n".toRegex()).toTypedArray()
            for (line in lineArray) {
                val lineSplit = line.split("===".toRegex()).toTypedArray()
                if (lineSplit.isNotEmpty()) {
                    val regex = lineSplit[0]
                    val replacement =
                        if (lineSplit.size >= 2)
                            lineSplit[1].replace("\\\\n".toRegex(), "\n") else ""
                    newContent = newContent.replace(regex.toRegex(), replacement)
                }
            }
            newContent
        } catch (e: Exception) {
            Log.e("RegexReplace", "Failed to get the receiving phone number:" + e.message)
            this
        }
    }

    //替换标签（支持正则替换）
    private fun String.replaceTag(tag: String, info: String, encoderName: String = "", ignoreCase: Boolean = true): String {
        var result = when (encoderName) {
            "Gson" -> this.replace(tag, toJsonStr(info), ignoreCase)
            "URLEncoder" -> this.replace(tag, URLEncoder.encode(info, "UTF-8"), ignoreCase)
            else -> this.replace(tag, info, ignoreCase)
        }

        val tagName = tag.removePrefix("{{").removeSuffix("}}")
        //使用 (.+?) 而非 ([^=]+)：正则部分可能包含 "=" 字符（如 (?=...) 正向先行断言），([^=]+) 会提前截断导致标签解析失败
        val tagRegex = "\\{\\{${tagName}###(.+?)===(.*?)\\}\\}".toRegex()
        tagRegex.findAll(result).toList().forEach {
            try {
                Log.d("MsgInfo", "tagRegex: ${it.value}, ${it.groupValues}")
                val regex = it.groupValues[1]
                val replacement = it.groupValues[2]
                val temp = info.replace(regex.toRegex(), replacement)
                Log.d("MsgInfo", "tagRegex: regex=$regex, replacement=$replacement, temp=$temp")
                result = when (encoderName) {
                    "Gson" -> result.replace(it.value, toJsonStr(temp), ignoreCase)
                    "URLEncoder" -> result.replace(it.value, URLEncoder.encode(temp, "UTF-8"), ignoreCase)
                    else -> result.replace(it.value, temp, ignoreCase)
                }
            } catch (e: Exception) {
                Log.e("MsgInfo", "Failed to replace tagRegex: ${e.message}")
            }
        }

        return result
    }

    //替换{{CONTACT_NAME}}标签
    private fun String.replaceContactNameTag(
        encoderName: String = "",
        renderContext: TemplateRenderContext
    ): String {
        if (this.isEmpty() || !this.contains("{{CONTACT_NAME", ignoreCase = true)) return this
        val contactName = renderContext.contactName(from)
        return this.replaceTag(TemplateTags.TAG_CONTACT_NAME, contactName, encoderName)
    }

    //替换{{PHONE_AREA}}标签
    private fun String.replacePhoneAreaTag(
        encoderName: String = "",
        renderContext: TemplateRenderContext
    ): String {
        if (this.isEmpty() || !this.contains("{{PHONE_AREA", ignoreCase = true)) return this
        val phoneArea = renderContext.phoneArea(from)
        return this.replaceTag(TemplateTags.TAG_PHONE_AREA, phoneArea, encoderName)
    }

    //替换{{APP_NAME}}标签
    private fun String.replaceAppNameTag(
        packageName: String,
        encoderName: String = "",
        renderContext: TemplateRenderContext
    ): String {
        if (this.isEmpty() || !this.contains("{{APP_NAME", ignoreCase = true)) return this
        val appName = renderContext.appName(packageName)
        return this.replaceTag(TemplateTags.TAG_APP_NAME, appName, encoderName)
    }

    //按需替换{{BATTERY_*}}标签（直接读取系统粘性广播，无需后台BatteryReceiver）
    private fun String.replaceBatteryTags(
        encoderName: String = "",
        renderContext: TemplateRenderContext
    ): String {
        if (this.isEmpty() || !this.contains("{{BATTERY", ignoreCase = true)) return this

        val battery = renderContext.batterySnapshot()
        return this.replaceTag(TemplateTags.TAG_BATTERY_PCT, battery.pct, encoderName)
            .replaceTag(TemplateTags.TAG_BATTERY_STATUS, battery.status, encoderName)
            .replaceTag(TemplateTags.TAG_BATTERY_PLUGGED, battery.plugged, encoderName)
            .replaceTag(TemplateTags.TAG_BATTERY_INFO, battery.info, encoderName)
            .replaceTag(TemplateTags.TAG_BATTERY_INFO_SIMPLE, battery.infoSimple, encoderName)
    }

    //按需替换{{IPV4}}/{{IPV6}}/{{IP_LIST}}标签（读取本机网卡非回环地址，无需后台NetworkChangeReceiver）
    private fun String.replaceIpTags(
        encoderName: String = "",
        renderContext: TemplateRenderContext
    ): String {
        if (this.isEmpty() || !this.contains("{{IP", ignoreCase = true)) return this

        val nonLocalIps = renderContext.ipAddresses()
        val ipv4 = nonLocalIps.firstOrNull { !it.contains(":") } ?: ""
        val ipv6 = nonLocalIps.firstOrNull { it.contains(":") } ?: ""
        val ipList = nonLocalIps.joinToString("\n")
        return this.replaceTag(TemplateTags.TAG_IPV4, ipv4, encoderName)
            .replaceTag(TemplateTags.TAG_IPV6, ipv6, encoderName)
            .replaceTag(TemplateTags.TAG_IP_LIST, ipList, encoderName)
    }

    //定位功能已移除：兼容旧模板，将遗留的{{LOCATION*}}标签替换为空字符串
    private fun String.replaceLocationTag(encoderName: String = ""): String {
        if (this.isEmpty() || !this.contains("{{LOCATION", ignoreCase = true)) return this

        return this.replaceTag(TemplateTags.TAG_LOCATION, "", encoderName)
            .replaceTag(TemplateTags.TAG_LOCATION_LONGITUDE, "", encoderName)
            .replaceTag(TemplateTags.TAG_LOCATION_LATITUDE, "", encoderName)
            .replaceTag(TemplateTags.TAG_LOCATION_ADDRESS, "", encoderName)
    }

    //直接插入json字符串需要转义
    private fun toJsonStr(string: String?): String {
        if (string == null) return "null"

        val jsonStr: String = Gson().toJson(string)
        return if (jsonStr.length >= 2) jsonStr.substring(1, jsonStr.length - 1) else jsonStr
    }

    override fun toString(): String {
        return "MsgInfo{" +
            "mobile='" + from + '\'' +
            ", content='" + content + '\'' +
            ", date=" + date +
            ", simInfo=" + simInfo +
            '}'
    }

    companion object {
        private val DEFAULT_RENDER_CONTEXT = TemplateRenderContext()
        private val LEADING_EMPTY_BRACKETS_REGEX = Regex("^\\[\\]\\s+")
        private val LABEL_PREFIX_REGEX = Regex("^[^·：:\\n]{1,12}(?:：|:(?!\\d))\\s*")

        internal fun cleanDanglingSeparators(input: String): String {
            if (input.isEmpty()) return input
            val lines = input.split("\n")
            val cleaned = lines.map { rawLine ->
                var line = rawLine.replace(LEADING_EMPTY_BRACKETS_REGEX, "")
                if (line.contains('·')) {
                    val prefixMatch = LABEL_PREFIX_REGEX.find(line)
                    val prefix = prefixMatch?.value ?: ""
                    val body = if (prefix.isNotEmpty()) line.substring(prefix.length) else line
                    val parts = body.split("·")
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                    val deduped = mutableListOf<String>()
                    for (part in parts) {
                        if (deduped.isEmpty() || deduped.last() != part) {
                            deduped.add(part)
                        }
                    }
                    line = if (deduped.isEmpty()) {
                        prefix.trimEnd()
                    } else {
                        prefix + deduped.joinToString(" · ")
                    }
                }
                line.trimEnd()
            }
            return cleaned.joinToString("\n").trim()
        }
    }
}
