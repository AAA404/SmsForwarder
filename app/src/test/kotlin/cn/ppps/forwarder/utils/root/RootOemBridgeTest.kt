package cn.ppps.forwarder.utils.root

import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class RootOemBridgeTest {

    private val pkg = "cn.ppps.forwarder"
    private val workDir = "/data/user_de/0/cn.ppps.forwarder/files/root_keepalive"

    private data class RecordedCall(
        val authority: String,
        val method: String,
        val userId: Int
    )

    private class FakeProviderCaller(
        private val handler: (authority: String, method: String, userId: Int) -> Bundle? = { _, _, _ -> Bundle() }
    ) : ExternalProviderCaller {
        val calls = mutableListOf<RecordedCall>()

        override fun call(
            authority: String,
            method: String,
            arg: String?,
            extras: Bundle?,
            userId: Int
        ): Bundle? {
            calls += RecordedCall(authority, method, userId)
            return handler(authority, method, userId)
        }
    }

    private class FakeFileSystem(
        dirs: Set<String> = emptySet(),
        files: Map<String, String> = emptyMap()
    ) : OemFileReader, OemFileWriter {
        val dirSet = dirs.toMutableSet()
        val fileMap = files.toMutableMap()
        val writes = mutableListOf<Pair<String, String>>()
        val deletes = mutableListOf<String>()

        override fun isDirectory(path: String): Boolean = path in dirSet
        override fun readTextIfExists(path: String): String? = fileMap[path]

        override fun writeTextInPlace(path: String, content: String): Boolean {
            fileMap[path] = content
            writes += path to content
            return true
        }

        override fun deleteIfExists(path: String): Boolean {
            fileMap.remove(path)
            deletes += path
            return true
        }
    }

    private class FakeOplusCommonConfig(
        var hansKeepAliveSupported: Boolean = true,
        var liveHansKeepAliveQuery: Boolean? = null,
        var liveBgProtectList: List<String>? = null
    ) : OplusCommonConfigBridge {
        val hansKeepAliveCalls = mutableListOf<Pair<String, Boolean>>()
        val bgProtectListPuts = mutableListOf<List<String>>()

        override fun setHansKeepAlive(packageName: String, keepAlive: Boolean): Boolean {
            hansKeepAliveCalls += packageName to keepAlive
            return hansKeepAliveSupported
        }

        override fun queryHansKeepAlive(packageName: String): Boolean? = liveHansKeepAliveQuery

        override fun putBackgroundProtectList(allowList: List<String>): Boolean {
            bgProtectListPuts += allowList
            if (hansKeepAliveSupported) {
                liveBgProtectList = allowList
            }
            return hansKeepAliveSupported
        }

        override fun getBackgroundProtectList(): List<String>? = liveBgProtectList
    }

    private class FakeDeviceIdle(
        var whitelisted: Boolean? = false
    ) : DeviceIdleBridge {
        val actions = mutableListOf<String>()

        override fun isPowerSaveWhitelistApp(packageName: String): Boolean? = whitelisted

        override fun removePowerSaveWhitelistApp(packageName: String): Boolean {
            actions += "remove:$packageName"
            whitelisted = false
            return true
        }

        override fun addPowerSaveWhitelistApp(packageName: String): Boolean {
            actions += "add:$packageName"
            whitelisted = true
            return true
        }
    }

    private fun runAndCapture(
        args: Array<String>,
        caller: ExternalProviderCaller,
        fs: FakeFileSystem = FakeFileSystem(),
        commonConfig: OplusCommonConfigBridge = FakeOplusCommonConfig(hansKeepAliveSupported = false),
        deviceIdle: DeviceIdleBridge = FakeDeviceIdle(whitelisted = null),
        bootId: String? = "boot-uuid-1",
        sleeps: MutableList<Long> = mutableListOf()
    ): Pair<Int, String> {
        val baos = ByteArrayOutputStream()
        val ps = PrintStream(baos, true, Charsets.UTF_8.name())
        val code = RootOemBridge.runCommand(
            args = args,
            caller = caller,
            fileReader = fs,
            out = ps,
            fileWriter = fs,
            commonConfig = commonConfig,
            deviceIdle = deviceIdle,
            bootIdProvider = { bootId },
            sleeper = { sleeps += it }
        )
        return code to baos.toString(Charsets.UTF_8.name())
    }

    @Test
    fun containsPackageToken_matchesWholePackageAndRejectsPrefixCollisions() {
        val xml = """
            <gs>
                <p att="cn.ppps.forwarder" />
                <p att="com.tencent.mm" />
            </gs>
        """.trimIndent()
        assertTrue(RootOemBridge.containsPackageToken(xml, "cn.ppps.forwarder"))
        assertTrue(RootOemBridge.containsPackageToken("<pkg>cn.ppps.forwarder</pkg>", "cn.ppps.forwarder"))
        assertTrue(RootOemBridge.containsPackageToken("com.a\ncn.ppps.forwarder\ncom.b", "cn.ppps.forwarder"))

        // Prefix/suffix collisions must NOT falsely match
        assertFalse(RootOemBridge.containsPackageToken("<p att=\"cn.ppps.forwarder.debug\" />", "cn.ppps.forwarder"))
        assertFalse(RootOemBridge.containsPackageToken("<p att=\"my.cn.ppps.forwarder\" />", "cn.ppps.forwarder"))
        assertFalse(RootOemBridge.containsPackageToken("", "cn.ppps.forwarder"))
    }

    @Test
    fun parseAndSerializeAllowProhibitXml_preservesAllSectionsAndMatchesBatteryApkSchema() {
        val input = """
            <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <gs>
                <filter-name>allow_prohibit</filter-name>
                <allow>com.tencent.mm</allow>
                <allow>cn.ppps.forwarder</allow>
                <allow>com.tencent.mm</allow>
                <prohibit>com.bad.app</prohibit>
                <intelligent>com.auto.app</intelligent>
            </gs>
        """.trimIndent()

        val parsed = RootOemBridge.parseAllowProhibitXml(input)
        assertEquals(listOf("com.tencent.mm", "cn.ppps.forwarder"), parsed.allow)
        assertEquals(listOf("com.bad.app"), parsed.prohibit)
        assertEquals(listOf("com.auto.app"), parsed.intelligent)

        val serialized = RootOemBridge.serializeAllowProhibitXml(parsed)
        assertTrue(serialized.contains("<filter-name>allow_prohibit</filter-name>"))
        assertTrue(serialized.contains("<allow>com.tencent.mm</allow>"))
        assertTrue(serialized.contains("<allow>cn.ppps.forwarder</allow>"))
        assertTrue(serialized.contains("<prohibit>com.bad.app</prohibit>"))
        assertTrue(serialized.contains("<intelligent>com.auto.app</intelligent>"))
        assertEquals(parsed, RootOemBridge.parseAllowProhibitXml(serialized))
    }

    @Test
    fun evaluateOplusBackgroundAllowed_respectsProhibitAndBpmPrecedence() {
        // Explicit prohibit always wins
        assertFalse(
            RootOemBridge.evaluateOplusBackgroundAllowed(
                inAllowList = true,
                inProhibitList = true,
                bpmFilePresent = true,
                inBpmWhitelist = true,
                inPowerControlWhitelist = true
            )
        )
        // When bpm.xml exists, bpm.xml is authoritative alongside allow_list (not stale power_control_white_list)
        assertTrue(
            RootOemBridge.evaluateOplusBackgroundAllowed(
                inAllowList = false,
                inProhibitList = false,
                bpmFilePresent = true,
                inBpmWhitelist = true,
                inPowerControlWhitelist = false
            )
        )
        assertFalse(
            RootOemBridge.evaluateOplusBackgroundAllowed(
                inAllowList = false,
                inProhibitList = false,
                bpmFilePresent = true,
                inBpmWhitelist = false,
                inPowerControlWhitelist = true
            )
        )
        // When bpm.xml does not exist yet, fall back to allow_list || power_control_white_list
        assertTrue(
            RootOemBridge.evaluateOplusBackgroundAllowed(
                inAllowList = false,
                inProhibitList = false,
                bpmFilePresent = false,
                inBpmWhitelist = false,
                inPowerControlWhitelist = true
            )
        )
        assertTrue(
            RootOemBridge.evaluateOplusBackgroundAllowed(
                inAllowList = true,
                inProhibitList = false,
                bpmFilePresent = false,
                inBpmWhitelist = false,
                inPowerControlWhitelist = false
            )
        )
    }

    @Test
    fun runCommand_oplusKeepAliveRegistersHansKeepAliveAndRecordsBootMarker() {
        val fs = FakeFileSystem(dirs = setOf(workDir))
        val config = FakeOplusCommonConfig(hansKeepAliveSupported = true)

        val (code, out) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_KEEPALIVE, pkg, "0", workDir),
            caller = FakeProviderCaller(),
            fs = fs,
            commonConfig = config,
            bootId = "boot-abc-123"
        )
        assertEquals(0, code)
        assertTrue(out.contains("SMSF_OEM_HANS_KA=1"))
        assertEquals(listOf(pkg to true), config.hansKeepAliveCalls)
        assertEquals("boot-abc-123\n", fs.fileMap["$workDir/${RootKeepAliveConstants.OEM_HANS_KA_BOOT_FILE}"])

        // Non-OPlus device (OplusCommonConfig unavailable) -> exit 1, SMSF_OEM_HANS_KA=0
        val unsupported = FakeOplusCommonConfig(hansKeepAliveSupported = false)
        val (failCode, failOut) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_KEEPALIVE, pkg, "0", workDir),
            caller = FakeProviderCaller(),
            fs = FakeFileSystem(),
            commonConfig = unsupported
        )
        assertEquals(1, failCode)
        assertTrue(failOut.contains("SMSF_OEM_HANS_KA=0"))
    }

    @Test
    fun runCommand_oplusAllowFullColorOsParityPurgesInvalidDozeRetriesColdBindAndSyncsAllowXml() {
        val bpmPath = "/data/oplus/os/bpm/bpm.xml"
        val allowXmlPath = "/data/oplus/os/battery/allow_prohibit_app.xml"
        val fs = FakeFileSystem(
            dirs = setOf("/data/oplus/os/battery", "/data/oplus/os/bpm", workDir),
            files = mapOf(
                bpmPath to "<gs><p att=\"com.tencent.mm\"/></gs>",
                allowXmlPath to """
                    <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
                    <gs>
                        <filter-name>allow_prohibit</filter-name>
                        <allow>com.tencent.mm</allow>
                        <prohibit>$pkg</prohibit>
                        <intelligent>com.other.app</intelligent>
                    </gs>
                """.trimIndent(),
                RootOemBridge.INVALID_DOZE_WHITELIST_FILE to "<gs><wl>$pkg</wl></gs>"
            )
        )
        val config = FakeOplusCommonConfig(hansKeepAliveSupported = true)
        val deviceIdle = FakeDeviceIdle(whitelisted = true)
        val sleeps = mutableListOf<Long>()
        var addPowerCalls = 0
        val caller = FakeProviderCaller { authority, method, _ ->
            if (authority == RootOemBridge.AUTHORITY_OPLUS_POWER && method == RootOemBridge.METHOD_POWER_ADD_WHITELIST) {
                addPowerCalls++
                // Simulate 1st call missing cold RemoteGuardElfService bind, 2nd call updating bpm.xml
                if (addPowerCalls == 2) {
                    fs.fileMap[bpmPath] = "<gs><p att=\"com.tencent.mm\"/><p att=\"$pkg\"/></gs>"
                }
            }
            Bundle()
        }

        val (code, out) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_ALLOW, pkg, "0", workDir),
            caller = caller,
            fs = fs,
            commonConfig = config,
            deviceIdle = deviceIdle,
            bootId = "boot-xyz",
            sleeps = sleeps
        )

        assertEquals(0, code)
        assertTrue(out.contains("SMSF_OEM_HANS_KA=1"))
        assertTrue(out.contains("SMSF_OEM_OPLUS_ALLOW=1"))
        assertTrue(out.contains("SMSF_OEM_OPLUS_STARTUP=1"))

        // 1. HANS keep-alive registered & boot marker recorded
        assertEquals(listOf(pkg to true), config.hansKeepAliveCalls)
        assertEquals("boot-xyz\n", fs.fileMap["$workDir/${RootKeepAliveConstants.OEM_HANS_KA_BOOT_FILE}"])

        // 2. Stale Doze entry purged before power_control_add_white_list and re-added as safety net
        assertEquals(listOf("remove:$pkg", "add:$pkg"), deviceIdle.actions)

        // 3. Cold-bind retry fired once after 500ms wait because bpm.xml lacked pkg
        assertEquals(2, addPowerCalls)
        assertEquals(listOf(RootOemBridge.BPM_VERIFY_WAIT_MS, RootOemBridge.BPM_RETRY_WAIT_MS), sleeps)

        // 4. allow_prohibit_app.xml updated in-place preserving existing entries and moving pkg out of prohibit
        val updatedAllowLists = RootOemBridge.parseAllowProhibitXml(fs.fileMap[allowXmlPath]!!)
        assertEquals(listOf("com.tencent.mm", pkg), updatedAllowLists.allow)
        assertTrue(updatedAllowLists.prohibit.isEmpty())
        assertEquals(listOf("com.other.app"), updatedAllowLists.intelligent)

        // 5. OplusCommonConfig("background_protect_list") published with merged allow list
        assertEquals(listOf(listOf("com.tencent.mm", pkg)), config.bgProtectListPuts)

        // 6. StartupProvider also invoked
        assertTrue(
            caller.calls.contains(
                RecordedCall(RootOemBridge.AUTHORITY_OPLUS_STARTUP, RootOemBridge.METHOD_STARTUP_SET, 0)
            )
        )
        assertTrue(
            caller.calls.contains(
                RecordedCall(RootOemBridge.AUTHORITY_OPLUS_STARTUP, RootOemBridge.METHOD_STARTUP_SET_ASSOCIATE, 0)
            )
        )
    }

    @Test
    fun runCommand_oplusAllowSurvivesStartupProviderException() {
        val caller = FakeProviderCaller { authority, _, _ ->
            if (authority == RootOemBridge.AUTHORITY_OPLUS_STARTUP) {
                throw SecurityException("StartupProvider absent on global ROM")
            }
            Bundle()
        }
        val (code, out) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_ALLOW, pkg, "0"),
            caller = caller
        )
        assertEquals(0, code)
        assertTrue(out.contains("SMSF_OEM_OPLUS_ALLOW=1"))
        assertFalse(out.contains("SMSF_OEM_OPLUS_STARTUP=1"))
    }

    @Test
    fun runCommand_oplusRemoveReversesHansKeepAlivePowerWhitelistAndAllowXml() {
        val allowXmlPath = "/data/oplus/os/battery/allow_prohibit_app.xml"
        val markerPath = "$workDir/${RootKeepAliveConstants.OEM_HANS_KA_BOOT_FILE}"
        val fs = FakeFileSystem(
            dirs = setOf("/data/oplus/os/battery", workDir),
            files = mapOf(
                allowXmlPath to "<gs><filter-name>allow_prohibit</filter-name><allow>com.tencent.mm</allow><allow>$pkg</allow></gs>",
                markerPath to "boot-xyz\n"
            )
        )
        val config = FakeOplusCommonConfig(hansKeepAliveSupported = true)
        val caller = FakeProviderCaller()

        val (code, out) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_REMOVE, pkg, "10", workDir),
            caller = caller,
            fs = fs,
            commonConfig = config
        )
        assertEquals(0, code)
        assertTrue(out.contains("SMSF_OEM_HANS_KA=0"))
        assertTrue(out.contains("SMSF_OEM_OPLUS_REMOVE=1"))
        assertEquals(listOf(pkg to false), config.hansKeepAliveCalls)
        assertNull(fs.fileMap[markerPath])
        assertTrue(
            caller.calls.contains(
                RecordedCall(RootOemBridge.AUTHORITY_OPLUS_POWER, RootOemBridge.METHOD_POWER_REMOVE_WHITELIST, 10)
            )
        )
        val updated = RootOemBridge.parseAllowProhibitXml(fs.fileMap[allowXmlPath]!!)
        assertEquals(listOf("com.tencent.mm"), updated.allow)
        assertEquals(listOf(listOf("com.tencent.mm")), config.bgProtectListPuts)
    }

    @Test
    fun runCommand_oplusStatusReportsTruthfulBgInvalidDozeAndBootScopedHansKeepAlive() {
        val markerPath = "$workDir/${RootKeepAliveConstants.OEM_HANS_KA_BOOT_FILE}"

        // 1. Healthy ColorOS state: bpm.xml + allow_prohibit_app.xml + matching boot_id + clean invalid Doze
        val healthyFs = FakeFileSystem(
            dirs = setOf("/data/oplus/os/bpm", "/data/oplus/os/battery", workDir),
            files = mapOf(
                "/data/oplus/os/bpm/bpm.xml" to "<gs><p att=\"$pkg\"/></gs>",
                "/data/oplus/os/battery/allow_prohibit_app.xml" to "<gs><allow>$pkg</allow></gs>",
                RootOemBridge.INVALID_DOZE_WHITELIST_FILE to "<gs><wl>com.other.app</wl></gs>",
                markerPath to "boot-current\n"
            )
        )
        val (c1, o1) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_STATUS, pkg, "0", workDir),
            caller = FakeProviderCaller(),
            fs = healthyFs,
            bootId = "boot-current"
        )
        assertEquals(0, c1)
        assertTrue(o1.contains("SMSF_OEM_OPLUS_BG=1"))
        assertTrue(o1.contains("SMSF_OEM_INVALID_DOZE=0"))
        assertTrue(o1.contains("SMSF_OEM_HANS_KA=1"))

        // 2. Stale boot marker (device rebooted) + trapped in doze_wl_invalid.xml + absent from bpm.xml
        val degradedFs = FakeFileSystem(
            dirs = setOf("/data/oplus/os/bpm", workDir),
            files = mapOf(
                "/data/oplus/os/bpm/bpm.xml" to "<gs><p att=\"com.tencent.mm\"/></gs>",
                RootOemBridge.INVALID_DOZE_WHITELIST_FILE to "<gs><wl>$pkg</wl></gs>",
                markerPath to "boot-old\n"
            )
        )
        val (c2, o2) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_STATUS, pkg, "0", workDir),
            caller = FakeProviderCaller(),
            fs = degradedFs,
            bootId = "boot-new"
        )
        assertEquals(0, c2)
        assertTrue(o2.contains("SMSF_OEM_OPLUS_BG=0"))
        assertTrue(o2.contains("SMSF_OEM_INVALID_DOZE=1"))
        assertTrue(o2.contains("SMSF_OEM_HANS_KA=0"))

        // 3. Non-OPlus ROM (providers return null, no OPlus dirs/config) -> exit 1, emits nothing
        val nonOplusCaller = FakeProviderCaller { _, _, _ -> null }
        val (c3, o3) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_STATUS, pkg, "0", workDir),
            caller = nonOplusCaller,
            fs = FakeFileSystem(),
            commonConfig = FakeOplusCommonConfig(hansKeepAliveSupported = false)
        )
        assertEquals(1, c3)
        assertFalse(o3.contains("SMSF_OEM_OPLUS_BG"))
        assertFalse(o3.contains("SMSF_OEM_INVALID_DOZE"))
        assertFalse(o3.contains("SMSF_OEM_HANS_KA"))
    }

    @Test
    fun runCommand_rejectsInvalidArgsAndShellInjectionPackage() {
        val caller = FakeProviderCaller()
        assertEquals(1, runAndCapture(emptyArray(), caller).first)
        assertEquals(1, runAndCapture(arrayOf("oplus-allow"), caller).first)
        assertEquals(1, runAndCapture(arrayOf("oplus-allow", "bad;rm -rf /"), caller).first)
        assertEquals(1, runAndCapture(arrayOf("oplus-keepalive", pkg, "0", "/bad\npath"), caller).first)
        assertEquals(1, runAndCapture(arrayOf("unknown-cmd", pkg), caller).first)
        assertTrue(caller.calls.isEmpty())
    }

    @Test
    fun parseAndSerializeAllowProhibitXml_preservesUnknownOemTagsAndFilterName() {
        val input = """
            <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <gs>
                <filter-name>allow_prohibit_v2</filter-name>
                <version>20260401</version>
                <allow>com.tencent.mm</allow>
                <custom-flag enabled="true" />
                <prohibit>com.bad.app</prohibit>
                <intelligent>com.auto.app</intelligent>
            </gs>
        """.trimIndent()

        val parsed = RootOemBridge.parseAllowProhibitXml(input)
        assertEquals("allow_prohibit_v2", parsed.filterName)
        assertEquals(listOf("<version>20260401</version>", "<custom-flag enabled=\"true\" />"), parsed.extraLines)

        val serialized = RootOemBridge.serializeAllowProhibitXml(parsed)
        assertTrue(serialized.contains("<filter-name>allow_prohibit_v2</filter-name>"))
        assertTrue(serialized.contains("<version>20260401</version>"))
        assertTrue(serialized.contains("<custom-flag enabled=\"true\" />"))
        assertEquals(parsed, RootOemBridge.parseAllowProhibitXml(serialized))
    }

    @Test
    fun runCommand_oplusAllowNeverCreatesMissingAllowXmlAndSkipsRedundantWriteWhenSynced() {
        val allowXmlPath = "/data/oplus/os/battery/allow_prohibit_app.xml"

        // 1. Missing allow_prohibit_app.xml -> MUST NOT create file as root:root, still updates commonConfig
        val missingFs = FakeFileSystem(dirs = setOf("/data/oplus/os/battery", workDir))
        val cfg1 = FakeOplusCommonConfig(hansKeepAliveSupported = true)
        val (c1, _) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_ALLOW, pkg, "0", workDir),
            caller = FakeProviderCaller(),
            fs = missingFs,
            commonConfig = cfg1
        )
        assertEquals(0, c1)
        assertNull("Must not create missing OEM allow_prohibit_app.xml as root:root", missingFs.fileMap[allowXmlPath])
        assertFalse(missingFs.writes.any { it.first == allowXmlPath })
        assertEquals(listOf(listOf(pkg)), cfg1.bgProtectListPuts)

        // 2. Existing allow_prohibit_app.xml already contains pkg in <allow> (synced by BatteryStatsProvider) -> skip redundant write
        val syncedFs = FakeFileSystem(
            dirs = setOf("/data/oplus/os/battery", workDir),
            files = mapOf(
                allowXmlPath to "<gs><filter-name>allow_prohibit</filter-name><allow>com.tencent.mm</allow><allow>$pkg</allow></gs>"
            )
        )
        val cfg2 = FakeOplusCommonConfig(hansKeepAliveSupported = true)
        val (c2, _) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_ALLOW, pkg, "0", workDir),
            caller = FakeProviderCaller(),
            fs = syncedFs,
            commonConfig = cfg2
        )
        assertEquals(0, c2)
        assertFalse(
            "Must skip redundant write when pkg is already synced in allow_prohibit_app.xml",
            syncedFs.writes.any { it.first == allowXmlPath }
        )

        // 3. Updating existing allow_prohibit_app.xml preserves unknown OEM tags
        val extraTagFs = FakeFileSystem(
            dirs = setOf("/data/oplus/os/battery", workDir),
            files = mapOf(
                allowXmlPath to "<gs><filter-name>allow_prohibit</filter-name><version>20260401</version><allow>com.tencent.mm</allow><prohibit>$pkg</prohibit></gs>"
            )
        )
        val (c3, _) = runAndCapture(
            args = arrayOf(RootOemBridge.CMD_OPLUS_ALLOW, pkg, "0", workDir),
            caller = FakeProviderCaller(),
            fs = extraTagFs,
            commonConfig = FakeOplusCommonConfig(hansKeepAliveSupported = true)
        )
        assertEquals(0, c3)
        val updatedXml = extraTagFs.fileMap[allowXmlPath]!!
        assertTrue(updatedXml.contains("<version>20260401</version>"))
        assertTrue(updatedXml.contains("<allow>$pkg</allow>"))
        assertFalse(updatedXml.contains("<prohibit>$pkg</prohibit>"))
    }

    @Test
    fun defaultFileWriter_lockedInPlaceOverwriteTruncatesTrailingBytesCleanly() {
        val tempDir = java.io.File.createTempFile("smsf_oem_rw_", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val out = PrintStream(ByteArrayOutputStream(), true, Charsets.UTF_8.name())
            val config = FakeOplusCommonConfig(hansKeepAliveSupported = true)
            val markerFile = java.io.File(tempDir, RootKeepAliveConstants.OEM_HANS_KA_BOOT_FILE)

            // 1. Create new file with long boot_id
            val c1 = RootOemBridge.runCommand(
                args = arrayOf(RootOemBridge.CMD_OPLUS_KEEPALIVE, pkg, "0", tempDir.absolutePath),
                caller = FakeProviderCaller(),
                out = out,
                commonConfig = config,
                bootIdProvider = { "boot-uuid-very-long-initial-value-1234567890" }
            )
            assertEquals(0, c1)
            assertEquals("boot-uuid-very-long-initial-value-1234567890\n", markerFile.readText(Charsets.UTF_8))

            // 2. Overwrite existing file in-place with shorter boot_id -> setLength must leave zero trailing bytes
            val c2 = RootOemBridge.runCommand(
                args = arrayOf(RootOemBridge.CMD_OPLUS_KEEPALIVE, pkg, "0", tempDir.absolutePath),
                caller = FakeProviderCaller(),
                out = out,
                commonConfig = config,
                bootIdProvider = { "boot-2" }
            )
            assertEquals(0, c2)
            assertEquals("boot-2\n", markerFile.readText(Charsets.UTF_8))
        } finally {
            tempDir.deleteRecursively()
        }
    }
}
