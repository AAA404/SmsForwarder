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
        var template = titleTemplate.trim()
        if (template.isEmpty() && useGlobalFallback && renderContext.globalTemplateEnabled()) {
            val globalTitle = renderContext.globalTitleTemplate().trim()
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
            customSmsTemplate = ruleSmsTemplate
        } else {
            val switchSmsTemplate = renderContext.globalTemplateEnabled()
            val globalBody = renderContext.globalBodyTemplate().trim()
            if (switchSmsTemplate && globalBody.isNotEmpty()) {
                customSmsTemplate = globalBody
            }
        }

        return replaceTemplate(customSmsTemplate, regexReplace, "", ruleTitle, renderContext)
    }

    fun getContentFromJson(
        jsonTemplate: String,
        ruleTitle: String = "",
        renderContext: TemplateRenderContext = DEFAULT_RENDER_CONTEXT
    ): String {
        var template = jsonTemplate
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
        if (template.isEmpty()) return ""

        val receiveTimeFormatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
        val shortTimeFormatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        val shortTime = shortTimeFormatter.format(date)

        // 按需惰性求值缓存：同一个标签在模板中多次出现只计算一次，未出现则完全不触发外部依赖（如电池/网卡/归属地）
        var receiveTimeCache: String? = null
        var currentTimeCache: String? = null
        var deviceNameCache: String? = null
        var appVersionCache: String? = null
        var callTypeCache: String? = null
        var netTypeCache: String? = null
        var appNameCache: String? = null
        var contactNameCache: String? = null
        var phoneAreaCache: String? = null
        var batteryCache: BatterySnapshotValues? = null
        var ipsCache: List<String>? = null
        var verifyCodeCache: String? = null
        var senderDisplayCache: String? = null
        var sourceMetaCache: String? = null
        var typeLabelCache: String? = null

        fun getBattery(): BatterySnapshotValues =
            batteryCache ?: renderContext.batterySnapshot().also { batteryCache = it }

        fun getIps(): List<String> =
            ipsCache ?: renderContext.ipAddresses().also { ipsCache = it }

        fun getVerifyCode(): String =
            verifyCodeCache ?: TemplatePresets.extractVerifyCode(content).also { verifyCodeCache = it }

        // 保护非信任正文（{{MSG}}/{{SMS}}）不被模板分隔符清理器修改（如“史蒂夫·乔布斯”、“3·15”）
        val protectBodyFromCleaner = encoderName.isEmpty()
        val protectedBodies = mutableListOf<Pair<String, String>>()
        val sentinelPrefix = buildSafeSentinelPrefix(template, content)

        // 单遍正则扫描替换：已替换的外部内容（如短信正文、通知标题）永不被二次扫描，彻底根除模板注入
        var rendered = TEMPLATE_TOKEN_REGEX.replace(template) { match ->
            val rawTagName = match.groupValues[1]
            val normalizedTagName = rawTagName.uppercase(Locale.ROOT)
            val isBodyTag = normalizedTagName == "SMS" || normalizedTagName == "MSG"

            val rawValue: String = when (normalizedTagName) {
                "SENDER_DISPLAY" -> senderDisplayCache ?: computeSenderDisplay(renderContext).also { senderDisplayCache = it }
                "VERIFY_CODE" -> getVerifyCode()
                "VERIFY_CODE_PREFIX" -> {
                    val code = getVerifyCode()
                    if (code.isNotEmpty()) "${renderContext.verifyCodePrefixLabel()} $code · " else ""
                }
                "SHORT_TIME" -> shortTime
                "SOURCE_META" -> sourceMetaCache ?: computeSourceMeta(shortTime, renderContext).also { sourceMetaCache = it }
                "TYPE_LABEL" -> typeLabelCache ?: renderContext.typeLabel(type).also { typeLabelCache = it }
                "FROM", "PACKAGE_NAME" -> from
                "SMS", "MSG" -> content
                "CARD_SLOT", "TITLE" -> simInfo
                "CARD_SUBID" -> subId.toString()
                "UID" -> uid.toString()
                "RULE_TITLE" -> ruleTitle
                "RECEIVE_TIME" -> receiveTimeCache ?: receiveTimeFormatter.format(date).also { receiveTimeCache = it }
                "CURRENT_TIME" -> currentTimeCache ?: receiveTimeFormatter.format(renderContext.nowProvider()).also { currentTimeCache = it }
                "DEVICE_NAME" -> deviceNameCache ?: renderContext.deviceName().trim().also { deviceNameCache = it }
                "APP_VERSION" -> appVersionCache ?: renderContext.appVersion().also { appVersionCache = it }
                "CALL_TYPE" -> callTypeCache ?: renderContext.callTypeLabel(callType).also { callTypeCache = it }
                "IPV4" -> getIps().firstOrNull { !it.contains(":") } ?: ""
                "IPV6" -> getIps().firstOrNull { it.contains(":") } ?: ""
                "IP_LIST" -> getIps().joinToString("\n")
                "BATTERY_PCT" -> getBattery().pct
                "BATTERY_STATUS" -> getBattery().status
                "BATTERY_PLUGGED" -> getBattery().plugged
                "BATTERY_INFO" -> getBattery().info
                "BATTERY_INFO_SIMPLE" -> getBattery().infoSimple
                "NET_TYPE" -> netTypeCache ?: renderContext.netType().also { netTypeCache = it }
                "APP_NAME" -> appNameCache ?: renderContext.appName(from).also { appNameCache = it }
                "LOCATION", "LOCATION_LONGITUDE", "LOCATION_LATITUDE", "LOCATION_ADDRESS" -> ""
                "CONTACT_NAME" -> contactNameCache ?: renderContext.contactName(from).also { contactNameCache = it }
                "PHONE_AREA" -> phoneAreaCache ?: renderContext.phoneArea(from).also { phoneAreaCache = it }
                else -> return@replace match.value
            }

            val regexPart = match.groups[2]?.value
            val replacementPart = match.groups[3]?.value
            val transformedValue = if (regexPart != null && replacementPart != null) {
                applyInlineTagRegex(rawValue, regexPart, replacementPart)
            } else {
                rawValue
            }

            val encoded = encodeValue(transformedValue, encoderName)
            if (protectBodyFromCleaner && isBodyTag && encoded.isNotEmpty()) {
                val placeholder = "$sentinelPrefix${protectedBodies.size}\uE001"
                protectedBodies.add(placeholder to encoded)
                placeholder
            } else {
                encoded
            }
        }

        if (encoderName.isEmpty()) {
            rendered = cleanDanglingSeparators(rendered)
        }

        for ((placeholder, originalBody) in protectedBodies) {
            rendered = rendered.replace(placeholder, originalBody)
        }

        rendered = rendered.regexReplace(regexReplace)
        return rendered.trim()
    }

    private fun encodeValue(value: String, encoderName: String): String = when (encoderName) {
        "Gson" -> toJsonStr(value)
        "URLEncoder" -> URLEncoder.encode(value, "UTF-8")
        else -> value
    }

    private fun applyInlineTagRegex(info: String, regex: String, replacement: String): String {
        return try {
            val compiled = regex.toRegex()
            replaceWithSafeBackrefFallback(info, compiled, replacement)
        } catch (e: Exception) {
            Log.e("MsgInfo", "Failed to replace tagRegex: ${e.message}")
            info
        }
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

    //正则替换内容（逐行容错、兼容 CRLF、支持 $1 分组引用并在字面 $ / \ 时安全降级为字面替换）
    private fun String.regexReplace(regexReplace: String): String {
        if (regexReplace.isEmpty()) return this
        var newContent = this
        val lineArray = regexReplace.split(CRLF_SPLIT_REGEX)
        for (line in lineArray) {
            if (line.isBlank()) continue
            val sepIndex = line.indexOf("===")
            val regex = if (sepIndex >= 0) line.substring(0, sepIndex) else line
            if (regex.isEmpty()) continue
            val replacement = if (sepIndex >= 0) {
                line.substring(sepIndex + 3).replace("\\n", "\n")
            } else {
                ""
            }
            try {
                val compiled = regex.toRegex()
                newContent = replaceWithSafeBackrefFallback(newContent, compiled, replacement)
            } catch (e: Exception) {
                Log.e("RegexReplace", "Failed to apply regex line ($regex): ${e.message}")
            }
        }
        return newContent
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
        private val TEMPLATE_TOKEN_REGEX = Regex(
            "\\{\\{([A-Za-z0-9_]+)(?:###(.+?)===(.*?))?\\}\\}",
            setOf(RegexOption.DOT_MATCHES_ALL)
        )
        private val CRLF_SPLIT_REGEX = Regex("\\r?\\n")
        private val LEADING_EMPTY_BRACKETS_REGEX = Regex("^\\[\\]\\s+")
        private val LABEL_PREFIX_REGEX = Regex("^[^·：:\\n]{1,12}(?:：|:(?!\\d))\\s*")
        // 仅切分模板级的带空白或行首/行尾分隔点（保留 “史蒂夫·乔布斯”、“3·15” 这类紧贴字符的中文间隔号）
        private val TEMPLATE_MIDDOT_SPLIT_REGEX = Regex("(?:^\\s*·\\s*|\\s+·\\s*|\\s*·\\s+|\\s*·\\s*$)")

        private fun buildSafeSentinelPrefix(template: String, content: String): String {
            var candidate = "\uE000SMSF_BODY_"
            while (template.contains(candidate) || content.contains(candidate)) {
                candidate += "_"
            }
            return candidate
        }

        private fun replaceWithSafeBackrefFallback(
            source: String,
            compiled: Regex,
            replacement: String
        ): String {
            return try {
                source.replace(compiled, replacement)
            } catch (_: IllegalArgumentException) {
                source.replace(compiled, Regex.escapeReplacement(replacement))
            } catch (_: IndexOutOfBoundsException) {
                source.replace(compiled, Regex.escapeReplacement(replacement))
            }
        }

        internal fun cleanDanglingSeparators(input: String): String {
            if (input.isEmpty()) return input
            val lines = input.split("\n")
            val cleaned = lines.map { rawLine ->
                var line = rawLine.replace(LEADING_EMPTY_BRACKETS_REGEX, "")
                if (line.contains('·') && TEMPLATE_MIDDOT_SPLIT_REGEX.containsMatchIn(line)) {
                    val prefixMatch = LABEL_PREFIX_REGEX.find(line)
                    val prefix = prefixMatch?.value ?: ""
                    val body = if (prefix.isNotEmpty()) line.substring(prefix.length) else line
                    val parts = body.split(TEMPLATE_MIDDOT_SPLIT_REGEX)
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
