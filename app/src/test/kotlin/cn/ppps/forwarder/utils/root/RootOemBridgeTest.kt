package cn.ppps.forwarder.utils.root

import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.PrintStream

class RootOemBridgeTest {

    private val pkg = "cn.ppps.forwarder"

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

    private class FakeFileReader(
        private val dirs: Set<String> = emptySet(),
        private val files: Map<String, String> = emptyMap()
    ) : OemFileReader {
        override fun isDirectory(path: String): Boolean = path in dirs
        override fun readTextIfExists(path: String): String? = files[path]
    }

    private fun runAndCapture(
        args: Array<String>,
        caller: ExternalProviderCaller,
        fileReader: OemFileReader = FakeFileReader()
    ): Pair<Int, String> {
        val baos = ByteArrayOutputStream()
        val ps = PrintStream(baos, true, Charsets.UTF_8.name())
        val code = RootOemBridge.runCommand(args, caller, fileReader, ps)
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
    fun runCommand_oplusAllowCallsBatteryAndStartupProviders() {
        val caller = FakeProviderCaller()
        val (code, out) = runAndCapture(
            arrayOf(RootOemBridge.CMD_OPLUS_ALLOW, pkg, "0"),
            caller
        )
        assertEquals(0, code)
        assertTrue(out.contains("SMSF_OEM_OPLUS_ALLOW=1"))
        assertTrue(out.contains("SMSF_OEM_OPLUS_STARTUP=1"))
        assertEquals(
            listOf(
                RecordedCall(RootOemBridge.AUTHORITY_OPLUS_POWER, RootOemBridge.METHOD_POWER_ADD_WHITELIST, 0),
                RecordedCall(RootOemBridge.AUTHORITY_OPLUS_STARTUP, RootOemBridge.METHOD_STARTUP_SET, 0),
                RecordedCall(RootOemBridge.AUTHORITY_OPLUS_STARTUP, RootOemBridge.METHOD_STARTUP_SET_ASSOCIATE, 0)
            ),
            caller.calls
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
            arrayOf(RootOemBridge.CMD_OPLUS_ALLOW, pkg, "0"),
            caller
        )
        assertEquals(0, code)
        assertTrue(out.contains("SMSF_OEM_OPLUS_ALLOW=1"))
        assertFalse(out.contains("SMSF_OEM_OPLUS_STARTUP=1"))
    }

    @Test
    fun runCommand_oplusRemoveCallsPowerControlRemoveWhiteList() {
        val caller = FakeProviderCaller()
        val (code, out) = runAndCapture(
            arrayOf(RootOemBridge.CMD_OPLUS_REMOVE, pkg, "10"),
            caller
        )
        assertEquals(0, code)
        assertTrue(out.contains("SMSF_OEM_OPLUS_REMOVE=1"))
        assertEquals(
            listOf(
                RecordedCall(RootOemBridge.AUTHORITY_OPLUS_POWER, RootOemBridge.METHOD_POWER_REMOVE_WHITELIST, 10)
            ),
            caller.calls
        )
    }

    @Test
    fun runCommand_oplusStatusEmitsBgStateOnOplusAndSilentOnNonOplus() {
        // 1. OPlus ROM with package present in Athena bpm.xml -> SMSF_OEM_OPLUS_BG=1
        val oplusAllowed = FakeFileReader(
            dirs = setOf("/data/oplus/os/bpm"),
            files = mapOf("/data/oplus/os/bpm/bpm.xml" to "<gs><p att=\"$pkg\"/></gs>")
        )
        val (c1, o1) = runAndCapture(
            arrayOf(RootOemBridge.CMD_OPLUS_STATUS, pkg),
            FakeProviderCaller(),
            oplusAllowed
        )
        assertEquals(0, c1)
        assertTrue(o1.contains("SMSF_OEM_OPLUS_BG=1"))

        // 2. OPlus ROM with package absent from bpm.xml -> SMSF_OEM_OPLUS_BG=0
        val oplusDenied = FakeFileReader(
            dirs = setOf("/data/oplus/os/bpm"),
            files = mapOf("/data/oplus/os/bpm/bpm.xml" to "<gs><p att=\"com.tencent.mm\"/></gs>")
        )
        val (c2, o2) = runAndCapture(
            arrayOf(RootOemBridge.CMD_OPLUS_STATUS, pkg),
            FakeProviderCaller(),
            oplusDenied
        )
        assertEquals(0, c2)
        assertTrue(o2.contains("SMSF_OEM_OPLUS_BG=0"))

        // 3. Non-OPlus ROM (providers return null and no OPlus dirs) -> exit 1, emits nothing
        val nonOplusCaller = FakeProviderCaller { _, _, _ -> null }
        val (c3, o3) = runAndCapture(
            arrayOf(RootOemBridge.CMD_OPLUS_STATUS, pkg),
            nonOplusCaller,
            FakeFileReader()
        )
        assertEquals(1, c3)
        assertFalse(o3.contains("SMSF_OEM_OPLUS_BG"))
    }

    @Test
    fun runCommand_rejectsInvalidArgsAndShellInjectionPackage() {
        val caller = FakeProviderCaller()
        assertEquals(1, runAndCapture(emptyArray(), caller).first)
        assertEquals(1, runAndCapture(arrayOf("oplus-allow"), caller).first)
        assertEquals(1, runAndCapture(arrayOf("oplus-allow", "bad;rm -rf /"), caller).first)
        assertEquals(1, runAndCapture(arrayOf("unknown-cmd", pkg), caller).first)
        assertTrue(caller.calls.isEmpty())
    }
}
