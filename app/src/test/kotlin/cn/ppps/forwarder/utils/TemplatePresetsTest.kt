package cn.ppps.forwarder.utils

import cn.ppps.forwarder.database.viewmodel.MsgViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class TemplatePresetsTest {

    @Test
    fun msgInfo_regexTagBugFix_combinesStandardAndRegexTagsInSameTemplate() {
        val (msgInfo, ctx) = TemplatePresets.buildSample(SampleType.SMS_OTP, locale = Locale.CHINA)

        // Combining plain {{MSG}} AND {{MSG###...===...}} on the same base tag must preserve BOTH
        val template = "码={{MSG###.*?(\\d{6}).*===$1}}\n全文={{MSG}}"
        val rendered = msgInfo.replaceTemplate(template, renderContext = ctx)

        assertEquals(
            "码=649208\n全文=【招商银行】您尾号8821储蓄卡验证码为 649208，5分钟内有效，请勿泄露。",
            rendered
        )

        // Two distinct regex tags on the same base tag must also both apply
        val twoRegexTemplate = "尾号={{MSG###.*?尾号(\\d{4}).*===$1}} | 码={{MSG###.*?(\\d{6}).*===$1}}"
        val renderedTwo = msgInfo.replaceTemplate(twoRegexTemplate, renderContext = ctx)
        assertEquals("尾号=8821 | 码=649208", renderedTwo)

        // JSON encoding mode must NOT strip valid empty JSON brackets []
        val jsonTemplate = """{"title":"{{FROM}}","items":[],"msg":"{{MSG}}"}"""
        val renderedJson = msgInfo.getContentFromJson(jsonTemplate, renderContext = ctx)
        assertTrue(renderedJson.contains("\"items\":[]"))
        assertTrue(renderedJson.contains("\"title\":\"106980001234\""))
    }

    @Test
    fun extractVerifyCode_handlesChineseEnglishMultilineAndRejectsFalsePositives() {
        assertEquals(
            "649208",
            TemplatePresets.extractVerifyCode("【招商银行】您尾号8821储蓄卡验证码为 649208，5分钟内有效，请勿泄露。")
        )
        assertEquals(
            "123456",
            TemplatePresets.extractVerifyCode("123456 是您的登录验证码，5分钟内有效")
        )
        assertEquals(
            "482910",
            TemplatePresets.extractVerifyCode("Your verification code is G-482910.")
        )
        assertEquals(
            "123456",
            TemplatePresets.extractVerifyCode("Code: 123 456 (valid 5 min)")
        )
        assertEquals(
            "A8B9C2",
            TemplatePresets.extractVerifyCode("您的验证码为 A8B9C2，请勿告知他人")
        )
        assertEquals(
            "889900",
            TemplatePresets.extractVerifyCode("您好\n您的动态码为：889900\n谢谢")
        )

        // False positive guards
        assertEquals("", TemplatePresets.extractVerifyCode("请勿向陌生人透露验证码"))
        assertEquals("", TemplatePresets.extractVerifyCode("【招商银行】您尾号8821储蓄卡验证码已过期，请勿泄露"))
        assertEquals("", TemplatePresets.extractVerifyCode("晚上7点老地方见，别忘了带充电器"))
        assertEquals("", TemplatePresets.extractVerifyCode("订单尾号8821已发货，预计明天送达"))
        assertEquals("", TemplatePresets.extractVerifyCode("回复验证码获取帮助"))
        assertEquals("", TemplatePresets.extractVerifyCode("Verification code valid for five minutes"))
    }

    @Test
    fun smartTags_smsKnownAndUnknownContact_andBlankDeviceName() {
        val (smsOtp, baseCtx) = TemplatePresets.buildSample(SampleType.SMS_OTP, locale = Locale.CHINA)

        // Unknown contact falls back cleanly to phone number (never "未知号码")
        assertEquals("106980001234", smsOtp.replaceTemplate("{{SENDER_DISPLAY}}", renderContext = baseCtx))
        assertEquals("649208", smsOtp.replaceTemplate("{{VERIFY_CODE}}", renderContext = baseCtx))
        assertEquals("验证码 649208 · 106980001234", smsOtp.replaceTemplate("{{VERIFY_CODE_PREFIX}}{{SENDER_DISPLAY}}", renderContext = baseCtx))
        assertEquals("09:41", smsOtp.replaceTemplate("{{SHORT_TIME}}", renderContext = baseCtx))
        assertEquals("SIM1_移动 · 备用机 · 09:41", smsOtp.replaceTemplate("{{SOURCE_META}}", renderContext = baseCtx))
        assertEquals("短信", smsOtp.replaceTemplate("{{TYPE_LABEL}}", renderContext = baseCtx))

        // Known contact takes priority over phone number
        val knownCtx = baseCtx.copy(contactName = { "王芳" })
        assertEquals("王芳", smsOtp.replaceTemplate("{{SENDER_DISPLAY}}", renderContext = knownCtx))

        // Blank deviceName and blank simInfo leave zero dangling separators
        val blankCtx = baseCtx.copy(deviceName = { "" })
        val smsNoSim = smsOtp.copy(simInfo = "")
        assertEquals("09:41", smsNoSim.replaceTemplate("{{SOURCE_META}}", renderContext = blankCtx))
        assertEquals("09:41", smsNoSim.replaceTemplate("{{SHORT_TIME}} · {{DEVICE_NAME}}", renderContext = blankCtx))
        assertEquals("短信 · 106980001234", smsNoSim.replaceTemplate("[{{DEVICE_NAME}}] {{TYPE_LABEL}} · {{SENDER_DISPLAY}}", renderContext = blankCtx))
    }

    @Test
    fun smartTags_callMissedKnownAndUnknownContact() {
        val (callMsg, baseCtx) = TemplatePresets.buildSample(SampleType.MISSED_CALL, locale = Locale.CHINA)

        assertEquals("未接来电 · 张伟", callMsg.replaceTemplate("{{SENDER_DISPLAY}}", renderContext = baseCtx))
        assertEquals("通话", callMsg.replaceTemplate("{{TYPE_LABEL}}", renderContext = baseCtx))
        assertEquals("", callMsg.replaceTemplate("{{VERIFY_CODE}}", renderContext = baseCtx))
        assertEquals("未接来电 · 张伟", callMsg.replaceTemplate("{{VERIFY_CODE_PREFIX}}{{SENDER_DISPLAY}}", renderContext = baseCtx))
        assertEquals("SIM1_移动 · 备用机 · 09:41", callMsg.replaceTemplate("{{SOURCE_META}}", renderContext = baseCtx))

        val unknownCall = callMsg.copy(from = "13900139000")
        assertEquals("未接来电 · 13900139000", unknownCall.replaceTemplate("{{SENDER_DISPLAY}}", renderContext = baseCtx))
    }

    @Test
    fun smartTags_appNotification_withDedupAndMissingAppName() {
        val (appMsg, baseCtx) = TemplatePresets.buildSample(SampleType.APP_WECHAT, locale = Locale.CHINA)

        assertEquals("微信 · 李明", appMsg.replaceTemplate("{{SENDER_DISPLAY}}", renderContext = baseCtx))
        assertEquals("备用机 · 09:41", appMsg.replaceTemplate("{{SOURCE_META}}", renderContext = baseCtx))
        assertEquals("通知", appMsg.replaceTemplate("{{TYPE_LABEL}}", renderContext = baseCtx))

        // Deduplicates when notification title equals app name
        val sameTitleMsg = appMsg.copy(simInfo = "微信")
        assertEquals("微信", sameTitleMsg.replaceTemplate("{{SENDER_DISPLAY}}", renderContext = baseCtx))

        // Missing appName (app list not loaded) falls back cleanly to notification title
        val noAppNameCtx = baseCtx.copy(appName = { "" })
        assertEquals("李明", appMsg.replaceTemplate("{{SENDER_DISPLAY}}", renderContext = noAppNameCtx))

        // Missing both appName and title falls back cleanly to package name
        val bareAppMsg = appMsg.copy(simInfo = "")
        assertEquals("com.tencent.mm", bareAppMsg.replaceTemplate("{{SENDER_DISPLAY}}", renderContext = noAppNameCtx))
    }

    @Test
    fun getTitleForSend_precedenceAndUseGlobalFallbackFlag() {
        val (appMsg, baseCtx) = TemplatePresets.buildSample(SampleType.APP_WECHAT, locale = Locale.CHINA)
        val enabledGlobalCtx = baseCtx.copy(
            globalTemplateEnabled = { true },
            globalTitleTemplate = { "{{SENDER_DISPLAY}}" }
        )

        // 1. Explicit per-sender title wins over global title
        assertEquals(
            "自定义标题-李明",
            appMsg.renderTitle(
                titleTemplate = "自定义标题-{{TITLE}}",
                useGlobalFallback = true,
                renderContext = enabledGlobalCtx
            )
        )

        // 2. Blank per-sender title inherits global title when enabled & useGlobalFallback=true
        assertEquals(
            "微信 · 李明",
            appMsg.renderTitle(
                titleTemplate = "",
                useGlobalFallback = true,
                renderContext = enabledGlobalCtx
            )
        )

        // 3. useGlobalFallback=false (e.g. Email nickname) ignores global title and falls back to {{FROM}}
        assertEquals(
            "com.tencent.mm",
            appMsg.renderTitle(
                titleTemplate = "",
                useGlobalFallback = false,
                renderContext = enabledGlobalCtx
            )
        )

        // 4. Global template disabled -> ignores globalTitleTemplate and falls back to {{FROM}}
        val disabledGlobalCtx = enabledGlobalCtx.copy(globalTemplateEnabled = { false })
        assertEquals(
            "com.tencent.mm",
            appMsg.renderTitle(
                titleTemplate = "",
                useGlobalFallback = true,
                renderContext = disabledGlobalCtx
            )
        )

        // 5. Global title blank (legacy upgrading user) -> falls back to {{FROM}}
        val legacyCtx = baseCtx.copy(
            globalTemplateEnabled = { true },
            globalTitleTemplate = { "" }
        )
        assertEquals(
            "com.tencent.mm",
            appMsg.renderTitle(
                titleTemplate = "",
                useGlobalFallback = true,
                renderContext = legacyCtx
            )
        )
    }

    @Test
    fun presets_definitions_detectPresetIdBackwardCompatibility_andActiveTags() {
        assertEquals(5, TemplatePresets.PRESETS.size)
        assertEquals(TemplatePresets.PRESET_MINIMAL_BARK, TemplatePresets.defaultPreset().id)
        assertEquals(5, TemplatePresets.BARK_TITLE_PRESETS.size)
        assertNotNull(TemplatePresets.findById(TemplatePresets.PRESET_OTP_FIRST))

        // Exact match for each built-in preset
        for (preset in TemplatePresets.PRESETS.filter { it.id != TemplatePresets.PRESET_CUSTOM }) {
            assertEquals(
                preset.id,
                TemplatePresets.detectPresetId(
                    enableSmsTemplate = true,
                    titleTemplate = preset.titleTemplate,
                    bodyTemplate = preset.bodyTemplate
                )
            )
        }

        // Existing custom templates or disabled global template must detect as "custom"
        assertEquals(
            TemplatePresets.PRESET_CUSTOM,
            TemplatePresets.detectPresetId(false, "{{SENDER_DISPLAY}}", "{{MSG}}\n{{SOURCE_META}}")
        )
        assertEquals(
            TemplatePresets.PRESET_CUSTOM,
            TemplatePresets.detectPresetId(true, "", "{{FROM}}\n{{SMS}}\n{{RECEIVE_TIME}}")
        )
        assertEquals(
            TemplatePresets.PRESET_CUSTOM,
            TemplatePresets.detectPresetId(true, "My Title", "{{MSG}}\n{{SOURCE_META}}")
        )

        // Curated ACTIVE_TAGS excludes dead LOCATION tags and includes all 6 smart tags
        val tagStrings = TemplatePresets.ACTIVE_TAGS.map { it.tag }.toSet()
        assertFalse(tagStrings.any { it.contains("LOCATION") })
        assertTrue(TemplateTags.TAG_SENDER_DISPLAY in tagStrings)
        assertTrue(TemplateTags.TAG_VERIFY_CODE in tagStrings)
        assertTrue(TemplateTags.TAG_VERIFY_CODE_PREFIX in tagStrings)
        assertTrue(TemplateTags.TAG_SHORT_TIME in tagStrings)
        assertTrue(TemplateTags.TAG_SOURCE_META in tagStrings)
        assertTrue(TemplateTags.TAG_TYPE_LABEL in tagStrings)
    }

    @Test
    fun renderPreview_matchesExpectedOutputsAndHasZeroDanglingSeparators() {
        val minimal = TemplatePresets.findById(TemplatePresets.PRESET_MINIMAL_BARK)!!
        val otpFirst = TemplatePresets.findById(TemplatePresets.PRESET_OTP_FIRST)!!
        val structured = TemplatePresets.findById(TemplatePresets.PRESET_STRUCTURED_CARD)!!
        val ops = TemplatePresets.findById(TemplatePresets.PRESET_OPS_DETAIL)!!

        // Sample 1: SMS OTP
        val smsMinimal = TemplatePresets.renderPreview(minimal, SampleType.SMS_OTP, locale = Locale.CHINA)
        assertEquals("106980001234", smsMinimal.title)
        assertEquals("649208", smsMinimal.verifyCode)
        assertEquals(
            "【招商银行】您尾号8821储蓄卡验证码为 649208，5分钟内有效，请勿泄露。\nSIM1_移动 · 备用机 · 09:41",
            smsMinimal.body
        )

        val smsOtpFirst = TemplatePresets.renderPreview(otpFirst, SampleType.SMS_OTP, locale = Locale.CHINA)
        assertEquals("验证码 649208 · 106980001234", smsOtpFirst.title)
        assertEquals(
            "【招商银行】您尾号8821储蓄卡验证码为 649208，5分钟内有效，请勿泄露。\n09:41 · 备用机",
            smsOtpFirst.body
        )

        // Sample 2: Missed Call
        val callMinimal = TemplatePresets.renderPreview(minimal, SampleType.MISSED_CALL, locale = Locale.CHINA)
        assertEquals("未接来电 · 张伟", callMinimal.title)
        assertEquals("", callMinimal.verifyCode)
        assertEquals("联系人：张伟 · 13800138000 (广东深圳)\nSIM1_移动 · 备用机 · 09:41", callMinimal.body)

        // Sample 3: App WeChat
        val appMinimal = TemplatePresets.renderPreview(minimal, SampleType.APP_WECHAT, locale = Locale.CHINA)
        assertEquals("微信 · 李明", appMinimal.title)
        assertEquals("晚上7点老地方见，别忘了带充电器\n备用机 · 09:41", appMinimal.body)

        // Structured & Ops sanity
        val appStructured = TemplatePresets.renderPreview(structured, SampleType.APP_WECHAT, locale = Locale.CHINA)
        assertEquals("[通知] 微信 · 李明", appStructured.title)
        assertTrue(appStructured.body.contains("──────────"))

        val smsOps = TemplatePresets.renderPreview(ops, SampleType.SMS_OTP, locale = Locale.CHINA)
        assertEquals("[备用机] 短信 · 106980001234", smsOps.title)
        assertTrue(smsOps.body.contains("来源：106980001234"))
        assertFalse("Identical sender/from must not duplicate", smsOps.body.contains("106980001234 · 106980001234"))
        assertTrue(smsOps.body.contains("86% - 充电中 · WIFI"))

        // Blank device name must produce zero dangling separators or empty [] across ALL presets & samples
        for (preset in listOf(minimal, otpFirst, structured, ops)) {
            for (sample in SampleType.values()) {
                for (loc in listOf(Locale.CHINA, Locale.ENGLISH)) {
                    val preview = TemplatePresets.renderPreview(preset, sample, deviceNameOverride = "", locale = loc)
                    assertFalse("Dangling [] in title (${preset.id}/$sample/$loc): ${preview.title}", preview.title.startsWith("[]"))
                    assertFalse("Trailing · in title (${preset.id}/$sample/$loc): ${preview.title}", preview.title.endsWith("·"))
                    assertFalse("Double · in body (${preset.id}/$sample/$loc): ${preview.body}", preview.body.contains("·  ·") || preview.body.contains("· ·"))
                    for (line in preview.body.split("\n")) {
                        assertFalse("Trailing · in line (${preset.id}/$sample/$loc): '$line'", line.trimEnd().endsWith("·"))
                        assertFalse("Leading · in line (${preset.id}/$sample/$loc): '$line'", line.trimStart().startsWith("·"))
                    }
                }
            }
        }
    }

    @Test
    fun renderPreview_englishLocale_usesEnglishFixturesAndLabels() {
        val otpFirst = TemplatePresets.findById(TemplatePresets.PRESET_OTP_FIRST)!!
        val structured = TemplatePresets.findById(TemplatePresets.PRESET_STRUCTURED_CARD)!!
        val ops = TemplatePresets.findById(TemplatePresets.PRESET_OPS_DETAIL)!!

        val smsOtpEn = TemplatePresets.renderPreview(otpFirst, SampleType.SMS_OTP, locale = Locale.ENGLISH)
        assertEquals("Code 649208 · 106980001234", smsOtpEn.title)
        assertEquals("649208", smsOtpEn.verifyCode)
        assertTrue(smsOtpEn.body.contains("Chase Bank"))
        assertTrue(smsOtpEn.body.contains("09:41 · Backup Phone"))

        val structuredEn = TemplatePresets.renderPreview(structured, SampleType.APP_WECHAT, locale = Locale.ENGLISH)
        assertEquals("[App] WeChat · Liam", structuredEn.title)
        assertTrue(structuredEn.body.contains("Source: WeChat · Liam"))
        assertTrue(structuredEn.body.contains("Time: "))
        assertTrue(structuredEn.body.contains("Info: Backup Phone · 09:41"))
        assertFalse("English structured preview must not contain Chinese labels", structuredEn.body.contains("来源："))

        val opsEn = TemplatePresets.renderPreview(ops, SampleType.MISSED_CALL, locale = Locale.ENGLISH)
        assertEquals("[Backup Phone] Call · Missed Call · Alex Chen", opsEn.title)
        assertTrue(opsEn.body.contains("Status: Backup Phone · 86% - Charging · WIFI"))

        // English preset body must still be detected by detectPresetId
        assertEquals(
            TemplatePresets.PRESET_STRUCTURED_CARD,
            TemplatePresets.detectPresetId(
                enableSmsTemplate = true,
                titleTemplate = structured.titleTemplate,
                bodyTemplate = structured.bodyTemplateForLocale(Locale.ENGLISH)
            )
        )
        assertTrue(
            TemplatePresets.getRuleBodyTemplate(TemplatePresets.PRESET_STRUCTURED_CARD, "sms", Locale.ENGLISH)
                .contains("Source:")
        )
    }

    @Test
    fun ruleBodyTemplates_returnTypeSpecificExplicitTemplates() {
        val smsMinimal = TemplatePresets.getRuleBodyTemplate(TemplatePresets.PRESET_MINIMAL_BARK, "sms")
        val callStructured = TemplatePresets.getRuleBodyTemplate(TemplatePresets.PRESET_STRUCTURED_CARD, "call")
        val appMinimal = TemplatePresets.getRuleBodyTemplate(TemplatePresets.PRESET_MINIMAL_BARK, "app")

        assertTrue(smsMinimal.contains(TemplateTags.TAG_CARD_SLOT))
        assertTrue(callStructured.contains(TemplateTags.TAG_CALL_TYPE))
        assertTrue(callStructured.contains(TemplateTags.TAG_PHONE_AREA))
        assertTrue(appMinimal.contains(TemplateTags.TAG_APP_NAME))
    }

    @Test
    fun msgViewModel_unifiedAllTypeAndParameterizedFilterQueries() {
        assertTrue(MsgViewModel.isAllType(MsgViewModel.TYPE_ALL))
        assertTrue(MsgViewModel.isAllType(""))
        assertFalse(MsgViewModel.isAllType("sms"))
        assertFalse(MsgViewModel.isAllType("call"))
        assertFalse(MsgViewModel.isAllType("app"))

        // Unified "all" query with search, sim_slot, forward_status, and single-quote input
        val filter = mapOf<String, Any>(
            "from" to "O'Brien",
            "content" to "验证码",
            "sim_slot" to 0,
            "forward_status" to listOf(0, 2)
        )
        val (allSql, allArgs) = MsgViewModel.buildFilteredQuerySpec(
            selectPrefix = "SELECT * FROM Msg",
            type = MsgViewModel.TYPE_ALL,
            filter = filter,
            orderBy = "ORDER BY id DESC"
        )
        assertTrue(allSql.startsWith("SELECT * FROM Msg WHERE 1 = 1"))
        assertFalse("Unified all query must not filter Logs subquery by type", allSql.contains("WHERE type = ?"))
        assertTrue(allSql.contains("SELECT DISTINCT msg_id FROM Logs WHERE forward_status IN (?,?)"))
        assertTrue(allSql.endsWith("ORDER BY id DESC"))
        assertEquals(listOf("%O'Brien%", "%验证码%", 0, 0, 2), allArgs.toList())

        // Single-type query ("sms") binds type on both Msg and Logs subquery
        val (smsSql, smsArgs) = MsgViewModel.buildFilteredQuerySpec(
            selectPrefix = "SELECT * FROM Msg",
            type = "sms",
            filter = mapOf("forward_status" to listOf(2)),
            orderBy = "ORDER BY id DESC"
        )
        assertTrue(smsSql.startsWith("SELECT * FROM Msg WHERE type = ?"))
        assertTrue(smsSql.contains("SELECT DISTINCT msg_id FROM Logs WHERE type = ? AND forward_status IN (?)"))
        assertEquals(listOf("sms", "sms", 2), smsArgs.toList())
    }
}
