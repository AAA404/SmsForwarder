package cn.ppps.forwarder.utils.root

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class RootKeepAliveCommandsTest {

    private val pkg = "cn.ppps.forwarder"
    private val fgService = "cn.ppps.forwarder/cn.ppps.forwarder.service.ForegroundService"
    private val shortFgService = "cn.ppps.forwarder/.service.ForegroundService"
    private val notifService = "cn.ppps.forwarder/cn.ppps.forwarder.service.NotificationService"
    private val workDir = "/data/user_de/0/cn.ppps.forwarder/files/root_keepalive"

    @Test
    fun parseRootCheckOutput_recognizesUidZeroAndRejectsNonRoot() {
        assertTrue(
            RootKeepAliveCommands.parseRootCheckOutput(
                ShellResult(0, "uid=0(root) gid=0(root) groups=0(root) context=u:r:magisk:s0", "")
            )
        )
        assertTrue(
            RootKeepAliveCommands.parseRootCheckOutput(
                ShellResult(0, "uid=0", "")
            )
        )
        assertFalse(
            RootKeepAliveCommands.parseRootCheckOutput(
                ShellResult(0, "uid=2000(shell) gid=2000(shell)", "")
            )
        )
        assertFalse(
            RootKeepAliveCommands.parseRootCheckOutput(
                ShellResult(0, "uid=0123(custom)", "")
            )
        )
        assertFalse(
            RootKeepAliveCommands.parseRootCheckOutput(
                ShellResult(1, "uid=0(root)", "Permission denied")
            )
        )
        assertFalse(
            RootKeepAliveCommands.parseRootCheckOutput(
                ShellResult(0, "uid=0(root)", "", timedOut = true, error = "timeout")
            )
        )
    }

    @Test
    fun buildDozeAndAppOpsCommands_versionGatingAcrossAndroid8To15() {
        // Android 8.0 (API 26)
        val api26 = RootKeepAliveCommands.buildDozeAndAppOpsCommands(pkg, userId = 0, sdkInt = 26)
        assertTrue(api26.any { it.contains("dumpsys deviceidle whitelist +$pkg") })
        assertTrue(api26.any { it.contains("am set-inactive --user 0 $pkg false") })
        assertTrue(api26.any { it.contains("RUN_IN_BACKGROUND allow") })
        assertTrue(api26.any { it.contains("WAKE_LOCK allow") })
        assertFalse(api26.any { it.contains("RUN_ANY_IN_BACKGROUND") })
        assertFalse(api26.any { it.contains("set-standby-bucket") })
        assertFalse(api26.any { it.contains("app_hibernation") })
        assertTrue(api26.all { it.endsWith("|| true") })

        // Android 9 (API 28)
        val api28 = RootKeepAliveCommands.buildDozeAndAppOpsCommands(pkg, userId = 10, sdkInt = 28)
        assertTrue(api28.any { it.contains("cmd appops set --user 10 $pkg RUN_ANY_IN_BACKGROUND allow") })
        assertTrue(api28.any { it.contains("cmd appops set --user 10 $pkg START_FOREGROUND allow") })
        assertTrue(api28.any { it.contains("am set-standby-bucket --user 10 $pkg active") })
        assertFalse(api28.any { it.contains("AUTO_REVOKE_PERMISSIONS_IF_UNUSED") })

        // Android 11 (API 30)
        val api30 = RootKeepAliveCommands.buildDozeAndAppOpsCommands(pkg, userId = 0, sdkInt = 30)
        assertTrue(api30.any { it.contains("AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore") })
        assertFalse(api30.any { it.contains("app_hibernation") })

        // Android 12 / 12L (API 31–32)
        val api31 = RootKeepAliveCommands.buildDozeAndAppOpsCommands(pkg, userId = 0, sdkInt = 31)
        assertTrue(api31.any { it.contains("cmd app_hibernation set-state --user 0 $pkg false") })
        assertTrue(api31.any { it.contains("SCHEDULE_EXACT_ALARM allow") })
        assertFalse(api31.any { it.contains("SYSTEM_EXEMPT_FROM_POWER_RESTRICTIONS") })

        val api32 = RootKeepAliveCommands.buildDozeAndAppOpsCommands(pkg, userId = 0, sdkInt = 32)
        assertFalse(api32.any { it.contains("ACCESS_RESTRICTED_SETTINGS") })
        assertFalse(api32.any { it.contains("RECEIVE_SENSITIVE_NOTIFICATIONS") })

        // Android 13–14 (API 33–34)
        val api33 = RootKeepAliveCommands.buildDozeAndAppOpsCommands(pkg, userId = 0, sdkInt = 33)
        assertTrue(api33.any { it.contains("SYSTEM_EXEMPT_FROM_POWER_RESTRICTIONS allow") })
        assertTrue(api33.any { it.contains("cmd appops set --user 0 $pkg ACCESS_RESTRICTED_SETTINGS allow") })
        assertFalse(api33.any { it.contains("RECEIVE_SENSITIVE_NOTIFICATIONS") })
        assertTrue(api33.all { it.endsWith("|| true") })

        // Android 15–16 (API 35–36)
        val api35 = RootKeepAliveCommands.buildDozeAndAppOpsCommands(pkg, userId = 0, sdkInt = 35)
        assertTrue(api35.any { it.contains("SYSTEM_EXEMPT_FROM_POWER_RESTRICTIONS allow") })
        assertTrue(api35.any { it.contains("cmd appops set --user 0 $pkg ACCESS_RESTRICTED_SETTINGS allow") })
        assertTrue(api35.any { it.contains("cmd appops set --user 0 $pkg RECEIVE_SENSITIVE_NOTIFICATIONS allow") })
        assertTrue(api35.all { it.endsWith("|| true") })

        val api36 = RootKeepAliveCommands.buildDozeAndAppOpsCommands(pkg, userId = 10, sdkInt = 36)
        assertTrue(api36.any { it.contains("cmd appops set --user 10 $pkg ACCESS_RESTRICTED_SETTINGS allow") })
        assertTrue(api36.any { it.contains("cmd appops set --user 10 $pkg RECEIVE_SENSITIVE_NOTIFICATIONS allow") })
        assertTrue(api36.all { it.endsWith("|| true") })
    }

    @Test
    fun buildAllowNotificationListenerCommand_respectsApiLevelAndPositionalUserId() {
        assertNull(RootKeepAliveCommands.buildAllowNotificationListenerCommand(notifService, 0, sdkInt = 25))

        val primaryUser = RootKeepAliveCommands.buildAllowNotificationListenerCommand(notifService, 0, sdkInt = 26)
        assertNotNull(primaryUser)
        assertTrue(primaryUser!!.contains("cmd notification allow_listener $notifService"))
        assertFalse(primaryUser.contains("--user"))

        val secondaryUser = RootKeepAliveCommands.buildAllowNotificationListenerCommand(notifService, 10, sdkInt = 34)
        assertNotNull(secondaryUser)
        assertTrue(secondaryUser!!.contains("cmd notification allow_listener $notifService 10"))
        assertFalse(secondaryUser.contains("--user"))
    }

    @Test
    fun buildStartForegroundServiceCommand_includesExplicitStartActionAndFallback() {
        val api26 = RootKeepAliveCommands.buildStartForegroundServiceCommand(fgService, "START", 0, sdkInt = 26)
        assertTrue(api26.contains("am start-foreground-service --user 0 -n $fgService -a START"))
        assertTrue(api26.contains("am startservice --user 0 -n $fgService -a START"))

        val api25 = RootKeepAliveCommands.buildStartForegroundServiceCommand(fgService, "START", 0, sdkInt = 25)
        assertFalse(api25.contains("start-foreground-service"))
        assertTrue(api25.contains("am startservice --user 0 -n $fgService -a START"))
    }

    @Test
    fun buildShortComponentName_handlesRelativeAndFullClassNames() {
        assertEquals(
            "cn.ppps.forwarder/.service.ForegroundService",
            RootKeepAliveCommands.buildShortComponentName(pkg, "cn.ppps.forwarder.service.ForegroundService")
        )
        assertEquals(
            "cn.ppps.forwarder/.service.ForegroundService",
            RootKeepAliveCommands.buildShortComponentName(pkg, ".service.ForegroundService")
        )
        assertEquals(
            "cn.ppps.forwarder/com.other.CustomService",
            RootKeepAliveCommands.buildShortComponentName(pkg, "com.other.CustomService")
        )
    }

    @Test
    fun validation_rejectsShellInjectionInputs() {
        assertThrowsIllegalArg { RootKeepAliveCommands.validatePackageName("cn.ppps.forwarder; rm -rf /") }
        assertThrowsIllegalArg { RootKeepAliveCommands.validatePackageName("bad") }
        assertThrowsIllegalArg { RootKeepAliveCommands.validateComponentName("cn.ppps.forwarder") }
        assertThrowsIllegalArg { RootKeepAliveCommands.validateComponentName("a/b;id") }
        assertThrowsIllegalArg { RootKeepAliveCommands.validateComponentName("cn.ppps.forwarder/\$HOME") }
        assertThrowsIllegalArg { RootKeepAliveCommands.validateComponentName("cn.ppps.forwarder/\$(id)") }
        assertThrowsIllegalArg { RootKeepAliveCommands.buildAllowNotificationListenerCommand("cn.ppps.forwarder/\$HOME", 0, 34) }
        assertThrowsIllegalArg { RootKeepAliveCommands.buildStartForegroundServiceCommand("cn.ppps.forwarder/\$HOME", "START", 0, 34) }
        assertThrowsIllegalArg { RootKeepAliveCommands.validateAction("START;reboot") }
        assertThrowsIllegalArg { RootKeepAliveCommands.validateWorkDir("/tmp/a\nrm -rf /") }
        assertThrowsIllegalArg { RootKeepAliveCommands.validateProcessSuffixes(listOf("bg")) }
        assertThrowsIllegalArg { RootKeepAliveCommands.validateProcessSuffixes(listOf(":bg;id")) }

        assertEquals("'a'\"'\"'b'", RootKeepAliveCommands.shellQuote("a'b"))
    }

    @Test
    fun buildWatchdogScript_containsRequiredGuardsAndUsesOnlyPortableTools() {
        val script = RootKeepAliveCommands.buildWatchdogScript(
            WatchdogScriptSpec(
                packageName = pkg,
                userId = 0,
                appUid = 10234,
                sdkInt = 36,
                workDir = workDir,
                foregroundServiceComponent = fgService,
                shortForegroundServiceComponent = shortFgService,
                startAction = "START",
                notificationServiceComponent = notifService,
                intervalSeconds = 5, // should clamp to 10
                enableOomScoreAdj = true,
                oomScoreAdj = -1500, // should clamp to -1000
                enableUnfreeze = true,
                enableNotificationListenerGuard = true,
                extraProcessSuffixes = listOf(":bg")
            )
        )

        assertTrue(script.startsWith("#!/system/bin/sh\n"))
        assertTrue(script.contains("INTERVAL=10\n"))
        assertTrue(script.contains("OOM_ADJ=-1000\n"))
        assertTrue(script.contains("ACTION_START='START'"))
        assertTrue(script.contains("mkdir \"\$LOCK_DIR\""))
        assertTrue(script.contains("[ -f \"\$STOP_FILE\" ] && break"))
        assertTrue(script.contains("[ -d \"\$WORK_DIR\" ] || break"))
        assertTrue(script.contains("trap 'cleanup' TERM INT HUP"))
        assertTrue(script.contains("am start-foreground-service --user \"\$USER_ID\" -n \"\$SERVICE_COMP\" -a \"\$ACTION_START\""))
        assertTrue(script.contains("cmd notification allow_listener \"\$NOTIF_COMP\""))
        assertTrue(script.contains("/oom_score_adj"))
        assertTrue(script.contains("cgroup.freeze"))
        assertTrue(script.contains("freezer.state"))
        assertTrue(script.contains("T (stopped)"))
        assertTrue(script.contains("pidof 'cn.ppps.forwarder' 'cn.ppps.forwarder:bg'"))

        // Verify non-portable utilities are NOT used
        assertFalse(script.contains("awk "))
        assertFalse(script.contains("flock "))
        assertFalse(script.contains("pgrep "))
    }

    @Test
    fun generatedScripts_passPosixShSyntaxCheck() {
        val shBinary = File("/bin/sh")
        assumeTrue("Skipping /bin/sh -n check because /bin/sh is not available", shBinary.exists() && shBinary.canExecute())

        val watchdogScript = RootKeepAliveCommands.buildWatchdogScript(
            WatchdogScriptSpec(
                packageName = pkg,
                userId = 0,
                appUid = 10234,
                sdkInt = 36,
                workDir = workDir,
                foregroundServiceComponent = fgService,
                shortForegroundServiceComponent = shortFgService,
                startAction = "START",
                notificationServiceComponent = notifService,
                intervalSeconds = 30,
                enableOomScoreAdj = true,
                oomScoreAdj = -900,
                enableUnfreeze = true,
                enableNotificationListenerGuard = true
            )
        )
        val applyScript = RootKeepAliveCommands.buildBatchedApplyScript(
            packageName = pkg,
            userId = 0,
            appUid = 10234,
            sdkInt = 36,
            workDir = workDir,
            config = RootKeepAliveConfig(enabled = true),
            alsoStartForegroundService = true
        )
        val stopScript = RootKeepAliveCommands.buildStopWatchdogCommand(workDir)
        val statusScript = RootKeepAliveCommands.buildStatusQueryScript(
            packageName = pkg,
            userId = 0,
            appPid = 1234,
            sdkInt = 36,
            workDir = workDir
        )

        assertShSyntaxValid("watchdog.sh", watchdogScript)
        assertShSyntaxValid("apply.sh", applyScript)
        assertShSyntaxValid("stop.sh", stopScript)
        assertShSyntaxValid("status.sh", statusScript)
    }

    @Test
    fun parseStatusOutput_parsesHealthyProtectedStateWithNoisyStdout() {
        val rawStdout = """
            WARNING: linker: some oem noise
            SMSF_ROOT=1
            SMSF_WD_ALIVE=1
            SMSF_WD_PID=24680
            SMSF_WD_HEARTBEAT=1730000123
            SMSF_OOM_ADJ=-900
            SMSF_FROZEN=0
            SMSF_DOZE=1
            SMSF_APPOPS=Uid mode: RUN_ANY_IN_BACKGROUND: allow
        """.trimIndent()

        val status = RootKeepAliveCommands.parseStatusOutput(
            result = ShellResult(0, rawStdout, ""),
            suBinaryDetected = false,
            fallbackOomScoreAdj = 200,
            fallbackDozeWhitelisted = false,
            checkedAtMs = 9999L
        )

        assertTrue(status.rootGranted)
        assertTrue(status.suBinaryDetected)
        assertTrue(status.watchdogRunning)
        assertEquals(24680, status.watchdogPid)
        assertEquals(1730000123L, status.watchdogHeartbeatEpochSec)
        assertEquals(-900, status.oomScoreAdj)
        assertTrue(status.isOomProtected)
        assertEquals(true, status.dozeWhitelisted)
        assertEquals(true, status.appOpsAllowed)
        assertEquals(FreezeState.UNFROZEN, status.freezeState)
        assertEquals(9999L, status.checkedAtMs)
        assertNull(status.detailMessage)
    }

    @Test
    fun parseStatusOutput_handlesDeniedRootFrozenProcessAndFallbackTelemetry() {
        val denied = RootKeepAliveCommands.parseStatusOutput(
            result = ShellResult(1, "", "Permission denied"),
            suBinaryDetected = true,
            fallbackOomScoreAdj = 200,
            fallbackDozeWhitelisted = true,
            checkedAtMs = 1234L
        )
        assertFalse(denied.rootGranted)
        assertTrue(denied.suBinaryDetected)
        assertFalse(denied.watchdogRunning)
        assertNull(denied.watchdogPid)
        assertEquals(200, denied.oomScoreAdj)
        assertFalse(denied.isOomProtected)
        assertEquals(true, denied.dozeWhitelisted)
        assertNull(denied.appOpsAllowed)
        assertEquals(FreezeState.UNKNOWN, denied.freezeState)
        assertEquals("Permission denied", denied.detailMessage)

        val frozen = RootKeepAliveCommands.parseStatusOutput(
            result = ShellResult(
                0,
                """
                SMSF_ROOT=1
                SMSF_WD_ALIVE=0
                SMSF_WD_PID=99999
                SMSF_OOM_ADJ=900
                SMSF_FROZEN=1
                SMSF_DOZE=0
                SMSF_APPOPS=Uid mode: RUN_ANY_IN_BACKGROUND: ignore
                """.trimIndent(),
                ""
            ),
            fallbackDozeWhitelisted = false
        )
        assertTrue(frozen.rootGranted)
        assertFalse(frozen.watchdogRunning)
        assertNull(frozen.watchdogPid)
        assertEquals(900, frozen.oomScoreAdj)
        assertFalse(frozen.isOomProtected)
        assertEquals(false, frozen.dozeWhitelisted)
        assertEquals(false, frozen.appOpsAllowed)
        assertEquals(FreezeState.FROZEN, frozen.freezeState)
    }

    private fun assertShSyntaxValid(label: String, script: String) {
        val tempFile = File.createTempFile("smsf_syntax_", ".sh")
        try {
            tempFile.writeText(script, Charsets.UTF_8)
            val proc = ProcessBuilder("/bin/sh", "-n", tempFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
            val exitCode = proc.waitFor()
            assertEquals("POSIX sh -n failed for $label:\n$output", 0, exitCode)
        } finally {
            tempFile.delete()
        }
    }

    private fun assertThrowsIllegalArg(block: () -> Unit) {
        try {
            block()
            throw AssertionError("Expected IllegalArgumentException to be thrown")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
