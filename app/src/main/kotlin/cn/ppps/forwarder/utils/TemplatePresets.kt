package cn.ppps.forwarder.utils

import cn.ppps.forwarder.entity.BatterySnapshotValues
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.TemplateRenderContext
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Exact `{{TAG}}` constants matching `res/values/strings.xml` (`translatable="false"`) plus
 * the 6 additive smart tags for Bark & cross-channel presets.
 */
object TemplateTags {
    const val TAG_FROM = "{{FROM}}"
    const val TAG_SMS = "{{SMS}}"
    const val TAG_PACKAGE_NAME = "{{PACKAGE_NAME}}"
    const val TAG_APP_NAME = "{{APP_NAME}}"
    const val TAG_MSG = "{{MSG}}"
    const val TAG_CARD_SLOT = "{{CARD_SLOT}}"
    const val TAG_CARD_SUBID = "{{CARD_SUBID}}"
    const val TAG_RECEIVE_TIME = "{{RECEIVE_TIME}}"
    const val TAG_CURRENT_TIME = "{{CURRENT_TIME}}"
    const val TAG_DEVICE_NAME = "{{DEVICE_NAME}}"
    const val TAG_APP_VERSION = "{{APP_VERSION}}"
    const val TAG_TITLE = "{{TITLE}}"
    const val TAG_CALL_TYPE = "{{CALL_TYPE}}"
    const val TAG_LOCATION = "{{LOCATION}}"
    const val TAG_LOCATION_LONGITUDE = "{{LOCATION_LONGITUDE}}"
    const val TAG_LOCATION_LATITUDE = "{{LOCATION_LATITUDE}}"
    const val TAG_LOCATION_ADDRESS = "{{LOCATION_ADDRESS}}"
    const val TAG_BATTERY_PCT = "{{BATTERY_PCT}}"
    const val TAG_BATTERY_STATUS = "{{BATTERY_STATUS}}"
    const val TAG_BATTERY_PLUGGED = "{{BATTERY_PLUGGED}}"
    const val TAG_BATTERY_INFO = "{{BATTERY_INFO}}"
    const val TAG_BATTERY_INFO_SIMPLE = "{{BATTERY_INFO_SIMPLE}}"
    const val TAG_UID = "{{UID}}"
    const val TAG_IPV4 = "{{IPV4}}"
    const val TAG_IPV6 = "{{IPV6}}"
    const val TAG_IP_LIST = "{{IP_LIST}}"
    const val TAG_NET_TYPE = "{{NET_TYPE}}"
    const val TAG_CONTACT_NAME = "{{CONTACT_NAME}}"
    const val TAG_PHONE_AREA = "{{PHONE_AREA}}"
    const val TAG_RULE_TITLE = "{{RULE_TITLE}}"

    // Additive smart tags (100% backward-compatible with all legacy templates)
    const val TAG_SENDER_DISPLAY = "{{SENDER_DISPLAY}}"
    const val TAG_VERIFY_CODE = "{{VERIFY_CODE}}"
    const val TAG_VERIFY_CODE_PREFIX = "{{VERIFY_CODE_PREFIX}}"
    const val TAG_SHORT_TIME = "{{SHORT_TIME}}"
    const val TAG_SOURCE_META = "{{SOURCE_META}}"
    const val TAG_TYPE_LABEL = "{{TYPE_LABEL}}"
}

data class TemplatePreset(
    val id: String,
    val nameZh: String,
    val nameEn: String,
    val subtitleZh: String,
    val subtitleEn: String,
    val titleTemplate: String,
    val bodyTemplate: String,
    val isRecommended: Boolean = false,
    val bodyTemplateEn: String = ""
) {
    fun displayName(locale: Locale = Locale.getDefault()): String =
        if (locale.language.startsWith("zh")) nameZh else nameEn

    fun displaySubtitle(locale: Locale = Locale.getDefault()): String =
        if (locale.language.startsWith("zh")) subtitleZh else subtitleEn

    fun bodyTemplateForLocale(locale: Locale = Locale.getDefault()): String =
        if (!locale.language.startsWith("zh") && bodyTemplateEn.isNotEmpty()) bodyTemplateEn else bodyTemplate
}

data class BarkTitleQuickPreset(
    val id: String,
    val labelZh: String,
    val labelEn: String,
    val titleTemplate: String
) {
    fun displayLabel(locale: Locale = Locale.getDefault()): String =
        if (locale.language.startsWith("zh")) labelZh else labelEn
}

data class TemplateTagItem(
    val tag: String,
    val labelZh: String,
    val labelEn: String,
    val scenes: Set<String>
) {
    fun displayLabel(locale: Locale = Locale.getDefault()): String =
        if (locale.language.startsWith("zh")) labelZh else labelEn
}

