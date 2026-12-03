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
    private val shortNotifService = "cn.ppps.forwarder/.service.NotificationService"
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
        assertTrue(api26.contains("am start-foreground-service --user 0 -n $fgService -a START -f 0x00000020"))
        assertTrue(api26.contains("am startservice --user 0 -n $fgService -a START -f 0x00000020"))

        val api25 = RootKeepAliveCommands.buildStartForegroundServiceCommand(fgService, "START", 0, sdkInt = 25)
        assertFalse(api25.contains("start-foreground-service"))
        assertTrue(api25.contains("am startservice --user 0 -n $fgService -a START -f 0x00000020"))
    }

    @Test
    fun buildOemBridgeCommand_validatesInputsAndUsesDynamicApkPath() {
        val allow = RootKeepAliveCommands.buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_ALLOW, pkg, userId = 0)
        assertTrue(allow.contains("pm path com.oplus.battery"))
        assertTrue(allow.contains("/data/oplus/os/battery"))
        assertTrue(allow.contains("/data/oplus/os/bpm"))
        assertTrue(allow.contains("pm path '$pkg'"))
        assertTrue(allow.contains("cn.ppps.forwarder.utils.root.RootOemBridge 'oplus-allow' '$pkg' 0"))
        assertTrue(allow.contains("|| true"))

        val keepAlive = RootKeepAliveCommands.buildOemBridgeCommand(
            RootOemBridge.CMD_OPLUS_KEEPALIVE,
            pkg,
            userId = 0,
            workDir = workDir
        )
        assertTrue(keepAlive.contains("cn.ppps.forwarder.utils.root.RootOemBridge 'oplus-keepalive' '$pkg' 0 '$workDir'"))

        val remove = RootKeepAliveCommands.buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_REMOVE, pkg, userId = 10, workDir = workDir)
        assertTrue(remove.contains("cn.ppps.forwarder.utils.root.RootOemBridge 'oplus-remove' '$pkg' 10 '$workDir'"))

        val status = RootKeepAliveCommands.buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_STATUS, pkg, userId = 0, workDir = workDir)
        assertTrue(status.contains("cn.ppps.forwarder.utils.root.RootOemBridge 'oplus-status' '$pkg' 0 '$workDir'"))

        assertThrowsIllegalArg {
            RootKeepAliveCommands.buildOemBridgeCommand("invalid-cmd", pkg, 0)
        }
        assertThrowsIllegalArg {
            RootKeepAliveCommands.buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_ALLOW, "bad;id", 0)
        }
        assertThrowsIllegalArg {
            RootKeepAliveCommands.buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_KEEPALIVE, pkg, 0, "/bad\ndir")
        }
    }

    @Test
    fun buildBatchedApplyScript_ordersOplusDozePurgeBeforeOemAllowAndDozeAdd() {
        val script = RootKeepAliveCommands.buildBatchedApplyScript(
            packageName = pkg,
            userId = 0,
            appUid = 10303,
            sdkInt = 36,
            workDir = workDir,
            config = RootKeepAliveConfig(enabled = true)
        )
        val purgeIdx = script.indexOf("dumpsys deviceidle whitelist -$pkg")
        val oemAllowIdx = script.indexOf("'oplus-allow' '$pkg' 0 '$workDir'")
        val addIdx = script.indexOf("dumpsys deviceidle whitelist +$pkg")

        assertTrue("Expected OPlus Doze pre-purge command", purgeIdx >= 0)
        assertTrue("Expected oplus-allow invocation with workDir", oemAllowIdx > purgeIdx)
        assertTrue("Expected Doze whitelist +pkg AFTER oplus-allow so Battery.apk clears InvalidDozeWhitelist", addIdx > oemAllowIdx)

        // When Doze/AppOps is off but anti-freeze is on, lightweight oplus-keepalive is still applied
        val unfreezeOnly = RootKeepAliveCommands.buildBatchedApplyScript(
            packageName = pkg,
            userId = 0,
            appUid = 10303,
            sdkInt = 36,
            workDir = workDir,
            config = RootKeepAliveConfig(
                enabled = true,
                enableDozeAndAppOps = false,
                enableUnfreeze = true,
                enableWatchdog = false
            )
        )
        assertTrue(unfreezeOnly.contains("'oplus-keepalive' '$pkg' 0 '$workDir'"))
        assertFalse(unfreezeOnly.contains("'oplus-allow'"))
    }

    @Test
    fun buildDisableAndCleanScript_conditionallyIncludesOemRemoval() {
        val withOem = RootKeepAliveCommands.buildDisableAndCleanScript(
            packageName = pkg,
            userId = 0,
            workDir = workDir,
            removeOemWhitelist = true
        )
        assertTrue(withOem.contains("kill -TERM"))
        assertTrue(withOem.contains(RootKeepAliveCommands.SENTINEL_APPLY_WD_STOP))
        assertTrue(withOem.contains("'oplus-remove' '$pkg' 0"))

        val withoutOem = RootKeepAliveCommands.buildDisableAndCleanScript(
            packageName = pkg,
            userId = 0,
            workDir = workDir,
            removeOemWhitelist = false
        )
        assertTrue(withoutOem.contains("kill -TERM"))
        assertFalse(withoutOem.contains("oplus-remove"))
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
        assertTrue(script.contains("am start-foreground-service --user \"\$USER_ID\" -n \"\$SERVICE_COMP\" -a \"\$ACTION_START\" -f 0x00000020"))
        assertTrue(script.contains("SHORT_NOTIF_COMP='$shortNotifService'"))
        assertTrue(script.contains("enabled_notification_listeners"))
        assertTrue(script.contains("dumpsys activity services \"\$SHORT_NOTIF_COMP\""))
        assertTrue(script.contains("hasBound=true"))
        assertTrue(script.contains("ensure_notif_listener 1"))
        assertTrue(script.contains("ensure_notif_listener 0"))
        assertTrue(script.contains("cmd notification allow_listener \"\$NOTIF_COMP\""))
        assertTrue(script.contains("/oom_score_adj"))
        assertTrue(script.contains("thaw_cgroup_v2_ancestors"))
        assertTrue(script.contains("cgroup.events"))
        assertTrue(script.contains("cgroup.freeze"))
        assertTrue(script.contains("/sys/fs/cgroup/apps/uid_\${APP_UID}/cgroup.freeze"))
        assertTrue(script.contains("ensure_oplus_hans_keepalive"))
        assertTrue(script.contains("'oplus-keepalive' '$pkg' 0 '$workDir'"))
        assertTrue(script.contains("ensure_oplus_oem_exemption"))
        assertTrue(script.contains("'oplus-allow' '$pkg' 0 '$workDir'"))
        assertTrue(script.contains("OEM_REENSURE_COOLDOWN=600"))
        assertTrue(script.contains("OEM_KA_REFRESH_TICKS=20"))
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
        val applyDeepSleepScript = RootKeepAliveCommands.buildBatchedApplyScript(
            packageName = pkg,
            userId = 0,
            appUid = 10234,
            sdkInt = 36,
            workDir = workDir,
            config = RootKeepAliveConfig(enabled = true, enableDisableOemDeepSleep = true),
            alsoStartForegroundService = false
        )
        val applyDeepSleepMultiUser = RootKeepAliveCommands.buildBatchedApplyScript(
            packageName = pkg,
            userId = 10,
            appUid = 1010234,
            sdkInt = 36,
            workDir = workDir,
            config = RootKeepAliveConfig(enabled = true, enableDisableOemDeepSleep = true),
            alsoStartForegroundService = false
        )
        val stopScript = RootKeepAliveCommands.buildStopWatchdogCommand(workDir)
        val disableScript = RootKeepAliveCommands.buildDisableAndCleanScript(
            packageName = pkg,
            userId = 0,
            workDir = workDir,
            removeOemWhitelist = true
        )
        val disableMultiUserScript = RootKeepAliveCommands.buildDisableAndCleanScript(
            packageName = pkg,
            userId = 10,
            workDir = workDir,
            removeOemWhitelist = true
        )
        val statusScript = RootKeepAliveCommands.buildStatusQueryScript(
            packageName = pkg,
            userId = 0,
            appPid = 1234,
            sdkInt = 36,
            workDir = workDir,
            appUid = 10303
        )
        val statusMultiUserScript = RootKeepAliveCommands.buildStatusQueryScript(
            packageName = pkg,
            userId = 10,
            appPid = 1234,
            sdkInt = 36,
            workDir = workDir,
            appUid = 1010303
        )
        val oemScript = RootKeepAliveCommands.buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_ALLOW, pkg, 0, workDir)
        val oemMultiUserScript = RootKeepAliveCommands.buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_ALLOW, pkg, 10, workDir)
        val oemKaScript = RootKeepAliveCommands.buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_KEEPALIVE, pkg, 0, workDir)

        assertShSyntaxValid("watchdog.sh", watchdogScript)
        assertShSyntaxValid("apply.sh", applyScript)
        assertShSyntaxValid("apply_deepsleep.sh", applyDeepSleepScript)
        assertShSyntaxValid("apply_deepsleep_u10.sh", applyDeepSleepMultiUser)
        assertShSyntaxValid("stop.sh", stopScript)
        assertShSyntaxValid("disable.sh", disableScript)
        assertShSyntaxValid("disable_u10.sh", disableMultiUserScript)
        assertShSyntaxValid("status.sh", statusScript)
        assertShSyntaxValid("status_u10.sh", statusMultiUserScript)
        assertShSyntaxValid("oem.sh", oemScript)
        assertShSyntaxValid("oem_u10.sh", oemMultiUserScript)
        assertShSyntaxValid("oem_ka.sh", oemKaScript)
    }

    @Test
    fun ensureNotifListener_skipsRebindWhenEnabledAndBoundAndRebindsWhenMissingUnboundOrForced() {
        val shBinary = File("/bin/sh")
        assumeTrue("Skipping /bin/sh runtime check because /bin/sh is not available", shBinary.exists() && shBinary.canExecute())

        val watchdogScript = RootKeepAliveCommands.buildWatchdogScript(
            WatchdogScriptSpec(
                packageName = pkg,
                userId = 0,
                appUid = 10303,
                sdkInt = 36,
                workDir = workDir,
                foregroundServiceComponent = fgService,
                shortForegroundServiceComponent = shortFgService,
                startAction = "START",
                notificationServiceComponent = notifService,
                shortNotificationServiceComponent = shortNotifService
            )
        )
        val fnStart = watchdogScript.indexOf("ensure_notif_listener() {")
        val fnEnd = watchdogScript.indexOf("\nTICK=0", fnStart)
        assertTrue("ensure_notif_listener function must exist", fnStart >= 0 && fnEnd > fnStart)
        val ensureFn = watchdogScript.substring(fnStart, fnEnd)

        val mockRoot = File.createTempFile("smsf_nl_", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val binDir = File(mockRoot, "bin").apply { mkdirs() }
            val cmdLog = File(mockRoot, "cmd.log")
            val nlStateFile = File(mockRoot, "nl_setting.txt")
            val svcStateFile = File(mockRoot, "svc_dump.txt")

            File(binDir, "settings").apply {
                writeText(
                    """
                    #!/bin/sh
                    cat '${nlStateFile.absolutePath}'
                    """.trimIndent() + "\n"
                )
                setExecutable(true)
            }
            File(binDir, "dumpsys").apply {
                writeText(
                    """
                    #!/bin/sh
                    cat '${svcStateFile.absolutePath}'
                    """.trimIndent() + "\n"
                )
                setExecutable(true)
            }
            File(binDir, "cmd").apply {
                writeText(
                    """
                    #!/bin/sh
                    echo "$*" >> '${cmdLog.absolutePath}'
                    """.trimIndent() + "\n"
                )
                setExecutable(true)
            }

            fun invokeEnsure(forceArg: String): List<String> {
                cmdLog.writeText("")
                val script = """
                    PATH='${binDir.absolutePath}':"${'$'}PATH"
                    USER_ID=0
                    SDK_INT=36
                    ENABLE_NOTIF_LISTENER=1
                    NOTIF_COMP='$notifService'
                    SHORT_NOTIF_COMP='$shortNotifService'
                    $ensureFn
                    ensure_notif_listener $forceArg
                """.trimIndent()
                runSh(script)
                return cmdLog.readLines().filter { it.isNotBlank() }
            }

            val boundDump = """
                * ServiceRecord{5e5ba53 u0 $shortNotifService c:android}
                  app=ProcessRecord{e8a19d6 19931:cn.ppps.forwarder/u0a303}
                  requested=true received=true hasBound=true doRebind=false
            """.trimIndent() + "\n"

            // 1. Enabled (full component) + bound + FORCE=0 -> MUST NOT call allow_listener
            nlStateFile.writeText("$notifService\n")
            svcStateFile.writeText(boundDump)
            assertTrue("Expected skip when full component enabled+bound", invokeEnsure("0").isEmpty())

            // 2. Enabled (short component in colon list) + bound + FORCE=0 -> MUST NOT call allow_listener
            nlStateFile.writeText("com.other/.Listener:$shortNotifService:com.another/.Svc\n")
            svcStateFile.writeText(boundDump)
            assertTrue("Expected skip when short component enabled+bound", invokeEnsure("0").isEmpty())

            // 3. Prefix-only match (not exact colon token) + bound + FORCE=0 -> MUST call allow_listener
            nlStateFile.writeText("${notifService}Extra\n")
            svcStateFile.writeText(boundDump)
            val prefixCalls = invokeEnsure("0")
            assertEquals(1, prefixCalls.size)
            assertEquals("notification allow_listener $notifService", prefixCalls.single())

            // 4. Missing from enabled_notification_listeners (null) + FORCE=0 -> MUST call allow_listener
            nlStateFile.writeText("null\n")
            svcStateFile.writeText(boundDump)
            val missingCalls = invokeEnsure("0")
            assertEquals(1, missingCalls.size)
            assertEquals("notification allow_listener $notifService", missingCalls.single())

            // 5. Enabled, but unbound (hasBound=false) + FORCE=0 -> MUST call allow_listener
            nlStateFile.writeText("$notifService\n")
            svcStateFile.writeText(
                """
                * ServiceRecord{5e5ba53 u0 $shortNotifService c:android}
                  app=ProcessRecord{e8a19d6 19931:cn.ppps.forwarder/u0a303}
                  requested=true received=true hasBound=false doRebind=false
                """.trimIndent() + "\n"
            )
            val unboundCalls = invokeEnsure("0")
            assertEquals(1, unboundCalls.size)
            assertEquals("notification allow_listener $notifService", unboundCalls.single())

            // 6. Enabled, but no ProcessRecord (app=null / nothing) + FORCE=0 -> MUST call allow_listener
            nlStateFile.writeText("$notifService\n")
            svcStateFile.writeText("(nothing)\n")
            val noProcCalls = invokeEnsure("0")
            assertEquals(1, noProcCalls.size)
            assertEquals("notification allow_listener $notifService", noProcCalls.single())

            // 7. Enabled + bound + FORCE=1 (after RESTARTED=1) -> MUST call allow_listener
            nlStateFile.writeText("$notifService\n")
            svcStateFile.writeText(boundDump)
            val forcedCalls = invokeEnsure("1")
            assertEquals(1, forcedCalls.size)
            assertEquals("notification allow_listener $notifService", forcedCalls.single())
        } finally {
            mockRoot.deleteRecursively()
        }
    }

    @Test
    fun oemDeepSleepScript_disablesRestoresIdempotentlyAndRespectsOplusGuard() {
        val shBinary = File("/bin/sh")
        assumeTrue("Skipping /bin/sh runtime check because /bin/sh is not available", shBinary.exists() && shBinary.canExecute())

        val mockRoot = File.createTempFile("smsf_ds_", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val binDir = File(mockRoot, "bin").apply { mkdirs() }
            val mockWorkDir = File(mockRoot, "work").apply { mkdirs() }
            val pmStateFile = File(mockRoot, "pm_oplus.txt")
            val dsValueFile = File(mockRoot, "ds_value.txt")
            val settingsLog = File(mockRoot, "settings.log")

            File(binDir, "pm").apply {
                val pmStatePath = pmStateFile.absolutePath
                writeText(
                    buildString {
                        appendLine("#!/bin/sh")
                        appendLine("if [ \"\$1\" = \"path\" ] && [ \"\$2\" = \"com.oplus.battery\" ]; then")
                        appendLine("    VAL=\$(cat '$pmStatePath' 2>/dev/null)")
                        appendLine("    if [ -n \"\$VAL\" ]; then")
                        appendLine("        printf '%s\\n' \"\$VAL\"")
                        appendLine("        exit 0")
                        appendLine("    fi")
                        appendLine("    exit 1")
                        appendLine("fi")
                        appendLine("exit 1")
                    }
                )
                setExecutable(true)
            }
            File(binDir, "settings").apply {
                val logPath = settingsLog.absolutePath
                val dsValPath = dsValueFile.absolutePath
                writeText(
                    buildString {
                        appendLine("#!/bin/sh")
                        appendLine("echo \"\$*\" >> '$logPath'")
                        appendLine("if [ \"\$1\" = \"--user\" ]; then")
                        appendLine("    shift 2")
                        appendLine("fi")
                        appendLine("ACTION=\"\$1\"")
                        appendLine("NS=\"\$2\"")
                        appendLine("KEY=\"\$3\"")
                        appendLine("VAL=\"\$4\"")
                        appendLine("if [ \"\$NS\" = \"secure\" ] && [ \"\$KEY\" = \"deepsleep_switch_state\" ]; then")
                        appendLine("    case \"\$ACTION\" in")
                        appendLine("        get)")
                        appendLine("            if [ -f '$dsValPath' ]; then")
                        appendLine("                cat '$dsValPath'")
                        appendLine("            else")
                        appendLine("                echo \"null\"")
                        appendLine("            fi")
                        appendLine("            exit 0")
                        appendLine("            ;;")
                        appendLine("        put)")
                        appendLine("            printf '%s\\n' \"\$VAL\" > '$dsValPath'")
                        appendLine("            exit 0")
                        appendLine("            ;;")
                        appendLine("        delete)")
                        appendLine("            rm -f '$dsValPath'")
                        appendLine("            exit 0")
                        appendLine("            ;;")
                        appendLine("    esac")
                        appendLine("fi")
                        appendLine("exit 0")
                    }
                )
                setExecutable(true)
            }

            fun extractApplyDeepSleepBlock(enableDisable: Boolean): String {
                val script = RootKeepAliveCommands.buildBatchedApplyScript(
                    packageName = pkg,
                    userId = 0,
                    appUid = 10303,
                    sdkInt = 36,
                    workDir = mockWorkDir.absolutePath,
                    config = RootKeepAliveConfig(
                        enabled = true,
                        enableDozeAndAppOps = false,
                        enableOomScoreAdj = false,
                        enableUnfreeze = false,
                        enableWatchdog = false,
                        enableNotificationListenerGuard = false,
                        enableDisableOemDeepSleep = enableDisable
                    )
                )
                val stopMarker = script.indexOf("WORK_DIR=")
                assertTrue(stopMarker > 0)
                return script.substring(0, stopMarker)
            }

            fun extractDisableDeepSleepBlock(): String {
                val script = RootKeepAliveCommands.buildDisableAndCleanScript(
                    packageName = pkg,
                    userId = 0,
                    workDir = mockWorkDir.absolutePath,
                    removeOemWhitelist = false
                )
                val start = script.indexOf("DS_PREV_FILE=")
                assertTrue(start >= 0)
                return script.substring(start)
            }

            fun extractStatusDeepSleepBlock(): String {
                val script = RootKeepAliveCommands.buildStatusQueryScript(
                    packageName = pkg,
                    userId = 0,
                    appPid = 0,
                    sdkInt = 36,
                    workDir = mockWorkDir.absolutePath,
                    appUid = 10303
                )
                val start = script.indexOf("if [ -n \"\$(pm path com.oplus.battery")
                val end = script.indexOf("if [ -d /data/oplus/os/battery", start)
                assertTrue(start >= 0 && end > start)
                return script.substring(start, end)
            }

            fun runWithMockPath(snippet: String): String {
                return runSh("PATH='${binDir.absolutePath}':\"${'$'}PATH\"\n$snippet")
            }

            val prevFile = File(mockWorkDir, RootKeepAliveConstants.OEM_DEEPSLEEP_PREV_FILE)

            // --- Scenario 1: OPlus ROM with unset (null) deepsleep_switch_state ---
            pmStateFile.writeText("package:/system_ext/app/Battery/Battery.apk\n")
            dsValueFile.delete()
            settingsLog.writeText("")

            assertTrue(runWithMockPath(extractStatusDeepSleepBlock()).contains("SMSF_OEM_DEEPSLEEP_CUT=1"))

            // Apply with opt-in OFF first -> untouched (no prev file, no settings write)
            settingsLog.writeText("")
            runWithMockPath(extractApplyDeepSleepBlock(enableDisable = false))
            assertFalse(prevFile.exists())
            assertTrue(settingsLog.readText().isBlank())

            // Apply with opt-in ON -> records "null", sets 0, emits sentinel=1
            val outOn = runWithMockPath(extractApplyDeepSleepBlock(enableDisable = true))
            assertTrue(outOn.contains("SMSF_APPLY_OEM_DEEPSLEEP=1"))
            assertTrue(prevFile.exists())
            assertEquals("null", prevFile.readText().trim())
            assertEquals("0", dsValueFile.readText().trim())
            assertTrue(runWithMockPath(extractStatusDeepSleepBlock()).contains("SMSF_OEM_DEEPSLEEP_CUT=0"))

            // Idempotent re-apply -> does NOT overwrite prevFile with "0"
            runWithMockPath(extractApplyDeepSleepBlock(enableDisable = true))
            assertEquals("null", prevFile.readText().trim())
            assertEquals("0", dsValueFile.readText().trim())

            // Sub-toggle OFF -> deletes setting (restores unset/null) and removes prevFile
            settingsLog.writeText("")
            runWithMockPath(extractApplyDeepSleepBlock(enableDisable = false))
            assertFalse(prevFile.exists())
            assertFalse(dsValueFile.exists())
            assertTrue(settingsLog.readText().contains("delete secure deepsleep_switch_state"))
            assertTrue(runWithMockPath(extractStatusDeepSleepBlock()).contains("SMSF_OEM_DEEPSLEEP_CUT=1"))

            // --- Scenario 2: OPlus ROM with explicit "1" -> master disableAndClean restores "1" ---
            dsValueFile.writeText("1\n")
            runWithMockPath(extractApplyDeepSleepBlock(enableDisable = true))
            assertEquals("1", prevFile.readText().trim())
            assertEquals("0", dsValueFile.readText().trim())

            settingsLog.writeText("")
            runWithMockPath(extractDisableDeepSleepBlock())
            assertFalse(prevFile.exists())
            assertEquals("1", dsValueFile.readText().trim())
            assertTrue(settingsLog.readText().contains("put secure deepsleep_switch_state 1"))

            // --- Scenario 3: OPlus ROM where user already had "0" -> restore leaves "0" untouched ---
            dsValueFile.writeText("0\n")
            runWithMockPath(extractApplyDeepSleepBlock(enableDisable = true))
            assertEquals("0", prevFile.readText().trim())

            settingsLog.writeText("")
            runWithMockPath(extractDisableDeepSleepBlock())
            assertFalse(prevFile.exists())
            assertEquals("0", dsValueFile.readText().trim())
            assertTrue("Expected zero settings writes when restoring prior '0', got:\n${settingsLog.readText()}", settingsLog.readText().isBlank())

            // --- Scenario 4: Non-OPlus ROM (pm path empty) -> completely skipped ---
            pmStateFile.writeText("")
            dsValueFile.delete()
            settingsLog.writeText("")
            val nonOplusApplyOut = runWithMockPath(extractApplyDeepSleepBlock(enableDisable = true))
            assertFalse(nonOplusApplyOut.contains("SMSF_APPLY_OEM_DEEPSLEEP"))
            assertFalse(prevFile.exists())
            assertTrue(settingsLog.readText().isBlank())
            val nonOplusStatusOut = runWithMockPath(extractStatusDeepSleepBlock())
            assertFalse(nonOplusStatusOut.contains("SMSF_OEM_DEEPSLEEP_CUT"))
        } finally {
            mockRoot.deleteRecursively()
        }
    }

    @Test
    fun cgroupV2AncestorWalk_detectsAndThawsColorOsAppsUidParentCgroup() {
        val shBinary = File("/bin/sh")
        assumeTrue("Skipping /bin/sh runtime check because /bin/sh is not available", shBinary.exists() && shBinary.canExecute())

        // Simulate ColorOS 16 / Realme UI 7.0 nested cgroup layout:
        // /sys/fs/cgroup/apps/uid_10303/cgroup.freeze == 1 (parent frozen by HANS)
        // /sys/fs/cgroup/apps/uid_10303/pid_22942/cgroup.freeze == 0 (child inherits freeze)
        // /sys/fs/cgroup/apps/uid_10303/pid_22942/cgroup.events == "populated 1\nfrozen 1\n"
        val mockRoot = File.createTempFile("smsf_cg_", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val cgRoot = File(mockRoot, "sys_cgroup")
            val appsDir = File(cgRoot, "apps").apply { mkdirs() }
            val uidDir = File(appsDir, "uid_10303").apply { mkdirs() }
            val pidDir = File(uidDir, "pid_22942").apply { mkdirs() }
            val rootFreeze = File(cgRoot, "cgroup.freeze").apply { writeText("1\n") } // must NOT be touched!
            val appsFreeze = File(appsDir, "cgroup.freeze").apply { writeText("0\n") }
            val uidFreeze = File(uidDir, "cgroup.freeze").apply { writeText("1\n") }
            val pidFreeze = File(pidDir, "cgroup.freeze").apply { writeText("0\n") }
            val pidEvents = File(pidDir, "cgroup.events").apply { writeText("populated 1\nfrozen 1\n") }

            // 1. Extract and execute the exact thaw_cgroup_v2_ancestors function from buildPinOomAndUnfreezeScript
            val pinScript = RootKeepAliveCommands.buildPinOomAndUnfreezeScript(pkg, appUid = 10303)
            val fnStart = pinScript.indexOf("thaw_cgroup_v2_ancestors() {")
            val fnEnd = pinScript.indexOf("\nprotect_pid()", fnStart)
            assertTrue("thaw_cgroup_v2_ancestors must exist", fnStart >= 0 && fnEnd > fnStart)
            val thawFn = pinScript.substring(fnStart, fnEnd)
                .replace("/sys/fs/cgroup", cgRoot.absolutePath)

            val runThaw = """
                ANY_FROZEN=0
                $thawFn
                thaw_cgroup_v2_ancestors '/apps/uid_10303/pid_22942'
                echo "ANY_FROZEN=${'$'}ANY_FROZEN"
            """.trimIndent()
            val thawOut = runSh(runThaw)
            assertTrue("Expected ANY_FROZEN=1, got:\n$thawOut", thawOut.contains("ANY_FROZEN=1"))
            assertEquals("Parent UID cgroup must be thawed to 0", "0", uidFreeze.readText().trim())
            assertEquals("PID cgroup remains 0", "0", pidFreeze.readText().trim())
            assertEquals("Apps cgroup remains 0", "0", appsFreeze.readText().trim())
            assertEquals("Root cgroup must never be modified", "1", rootFreeze.readText().trim())

            // 2. Verify buildStatusQueryScript ancestor walk detects parent freeze even when cgroup.events is unreadable
            uidFreeze.writeText("1\n")
            pidEvents.delete()
            val statusScript = RootKeepAliveCommands.buildStatusQueryScript(
                packageName = pkg,
                userId = 0,
                appPid = 22942,
                sdkInt = 36,
                workDir = workDir,
                appUid = 10303
            )
            assertTrue(statusScript.contains("cgroup.events"))
            assertTrue(statusScript.contains("/sys/fs/cgroup/apps/uid_\${APP_UID}/cgroup.freeze"))
            assertTrue(statusScript.contains("SMSF_FROZEN="))
            assertTrue(statusScript.contains("'oplus-status' '$pkg' 0"))

            val mockProc = File(mockRoot, "proc_22942").apply { mkdirs() }
            File(mockProc, "cgroup").writeText("0::/apps/uid_10303/pid_22942\n")
            val frzStart = statusScript.indexOf("FRZ=\"unknown\"")
            val frzEnd = statusScript.indexOf("echo \"SMSF_FROZEN=\$FRZ\"", frzStart)
            assertTrue(frzStart >= 0 && frzEnd > frzStart)
            val frzSnippet = statusScript.substring(frzStart, frzEnd + "echo \"SMSF_FROZEN=\$FRZ\"".length)
                .replace("/proc/\$APP_PID", mockProc.absolutePath)
                .replace("/sys/fs/cgroup", cgRoot.absolutePath)
            val statusOut = runSh("APP_PID=22942\nAPP_UID=10303\n$frzSnippet")
            assertTrue("Status snippet must detect parent UID freeze, got:\n$statusOut", statusOut.contains("SMSF_FROZEN=1"))

            // 3. Also verify cgroup.events `frozen 1` alone triggers SMSF_FROZEN=1
            uidFreeze.writeText("0\n")
            pidEvents.writeText("populated 1\nfrozen 1\n")
            val eventsOut = runSh("APP_PID=22942\nAPP_UID=10303\n$frzSnippet")
            assertTrue("Status snippet must detect cgroup.events frozen 1, got:\n$eventsOut", eventsOut.contains("SMSF_FROZEN=1"))

            // 4. When both cgroup.events and all ancestors are 0 -> SMSF_FROZEN=0
            pidEvents.writeText("populated 1\nfrozen 0\n")
            val unfrozenOut = runSh("APP_PID=22942\nAPP_UID=10303\n$frzSnippet")
            assertTrue("Status snippet must report unfrozen when all 0, got:\n$unfrozenOut", unfrozenOut.contains("SMSF_FROZEN=0"))
        } finally {
            mockRoot.deleteRecursively()
        }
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
            SMSF_OEM_OPLUS_BG=1
            SMSF_OEM_HANS_KA=1
            SMSF_OEM_INVALID_DOZE=0
            SMSF_OEM_DEEPSLEEP_CUT=0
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
        assertEquals(true, status.oemWhitelistActive)
        assertEquals(true, status.oemHansKeepAliveActive)
        assertEquals(false, status.inInvalidDozeWhitelist)
        assertEquals(false, status.oemDeepSleepNetworkCut)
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
        assertNull(denied.oemWhitelistActive)
        assertNull(denied.oemHansKeepAliveActive)
        assertNull(denied.inInvalidDozeWhitelist)
        assertNull(denied.oemDeepSleepNetworkCut)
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
                SMSF_OEM_OPLUS_BG=0
                SMSF_OEM_HANS_KA=0
                SMSF_OEM_INVALID_DOZE=1
                SMSF_OEM_DEEPSLEEP_CUT=1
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
        assertEquals(false, frozen.oemWhitelistActive)
        assertEquals(false, frozen.oemHansKeepAliveActive)
        assertEquals(true, frozen.inInvalidDozeWhitelist)
        assertEquals(true, frozen.oemDeepSleepNetworkCut)

        // Non-OPlus ROM omits OEM sentinels -> OEM fields remain null
        val nonOplus = RootKeepAliveCommands.parseStatusOutput(
            result = ShellResult(0, "SMSF_ROOT=1\nSMSF_FROZEN=0\n", "")
        )
        assertTrue(nonOplus.rootGranted)
        assertNull(nonOplus.oemWhitelistActive)
        assertNull(nonOplus.oemHansKeepAliveActive)
        assertNull(nonOplus.inInvalidDozeWhitelist)
        assertNull(nonOplus.oemDeepSleepNetworkCut)

        // Default-allowed AOSP `cmd appops get` prints "No operations." -> appOpsAllowed = true
        val noOps = RootKeepAliveCommands.parseStatusOutput(
            result = ShellResult(0, "SMSF_ROOT=1\nSMSF_APPOPS=No operations.\n", "")
        )
        assertEquals(true, noOps.appOpsAllowed)
    }

    @Test
    fun watchdogCleanup_preservesNewDaemonLockDirWhenPidFileBelongsToAnotherProcess() {
        val shBinary = File("/bin/sh")
        assumeTrue("Skipping /bin/sh runtime check because /bin/sh is not available", shBinary.exists() && shBinary.canExecute())

        val watchdogScript = RootKeepAliveCommands.buildWatchdogScript(
            WatchdogScriptSpec(
                packageName = pkg,
                userId = 0,
                appUid = 10303,
                sdkInt = 36,
                workDir = workDir,
                foregroundServiceComponent = fgService,
                shortForegroundServiceComponent = shortFgService,
                startAction = "START",
                notificationServiceComponent = notifService,
                shortNotificationServiceComponent = shortNotifService
            )
        )
        val fnStart = watchdogScript.indexOf("cleanup() {")
        val fnEnd = watchdogScript.indexOf("trap 'cleanup'", fnStart)
        assertTrue("cleanup() must exist", fnStart >= 0 && fnEnd > fnStart)
        val cleanupFn = watchdogScript.substring(fnStart, fnEnd)

        val mockRoot = File.createTempFile("smsf_lock_", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val pidFile = File(mockRoot, "watchdog.pid")
            val lockDir = File(mockRoot, "watchdog.lock").apply { mkdirs() }

            // Case 1: PID_FILE already owned by a new daemon PID (99999 != $$) -> cleanup MUST preserve both PID_FILE and LOCK_DIR
            pidFile.writeText("99999\n")
            runSh(
                """
                PID_FILE='${pidFile.absolutePath}'
                LOCK_DIR='${lockDir.absolutePath}'
                SLEEP_PID=""
                LOCK_OWNED=1
                $cleanupFn
                cleanup
                """.trimIndent()
            )
            assertTrue("New daemon PID_FILE must remain untouched", pidFile.exists())
            assertEquals("99999", pidFile.readText().trim())
            assertTrue("New daemon LOCK_DIR must NOT be deleted by dying old daemon", lockDir.isDirectory)

            // Case 2: PID_FILE belongs to current shell ($$) -> cleanup removes both PID_FILE and LOCK_DIR
            runSh(
                """
                PID_FILE='${pidFile.absolutePath}'
                LOCK_DIR='${lockDir.absolutePath}'
                SLEEP_PID=""
                LOCK_OWNED=1
                echo "${'$'}${'$'}" > "${'$'}PID_FILE"
                $cleanupFn
                cleanup
                """.trimIndent()
            )
            assertFalse("Own PID_FILE must be removed", pidFile.exists())
            assertFalse("Own LOCK_DIR must be removed", lockDir.exists())
        } finally {
            mockRoot.deleteRecursively()
        }
    }

    @Test
    fun oplusDetectCondition_rejectsZeroExitEmptyPmPathOnNonOplusRoms() {
        val shBinary = File("/bin/sh")
        assumeTrue("Skipping /bin/sh runtime check because /bin/sh is not available", shBinary.exists() && shBinary.canExecute())

        val mockRoot = File.createTempFile("smsf_oplus_detect_", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val binDir = File(mockRoot, "bin").apply { mkdirs() }
            val appProcLog = File(mockRoot, "app_proc.log")
            val apkFile = File(mockRoot, "base.apk").apply { writeText("fake-apk") }

            // Simulate Android 8–9 `pm path` exiting 0 with EMPTY stdout for missing com.oplus.battery
            File(binDir, "pm").apply {
                writeText(
                    """
                    #!/bin/sh
                    if [ "${'$'}1" = "path" ] && [ "${'$'}2" = "com.oplus.battery" ]; then
                        exit 0
                    fi
                    printf 'package:%s\r\n' '${apkFile.absolutePath}'
                    exit 0
                    """.trimIndent() + "\n"
                )
                setExecutable(true)
            }
            File(binDir, "app_process").apply {
                writeText(
                    """
                    #!/bin/sh
                    echo "${'$'}*" >> '${appProcLog.absolutePath}'
                    """.trimIndent() + "\n"
                )
                setExecutable(true)
            }

            val oemCmd = RootKeepAliveCommands.buildOemBridgeCommand(
                RootOemBridge.CMD_OPLUS_ALLOW,
                pkg,
                userId = 10,
                workDir = mockRoot.absolutePath
            )
            assertTrue(oemCmd.contains("[ -n \"\$(pm path com.oplus.battery 2>/dev/null)\" ]"))
            assertTrue(oemCmd.contains("pm path --user 10 '$pkg'"))

            // Rewrite hardcoded /data/oplus paths to nonexistent temp subpaths so test is host-independent
            val isolatedCmd = oemCmd
                .replace("/data/oplus", "${mockRoot.absolutePath}/no_oplus")
                .replace("/data/oppo", "${mockRoot.absolutePath}/no_oppo")
            runSh("PATH='${binDir.absolutePath}':\"${'$'}PATH\"\n$isolatedCmd")
            assertFalse("Non-OPlus ROM with empty exit-0 pm path must NOT invoke app_process", appProcLog.exists())

            // Now create fake OPlus indicator dir -> CRLF pm path + --user 10 must resolve cleanly and invoke app_process
            File(mockRoot, "no_oplus/os/battery").mkdirs()
            runSh("PATH='${binDir.absolutePath}':\"${'$'}PATH\"\n$isolatedCmd")
            assertTrue("Expected app_process invocation on OPlus ROM", appProcLog.exists())
            assertTrue(appProcLog.readText().contains("oplus-allow $pkg 10"))
        } finally {
            mockRoot.deleteRecursively()
        }
    }

    @Test
    fun watchdogFgsAndNotifChecks_requireIsForegroundAndIsolateUsers() {
        val shBinary = File("/bin/sh")
        assumeTrue("Skipping /bin/sh runtime check because /bin/sh is not available", shBinary.exists() && shBinary.canExecute())

        val watchdogScript = RootKeepAliveCommands.buildWatchdogScript(
            WatchdogScriptSpec(
                packageName = pkg,
                userId = 0,
                appUid = 10303,
                sdkInt = 36,
                workDir = workDir,
                foregroundServiceComponent = fgService,
                shortForegroundServiceComponent = shortFgService,
                startAction = "START",
                notificationServiceComponent = notifService,
                shortNotificationServiceComponent = shortNotifService
            )
        )
        // Verify watchdog uses AND-check (no OR pattern between app=ProcessRecord and isForeground=true)
        assertFalse(watchdogScript.contains("*\"app=ProcessRecord\"*|*\"isForeground=true\"*"))
        assertTrue(watchdogScript.contains("pid_matches_uid"))

        val fgsStart = watchdogScript.indexOf("SVC_OUT=\$(dumpsys activity services")
        val fgsEnd = watchdogScript.indexOf("ANY_FROZEN=0", fgsStart)
        assertTrue("FGS health check block must exist", fgsStart >= 0 && fgsEnd > fgsStart)
        // Trim the trailing `fi` that closes `if [ -z "$MAIN_PIDS" ] ... elif`
        val rawFgsBlock = watchdogScript.substring(fgsStart, fgsEnd).trimEnd()
        val fgsBlock = rawFgsBlock.substringBeforeLast("\n    fi").trimEnd()

        val mockRoot = File.createTempFile("smsf_fgs_", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val binDir = File(mockRoot, "bin").apply { mkdirs() }
            val dumpFile = File(mockRoot, "svc.dump")
            val restartLog = File(mockRoot, "restart.log")

            File(binDir, "dumpsys").apply {
                writeText("#!/bin/sh\ncat '${dumpFile.absolutePath}'\n")
                setExecutable(true)
            }

            fun runFgsCheck(userId: Int, dumpText: String): Boolean {
                dumpFile.writeText(dumpText)
                restartLog.delete()
                runSh(
                    """
                    PATH='${binDir.absolutePath}':"${'$'}PATH"
                    USER_ID=$userId
                    SHORT_SERVICE_COMP='$shortFgService'
                    RESTARTED=0
                    start_foreground_service() { echo "STARTED" >> '${restartLog.absolutePath}'; }
                    sleep() { :; }
                    $fgsBlock
                    """.trimIndent()
                )
                return restartLog.exists() && restartLog.readText().contains("STARTED")
            }

            // 1. Healthy u0 foreground service -> MUST NOT restart for user 0
            val healthyU0 = """
                * ServiceRecord{1234 u0 $shortFgService}
                  app=ProcessRecord{abcd 1234:$pkg/u0a303}
                  isForeground=true foregroundId=1
            """.trimIndent() + "\n"
            assertFalse("Healthy u0 FGS must not restart", runFgsCheck(0, healthyU0))

            // 2. Non-foreground ServiceRecord (app=ProcessRecord present, isForeground=false) -> MUST restart!
            val demotedU0 = """
                * ServiceRecord{1234 u0 $shortFgService}
                  app=ProcessRecord{abcd 1234:$pkg/u0a303}
                  isForeground=false
            """.trimIndent() + "\n"
            assertTrue("Demoted non-foreground service must trigger FGS restart", runFgsCheck(0, demotedU0))

            // 3. Multi-user isolation: healthy u0 FGS must NOT suppress restart for u10!
            assertTrue("u0 FGS must not satisfy u10 health check", runFgsCheck(10, healthyU0))

            // 4. Healthy u10 FGS satisfies u10
            val healthyU10 = """
                * ServiceRecord{1234 u0 $shortFgService}
                  app=ProcessRecord{abcd 1234:$pkg/u0a303}
                  isForeground=false
                * ServiceRecord{5678 u10 $shortFgService}
                  app=ProcessRecord{ef01 5678:$pkg/u10a303}
                  isForeground=true
            """.trimIndent() + "\n"
            assertFalse("Healthy u10 FGS must not restart", runFgsCheck(10, healthyU10))
        } finally {
            mockRoot.deleteRecursively()
        }
    }

    @Test
    fun oemDeepSleepScript_handlesSettingsFailureWithoutCorruptingBackupOrStatus() {
        val shBinary = File("/bin/sh")
        assumeTrue("Skipping /bin/sh runtime check because /bin/sh is not available", shBinary.exists() && shBinary.canExecute())

        val mockRoot = File.createTempFile("smsf_ds_err_", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val binDir = File(mockRoot, "bin").apply { mkdirs() }
            val mockWorkDir = File(mockRoot, "work").apply { mkdirs() }
            val modeFile = File(mockRoot, "mode.txt")
            val prevFile = File(mockWorkDir, RootKeepAliveConstants.OEM_DEEPSLEEP_PREV_FILE)

            File(binDir, "pm").apply {
                writeText("#!/bin/sh\necho 'package:/system_ext/app/Battery/Battery.apk'\nexit 0\n")
                setExecutable(true)
            }
            File(binDir, "settings").apply {
                val modePath = modeFile.absolutePath
                writeText(
                    """
                    #!/bin/sh
                    MODE=${'$'}(cat '$modePath')
                    if [ "${'$'}1" = "get" ]; then
                        if [ "${'$'}MODE" = "fail_get" ]; then
                            exit 1
                        fi
                        echo "1"
                        exit 0
                    fi
                    if [ "${'$'}1" = "put" ]; then
                        if [ "${'$'}MODE" = "fail_put" ]; then
                            exit 1
                        fi
                        exit 0
                    fi
                    exit 0
                    """.trimIndent() + "\n"
                )
                setExecutable(true)
            }

            val applyScript = RootKeepAliveCommands.buildBatchedApplyScript(
                packageName = pkg,
                userId = 0,
                appUid = 10303,
                sdkInt = 36,
                workDir = mockWorkDir.absolutePath,
                config = RootKeepAliveConfig(
                    enabled = true,
                    enableDozeAndAppOps = false,
                    enableOomScoreAdj = false,
                    enableUnfreeze = false,
                    enableWatchdog = false,
                    enableNotificationListenerGuard = false,
                    enableDisableOemDeepSleep = true
                )
            )
            val applySnippet = applyScript.substring(0, applyScript.indexOf("WORK_DIR="))
            val statusScript = RootKeepAliveCommands.buildStatusQueryScript(
                packageName = pkg,
                userId = 0,
                appPid = 0,
                sdkInt = 36,
                workDir = mockWorkDir.absolutePath,
                appUid = 10303
            )
            val dsStatusStart = statusScript.indexOf("if [ -n \"\$(pm path com.oplus.battery")
            val dsStatusEnd = statusScript.indexOf("if [ -d /data/oplus/os/battery", dsStatusStart)
            val statusSnippet = statusScript.substring(dsStatusStart, dsStatusEnd)

            // 1. Transient `settings get` failure -> must NOT create empty oem_deepsleep.prev, and status omits sentinel
            modeFile.writeText("fail_get")
            runSh("PATH='${binDir.absolutePath}':\"${'$'}PATH\"\n$applySnippet")
            assertFalse("Failed settings get must not write corrupted empty prev file", prevFile.exists())
            val failedStatusOut = runSh("PATH='${binDir.absolutePath}':\"${'$'}PATH\"\n$statusSnippet")
            assertFalse("Failed settings get must not falsely emit SMSF_OEM_DEEPSLEEP_CUT=1", failedStatusOut.contains("SMSF_OEM_DEEPSLEEP_CUT="))

            // 2. `settings get` succeeds ("1") but `settings put ... 0` fails -> temp prev file must be cleaned up
            modeFile.writeText("fail_put")
            val failPutOut = runSh("PATH='${binDir.absolutePath}':\"${'$'}PATH\"\n$applySnippet")
            assertTrue(failPutOut.contains("SMSF_APPLY_OEM_DEEPSLEEP=0"))
            assertFalse("Failed settings put must roll back newly created prev file", prevFile.exists())
        } finally {
            mockRoot.deleteRecursively()
        }
    }

    @Test
    fun hybridCgroupV1AndV2_statusDetectsV1FrozenEvenWhenV2IsUnfrozen() {
        val shBinary = File("/bin/sh")
        assumeTrue("Skipping /bin/sh runtime check because /bin/sh is not available", shBinary.exists() && shBinary.canExecute())

        val mockRoot = File.createTempFile("smsf_hybrid_cg_", "_dir").apply {
            delete()
            mkdirs()
        }
        try {
            val cgRoot = File(mockRoot, "sys_cgroup")
            val v2PidDir = File(cgRoot, "apps/uid_10303/pid_22942").apply { mkdirs() }
            File(v2PidDir, "cgroup.events").writeText("populated 1\nfrozen 0\n")
            File(v2PidDir, "cgroup.freeze").writeText("0\n")

            val v1Dir = File(cgRoot, "freezer/frozen_app").apply { mkdirs() }
            File(v1Dir, "freezer.state").writeText("FROZEN\n")

            val mockProc = File(mockRoot, "proc_22942").apply { mkdirs() }
            File(mockProc, "cgroup").writeText(
                "0::/apps/uid_10303/pid_22942\n3:freezer:/frozen_app\n"
            )

            val statusScript = RootKeepAliveCommands.buildStatusQueryScript(
                packageName = pkg,
                userId = 0,
                appPid = 22942,
                sdkInt = 31,
                workDir = workDir,
                appUid = 10303
            )
            val frzStart = statusScript.indexOf("FRZ=\"unknown\"")
            val frzEnd = statusScript.indexOf("echo \"SMSF_FROZEN=\$FRZ\"", frzStart)
            val frzSnippet = statusScript.substring(frzStart, frzEnd + "echo \"SMSF_FROZEN=\$FRZ\"".length)
                .replace("/proc/\$APP_PID", mockProc.absolutePath)
                .replace("/sys/fs/cgroup", cgRoot.absolutePath)

            val out = runSh("APP_PID=22942\nAPP_UID=10303\n$frzSnippet")
            assertTrue("Hybrid v1 FROZEN must not be masked by v2 0, got:\n$out", out.contains("SMSF_FROZEN=FROZEN"))
        } finally {
            mockRoot.deleteRecursively()
        }
    }

    @Test
    fun buildStopWatchdogCommand_usesFastPidofPrimaryAndSingleProcessGrepFallback() {
        val stopCmd = RootKeepAliveCommands.buildStopWatchdogCommand(workDir)
        assertTrue(stopCmd.contains("pidof sh 2>/dev/null"))
        assertTrue(stopCmd.contains("pidof mksh 2>/dev/null"))
        assertTrue(stopCmd.contains("grep -alF \"\$SCRIPT_PATH\" /proc/[0-9]*/cmdline"))
        assertFalse(
            "Must NOT scan all /proc/[0-9]*/cmdline PIDs with per-PID tr forks (causes 12s+ timeout on Android)",
            stopCmd.contains("for _PF in /proc/[0-9]*/cmdline")
        )
        assertTrue(stopCmd.contains("kill -TERM -\"\$OLD_PID\""))
        assertTrue(stopCmd.contains("kill -KILL -\"\$OLD_PID\""))
        assertTrue(stopCmd.contains("kill -TERM -\"\$P\""))
        assertTrue(stopCmd.contains("kill -KILL -\"\$P\""))
    }

    private fun runSh(script: String): String {
        val tempFile = File.createTempFile("smsf_run_", ".sh")
        try {
            tempFile.writeText(script, Charsets.UTF_8)
            val proc = ProcessBuilder("/bin/sh", tempFile.absolutePath)
                .redirectErrorStream(true)
                .start()
            val output = proc.inputStream.bufferedReader(Charsets.UTF_8).readText()
            val exitCode = proc.waitFor()
            assertEquals("POSIX sh execution failed (exit=$exitCode):\n$output", 0, exitCode)
            return output
        } finally {
            tempFile.delete()
        }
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
