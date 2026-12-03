package cn.ppps.forwarder.utils.root

import android.app.ActivityManager
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.os.Process
import cn.ppps.forwarder.utils.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Runtime environment descriptor extracted from Android [Context] (or constructed directly in tests).
 */
data class RootEnvironment(
    val packageName: String,
    val workDir: File,
    val isMainProcess: Boolean = true,
    val localDozeWhitelisted: () -> Boolean? = { null }
)

/**
 * Orchestrates all Root Background Keep-Alive layers with mutex serialization, startup
 * deduplication, safe async execution, and graceful degradation on non-rooted devices.
 */
class RootKeepAliveManager(
    private val shellExecutor: ShellExecutor = RootShellExecutor(),
    private val sdkIntProvider: () -> Int = { Build.VERSION.SDK_INT },
    private val pidProvider: () -> Int = { Process.myPid() },
    private val uidProvider: () -> Int = { Process.myUid() },
    private val timeProvider: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val startupVerifyDelayMs: Long = RootKeepAliveConstants.WATCHDOG_STARTUP_VERIFY_DELAY_MS,
    private val applyDebounceMs: Long = RootKeepAliveConstants.DEFAULT_APPLY_DEBOUNCE_MS,
    private val workDirProvider: (Context) -> File = { defaultWorkDir(it) },
    private val localOomScoreReader: () -> Int? = { readSelfOomScoreAdj() },
    private val localDozeChecker: (Context, String) -> Boolean? = { ctx, pkg ->
        isIgnoringBatteryOptimizationsLocal(ctx, pkg)
    },
    private val processNameProvider: (Context) -> String? = { resolveCurrentProcessName(it) },
    private val logger: (level: Char, tag: String, message: String) -> Unit = { level, tag, msg ->
        defaultLog(level, tag, msg)
    }
) {
    private val mutex = Mutex()
    private val internalScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    @Volatile
    private var lastAppliedConfig: RootKeepAliveConfig? = null

    @Volatile
    private var lastAppliedAtMs: Long = 0L

    @Volatile
    private var lastApplyReport: RootApplyReport? = null

    @Volatile
    private var lastApplyVerifiedLive: Boolean = false

    fun hasSuBinaryHint(): Boolean = shellExecutor.hasSuBinaryHint()

    suspend fun checkRootAccess(
        timeoutMs: Long = RootKeepAliveConstants.INTERACTIVE_ROOT_CHECK_TIMEOUT_MS
    ): Boolean = shellExecutor.checkRootAccess(timeoutMs)

    /**
     * Interactive activation entry point (e.g., Settings UI master toggle ON or "Apply Now").
     * Uses an extended timeout so Magisk / SuperSU can show a first-time grant dialog,
     * applies all enabled layers, and returns refreshed live diagnostics.
     */
    suspend fun requestRootAndApply(
        context: Context,
        config: RootKeepAliveConfig
    ): RootApplyReport = requestRootAndApply(buildEnvironment(context), config)

    suspend fun requestRootAndApply(
        env: RootEnvironment,
        config: RootKeepAliveConfig
    ): RootApplyReport = withContext(ioDispatcher) {
        mutex.withLock {
            val checkResult = shellExecutor.execRoot(
                RootKeepAliveCommands.buildRootCheckCommand(),
                RootKeepAliveConstants.INTERACTIVE_ROOT_CHECK_TIMEOUT_MS
            )
            val granted = RootKeepAliveCommands.parseRootCheckOutput(checkResult)
            if (!granted) {
                val detail = formatShellFailureDetail(
                    result = checkResult,
                    fallback = "Root permission denied or su unavailable"
                )
                logger('W', TAG, "Root check failed: $detail")
                val status = buildLocalStatus(
                    env = env,
                    rootGranted = false,
                    detailMessage = detail
                )
                return@withLock RootApplyReport(
                    rootGranted = false,
                    status = status,
                    errorMessage = detail
                )
            }
            applyLocked(
                env = env,
                config = config.copy(enabled = true),
                alsoStartForegroundService = false,
                verifyLiveStatus = true,
                rootAlreadyVerified = true
            )
        }
    }

    /**
     * Applies enabled keep-alive layers silently (App startup, ForegroundService start, config change).
     *
     * Returns `null` without executing any `su` commands if `config.enabled` is `false` or when
     * invoked from a secondary process (such as `:bg`).
     */
    suspend fun applyIfEnabled(
        context: Context,
        config: RootKeepAliveConfig,
        force: Boolean = false
    ): RootApplyReport? = applyIfEnabled(buildEnvironment(context), config, force)

    suspend fun applyIfEnabled(
        env: RootEnvironment,
        config: RootKeepAliveConfig,
        force: Boolean = false,
        alsoStartForegroundService: Boolean = false,
        verifyLiveStatus: Boolean = false
    ): RootApplyReport? {
        if (!config.enabled) return null
        if (!env.isMainProcess) {
            logger('D', TAG, "Skip root keep-alive in non-main process")
            return null
        }
        return withContext(ioDispatcher) {
            mutex.withLock {
                val now = timeProvider()
                val cached = lastApplyReport
                if (!force &&
                    !alsoStartForegroundService &&
                    (!verifyLiveStatus || lastApplyVerifiedLive) &&
                    cached != null &&
                    cached.rootGranted &&
                    lastAppliedConfig == config &&
                    (now - lastAppliedAtMs) in 0 until applyDebounceMs
                ) {
                    return@withLock cached
                }
                applyLocked(
                    env = env,
                    config = config,
                    alsoStartForegroundService = alsoStartForegroundService,
                    verifyLiveStatus = verifyLiveStatus
                )
            }
        }
    }

    /**
     * Fire-and-forget async startup hook safe to call from `App.onCreate()` or `ForegroundService`.
     * Performs zero work and spawns zero coroutines if `config.enabled == false`.
     */
    fun applyAsyncIfEnabled(
        context: Context,
        config: RootKeepAliveConfig,
        scope: CoroutineScope? = null,
        force: Boolean = false
    ) {
        if (!config.enabled) return
        val appContext = context.applicationContext ?: context
        (scope ?: internalScope).launch(ioDispatcher) {
            try {
                applyIfEnabled(appContext, config, force = force)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                logger('E', TAG, "applyAsyncIfEnabled failed: ${t.message}")
            }
        }
    }

    /**
     * Boot / Direct-Boot entry point (called from `BootCompletedReceiver` inside `goAsync()`).
     * Attempts normal `ForegroundService` launch first and falls back to root `am start-foreground-service`
     * if Android 12–15 blocks background FGS start, while re-applying all keep-alive layers & watchdog.
     */
    suspend fun onBootCompleted(
        context: Context,
        config: RootKeepAliveConfig
    ): RootApplyReport? {
        if (!config.enabled) return null
        val appContext = context.applicationContext ?: context
        val normalStartSucceeded = tryStartForegroundServiceNormally(appContext, config)
        return applyIfEnabled(
            env = buildEnvironment(appContext),
            config = config,
            force = false,
            alsoStartForegroundService = !normalStartSucceeded,
            verifyLiveStatus = false
        )
    }

    /**
     * Cleanly terminates the detached Root Watchdog Daemon and clears its PID/lock files.
     * When [removeOemWhitelist] is `true`, also removes OEM background-allow exemptions
     * (e.g., ColorOS / Realme UI `power_control_remove_white_list`).
     * Safe to call even if the daemon is not running or root is unavailable.
     */
    suspend fun stopWatchdog(
        context: Context,
        removeOemWhitelist: Boolean = false
    ): Boolean = stopWatchdog(buildEnvironment(context), removeOemWhitelist)

    suspend fun stopWatchdog(
        env: RootEnvironment,
        removeOemWhitelist: Boolean = false
    ): Boolean = withContext(ioDispatcher) {
        mutex.withLock {
            // Write stop flag from app side as well (works even before/without `su` completing).
            try {
                if (env.workDir.exists()) {
                    File(env.workDir, RootKeepAliveConstants.WATCHDOG_STOP_FILE).writeText("1")
                }
            } catch (_: Throwable) {
                // Root stop command will still handle stop flag creation.
            }

            val stopCmd = if (removeOemWhitelist) {
                RootKeepAliveCommands.buildDisableAndCleanScript(
                    packageName = env.packageName,
                    userId = currentUserId(),
                    workDir = env.workDir.absolutePath,
                    removeOemWhitelist = true
                )
            } else {
                RootKeepAliveCommands.buildStopWatchdogCommand(env.workDir.absolutePath)
            }
            val result = shellExecutor.execRoot(
                stopCmd,
                RootKeepAliveConstants.STOP_WATCHDOG_TIMEOUT_MS
            )
            lastAppliedConfig = null
            lastAppliedAtMs = 0L
            lastApplyReport = null
            lastApplyVerifiedLive = false

            val map = RootKeepAliveCommands.parseSentinelMap(result.stdout)
            val stopped = result.isSuccess && map[RootKeepAliveCommands.SENTINEL_APPLY_WD_STOP] == "1"
            if (!stopped) {
                logger('W', TAG, "stopWatchdog finished with exit=${result.exitCode}, err=${result.error ?: result.stderr}")
            }
            stopped
        }
    }

    /**
     * Full teardown called when the user toggles Root Background Keep-Alive OFF:
     * terminates the watchdog daemon AND removes OEM background-allow whitelist exemptions.
     */
    suspend fun disableAndClean(context: Context): Boolean =
        stopWatchdog(context, removeOemWhitelist = true)

    suspend fun disableAndClean(env: RootEnvironment): Boolean =
        stopWatchdog(env, removeOemWhitelist = true)

    /**
     * Queries live Root Keep-Alive diagnostics.
     *
     * When [useRoot] is `false` or root execution fails, degrades gracefully using local
     * non-root reads (`/proc/self/oom_score_adj` and `PowerManager.isIgnoringBatteryOptimizations`).
     */
    suspend fun queryStatus(
        context: Context,
        useRoot: Boolean = true
    ): RootKeepAliveStatus = queryStatus(buildEnvironment(context), useRoot)

    suspend fun queryStatus(
        env: RootEnvironment,
        useRoot: Boolean = true
    ): RootKeepAliveStatus = withContext(ioDispatcher) {
        if (!useRoot) {
            return@withContext buildLocalStatus(env = env, rootGranted = false)
        }
        val queryScript = RootKeepAliveCommands.buildStatusQueryScript(
            packageName = env.packageName,
            userId = currentUserId(),
            appPid = pidProvider(),
            sdkInt = sdkIntProvider(),
            workDir = env.workDir.absolutePath,
            appUid = uidProvider()
        )
        val result = shellExecutor.execRoot(
            queryScript,
            RootKeepAliveConstants.DEFAULT_COMMAND_TIMEOUT_MS
        )
        RootKeepAliveCommands.parseStatusOutput(
            result = result,
            suBinaryDetected = shellExecutor.hasSuBinaryHint(),
            fallbackOomScoreAdj = localOomScoreReader(),
            fallbackDozeWhitelisted = env.localDozeWhitelisted(),
            checkedAtMs = timeProvider()
        )
    }

    private suspend fun applyLocked(
        env: RootEnvironment,
        config: RootKeepAliveConfig,
        alsoStartForegroundService: Boolean,
        verifyLiveStatus: Boolean,
        rootAlreadyVerified: Boolean = false
    ): RootApplyReport {
        val sdkInt = sdkIntProvider()
        val appUid = uidProvider()
        val userId = currentUserId()

        if (config.enableWatchdog) {
            val spec = WatchdogScriptSpec(
                packageName = env.packageName,
                userId = userId,
                appUid = appUid,
                sdkInt = sdkInt,
                workDir = env.workDir.absolutePath,
                foregroundServiceComponent = RootKeepAliveCommands.buildComponentName(
                    env.packageName,
                    config.foregroundServiceClass
                ),
                shortForegroundServiceComponent = RootKeepAliveCommands.buildShortComponentName(
                    env.packageName,
                    config.foregroundServiceClass
                ),
                startAction = config.startAction,
                notificationServiceComponent = RootKeepAliveCommands.buildComponentName(
                    env.packageName,
                    config.notificationServiceClass
                ),
                shortNotificationServiceComponent = RootKeepAliveCommands.buildShortComponentName(
                    env.packageName,
                    config.notificationServiceClass
                ),
                intervalSeconds = config.clampedWatchdogIntervalSeconds,
                enableOomScoreAdj = config.enableOomScoreAdj,
                oomScoreAdj = config.clampedOomScoreAdj,
                enableUnfreeze = config.enableUnfreeze,
                enableNotificationListenerGuard = config.enableNotificationListenerGuard,
                extraProcessSuffixes = config.extraProcessSuffixes
            )
            try {
                val scriptContent = RootKeepAliveCommands.buildWatchdogScript(spec)
                writeWatchdogScriptAtomically(env.workDir, scriptContent)
            } catch (e: Throwable) {
                logger('E', TAG, "Failed to write watchdog script: ${e.message}")
                val status = buildLocalStatus(
                    env = env,
                    rootGranted = rootAlreadyVerified,
                    detailMessage = "Failed to prepare watchdog script: ${e.message}"
                )
                return RootApplyReport(
                    rootGranted = rootAlreadyVerified,
                    status = status,
                    errorMessage = status.detailMessage
                )
            }
        }

        val batchedScript = RootKeepAliveCommands.buildBatchedApplyScript(
            packageName = env.packageName,
            userId = userId,
            appUid = appUid,
            sdkInt = sdkInt,
            workDir = env.workDir.absolutePath,
            config = config,
            alsoStartForegroundService = alsoStartForegroundService
        )
        val result = shellExecutor.execRoot(
            batchedScript,
            RootKeepAliveConstants.DEFAULT_COMMAND_TIMEOUT_MS
        )
        val sentinels = RootKeepAliveCommands.parseSentinelMap(result.stdout)
        val rootConfirmed = rootAlreadyVerified || sentinels[RootKeepAliveCommands.SENTINEL_UID] == "0"
        val scriptSucceeded = result.isSuccess && sentinels[RootKeepAliveCommands.SENTINEL_UID] == "0"

        if (!rootConfirmed) {
            val err = formatShellFailureDetail(
                result = result,
                fallback = "Root apply failed"
            )
            logger('W', TAG, "Root keep-alive apply failed: $err")
            val status = buildLocalStatus(
                env = env,
                rootGranted = false,
                detailMessage = err
            )
            return RootApplyReport(
                rootGranted = false,
                status = status,
                errorMessage = err
            )
        }

        val appliedOemHansKeepAlive = sentinels[RootKeepAliveCommands.SENTINEL_OEM_HANS_KA] == "1"
        val appliedOemExemption = sentinels[RootKeepAliveCommands.SENTINEL_OEM_OPLUS_ALLOW] == "1" ||
            appliedOemHansKeepAlive
        val appliedOemDeepSleepDisable =
            sentinels[RootKeepAliveCommands.SENTINEL_APPLY_OEM_DEEPSLEEP] == "1"
        val wdStarted = config.enableWatchdog &&
            sentinels[RootKeepAliveCommands.SENTINEL_APPLY_WD_START] == "1"
        val wdStopped = !config.enableWatchdog &&
            sentinels[RootKeepAliveCommands.SENTINEL_APPLY_WD_STOP] == "1"

        if (!scriptSucceeded) {
            val err = formatShellFailureDetail(
                result = result,
                fallback = "Root keep-alive apply failed"
            )
            logger('W', TAG, "Root keep-alive apply incomplete (root granted): $err")
            val status = if (verifyLiveStatus) {
                queryStatus(env, useRoot = true).let { queried ->
                    if (queried.rootGranted) {
                        queried.copy(detailMessage = queried.detailMessage ?: err)
                    } else {
                        buildLocalStatus(env = env, rootGranted = true, detailMessage = err)
                    }
                }
            } else {
                buildLocalStatus(env = env, rootGranted = true, detailMessage = err)
            }
            return RootApplyReport(
                rootGranted = true,
                appliedDozeAndAppOps = sentinels[RootKeepAliveCommands.SENTINEL_APPLY_DOZE] == "1",
                appliedOemExemption = appliedOemExemption,
                appliedOemHansKeepAlive = appliedOemHansKeepAlive,
                appliedOemDeepSleepDisable = appliedOemDeepSleepDisable,
                appliedOomScoreAdj = sentinels[RootKeepAliveCommands.SENTINEL_APPLY_OOM] == "1",
                appliedNotificationListener = sentinels[RootKeepAliveCommands.SENTINEL_APPLY_NOTIF] == "1",
                watchdogStarted = wdStarted,
                watchdogStopped = wdStopped,
                status = status,
                errorMessage = err
            )
        }

        val liveStatus = if (verifyLiveStatus) {
            if ((wdStarted || appliedOemExemption) && startupVerifyDelayMs > 0L) {
                delay(startupVerifyDelayMs)
            }
            queryStatus(env, useRoot = true)
        } else {
            buildLocalStatus(env = env, rootGranted = true)
        }

        val report = RootApplyReport(
            rootGranted = true,
            appliedDozeAndAppOps = sentinels[RootKeepAliveCommands.SENTINEL_APPLY_DOZE] == "1",
            appliedOemExemption = appliedOemExemption,
            appliedOemHansKeepAlive = appliedOemHansKeepAlive,
            appliedOemDeepSleepDisable = appliedOemDeepSleepDisable,
            appliedOomScoreAdj = sentinels[RootKeepAliveCommands.SENTINEL_APPLY_OOM] == "1",
            appliedNotificationListener = sentinels[RootKeepAliveCommands.SENTINEL_APPLY_NOTIF] == "1",
            watchdogStarted = wdStarted,
            watchdogStopped = wdStopped,
            status = liveStatus,
            errorMessage = if (config.enableWatchdog && !wdStarted) {
                "Watchdog script failed to launch"
            } else {
                null
            }
        )

        lastAppliedConfig = config
        lastAppliedAtMs = timeProvider()
        lastApplyReport = report
        lastApplyVerifiedLive = verifyLiveStatus
        logger(
            'I',
            TAG,
            "Root keep-alive applied: doze=${report.appliedDozeAndAppOps}, oem=${report.appliedOemExemption}, " +
                "hansKa=${report.appliedOemHansKeepAlive}, oemDeepSleep=${report.appliedOemDeepSleepDisable}, " +
                "oom=${report.appliedOomScoreAdj}, notif=${report.appliedNotificationListener}, " +
                "wdStarted=${report.watchdogStarted}"
        )
        return report
    }

    private fun formatShellFailureDetail(result: ShellResult, fallback: String): String {
        result.error?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        result.stderr.trim().takeIf { it.isNotEmpty() }?.let { return it }
        val stdout = result.stdout.trim()
        if (result.exitCode != 0) {
            return if (stdout.isNotEmpty()) {
                "su exited ${result.exitCode}: $stdout"
            } else {
                "$fallback (exit=${result.exitCode})"
            }
        }
        return if (stdout.isNotEmpty()) "$fallback ($stdout)" else fallback
    }

    private fun buildEnvironment(context: Context): RootEnvironment {
        val appContext = context.applicationContext ?: context
        val pkg = appContext.packageName
        val currentProc = processNameProvider(appContext)
        val isMain = currentProc == null || currentProc == pkg
        return RootEnvironment(
            packageName = pkg,
            workDir = workDirProvider(appContext),
            isMainProcess = isMain,
            localDozeWhitelisted = { localDozeChecker(appContext, pkg) }
        )
    }

    private fun buildLocalStatus(
        env: RootEnvironment,
        rootGranted: Boolean,
        detailMessage: String? = null
    ): RootKeepAliveStatus {
        return RootKeepAliveStatus(
            rootGranted = rootGranted,
            suBinaryDetected = shellExecutor.hasSuBinaryHint() || rootGranted,
            watchdogRunning = false,
            watchdogPid = null,
            watchdogHeartbeatEpochSec = null,
            oomScoreAdj = localOomScoreReader(),
            dozeWhitelisted = env.localDozeWhitelisted(),
            appOpsAllowed = null,
            freezeState = FreezeState.UNKNOWN,
            checkedAtMs = timeProvider(),
            detailMessage = detailMessage
        )
    }

    private fun writeWatchdogScriptAtomically(workDir: File, scriptContent: String): File {
        if (!workDir.exists() && !workDir.mkdirs() && !workDir.exists()) {
            throw IOException("Cannot create directory: ${workDir.absolutePath}")
        }
        val target = File(workDir, RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME)
        val temp = File(workDir, "${RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME}.tmp.${pidProvider()}")
        temp.writeText(scriptContent, Charsets.UTF_8)
        temp.setReadable(true, true)
        if (!temp.renameTo(target)) {
            target.writeText(scriptContent, Charsets.UTF_8)
            temp.delete()
        }
        target.setReadable(true, true)
        return target
    }

    private fun tryStartForegroundServiceNormally(
        context: Context,
        config: RootKeepAliveConfig
    ): Boolean {
        return try {
            val intent = Intent().apply {
                component = ComponentName(context.packageName, config.foregroundServiceClass)
                action = config.startAction
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
            true
        } catch (t: Throwable) {
            logger('W', TAG, "Normal ForegroundService start at boot failed (will use root fallback): ${t.message}")
            false
        }
    }

    private fun currentUserId(): Int {
        val uid = uidProvider()
        return if (uid >= 0) uid / PER_USER_RANGE else 0
    }

    companion object {
        private const val TAG = "RootKeepAlive"
        private const val PER_USER_RANGE = 100_000

        /** Default app-wide singleton instance. */
        val instance: RootKeepAliveManager by lazy { RootKeepAliveManager() }

        fun hasSuBinaryHint(): Boolean = instance.hasSuBinaryHint()

        suspend fun checkRootAccess(
            timeoutMs: Long = RootKeepAliveConstants.INTERACTIVE_ROOT_CHECK_TIMEOUT_MS
        ): Boolean = instance.checkRootAccess(timeoutMs)

        suspend fun requestRootAndApply(
            context: Context,
            config: RootKeepAliveConfig
        ): RootApplyReport = instance.requestRootAndApply(context, config)

        suspend fun applyIfEnabled(
            context: Context,
            config: RootKeepAliveConfig,
            force: Boolean = false
        ): RootApplyReport? = instance.applyIfEnabled(context, config, force)

        fun applyAsyncIfEnabled(
            context: Context,
            config: RootKeepAliveConfig,
            scope: CoroutineScope? = null,
            force: Boolean = false
        ) = instance.applyAsyncIfEnabled(context, config, scope, force)

        suspend fun onBootCompleted(
            context: Context,
            config: RootKeepAliveConfig
        ): RootApplyReport? = instance.onBootCompleted(context, config)

        suspend fun stopWatchdog(
            context: Context,
            removeOemWhitelist: Boolean = false
        ): Boolean = instance.stopWatchdog(context, removeOemWhitelist)

        suspend fun disableAndClean(context: Context): Boolean = instance.disableAndClean(context)

        suspend fun queryStatus(
            context: Context,
            useRoot: Boolean = true
        ): RootKeepAliveStatus = instance.queryStatus(context, useRoot)

        /**
         * Resolves a Direct-Boot-safe work directory under device-protected storage on API 24+.
         */
        fun defaultWorkDir(context: Context): File {
            val storageContext = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                context.createDeviceProtectedStorageContext()
            } else {
                context.applicationContext ?: context
            }
            return File(storageContext.filesDir, RootKeepAliveConstants.WORK_DIR_NAME)
        }

        /**
         * Reads the current process's `/proc/self/oom_score_adj` locally (no root required).
         */
        fun readSelfOomScoreAdj(): Int? {
            return try {
                val file = File("/proc/self/oom_score_adj")
                if (file.canRead()) file.readText().trim().toIntOrNull() else null
            } catch (_: Throwable) {
                null
            }
        }

        fun isIgnoringBatteryOptimizationsLocal(context: Context, packageName: String): Boolean? {
            return if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) {
                true
            } else {
                try {
                    val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
                    pm?.isIgnoringBatteryOptimizations(packageName)
                } catch (_: Throwable) {
                    null
                }
            }
        }

        fun resolveCurrentProcessName(context: Context): String? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    val name = Application.getProcessName()
                    if (!name.isNullOrBlank()) return name
                } catch (_: Throwable) {
                    // Fallback below.
                }
            }
            try {
                val cmdline = File("/proc/self/cmdline")
                if (cmdline.canRead()) {
                    val raw = cmdline.readText(Charsets.UTF_8)
                    val end = raw.indexOf('\u0000')
                    val trimmed = (if (end >= 0) raw.substring(0, end) else raw).trim()
                    if (trimmed.isNotEmpty()) return trimmed
                }
            } catch (_: Throwable) {
                // Fallback below.
            }
            return try {
                val pid = Process.myPid()
                val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                am?.runningAppProcesses?.firstOrNull { it.pid == pid }?.processName
            } catch (_: Throwable) {
                null
            }
        }

        private fun defaultLog(level: Char, tag: String, message: String) {
            try {
                when (level) {
                    'E' -> Log.e(tag, message)
                    'W' -> Log.w(tag, message)
                    'I' -> Log.i(tag, message)
                    else -> Log.d(tag, message)
                }
            } catch (_: Throwable) {
                // Ignore logger failures in non-Android JVM environments.
            }
        }
    }
}