enum class SampleType {
    SMS_OTP,
    MISSED_CALL,
    APP_WECHAT
}

data class TemplatePreviewResult(
    val title: String,
    val body: String,
    val verifyCode: String
)

/**
 * Built-in Bark & cross-channel forwarding template presets, pure-Kotlin OTP extraction,
 * per-rule preset templates, curated active tag chips, and live sample preview renderer.
 */
object TemplatePresets {

    const val PRESET_MINIMAL_BARK = "minimal_bark"
    const val PRESET_OTP_FIRST = "otp_first"
    const val PRESET_STRUCTURED_CARD = "structured_card"
    const val PRESET_OPS_DETAIL = "ops_detail"
    const val PRESET_CUSTOM = "custom"

    val PRESETS: List<TemplatePreset> = listOf(
        TemplatePreset(
            id = PRESET_MINIMAL_BARK,
            nameZh = "极简清爽（Bark 推荐）",
            nameEn = "Minimal Clean (Bark Recommended)",
            subtitleZh = "标题仅展示发送方，正文直接呈现内容与紧凑元信息，适合 iOS 锁屏",
            subtitleEn = "Sender in title, message first + compact footer, ideal for iOS lock screen",
            titleTemplate = TemplateTags.TAG_SENDER_DISPLAY,
            bodyTemplate = "${TemplateTags.TAG_MSG}\n${TemplateTags.TAG_SOURCE_META}",
            isRecommended = true
        ),
        TemplatePreset(
            id = PRESET_OTP_FIRST,
            nameZh = "验证码优先（锁屏直出）",
            nameEn = "OTP First (Lock Screen)",
            subtitleZh = "自动提取验证码置顶标题，配合 Bark 自动复制，抬腕/锁屏一眼抄码",
            subtitleEn = "Hoists detected OTP into title with Bark auto-copy for instant 2FA reading",
            titleTemplate = "${TemplateTags.TAG_VERIFY_CODE_PREFIX}${TemplateTags.TAG_SENDER_DISPLAY}",
            bodyTemplate = "${TemplateTags.TAG_MSG}\n${TemplateTags.TAG_SHORT_TIME} · ${TemplateTags.TAG_DEVICE_NAME}"
        ),
        TemplatePreset(
            id = PRESET_STRUCTURED_CARD,
            nameZh = "结构卡片（多渠道通用）",
            nameEn = "Structured Card (Cross-Channel)",
            subtitleZh = "清晰分隔线与字段标签，适配 Telegram / 企微 / 钉钉 / 飞书 / 邮件 / Bark",
            subtitleEn = "Clean divider & structured metadata for Telegram, WeCom, DingTalk, Email & Bark",
            titleTemplate = "[${TemplateTags.TAG_TYPE_LABEL}] ${TemplateTags.TAG_SENDER_DISPLAY}",
            bodyTemplate = "${TemplateTags.TAG_MSG}\n\n──────────\n来源：${TemplateTags.TAG_SENDER_DISPLAY}\n时间：${TemplateTags.TAG_RECEIVE_TIME}\n信息：${TemplateTags.TAG_SOURCE_META}",
            bodyTemplateEn = "${TemplateTags.TAG_MSG}\n\n──────────\nSource: ${TemplateTags.TAG_SENDER_DISPLAY}\nTime: ${TemplateTags.TAG_RECEIVE_TIME}\nInfo: ${TemplateTags.TAG_SOURCE_META}"
        ),
        TemplatePreset(
            id = PRESET_OPS_DETAIL,
            nameZh = "详细运维（多卡多机）",
            nameEn = "Ops Detail (Multi-SIM / Device)",
            subtitleZh = "附带设备名、来源标识、规则、电量与网络状态，适合多备用机监控",
            subtitleEn = "Includes device mark, raw source, rule, battery & network for multi-device ops",
            titleTemplate = "[${TemplateTags.TAG_DEVICE_NAME}] ${TemplateTags.TAG_TYPE_LABEL} · ${TemplateTags.TAG_SENDER_DISPLAY}",
            bodyTemplate = "${TemplateTags.TAG_MSG}\n\n来源：${TemplateTags.TAG_SENDER_DISPLAY} · ${TemplateTags.TAG_FROM}\n信息：${TemplateTags.TAG_SOURCE_META} · ${TemplateTags.TAG_RULE_TITLE}\n时间：${TemplateTags.TAG_RECEIVE_TIME}\n状态：${TemplateTags.TAG_DEVICE_NAME} · ${TemplateTags.TAG_BATTERY_INFO_SIMPLE} · ${TemplateTags.TAG_NET_TYPE}",
            bodyTemplateEn = "${TemplateTags.TAG_MSG}\n\nSource: ${TemplateTags.TAG_SENDER_DISPLAY} · ${TemplateTags.TAG_FROM}\nInfo: ${TemplateTags.TAG_SOURCE_META} · ${TemplateTags.TAG_RULE_TITLE}\nTime: ${TemplateTags.TAG_RECEIVE_TIME}\nStatus: ${TemplateTags.TAG_DEVICE_NAME} · ${TemplateTags.TAG_BATTERY_INFO_SIMPLE} · ${TemplateTags.TAG_NET_TYPE}"
        ),
        TemplatePreset(
            id = PRESET_CUSTOM,
            nameZh = "自定义",
            nameEn = "Custom",
            subtitleZh = "自由编辑标题与正文模板，完整保留你已有的自定义标签",
            subtitleEn = "Fully editable title & body templates preserving existing custom tags",
            titleTemplate = "",
            bodyTemplate = ""
        )
    )

