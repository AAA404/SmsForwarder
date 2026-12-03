package cn.ppps.forwarder.utils

import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.database.ext.ConvertersSenderList
import cn.ppps.forwarder.database.repository.SenderRepository
import cn.ppps.forwarder.entity.BatterySnapshotValues
import cn.ppps.forwarder.entity.CloneInfo
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.TemplateRenderContext
import cn.ppps.forwarder.receiver.SmsReceiver
import cn.ppps.forwarder.utils.sender.EmailUtils
import cn.ppps.forwarder.utils.sender.TelegramUtils
import cn.ppps.forwarder.utils.sender.WebhookUtils
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.InvalidClassException
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class BugFixRegressionTest {

    private fun sampleDate(): Date = Date(1764812460000L)

    // ---- 1. MsgInfo Single-Pass Template Engine & Separator Protection ----

    @Test
    fun msgInfo_singlePass_preventsCascadingTemplateInjectionAndSideEffects() {
        val ipCalls = AtomicInteger(0)
        val batteryCalls = AtomicInteger(0)
        val phoneAreaCalls = AtomicInteger(0)

        val ctx = TemplateRenderContext(
            deviceName = { "MySecretPhone" },
            ipAddresses = {
                ipCalls.incrementAndGet()
                listOf("10.0.0.42")
            },
            batterySnapshot = {
                batteryCalls.incrementAndGet()
                BatterySnapshotValues(pct = "99%", info = "99% charging", infoSimple = "99%")
            },
            phoneArea = {
                phoneAreaCalls.incrementAndGet()
                "Beijing"
            },
            contactName = { "Alice" }
        )

        val maliciousContent = "Attack payload: {{IPV4}} {{BATTERY_INFO}} {{DEVICE_NAME}} {{PHONE_AREA}} {{MSG}}"
        val msg = MsgInfo("sms", "10086", maliciousContent, sampleDate(), "SIM1", 0, 1)

        val rendered = msg.replaceTemplate("From={{FROM}}\nBody={{SMS}}", renderContext = ctx)
        assertEquals("From=10086\nBody=$maliciousContent", rendered)
        assertEquals("Untrusted SMS body must never trigger IP lookup", 0, ipCalls.get())
        assertEquals("Untrusted SMS body must never trigger battery lookup", 0, batteryCalls.get())
        assertEquals("Untrusted SMS body must never trigger HTTP phoneArea lookup", 0, phoneAreaCalls.get())
    }

    @Test
    fun msgInfo_preservesLiteralNullInJsonTemplatesAndMiddleDotInSmsBody() {
        val (_, baseCtx) = TemplatePresets.buildSample(SampleType.SMS_OTP, locale = Locale.CHINA)
        val msg = MsgInfo(
            type = "sms",
            from = "10086",
            content = "【3·15消费维权】史蒂夫·乔布斯提醒您，A · A 与 nullable 字段原样保留。",
            date = sampleDate(),
            simInfo = "SIM1_移动",
            simSlot = 0,
            subId = 1
        )

        // Literal JSON null must NOT be stripped by .replace("null", "")
        val jsonTemplate = """{"extra": null, "note": "nullable", "msg": "{{MSG}}"}"""
        val jsonRendered = msg.getContentFromJson(jsonTemplate, renderContext = baseCtx)
        assertTrue(jsonRendered.contains("\"extra\": null"))
        assertTrue(jsonRendered.contains("\"note\": \"nullable\""))

        // Body middle dots (3·15, 史蒂夫·乔布斯, A · A) must survive cleanDanglingSeparators untouched
        val renderedBody = msg.replaceTemplate("{{MSG}}\n{{SHORT_TIME}} · {{DEVICE_NAME}}", renderContext = baseCtx.copy(deviceName = { "" }))
        assertTrue(renderedBody.startsWith("【3·15消费维权】史蒂夫·乔布斯提醒您，A · A 与 nullable 字段原样保留。\n"))
        assertFalse("Dangling template separator after empty deviceName must be cleaned", renderedBody.endsWith("·"))

        // Contact name with Chinese middle dot next to blank deviceName preserves the name's · while trimming dangling ·
        val contactCtx = baseCtx.copy(contactName = { "史蒂夫·乔布斯" }, deviceName = { "" })
        val titleRendered = msg.replaceTemplate("{{CONTACT_NAME}} · {{DEVICE_NAME}}", renderContext = contactCtx)
        assertEquals("史蒂夫·乔布斯", titleRendered)
    }

    @Test
    fun msgInfo_caseInsensitiveTagRegexAndSafeDollarReplacement() {
        val msg = MsgInfo("sms", "10086", "Code 649208 price USD100", sampleDate(), "SIM1", 0, 1)
        val (_, ctx) = TemplatePresets.buildSample(SampleType.SMS_OTP, locale = Locale.CHINA)

        // Lowercase inline tag regex must match
        assertEquals("649208", msg.replaceTemplate("{{msg###.*?(\\d{6}).*===$1}}", renderContext = ctx))

        // Literal $100 in regexReplace must not throw or discard previous lines (also verifies CRLF & blank line handling)
        val rendered = msg.replaceTemplate(
            template = "{{MSG}}",
            regexReplace = "Code===OTP\r\n\r\nUSD100===$100",
            renderContext = ctx
        )
        assertEquals("OTP 649208 price $100", rendered)
    }

    // ---- 2. ConvertersSenderList & SenderRepository Ordering ----

    @Test
    fun convertersSenderList_handlesEmptyBlankAndMalformedStringsWithoutCrashing() {
        assertEquals(emptyList<Long>(), ConvertersSenderList.parseSenderIds(null))
        assertEquals(emptyList<Long>(), ConvertersSenderList.parseSenderIds(""))
        assertEquals(emptyList<Long>(), ConvertersSenderList.parseSenderIds("   "))
        assertEquals(listOf(1L), ConvertersSenderList.parseSenderIds("1,"))
        assertEquals(listOf(12L, 1L, 2L), ConvertersSenderList.parseSenderIds(" 12 , 1 , , bad , 2 "))
    }

    @Test
    fun senderRepository_sortSendersByIds_avoidsSubstringCollision() {
        val s1 = Sender(id = 1L, type = TYPE_WEBHOOK, name = "S1", jsonSetting = "{}")
        val s2 = Sender(id = 2L, type = TYPE_WEBHOOK, name = "S2", jsonSetting = "{}")
        val s12 = Sender(id = 12L, type = TYPE_WEBHOOK, name = "S12", jsonSetting = "{}")

        // SQLite returns [1, 2, 12]; rule requested order [12, 1, 2]
        val sorted = SenderRepository.sortSendersByIds(listOf(s1, s2, s12), listOf(12L, 1L, 2L))
        assertEquals(listOf(12L, 1L, 2L), sorted.map { it.id })
    }

    // ---- 3. DataProvider Silent Period Including 24:00 (Index 144) ----

    @Test
    fun dataProvider_silentPeriodEndingAt2400_andCrossMidnight_andBoundsGuard() {
        // 22:00 (132) ~ 24:00 (144)
        assertTrue(DataProvider.isTimeInPeriod(132, 144, 22, 0))
        assertTrue(DataProvider.isTimeInPeriod(132, 144, 23, 59))
        assertFalse(DataProvider.isTimeInPeriod(132, 144, 21, 59))
        assertFalse(DataProvider.isTimeInPeriod(132, 144, 0, 0))

        // Full day 00:00 (0) ~ 24:00 (144)
        assertTrue(DataProvider.isTimeInPeriod(0, 144, 0, 0))
        assertTrue(DataProvider.isTimeInPeriod(0, 144, 12, 30))
        assertTrue(DataProvider.isTimeInPeriod(0, 144, 23, 59))

        // Cross-midnight 23:00 (138) ~ 07:00 (42)
        assertTrue(DataProvider.isTimeInPeriod(138, 42, 23, 30))
        assertTrue(DataProvider.isTimeInPeriod(138, 42, 6, 59))
        assertFalse(DataProvider.isTimeInPeriod(138, 42, 7, 0))
        assertFalse(DataProvider.isTimeInPeriod(138, 42, 12, 0))

        // Equal indices or out-of-bounds indices return false cleanly
        assertFalse(DataProvider.isTimeInPeriod(60, 60, 10, 0))
        assertFalse(DataProvider.isTimeInPeriod(-1, 144, 10, 0))
        assertFalse(DataProvider.isTimeInPeriod(0, 145, 10, 0))
    }

    // ---- 4. SharedPreference Safe Serialization & ObjectInputStream Allowlist ----

    @Test
    fun sharedPreference_typedJsonRoundTrip_andLegacyAllowlistRejectsArbitraryClasses() {
        val original = mapOf<String, Any>(
            "str" to "hello",
            "intVal" to 42,
            "longVal" to 9876543210123L,
            "boolVal" to true,
            "floatVal" to 3.5f,
            "setVal" to setOf("a", "b")
        )
        val exported = SharedPreference.exportMapToJson(original)
        assertTrue(exported.startsWith("JSON_V1:"))
        val imported = SharedPreference.parseImportData(exported)
        assertEquals("hello", imported["str"])
        assertEquals(42, imported["intVal"])
        assertEquals(9876543210123L, imported["longVal"])
        assertEquals(true, imported["boolVal"])
        assertEquals(3.5f, imported["floatVal"])
        assertEquals(setOf("a", "b"), imported["setVal"])

        // Legacy serialized HashMap of primitives still imports cleanly
        val legacyMap = HashMap<String, Any>().apply {
            put("k", "v")
            put("n", 7)
        }
        val legacyEncoded = SharedPreference.serialize(legacyMap)
        val legacyParsed = SharedPreference.parseImportData(legacyEncoded)
        assertEquals("v", legacyParsed["k"])
        assertEquals(7, legacyParsed["n"])

        // Disallowed class (java.io.File) in serialized payload MUST be blocked with InvalidClassException
        val maliciousEncoded = SharedPreference.serialize(File("/etc/passwd"))
        try {
            SharedPreference.parseImportData(maliciousEncoded)
            fail("Expected InvalidClassException for disallowed class in legacy deserialization")
        } catch (_: InvalidClassException) {
            // Expected
        }
    }

    @Test
    fun backupUtils_validateAndPrepareRestore_rejectsMissingSenderFkAndHandlesGsonNulls() {
        // Missing FK senderId must throw before any DB mutation occurs
        val brokenRule = Rule(
            id = 1L,
            type = "sms",
            filed = FILED_TRANSPOND_ALL,
            check = CHECK_IS,
            value = "",
            senderId = 999L,
            senderList = emptyList()
        )
        val brokenClone = CloneInfo(versionCode = 56, settings = "", senderList = emptyList(), ruleList = listOf(brokenRule))
        try {
            BackupUtils.validateAndPrepareRestore(brokenClone)
            fail("Expected IllegalArgumentException for missing Rule.senderId foreign key")
        } catch (_: IllegalArgumentException) {
            // Expected
        }

        // Valid backup deserialized via Gson with omitted Kotlin non-null fields sanitizes cleanly
        val sparseJson = """
            {
              "version_code": 56,
              "sender_list": [{"id": 5, "type": 3, "status": 1}],
              "rule_list": [{"id": 10, "senderId": 5, "status": 1}]
            }
        """.trimIndent()
        val parsed = Gson().fromJson(sparseJson, CloneInfo::class.java)
        val prepared = BackupUtils.validateAndPrepareRestore(parsed)
        assertEquals(1, prepared.senders.size)
        assertEquals(1, prepared.rules.size)
        assertEquals(5L, prepared.rules[0].senderId)
        assertEquals(listOf(5L), prepared.rules[0].senderList.map { it.id })
        assertEquals("", prepared.rules[0].title)
        assertEquals("", prepared.rules[0].silentDayOfWeek)
    }

    // ---- 5. TelegramUtils MarkdownV2 & HTML Encoding ----

    @Test
    fun telegramUtils_escapeMarkdownV2_escapesAll18ReservedCharsAndBackslash() {
        val raw = """a_b*c[d](e)~f`g>h#i+j-k=l|m{n}o.p!q\r"""
        val escaped = TelegramUtils.escapeMarkdownV2(raw)
        assertEquals("""a\_b\*c\[d\]\(e\)\~f\`g\>h\#i\+j\-k\=l\|m\{n\}o\.p\!q\\r""", escaped)
        assertEquals("&lt;#&gt; A&amp;B &quot;ok&quot;", TelegramUtils.htmlEncode("<#> A&B \"ok\""))
    }

    // ---- 6. WebhookUtils GET / Sign / Text / Form Fixes ----

    @Test
    fun webhookUtils_fixesGetDefaultUrl_singleSignEncoding_textBody_andFormAmpersands() {
        val msg = MsgInfo("sms", "100\"86", "AT&T url=https://a.com?x=1&y=2", sampleDate(), "SIM1", 0, 1)
        val receiveTimeTag = Regex("\\[receive_time(:(.*?))?]")

        // 1. Default GET URL must include ?from= and &content= on requestUrl
        val getUrl = WebhookUtils.buildDefaultGetUrl("https://example.com/hook", "10086", "hello", 12345L, "abc%2Bdef%3D")
        assertTrue(getUrl.startsWith("https://example.com/hook?from=10086&content=hello"))
        assertTrue(getUrl.contains("&sign=abc%2Bdef%3D"))
        assertFalse(getUrl.contains("hook&content"))

        // 2. Custom GET URL must NOT double-encode [sign]
        val customGet = WebhookUtils.buildCustomGetUrl(
            baseUrl = "https://example.com/hook",
            webParams = "ts=[timestamp]&sig=[sign]",
            msgInfo = msg,
            ruleTitle = "",
            from = "10086",
            content = "hi",
            orgContent = "hi",
            deviceMark = "dev",
            appVersion = "3.5.1",
            simInfo = "SIM1",
            receiveTimeTag = receiveTimeTag,
            timestamp = 12345L,
            encodedSign = "abc%2Bdef%3D",
            hasSecret = true
        )
        assertEquals("https://example.com/hook?ts=12345&sig=abc%2Bdef%3D", customGet)

        // 3. isText=true must not JSON-escape newlines; JSON mode must escape quotes in [from]
        val textBody = WebhookUtils.buildBodyPayload(
            webParams = "Line1\n{{MSG}}",
            isText = true,
            msgInfo = MsgInfo("sms", "10086", "hi\n\"world\"", sampleDate(), "SIM1"),
            ruleTitle = "",
            from = "10086",
            content = "hi\n\"world\"",
            orgContent = "hi\n\"world\"",
            deviceMark = "dev",
            appVersion = "3.5.1",
            simInfo = "SIM1",
            receiveTimeTag = receiveTimeTag,
            timestamp = 1L,
            sign = ""
        )
        assertEquals("Line1\nhi\n\"world\"", textBody)

        val jsonBody = WebhookUtils.buildBodyPayload(
            webParams = """{"from":"[from]","msg":"[msg]"}""",
            isText = false,
            msgInfo = msg,
            ruleTitle = "",
            from = "100\"86",
            content = "hello",
            orgContent = "hello",
            deviceMark = "dev",
            appVersion = "3.5.1",
            simInfo = "SIM1",
            receiveTimeTag = receiveTimeTag,
            timestamp = 1L,
            sign = ""
        )
        assertEquals("""{"from":"100\"86","msg":"hello"}""", jsonBody)

        // 4. Form POST splits & BEFORE expanding {{MSG}}, preserving & and = inside SMS body
        val formPairs = WebhookUtils.buildFormParams(
            webParams = "from={{FROM}}&body={{MSG}}&sign=[sign]",
            msgInfo = msg,
            ruleTitle = "",
            from = msg.from,
            content = msg.content,
            orgContent = msg.content,
            deviceMark = "dev",
            appVersion = "3.5.1",
            simInfo = "SIM1",
            receiveTimeTag = receiveTimeTag,
            timestamp = 1L,
            rawSign = "abc+def="
        )
        assertEquals(3, formPairs.size)
        assertEquals("body" to "AT&T url=https://a.com?x=1&y=2", formPairs[1])
        assertEquals("sign" to "abc+def=", formPairs[2])
    }

    // ---- 7. RuleLine English "and"/"or", Blank Guard, and CHECK_REGEX No-Split ----

    @Test
    fun ruleLine_acceptsEnglishAndOr_handlesBlankInput_andPreservesRegexOperators() {
        val msg = MsgInfo("sms", "10086", "code 649208 ok", sampleDate(), "SIM1", 0, 1)

        // Blank / null rule lines return false cleanly (no NPE)
        assertFalse(RuleLineUtils.checkRuleLines(msg, null))
        assertFalse(RuleLineUtils.checkRuleLines(msg, ""))
        assertFalse(RuleLineUtils.checkRuleLines(msg, "   \n  "))

        // English "and" / "or" conjunctions work alongside Chinese field/check tokens
        val ruleText = """
            and 是 手机号 相等 10086
             and 是 短信内容 包含 649208
             or 是 手机号 相等 99999
        """.trimIndent()
        assertTrue(RuleLineUtils.checkRuleLines(msg, ruleText))

        // Rule with CHECK_REGEX containing || must NOT be split as boolean OR
        val regexRule = Rule(
            id = 1L,
            type = "sms",
            filed = FILED_MSG_CONTENT,
            check = CHECK_REGEX,
            value = "a\\|\\|b",
            senderId = 1L,
            senderList = emptyList()
        )
        assertTrue(regexRule.checkMsg(MsgInfo("sms", "10086", "match a||b here", sampleDate(), "SIM1")))
        assertFalse(regexRule.checkMsg(MsgInfo("sms", "10086", "only a here", sampleDate(), "SIM1")))
    }

    // ---- 8. SendDispatcher Dedup 0L Sentinel, HistoryUtils Prune, WorkManager 10KB Guard ----

    @Test
    fun sendDispatcher_sameMillisecondDedup_historyPruning_andWorkDataSizeGuard() {
        // 0L sentinel (never seen) -> not duplicate; same-ms timestamp -> IS duplicate!
        assertFalse(DefaultForwardingEnvironment.isDuplicateTimestamp(0L, 1000L, 5000L))
        assertTrue(DefaultForwardingEnvironment.isDuplicateTimestamp(1000L, 1000L, 5000L))
        assertTrue(DefaultForwardingEnvironment.isDuplicateTimestamp(1000L, 6000L, 5000L))
        assertFalse(DefaultForwardingEnvironment.isDuplicateTimestamp(1000L, 6001L, 5000L))

        // HistoryUtils pruning evicts expired entries and enforces maxEntries
        val now = 100_000L
        val entries = mapOf(
            "expired" to 10_000L,
            "fresh1" to 95_000L,
            "fresh2" to 97_000L,
            "fresh3" to 99_000L
        )
        val toRemove = HistoryUtils.findKeysToPrune(entries, nowMillis = now, ttlMillis = 10_000L, maxEntries = 2)
        assertEquals(setOf("expired", "fresh1"), toRemove)

        // WorkManager Data 10KB protection: 24KB Chinese SMS is safely truncated below 8000 bytes
        val hugeContent = "中文短信内容测试".repeat(1000) // ~24KB UTF-8
        val hugeMsg = MsgInfo("sms", "10086", hugeContent, sampleDate(), "SIM1")
        val safeJson = DefaultForwardingEnvironment.buildSafeMsgInfoJson(Gson(), hugeMsg)
        assertTrue("Safe JSON must stay under 8000 bytes, got ${safeJson.toByteArray(Charsets.UTF_8).size}",
            safeJson.toByteArray(Charsets.UTF_8).size <= DefaultForwardingEnvironment.MAX_WORK_DATA_PAYLOAD_BYTES)
        val roundTripped = Gson().fromJson(safeJson, MsgInfo::class.java)
        assertTrue(roundTripped.content.endsWith("...[truncated]"))
    }

    // ---- 9. SmsReceiver, PhoneUtils, and EmailUtils Helpers ----

    @Test
    fun smsReceiver_phoneUtils_andEmailUtils_regressions() {
        assertTrue(SmsReceiver.isSupportedSmsAction("android.provider.OppoSpeechAssist.SMS_RECEIVED"))
        assertFalse(SmsReceiver.isSupportedSmsAction("com.evil.SPOOFED_SMS"))

        assertEquals(0, SmsReceiver.resolveCustomSimSlot(subscription = 2, subidSim1 = 2, subidSim2 = 5))
        assertEquals(1, SmsReceiver.resolveCustomSimSlot(subscription = 5, subidSim1 = 2, subidSim2 = 5))
        assertEquals(-1, SmsReceiver.resolveCustomSimSlot(subscription = -1, subidSim1 = 2, subidSim2 = 5))
        assertEquals(-1, SmsReceiver.resolveCustomSimSlot(subscription = 9, subidSim1 = 2, subidSim2 = 0))

        // +86 must NOT strip the leading '1' of 13800138000
        assertEquals("13800138000", PhoneUtils.normalizePhoneForContactLookup("+8613800138000"))
        assertEquals("13800138000", PhoneUtils.normalizePhoneForContactLookup("+86 138-0013-8000"))
        assertEquals("4155550100", PhoneUtils.normalizePhoneForContactLookup("+1 (415) 555-0100"))
        assertEquals("91234567", PhoneUtils.normalizePhoneForContactLookup("+852 9123 4567"))

        // Email HTML body escapes <#> Google SMS Retriever tag and preserves line breaks
        assertEquals("&lt;#&gt; Code &amp; 123456<br>Line2", EmailUtils.formatHtmlBody("<#> Code & 123456\r\nLine2"))
    }
}
