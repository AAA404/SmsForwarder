package cn.ppps.forwarder.utils.root

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RootKeepAliveManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class FakeShellExecutor(
        var suBinaryHint: Boolean = true,
        var rootAccessGranted: Boolean = true,
        var handler: (script: String, timeoutMs: Long) -> ShellResult = { _, _ ->
            ShellResult(0, "", "")
        }
    ) : ShellExecutor {
        val executedScripts = mutableListOf<String>()
        val timeoutsUsed = mutableListOf<Long>()
        var checkRootCalls = 0

        override fun hasSuBinaryHint(): Boolean = suBinaryHint

        override suspend fun execRoot(script: String, timeoutMs: Long): ShellResult {
            executedScripts += script
            timeoutsUsed += timeoutMs
            return handler(script, timeoutMs)
        }

        override suspend fun checkRootAccess(timeoutMs: Long): Boolean {
            checkRootCalls++
            timeoutsUsed += timeoutMs
            return rootAccessGranted
        }
    }

    private fun createEnv(
        isMainProcess: Boolean = true,
        localDoze: Boolean? = false
    ): RootEnvironment {
        val workDir = File(tempFolder.root, RootKeepAliveConstants.WORK_DIR_NAME)
        return RootEnvironment(
            packageName = "cn.ppps.forwarder",
            workDir = workDir,
            isMainProcess = isMainProcess,
            localDozeWhitelisted = { localDoze }
        )
    }

    private fun createManager(
        shell: ShellExecutor,
        sdkInt: Int = 34,
        pid: Int = 4321,
        uid: Int = 10234,
        clock: () -> Long = { 10_000L },
        localOom: Int? = 200
    ): RootKeepAliveManager {
        return RootKeepAliveManager(
            shellExecutor = shell,
            sdkIntProvider = { sdkInt },
            pidProvider = { pid },
            uidProvider = { uid },
            timeProvider = clock,
            ioDispatcher = Dispatchers.Unconfined,
            startupVerifyDelayMs = 0L,
            applyDebounceMs = 3_000L,
            localOomScoreReader = { localOom },
            logger = { _, _, _ -> }
        )
    }

    @Test
    fun applyIfEnabled_disabledConfigRunsZeroShellCommands() = runBlocking {
        val shell = FakeShellExecutor()
        val manager = createManager(shell)
        val env = createEnv()

        val report = manager.applyIfEnabled(env, RootKeepAliveConfig(enabled = false))
        assertNull(report)
        assertTrue(shell.executedScripts.isEmpty())
        assertEquals(0, shell.checkRootCalls)
        assertFalse(File(env.workDir, RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME).exists())
    }

    @Test
    fun applyIfEnabled_nonMainProcessIsSkipped() = runBlocking {
        val shell = FakeShellExecutor()
        val manager = createManager(shell)
        val env = createEnv(isMainProcess = false)

        val report = manager.applyIfEnabled(env, RootKeepAliveConfig(enabled = true))
        assertNull(report)
        assertTrue(shell.executedScripts.isEmpty())
    }

    @Test
    fun requestRootAndApply_deniedRootDegradesGracefullyWithoutWritingScript() = runBlocking {
        val shell = FakeShellExecutor(suBinaryHint = false, rootAccessGranted = false) { script, _ ->
            if (script == RootKeepAliveCommands.buildRootCheckCommand()) {
                ShellResult(1, "", "Permission denied")
            } else {
                ShellResult(1, "", "unexpected script")
            }
        }
        val manager = createManager(shell, localOom = 200)
        val env = createEnv(localDoze = true)

        val report = manager.requestRootAndApply(env, RootKeepAliveConfig(enabled = true))
        assertFalse(report.rootGranted)
        assertFalse(report.isSuccess)
        assertEquals("Permission denied", report.errorMessage)
        assertEquals("Permission denied", report.status.detailMessage)
        assertEquals(1, shell.executedScripts.size)
        assertEquals(RootKeepAliveCommands.buildRootCheckCommand(), shell.executedScripts.single())
        assertEquals(RootKeepAliveConstants.INTERACTIVE_ROOT_CHECK_TIMEOUT_MS, shell.timeoutsUsed.first())
        assertFalse(File(env.workDir, RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME).exists())
        // Local fallback telemetry still populated
        assertEquals(200, report.status.oomScoreAdj)
        assertEquals(true, report.status.dozeWhitelisted)
    }

    @Test
    fun requestRootAndApply_grantedRootWritesWatchdogAppliesLayersAndQueriesLiveStatus() = runBlocking {
        val shell = FakeShellExecutor(suBinaryHint = true, rootAccessGranted = true) { script, _ ->
            if (script == RootKeepAliveCommands.buildRootCheckCommand()) {
                ShellResult(0, "uid=0(root) gid=0(root)\n", "")
            } else if (script.contains(RootKeepAliveCommands.SENTINEL_APPLY_DOZE)) {
                ShellResult(
                    0,
                    """
                    SMSF_UID=0
                    SMSF_OEM_HANS_KA=1
                    SMSF_OEM_OPLUS_ALLOW=1
                    SMSF_APPLY_DOZE=1
                    SMSF_APPLY_OEM_DEEPSLEEP=1
                    SMSF_APPLY_NOTIF=1
                    SMSF_APPLY_OOM=1
                    SMSF_APPLY_WD_STOP=1
                    SMSF_APPLY_WD_START=1
                    """.trimIndent(),
                    ""
                )
            } else {
                ShellResult(
                    0,
                    """
                    SMSF_ROOT=1
                    SMSF_WD_ALIVE=1
                    SMSF_WD_PID=8888
                    SMSF_WD_HEARTBEAT=1730000500
                    SMSF_OOM_ADJ=-900
                    SMSF_FROZEN=0
                    SMSF_DOZE=1
                    SMSF_APPOPS=Uid mode: RUN_ANY_IN_BACKGROUND: allow
                    SMSF_OEM_OPLUS_BG=1
                    SMSF_OEM_HANS_KA=1
                    SMSF_OEM_INVALID_DOZE=0
                    SMSF_OEM_DEEPSLEEP_CUT=0
                    """.trimIndent(),
                    ""
                )
            }
        }
        val manager = createManager(shell, sdkInt = 35, uid = 10234)
        val env = createEnv()
        val config = RootKeepAliveConfig(
            enabled = true,
            enableDisableOemDeepSleep = true,
            watchdogIntervalSeconds = 45,
            oomScoreAdj = -950
        )

        val report = manager.requestRootAndApply(env, config)
        assertTrue(report.isSuccess)
        assertTrue(report.rootGranted)
        assertTrue(report.appliedDozeAndAppOps)
        assertTrue(report.appliedOemExemption)
        assertTrue(report.appliedOemHansKeepAlive)
        assertTrue(report.appliedOemDeepSleepDisable)
        assertTrue(report.appliedOomScoreAdj)
        assertTrue(report.appliedNotificationListener)
        assertTrue(report.watchdogStarted)
        assertFalse(report.watchdogStopped)

        assertTrue(report.status.rootGranted)
        assertTrue(report.status.watchdogRunning)
        assertEquals(8888, report.status.watchdogPid)
        assertEquals(-900, report.status.oomScoreAdj)
        assertEquals(true, report.status.dozeWhitelisted)
        assertEquals(FreezeState.UNFROZEN, report.status.freezeState)
        assertEquals(true, report.status.oemWhitelistActive)
        assertEquals(true, report.status.oemHansKeepAliveActive)
        assertEquals(false, report.status.inInvalidDozeWhitelist)
        assertEquals(false, report.status.oemDeepSleepNetworkCut)

        // Verify watchdog script was atomically written with configured interval & oom_score_adj
        val scriptFile = File(env.workDir, RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME)
        assertTrue(scriptFile.exists())
        val scriptText = scriptFile.readText(Charsets.UTF_8)
        assertTrue(scriptText.contains("INTERVAL=45"))
        assertTrue(scriptText.contains("OOM_ADJ=-950"))
        assertTrue(scriptText.contains("SHORT_NOTIF_COMP='cn.ppps.forwarder/.service.NotificationService'"))
        assertTrue(scriptText.contains("ensure_oplus_hans_keepalive"))
        assertEquals(3, shell.executedScripts.size) // 1 root check + 1 batched apply + 1 live status query
        val workDirPath = env.workDir.absolutePath
        assertEquals(RootKeepAliveCommands.buildRootCheckCommand(), shell.executedScripts[0])
        assertTrue(shell.executedScripts[1].contains("'oplus-allow' 'cn.ppps.forwarder' 0 '$workDirPath'"))
        assertTrue(shell.executedScripts[1].contains("settings put secure deepsleep_switch_state 0"))
        assertTrue(shell.executedScripts[2].contains("APP_UID=10234"))
        assertTrue(shell.executedScripts[2].contains("'oplus-status' 'cn.ppps.forwarder' 0 '$workDirPath'"))
        assertTrue(shell.executedScripts[2].contains("deepsleep_switch_state"))
    }

    @Test
    fun requestRootAndApply_preservesRootGrantedAndRealErrorWhenBatchedApplyTimesOut() = runBlocking {
        val shell = FakeShellExecutor(suBinaryHint = true, rootAccessGranted = true) { script, _ ->
            when {
                script == RootKeepAliveCommands.buildRootCheckCommand() ->
                    ShellResult(0, "uid=0(root)\n", "")
                script.contains(RootKeepAliveCommands.SENTINEL_APPLY_DOZE) ->
                    ShellResult(
                        exitCode = -1,
                        stdout = "SMSF_UID=0\nSMSF_APPLY_DOZE=1\n",
                        stderr = "",
                        timedOut = true,
                        error = "Root command timed out after 20000ms"
                    )
                else ->
                    ShellResult(
                        exitCode = 0,
                        stdout = "SMSF_ROOT=1\nSMSF_WD_ALIVE=0\nSMSF_OOM_ADJ=-900\nSMSF_DOZE=1\n",
                        stderr = ""
                    )
            }
        }
        val manager = createManager(shell)
        val env = createEnv()

        val report = manager.requestRootAndApply(env, RootKeepAliveConfig(enabled = true))
        assertTrue("Root was verified by id=uid=0; timeout must NOT flip rootGranted to false", report.rootGranted)
        assertFalse(report.isSuccess)
        assertTrue(report.appliedDozeAndAppOps)
        assertEquals("Root command timed out after 20000ms", report.errorMessage)
        assertTrue(report.status.rootGranted)
        assertEquals("Root command timed out after 20000ms", report.status.detailMessage)
    }

    @Test
    fun requestRootAndApply_preservesRealSuErrorAndStderrOnGenuineDenial() = runBlocking {
        val unavailableShell = FakeShellExecutor(suBinaryHint = false, rootAccessGranted = false) { _, _ ->
            ShellResult(
                exitCode = -1,
                stdout = "",
                stderr = "",
                error = "su unavailable: Cannot run program \"su\""
            )
        }
        val unavailableReport = createManager(unavailableShell).requestRootAndApply(
            createEnv(),
            RootKeepAliveConfig(enabled = true)
        )
        assertFalse(unavailableReport.rootGranted)
        assertEquals("su unavailable: Cannot run program \"su\"", unavailableReport.errorMessage)
        assertEquals("su unavailable: Cannot run program \"su\"", unavailableReport.status.detailMessage)

        val deniedShell = FakeShellExecutor(suBinaryHint = true, rootAccessGranted = false) { _, _ ->
            ShellResult(
                exitCode = 1,
                stdout = "",
                stderr = "Permission denied by Magisk\n"
            )
        }
        val deniedReport = createManager(deniedShell).requestRootAndApply(
            createEnv(),
            RootKeepAliveConfig(enabled = true)
        )
        assertFalse(deniedReport.rootGranted)
        assertEquals("Permission denied by Magisk", deniedReport.errorMessage)
        assertEquals("Permission denied by Magisk", deniedReport.status.detailMessage)
    }

    @Test
    fun applyIfEnabled_debouncesDuplicateCallsWithinWindowAndReappliesOnConfigChange() = runBlocking {
        var nowMs = 10_000L
        val shell = FakeShellExecutor { _, _ ->
            ShellResult(
                0,
                """
                SMSF_UID=0
                SMSF_APPLY_DOZE=1
                SMSF_APPLY_OOM=1
                SMSF_APPLY_WD_STOP=1
                SMSF_APPLY_WD_START=1
                """.trimIndent(),
                ""
            )
        }
        val manager = createManager(shell, clock = { nowMs })
        val env = createEnv()
        val cfg1 = RootKeepAliveConfig(enabled = true, watchdogIntervalSeconds = 30)

        val r1 = manager.applyIfEnabled(env, cfg1)
        assertNotNull(r1)
        assertTrue(r1!!.rootGranted)
        assertEquals(1, shell.executedScripts.size)

        // Within 3s debounce window with identical config -> cached, zero extra su invocations
        nowMs = 11_000L
        val r2 = manager.applyIfEnabled(env, cfg1)
        assertEquals(r1, r2)
        assertEquals(1, shell.executedScripts.size)

        // Config changed within window -> immediately reapplies
        val cfg2 = cfg1.copy(watchdogIntervalSeconds = 60)
        manager.applyIfEnabled(env, cfg2)
        assertEquals(2, shell.executedScripts.size)

        // Force flag bypasses debounce
        manager.applyIfEnabled(env, cfg2, force = true)
        assertEquals(3, shell.executedScripts.size)

        // After debounce window expires -> reapplies
        nowMs = 15_000L
        manager.applyIfEnabled(env, cfg2)
        assertEquals(4, shell.executedScripts.size)
    }

    @Test
    fun applyIfEnabled_withWatchdogDisabledStopsExistingDaemonInsteadOfStarting() = runBlocking {
        val shell = FakeShellExecutor { _, _ ->
            ShellResult(
                0,
                """
                SMSF_UID=0
                SMSF_APPLY_DOZE=1
                SMSF_APPLY_WD_STOP=1
                """.trimIndent(),
                ""
            )
        }
        val manager = createManager(shell)
        val env = createEnv()
        val cfg = RootKeepAliveConfig(
            enabled = true,
            enableDozeAndAppOps = true,
            enableOomScoreAdj = false,
            enableUnfreeze = false,
            enableWatchdog = false,
            enableNotificationListenerGuard = false
        )

        val report = manager.applyIfEnabled(env, cfg)
        assertNotNull(report)
        assertTrue(report!!.isSuccess)
        assertTrue(report.appliedDozeAndAppOps)
        assertFalse(report.watchdogStarted)
        assertTrue(report.watchdogStopped)
        assertFalse(shell.executedScripts.single().contains("SMSF_APPLY_WD_START"))
    }

    @Test
    fun stopWatchdog_createsStopFlagExecutesStopScriptAndClearsDebounceCache() = runBlocking {
        val shell = FakeShellExecutor { _, _ ->
            ShellResult(0, "SMSF_APPLY_WD_STOP=1\n", "")
        }
        val manager = createManager(shell)
        val env = createEnv()
        env.workDir.mkdirs()

        val stopped = manager.stopWatchdog(env)
        assertTrue(stopped)
        assertTrue(File(env.workDir, RootKeepAliveConstants.WATCHDOG_STOP_FILE).exists())
        assertEquals(1, shell.executedScripts.size)
        assertTrue(shell.executedScripts.single().contains("kill -TERM"))
        assertFalse(shell.executedScripts.single().contains("oplus-remove"))
        assertEquals(RootKeepAliveConstants.STOP_WATCHDOG_TIMEOUT_MS, shell.timeoutsUsed.single())
    }

    @Test
    fun disableAndClean_stopsWatchdogAndRemovesOemWhitelist() = runBlocking {
        val shell = FakeShellExecutor { _, _ ->
            ShellResult(0, "SMSF_APPLY_WD_STOP=1\nSMSF_OEM_OPLUS_REMOVE=1\n", "")
        }
        val manager = createManager(shell, uid = 10303)
        val env = createEnv()
        env.workDir.mkdirs()

        val stopped = manager.disableAndClean(env)
        assertTrue(stopped)
        assertTrue(File(env.workDir, RootKeepAliveConstants.WATCHDOG_STOP_FILE).exists())
        assertEquals(1, shell.executedScripts.size)
        val script = shell.executedScripts.single()
        assertTrue(script.contains("kill -TERM"))
        assertTrue(script.contains(RootKeepAliveConstants.OEM_DEEPSLEEP_PREV_FILE))
        assertTrue(script.contains("'oplus-remove' 'cn.ppps.forwarder' 0 '${env.workDir.absolutePath}'"))
        assertEquals(RootKeepAliveConstants.STOP_WATCHDOG_TIMEOUT_MS, shell.timeoutsUsed.single())
    }

    @Test
    fun applyIfEnabled_optInOemDeepSleepDefaultFalseRestoresInsteadOfDisabling() = runBlocking {
        val shell = FakeShellExecutor { _, _ ->
            ShellResult(
                0,
                """
                SMSF_UID=0
                SMSF_APPLY_DOZE=1
                SMSF_APPLY_WD_STOP=1
                """.trimIndent(),
                ""
            )
        }
        val manager = createManager(shell)
        val env = createEnv()
        val cfg = RootKeepAliveConfig(
            enabled = true,
            enableWatchdog = false
        )
        assertFalse(cfg.enableDisableOemDeepSleep)

        val report = manager.applyIfEnabled(env, cfg)
        assertNotNull(report)
        assertTrue(report!!.isSuccess)
        assertFalse(report.appliedOemDeepSleepDisable)
        val script = shell.executedScripts.single()
        assertFalse(script.contains("settings put secure deepsleep_switch_state 0"))
        assertTrue(script.contains(RootKeepAliveConstants.OEM_DEEPSLEEP_PREV_FILE))
    }

    @Test
    fun queryStatus_withoutRootReturnsLocalFallbackWithoutInvokingSu() = runBlocking {
        val shell = FakeShellExecutor(suBinaryHint = false)
        val manager = createManager(shell, localOom = 0)
        val env = createEnv(localDoze = true)

        val status = manager.queryStatus(env, useRoot = false)
        assertFalse(status.rootGranted)
        assertFalse(status.watchdogRunning)
        assertEquals(0, status.oomScoreAdj)
        assertEquals(true, status.dozeWhitelisted)
        assertTrue(shell.executedScripts.isEmpty())
    }

    @Test
    fun applyIfEnabled_handlesSuTimeoutGracefully() = runBlocking {
        val shell = FakeShellExecutor { _, _ ->
            ShellResult(-1, "", "", timedOut = true, error = "Root command timed out after 8000ms")
        }
        val manager = createManager(shell)
        val env = createEnv()

        val report = manager.applyIfEnabled(env, RootKeepAliveConfig(enabled = true))
        assertNotNull(report)
        assertFalse(report!!.rootGranted)
        assertFalse(report.isSuccess)
        assertEquals("Root command timed out after 8000ms", report.errorMessage)
    }

    @Test
    fun applyIfEnabled_debounceSkipsUnverifiedCacheWhenVerifyLiveStatusRequested() = runBlocking {
        var nowMs = 10_000L
        val shell = FakeShellExecutor { script, _ ->
            if (script.contains(RootKeepAliveCommands.SENTINEL_APPLY_DOZE)) {
                ShellResult(
                    0,
                    """
                    SMSF_UID=0
                    SMSF_APPLY_DOZE=1
                    SMSF_APPLY_OOM=1
                    SMSF_APPLY_WD_STOP=1
                    SMSF_APPLY_WD_START=1
                    """.trimIndent(),
                    ""
                )
            } else {
                ShellResult(
                    0,
                    """
                    SMSF_ROOT=1
                    SMSF_WD_ALIVE=1
                    SMSF_WD_PID=7777
                    SMSF_OOM_ADJ=-900
                    SMSF_FROZEN=0
                    SMSF_DOZE=1
                    SMSF_APPOPS=No operations.
                    """.trimIndent(),
                    ""
                )
            }
        }
        val manager = createManager(shell, clock = { nowMs })
        val env = createEnv()
        val cfg = RootKeepAliveConfig(enabled = true)

        // 1. Unverified apply (e.g. App.onCreate) populates local-only status (watchdogRunning=false)
        val localReport = manager.applyIfEnabled(env, cfg, verifyLiveStatus = false)
        assertNotNull(localReport)
        assertFalse(localReport!!.status.watchdogRunning)
        assertEquals(1, shell.executedScripts.size)

        // 2. Within 3s debounce window, verifyLiveStatus = true MUST NOT return unverified local status
        nowMs = 10_500L
        val liveReport = manager.applyIfEnabled(env, cfg, verifyLiveStatus = true)
        assertNotNull(liveReport)
        assertTrue(liveReport!!.status.watchdogRunning)
        assertEquals(7777, liveReport.status.watchdogPid)
        assertEquals(true, liveReport.status.appOpsAllowed)
        assertEquals(3, shell.executedScripts.size) // +1 apply +1 live status query

        // 3. Subsequent verifyLiveStatus = true within 3s CAN reuse the live-verified report
        nowMs = 11_000L
        val cachedLive = manager.applyIfEnabled(env, cfg, verifyLiveStatus = true)
        assertEquals(liveReport, cachedLive)
        assertEquals(3, shell.executedScripts.size)
    }
}