    val BARK_TITLE_PRESETS: List<BarkTitleQuickPreset> = listOf(
        BarkTitleQuickPreset(
            id = "minimal",
            labelZh = "极简来源",
            labelEn = "Minimal Sender",
            titleTemplate = TemplateTags.TAG_SENDER_DISPLAY
        ),
        BarkTitleQuickPreset(
            id = "otp_first",
            labelZh = "验证码优先",
            labelEn = "OTP First",
            titleTemplate = "${TemplateTags.TAG_VERIFY_CODE_PREFIX}${TemplateTags.TAG_SENDER_DISPLAY}"
        ),
        BarkTitleQuickPreset(
            id = "type_sender",
            labelZh = "类型+来源",
            labelEn = "Type + Sender",
            titleTemplate = "[${TemplateTags.TAG_TYPE_LABEL}] ${TemplateTags.TAG_SENDER_DISPLAY}"
        ),
        BarkTitleQuickPreset(
            id = "device_type",
            labelZh = "设备+类型",
            labelEn = "Device + Type",
            titleTemplate = "[${TemplateTags.TAG_DEVICE_NAME}] ${TemplateTags.TAG_TYPE_LABEL} · ${TemplateTags.TAG_SENDER_DISPLAY}"
        ),
        BarkTitleQuickPreset(
            id = "follow_global",
            labelZh = "留空跟随全局",
            labelEn = "Follow Global",
            titleTemplate = ""
        )
    )

    /**
     * Curated active template tags for M3 chip inserters (excludes removed LOCATION tags,
     * includes the 6 new smart tags).
     */
    val ACTIVE_TAGS: List<TemplateTagItem> = listOf(
        // Smart tags
        TemplateTagItem(TemplateTags.TAG_SENDER_DISPLAY, "智能来源", "Smart Sender", setOf("all", "sms", "call", "app", "title")),
        TemplateTagItem(TemplateTags.TAG_VERIFY_CODE, "验证码", "OTP Code", setOf("all", "sms", "app", "title")),
        TemplateTagItem(TemplateTags.TAG_VERIFY_CODE_PREFIX, "验证码前缀", "OTP Prefix", setOf("all", "sms", "app", "title")),
        TemplateTagItem(TemplateTags.TAG_SHORT_TIME, "简短时间", "Short Time", setOf("all", "sms", "call", "app", "title")),
        TemplateTagItem(TemplateTags.TAG_SOURCE_META, "紧凑元信息", "Compact Meta", setOf("all", "sms", "call", "app")),
        TemplateTagItem(TemplateTags.TAG_TYPE_LABEL, "消息类型", "Type Label", setOf("all", "sms", "call", "app", "title")),
        // Core message tags
        TemplateTagItem(TemplateTags.TAG_MSG, "消息内容", "Message", setOf("all", "sms", "call", "app")),
        TemplateTagItem(TemplateTags.TAG_FROM, "来源号码", "From", setOf("all", "sms", "call", "title")),
        TemplateTagItem(TemplateTags.TAG_CONTACT_NAME, "联系人", "Contact", setOf("all", "sms", "call", "title")),
        TemplateTagItem(TemplateTags.TAG_PHONE_AREA, "归属地", "Area", setOf("all", "sms", "call")),
        TemplateTagItem(TemplateTags.TAG_CARD_SLOT, "卡槽信息", "SIM Slot", setOf("all", "sms", "call", "title")),
        TemplateTagItem(TemplateTags.TAG_CARD_SUBID, "卡槽SubId", "SIM SubId", setOf("all", "sms", "call")),
        TemplateTagItem(TemplateTags.TAG_CALL_TYPE, "通话类型", "Call Type", setOf("all", "call", "title")),
        TemplateTagItem(TemplateTags.TAG_APP_NAME, "应用名称", "App Name", setOf("all", "app", "title")),
        TemplateTagItem(TemplateTags.TAG_TITLE, "通知标题", "Notif Title", setOf("all", "app", "title")),
        TemplateTagItem(TemplateTags.TAG_PACKAGE_NAME, "应用包名", "Package", setOf("all", "app")),
        TemplateTagItem(TemplateTags.TAG_UID, "应用UID", "UID", setOf("all", "app")),
        // Common / device / ops tags
        TemplateTagItem(TemplateTags.TAG_RECEIVE_TIME, "接收时间", "Receive Time", setOf("all", "sms", "call", "app")),
        TemplateTagItem(TemplateTags.TAG_CURRENT_TIME, "当前时间", "Current Time", setOf("all", "sms", "call", "app")),
        TemplateTagItem(TemplateTags.TAG_DEVICE_NAME, "设备名称", "Device Name", setOf("all", "sms", "call", "app", "title")),
        TemplateTagItem(TemplateTags.TAG_RULE_TITLE, "规则名称", "Rule Title", setOf("all", "sms", "call", "app", "title")),
        TemplateTagItem(TemplateTags.TAG_BATTERY_INFO_SIMPLE, "简要电量", "Battery", setOf("all", "sms", "call", "app")),
        TemplateTagItem(TemplateTags.TAG_BATTERY_PCT, "电量百分比", "Battery %", setOf("all", "sms", "call", "app")),
        TemplateTagItem(TemplateTags.TAG_NET_TYPE, "网络类型", "Network", setOf("all", "sms", "call", "app")),
        TemplateTagItem(TemplateTags.TAG_IPV4, "IPv4", "IPv4", setOf("all")),
        TemplateTagItem(TemplateTags.TAG_APP_VERSION, "版本号", "App Version", setOf("all"))
    )

    fun getTagsForScene(scene: String): List<TemplateTagItem> {
        val key = scene.lowercase(Locale.ROOT)
        return ACTIVE_TAGS.filter { key in it.scenes }
    }

    fun findById(id: String?): TemplatePreset? {
        if (id.isNullOrBlank()) return null
        return PRESETS.firstOrNull { it.id == id }
    }

    fun defaultPreset(): TemplatePreset = PRESETS.first()

    /**
     * Detects which built-in preset matches the user's current template settings.
     * Always returns [PRESET_CUSTOM] if the user has disabled templates or holds any customized
     * template that differs from the 4 built-in presets (100% backward-compatible on upgrade).
     */
    fun detectPresetId(
        enableSmsTemplate: Boolean,
        titleTemplate: String,
        bodyTemplate: String
    ): String {
        if (!enableSmsTemplate) return PRESET_CUSTOM
        val normTitle = normalizeLineEndings(titleTemplate)
        val normBody = normalizeLineEndings(bodyTemplate)
        val match = PRESETS.firstOrNull { preset ->
            preset.id != PRESET_CUSTOM &&
                normalizeLineEndings(preset.titleTemplate) == normTitle &&
                (
                    normalizeLineEndings(preset.bodyTemplate) == normBody ||
                        (preset.bodyTemplateEn.isNotEmpty() && normalizeLineEndings(preset.bodyTemplateEn) == normBody)
                    )
        }
        return match?.id ?: PRESET_CUSTOM
    }

    /**
     * Applies a preset to [SettingUtils] without destroying custom templates when selecting
     * [PRESET_CUSTOM].
     */
    fun applyPreset(presetId: String, locale: Locale = Locale.getDefault()): TemplatePreset? {
        val preset = findById(presetId) ?: return null
        if (preset.id == PRESET_CUSTOM) {
            SettingUtils.templatePresetId = PRESET_CUSTOM
            return preset
        }
        SettingUtils.enableSmsTemplate = true
        SettingUtils.templatePresetId = preset.id
        SettingUtils.titleTemplate = preset.titleTemplate
        SettingUtils.smsTemplate = preset.bodyTemplateForLocale(locale)
        return preset
    }

    /**
     * Explicit per-rule body templates for [cn.ppps.forwarder.fragment.RulesEditFragment] where
     * `ruleType` (`sms` / `call` / `app`) is known statically.
     */
    fun getRuleBodyTemplate(
        presetId: String,
        ruleType: String,
        locale: Locale = Locale.getDefault()
    ): String {
        val normalizedType = ruleType.lowercase(Locale.ROOT)
        val isZh = locale.language.startsWith("zh")
        return when (presetId) {
            PRESET_MINIMAL_BARK -> when (normalizedType) {
                "sms", "call" -> "${TemplateTags.TAG_MSG}\n${TemplateTags.TAG_CARD_SLOT} · ${TemplateTags.TAG_SHORT_TIME}"
                "app" -> "${TemplateTags.TAG_MSG}\n${TemplateTags.TAG_APP_NAME} · ${TemplateTags.TAG_SHORT_TIME}"
                else -> findById(PRESET_MINIMAL_BARK)!!.bodyTemplateForLocale(locale)
            }

            PRESET_OTP_FIRST -> "${TemplateTags.TAG_MSG}\n${TemplateTags.TAG_SHORT_TIME} · ${TemplateTags.TAG_DEVICE_NAME}"

            PRESET_STRUCTURED_CARD -> when (normalizedType) {
                "sms" -> if (isZh) {
                    "${TemplateTags.TAG_MSG}\n\n──────────\n来源：${TemplateTags.TAG_FROM} (${TemplateTags.TAG_CONTACT_NAME})\n卡槽：${TemplateTags.TAG_CARD_SLOT}\n时间：${TemplateTags.TAG_RECEIVE_TIME}"
                } else {
                    "${TemplateTags.TAG_MSG}\n\n──────────\nSource: ${TemplateTags.TAG_FROM} (${TemplateTags.TAG_CONTACT_NAME})\nSIM: ${TemplateTags.TAG_CARD_SLOT}\nTime: ${TemplateTags.TAG_RECEIVE_TIME}"
                }

                "call" -> if (isZh) {
                    "${TemplateTags.TAG_MSG}\n\n──────────\n来电：${TemplateTags.TAG_FROM} (${TemplateTags.TAG_PHONE_AREA})\n类型：${TemplateTags.TAG_CALL_TYPE} · ${TemplateTags.TAG_CARD_SLOT}\n时间：${TemplateTags.TAG_RECEIVE_TIME}"
                } else {
                    "${TemplateTags.TAG_MSG}\n\n──────────\nCaller: ${TemplateTags.TAG_FROM} (${TemplateTags.TAG_PHONE_AREA})\nType: ${TemplateTags.TAG_CALL_TYPE} · ${TemplateTags.TAG_CARD_SLOT}\nTime: ${TemplateTags.TAG_RECEIVE_TIME}"
                }

                "app" -> if (isZh) {
                    "${TemplateTags.TAG_MSG}\n\n──────────\n应用：${TemplateTags.TAG_APP_NAME} · ${TemplateTags.TAG_TITLE}\n时间：${TemplateTags.TAG_RECEIVE_TIME}\n设备：${TemplateTags.TAG_DEVICE_NAME}"
                } else {
                    "${TemplateTags.TAG_MSG}\n\n──────────\nApp: ${TemplateTags.TAG_APP_NAME} · ${TemplateTags.TAG_TITLE}\nTime: ${TemplateTags.TAG_RECEIVE_TIME}\nDevice: ${TemplateTags.TAG_DEVICE_NAME}"
                }

                else -> findById(PRESET_STRUCTURED_CARD)!!.bodyTemplateForLocale(locale)
            }

            PRESET_OPS_DETAIL -> when (normalizedType) {
                "sms" -> if (isZh) {
                    "${TemplateTags.TAG_MSG}\n\n来源：${TemplateTags.TAG_FROM} (${TemplateTags.TAG_CONTACT_NAME})\n卡槽：${TemplateTags.TAG_CARD_SLOT} · ${TemplateTags.TAG_RULE_TITLE}\n时间：${TemplateTags.TAG_RECEIVE_TIME}\n状态：${TemplateTags.TAG_DEVICE_NAME} · ${TemplateTags.TAG_BATTERY_INFO_SIMPLE} · ${TemplateTags.TAG_NET_TYPE}"
                } else {
                    "${TemplateTags.TAG_MSG}\n\nSource: ${TemplateTags.TAG_FROM} (${TemplateTags.TAG_CONTACT_NAME})\nSIM: ${TemplateTags.TAG_CARD_SLOT} · ${TemplateTags.TAG_RULE_TITLE}\nTime: ${TemplateTags.TAG_RECEIVE_TIME}\nStatus: ${TemplateTags.TAG_DEVICE_NAME} · ${TemplateTags.TAG_BATTERY_INFO_SIMPLE} · ${TemplateTags.TAG_NET_TYPE}"
                }

                "call" -> if (isZh) {
                    "${TemplateTags.TAG_MSG}\n\n来电：${TemplateTags.TAG_FROM} (${TemplateTags.TAG_CONTACT_NAME} · ${TemplateTags.TAG_PHONE_AREA})\n类型：${TemplateTags.TAG_CALL_TYPE} · ${TemplateTags.TAG_CARD_SLOT}\n时间：${TemplateTags.TAG_RECEIVE_TIME}\n状态：${TemplateTags.TAG_DEVICE_NAME} · ${TemplateTags.TAG_BATTERY_INFO_SIMPLE} · ${TemplateTags.TAG_NET_TYPE}"
                } else {
                    "${TemplateTags.TAG_MSG}\n\nCaller: ${TemplateTags.TAG_FROM} (${TemplateTags.TAG_CONTACT_NAME} · ${TemplateTags.TAG_PHONE_AREA})\nType: ${TemplateTags.TAG_CALL_TYPE} · ${TemplateTags.TAG_CARD_SLOT}\nTime: ${TemplateTags.TAG_RECEIVE_TIME}\nStatus: ${TemplateTags.TAG_DEVICE_NAME} · ${TemplateTags.TAG_BATTERY_INFO_SIMPLE} · ${TemplateTags.TAG_NET_TYPE}"
                }

                "app" -> if (isZh) {
                    "${TemplateTags.TAG_MSG}\n\n应用：${TemplateTags.TAG_APP_NAME} · ${TemplateTags.TAG_TITLE} (${TemplateTags.TAG_PACKAGE_NAME})\n规则：${TemplateTags.TAG_RULE_TITLE}\n时间：${TemplateTags.TAG_RECEIVE_TIME}\n状态：${TemplateTags.TAG_DEVICE_NAME} · ${TemplateTags.TAG_BATTERY_INFO_SIMPLE} · ${TemplateTags.TAG_NET_TYPE}"
                } else {
                    "${TemplateTags.TAG_MSG}\n\nApp: ${TemplateTags.TAG_APP_NAME} · ${TemplateTags.TAG_TITLE} (${TemplateTags.TAG_PACKAGE_NAME})\nRule: ${TemplateTags.TAG_RULE_TITLE}\nTime: ${TemplateTags.TAG_RECEIVE_TIME}\nStatus: ${TemplateTags.TAG_DEVICE_NAME} · ${TemplateTags.TAG_BATTERY_INFO_SIMPLE} · ${TemplateTags.TAG_NET_TYPE}"
                }

                else -> findById(PRESET_OPS_DETAIL)!!.bodyTemplateForLocale(locale)
            }

            else -> findById(presetId)?.bodyTemplateForLocale(locale).orEmpty()
        }
    }

    // ---- Shared Pure-Kotlin Verification Code Extractor (used by MsgInfo & BarkUtils) ----

    private val VERIFY_KEYWORD_REGEX = Regex(
        "(?<!回复)(验证码|授权码|校验码|检验码|确认码|激活码|动态码|安全码|(验证)?代码|校验代码|检验代码|激活代码|确认代码|动态代码|安全代码|登入码|认证码|识别码|短信口令|动态密码|交易码|上网密码|动态口令|随机码|驗證碼|授權碼|校驗碼|檢驗碼|確認碼|激活碼|動態碼|(驗證)?代碼|校驗代碼|檢驗代碼|確認代碼|激活代碼|動態代碼|登入碼|認證碼|識別碼|一次性密码|[Cc][Oo][Dd][Ee]|[Vv]erification)"
    )

    private val CODE_AFTER_KEYWORD_REGEX = Regex(
        "(?:(?<!回复)(?:验证码|授权码|校验码|检验码|确认码|激活码|动态码|安全码|(?:验证)?代码|校验代码|检验代码|激活代码|确认代码|动态代码|安全代码|登入码|认证码|识别码|短信口令|动态密码|交易码|上网密码|动态口令|随机码|驗證碼|授權碼|校驗碼|檢驗碼|確認碼|激活碼|動態碼|(?:驗證)?代碼|校驗代碼|檢驗代碼|確認代碼|激活代碼|動態代碼|登入碼|認證碼|識別碼|一次性密码|[Vv]erification\\s*[Cc]ode|[Cc][Oo][Dd][Ee]|[Vv]erification))(?:[:：\\s是为]|[Ii][Ss]|G-|<#>){0,6}[\\(（\\[【{「]?([0-9]{3,4}\\s?[0-9]{1,4}|[0-9A-Za-z]{4,8})[」}】\\]）\\)]?(?![0-9A-Za-z])"
    )

    private val CODE_BEFORE_KEYWORD_REGEX = Regex(
        "(?<!尾号)(?<!尾號)(?<![0-9A-Za-z])[\\(（\\[【{「]?([0-9]{3,4}\\s?[0-9]{1,4})[」}】\\]）\\)]?(?![0-9A-Za-z])[^。！？!?\n]{0,20}(?<!回复)(?:验证码|授权码|校验码|检验码|确认码|激活码|动态码|安全码|短信口令|动态密码|動態碼|驗證碼|[Vv]erification\\s*[Cc]ode|[Cc][Oo][Dd][Ee])"
    )

    private val VALID_VERIFY_CODE_REGEX = Regex("^[0-9A-Za-z]{4,8}$")

    /**
     * Pure-Kotlin 4–8 char OTP extractor shared by [MsgInfo] (`{{VERIFY_CODE}}`,
     * `{{VERIFY_CODE_PREFIX}}`) and [cn.ppps.forwarder.utils.sender.BarkUtils] (`autoCopy`).
     * Returns `""` when no genuine verification code is found.
     */
    fun extractVerifyCode(text: String): String {
        if (text.isBlank()) return ""
        val normalized = text.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
        if (!VERIFY_KEYWORD_REGEX.containsMatchIn(normalized)) return ""

        val afterMatch = CODE_AFTER_KEYWORD_REGEX.findAll(normalized)
            .mapNotNull { normalizeCandidateCode(it.groupValues.getOrNull(1)) }
            .firstOrNull()
        if (afterMatch != null) return afterMatch

        val beforeMatch = CODE_BEFORE_KEYWORD_REGEX.findAll(normalized)
            .mapNotNull { normalizeCandidateCode(it.groupValues.getOrNull(1)) }
            .firstOrNull()
        return beforeMatch ?: ""
    }

    private fun normalizeCandidateCode(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val compact = raw.replace("\\s+".toRegex(), "")
        if (!VALID_VERIFY_CODE_REGEX.matches(compact)) return null
        // Must contain at least one digit so English words like "code" / "valid" never match
        if (!compact.any { it.isDigit() }) return null
        return compact
    }

    // ---- Pure-Kotlin Sample Fixtures & Live Preview Renderer ----

    fun buildSample(
        sampleType: SampleType,
        deviceNameOverride: String? = null,
        locale: Locale = Locale.getDefault()
    ): Pair<MsgInfo, TemplateRenderContext> {
        val isZh = locale.language.startsWith("zh")
        val sampleDate = Calendar.getInstance().apply {
            set(Calendar.YEAR, 2026)
            set(Calendar.MONTH, Calendar.DECEMBER)
            set(Calendar.DAY_OF_MONTH, 4)
            set(Calendar.HOUR_OF_DAY, 9)
            set(Calendar.MINUTE, 41)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.time

        val deviceName = if (deviceNameOverride != null) {
            deviceNameOverride.trim()
        } else if (isZh) {
            "备用机"
        } else {
            "Backup Phone"
        }

        val renderContext = TemplateRenderContext(
            deviceName = { deviceName },
            appVersion = { "3.5.1" },
            callTypeLabel = { ct ->
                if (isZh) {
                    when (ct) {
                        1 -> "来电挂机"
                        2 -> "去电挂机"
                        3 -> "未接来电"
                        4 -> "来电提醒"
                        5 -> "来电接通"
                        6 -> "去电拨出"
                        else -> "未知通话"
                    }
                } else {
                    when (ct) {
                        1 -> "Incoming Ended"
                        2 -> "Outgoing Ended"
                        3 -> "Missed Call"
                        4 -> "Incoming Call"
                        5 -> "Call Answered"
                        6 -> "Outgoing Call"
                        else -> "Unknown Call"
                    }
                }
            },
            contactName = { phone ->
                when (phone) {
                    "13800138000" -> if (isZh) "张伟" else "Alex Chen"
                    else -> if (isZh) "未知号码" else "Unknown number"
                }
            },
            unknownContactSentinel = { if (isZh) "未知号码" else "Unknown number" },
            phoneArea = { phone ->
                when (phone) {
                    "13800138000" -> if (isZh) "广东深圳" else "San Francisco, CA"
                    else -> ""
                }
            },
            appName = { pkg ->
                when (pkg) {
                    "com.tencent.mm" -> if (isZh) "微信" else "WeChat"
                    else -> ""
                }
            },
            netType = { "WIFI" },
            batterySnapshot = {
                if (isZh) {
                    BatterySnapshotValues(
                        pct = "86%",
                        status = "充电中",
                        plugged = "USB",
                        info = "电量：86% | 状态：充电中",
                        infoSimple = "86% - 充电中"
                    )
                } else {
                    BatterySnapshotValues(
                        pct = "86%",
                        status = "Charging",
                        plugged = "USB",
                        info = "Battery: 86% | Status: Charging",
                        infoSimple = "86% - Charging"
                    )
                }
            },
            ipAddresses = { listOf("192.168.1.20") },
            typeLabel = { t -> defaultTypeLabel(t, locale) },
            verifyCodePrefixLabel = { defaultVerifyCodePrefixLabel(locale) },
            nowProvider = { sampleDate }
        )

        val msgInfo = when (sampleType) {
            SampleType.SMS_OTP -> MsgInfo(
                type = "sms",
                from = "106980001234",
                content = if (isZh) {
                    "【招商银行】您尾号8821储蓄卡验证码为 649208，5分钟内有效，请勿泄露。"
                } else {
                    "[Chase Bank] Card ending 8821: your verification code is 649208. Valid for 5 minutes."
                },
                date = sampleDate,
                simInfo = if (isZh) "SIM1_移动" else "SIM1_Carrier",
                simSlot = 0,
                subId = 1,
                callType = 0
            )

            SampleType.MISSED_CALL -> MsgInfo(
                type = "call",
                from = "13800138000",
                content = if (isZh) {
                    "联系人：张伟 · 13800138000 (广东深圳)"
                } else {
                    "Contact: Alex Chen · 13800138000 (San Francisco, CA)"
                },
                date = sampleDate,
                simInfo = if (isZh) "SIM1_移动" else "SIM1_Carrier",
                simSlot = 0,
                subId = 1,
                callType = 3
            )

            SampleType.APP_WECHAT -> MsgInfo(
                type = "app",
                from = "com.tencent.mm",
                content = if (isZh) {
                    "晚上7点老地方见，别忘了带充电器"
                } else {
                    "See you at 7pm, don't forget your charger"
                },
                date = sampleDate,
                simInfo = if (isZh) "李明" else "Liam",
                simSlot = -1,
                subId = 0,
                callType = 0,
                uid = 10248
            )
        }

        return msgInfo to renderContext
    }

    /**
     * Renders a live Bark/cross-channel preview using [MsgInfo]'s real template engine and
     * realistic sample fixtures (zero hardcoded preview outputs).
     */
    fun renderPreview(
        titleTemplate: String,
        bodyTemplate: String,
        sampleType: SampleType,
        deviceNameOverride: String? = null,
        ruleTitle: String = "",
        locale: Locale = Locale.getDefault()
    ): TemplatePreviewResult {
        val (msgInfo, baseCtx) = buildSample(sampleType, deviceNameOverride, locale)
        val trimmedTitle = titleTemplate.trim()
        val trimmedBody = bodyTemplate.trim()
        val previewCtx = baseCtx.copy(
            globalTemplateEnabled = { trimmedBody.isNotEmpty() || trimmedTitle.isNotEmpty() },
            globalTitleTemplate = { trimmedTitle },
            globalBodyTemplate = { trimmedBody }
        )
        val renderedTitle = msgInfo.renderTitle(
            titleTemplate = trimmedTitle,
            regexReplace = "",
            ruleTitle = ruleTitle,
            useGlobalFallback = true,
            renderContext = previewCtx
        )
        val renderedBody = msgInfo.renderContent(
            ruleSmsTemplate = trimmedBody,
            regexReplace = "",
            ruleTitle = ruleTitle,
            renderContext = previewCtx
        )
        val verifyCode = extractVerifyCode(msgInfo.content)
        return TemplatePreviewResult(
            title = renderedTitle,
            body = renderedBody,
            verifyCode = verifyCode
        )
    }

    fun renderPreview(
        preset: TemplatePreset,
        sampleType: SampleType,
        deviceNameOverride: String? = null,
        locale: Locale = Locale.getDefault()
    ): TemplatePreviewResult = renderPreview(
        titleTemplate = preset.titleTemplate,
        bodyTemplate = preset.bodyTemplateForLocale(locale),
        sampleType = sampleType,
        deviceNameOverride = deviceNameOverride,
        locale = locale
    )

    internal fun defaultTypeLabel(type: String, locale: Locale = Locale.getDefault()): String {
        val isZh = locale.language.startsWith("zh")
        return when (type.lowercase(Locale.ROOT)) {
            "sms" -> if (isZh) "短信" else "SMS"
            "call" -> if (isZh) "通话" else "Call"
            "app" -> if (isZh) "通知" else "App"
            else -> type
        }
    }

    internal fun defaultVerifyCodePrefixLabel(locale: Locale = Locale.getDefault()): String =
        if (locale.language.startsWith("zh")) "验证码" else "Code"

    private fun normalizeLineEndings(value: String): String =
        value.replace("\r\n", "\n").trim()
}
