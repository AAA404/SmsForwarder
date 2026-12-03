package cn.ppps.forwarder.utils.root

/**
 * Constants shared by the Root Background Keep-Alive subsystem.
 */
object RootKeepAliveConstants {
    const val WORK_DIR_NAME = "root_keepalive"
    const val WATCHDOG_SCRIPT_NAME = "smsf_root_watchdog.sh"
    const val WATCHDOG_PID_FILE = "watchdog.pid"
    const val WATCHDOG_LOCK_DIR = "watchdog.lock"
    const val WATCHDOG_STOP_FILE = "watchdog.stop"
    const val WATCHDOG_HEARTBEAT_FILE = "watchdog.heartbeat"
    const val OEM_HANS_KA_BOOT_FILE = "oem_hans_ka.boot"
    const val OEM_DEEPSLEEP_PREV_FILE = "oem_deepsleep.prev"

    const val DEFAULT_FOREGROUND_SERVICE_CLASS = "cn.ppps.forwarder.service.ForegroundService"
    const val DEFAULT_NOTIFICATION_SERVICE_CLASS = "cn.ppps.forwarder.service.NotificationService"
    const val DEFAULT_START_ACTION = "START"
    const val OEM_BRIDGE_CLASS = "cn.ppps.forwarder.utils.root.RootOemBridge"

    /** SYSTEM_ADJ (-900): protects from Android lmkd & OEM killers without risking kernel OOM panic. */
    const val DEFAULT_OOM_SCORE_ADJ = -900
    const val MIN_OOM_SCORE_ADJ = -1000
    const val MAX_OOM_SCORE_ADJ = 0

    const val DEFAULT_WATCHDOG_INTERVAL_SECONDS = 30
    const val MIN_WATCHDOG_INTERVAL_SECONDS = 10
    const val MAX_WATCHDOG_INTERVAL_SECONDS = 300

    /** Rate-limit cooldown (seconds) for full OEM HANS exemption re-application when a freeze is detected. */
    const val WATCHDOG_OEM_REENSURE_COOLDOWN_SECONDS = 600

    /** Watchdog tick cadence for lightweight in-memory ColorOS HANS keep-alive refresh (~10 min at 30s). */
    const val WATCHDOG_OEM_KEEPALIVE_REFRESH_TICKS = 20

    /** Allows time for interactive Magisk / SuperSU grant prompt on first activation. */
    const val INTERACTIVE_ROOT_CHECK_TIMEOUT_MS = 15_000L
    const val DEFAULT_COMMAND_TIMEOUT_MS = 20_000L
    const val STOP_WATCHDOG_TIMEOUT_MS = 12_000L

    const val DEFAULT_APPLY_DEBOUNCE_MS = 3_000L
    const val WATCHDOG_STARTUP_VERIFY_DELAY_MS = 600L
}

/**
 * Immutable configuration snapshot passed into [RootKeepAliveManager].
 *
 * Intentionally decoupled from persistent settings storage so the root subsystem
 * remains independent and unit-testable.
 */
data class RootKeepAliveConfig(
    val enabled: Boolean = false,
    val enableDozeAndAppOps: Boolean = true,
    val enableOomScoreAdj: Boolean = true,
    val enableUnfreeze: Boolean = true,
    val enableWatchdog: Boolean = true,
    val enableNotificationListenerGuard: Boolean = true,
    val enableDisableOemDeepSleep: Boolean = false,
    val watchdogIntervalSeconds: Int = RootKeepAliveConstants.DEFAULT_WATCHDOG_INTERVAL_SECONDS,
    val oomScoreAdj: Int = RootKeepAliveConstants.DEFAULT_OOM_SCORE_ADJ,
    val foregroundServiceClass: String = RootKeepAliveConstants.DEFAULT_FOREGROUND_SERVICE_CLASS,
    val notificationServiceClass: String = RootKeepAliveConstants.DEFAULT_NOTIFICATION_SERVICE_CLASS,
    val startAction: String = RootKeepAliveConstants.DEFAULT_START_ACTION,
    val extraProcessSuffixes: List<String> = listOf(":bg")
) {
    val clampedWatchdogIntervalSeconds: Int
        get() = watchdogIntervalSeconds.coerceIn(
            RootKeepAliveConstants.MIN_WATCHDOG_INTERVAL_SECONDS,
            RootKeepAliveConstants.MAX_WATCHDOG_INTERVAL_SECONDS
        )

    val clampedOomScoreAdj: Int
        get() = oomScoreAdj.coerceIn(
            RootKeepAliveConstants.MIN_OOM_SCORE_ADJ,
            RootKeepAliveConstants.MAX_OOM_SCORE_ADJ
        )
}

/**
 * Fully resolved parameters used to render `smsf_root_watchdog.sh`.
 */
data class WatchdogScriptSpec(
    val packageName: String,
    val userId: Int,
    val appUid: Int,
    val sdkInt: Int,
    val workDir: String,
    val foregroundServiceComponent: String,
    val shortForegroundServiceComponent: String,
    val startAction: String = RootKeepAliveConstants.DEFAULT_START_ACTION,
    val notificationServiceComponent: String,
    val shortNotificationServiceComponent: String = "",
    val intervalSeconds: Int = RootKeepAliveConstants.DEFAULT_WATCHDOG_INTERVAL_SECONDS,
    val enableOomScoreAdj: Boolean = true,
    val oomScoreAdj: Int = RootKeepAliveConstants.DEFAULT_OOM_SCORE_ADJ,
    val enableUnfreeze: Boolean = true,
    val enableNotificationListenerGuard: Boolean = true,
    val extraProcessSuffixes: List<String> = listOf(":bg")
)

/**
 * Process freezer status as observed via Linux cgroup v2 / v1.
 */
enum class FreezeState {
    UNFROZEN,
    FROZEN,
    UNKNOWN
}

/**
 * Live diagnostic telemetry displayed in Settings UI and logged during troubleshooting.
 */
data class RootKeepAliveStatus(
    val rootGranted: Boolean = false,
    val suBinaryDetected: Boolean = false,
    val watchdogRunning: Boolean = false,
    val watchdogPid: Int? = null,
    val watchdogHeartbeatEpochSec: Long? = null,
    val oomScoreAdj: Int? = null,
    val dozeWhitelisted: Boolean? = null,
    val appOpsAllowed: Boolean? = null,
    val freezeState: FreezeState = FreezeState.UNKNOWN,
    /**
     * OEM background-allow exemption status (e.g., ColorOS / Realme UI / OxygenOS HANS
     * `ThirdWhiteAppList` / "Allow background activity"). `null` on non-OPlus ROMs or when
     * root was not granted.
     */
    val oemWhitelistActive: Boolean? = null,
    /**
     * ColorOS / Realme UI / OxygenOS `OplusListManager` HANS keep-alive registration state
     * (`hans_airview_keep_alive`). `true` when registered for the current boot, `false` when
     * on an OPlus ROM but not registered, `null` on non-OPlus ROMs or when root is unavailable.
     */
    val oemHansKeepAliveActive: Boolean? = null,
    /**
     * ColorOS / Realme UI `OplusDeviceIdleHelper` invalid Doze whitelist trap state
     * (`/data/system/doze_wl_invalid.xml`). `true` means ColorOS HANS treats the app's Doze
     * whitelist entry as invalid in China mode; `false` means clean; `null` on non-OPlus ROMs
     * or when root is unavailable.
     */
    val inInvalidDozeWhitelist: Boolean? = null,
    /**
     * ColorOS / Realme UI / OxygenOS Sleep Standby Optimization (`deepsleep_switch_state`)
     * overnight Wi-Fi + Mobile Data shutdown risk state. `true` when `com.oplus.battery` is
     * present and `deepsleep_switch_state` is `null`/empty/`1` (enabled by default); `false`
     * when explicitly set to `0`; `null` on non-OPlus ROMs or when root is unavailable.
     */
    val oemDeepSleepNetworkCut: Boolean? = null,
    val checkedAtMs: Long = System.currentTimeMillis(),
    val detailMessage: String? = null
) {
    val isOomProtected: Boolean
        get() = oomScoreAdj != null && oomScoreAdj <= -500
}

/**
 * Structured outcome returned by root keep-alive apply operations.
 */
data class RootApplyReport(
    val rootGranted: Boolean,
    val appliedDozeAndAppOps: Boolean = false,
    val appliedOemExemption: Boolean = false,
    val appliedOemHansKeepAlive: Boolean = false,
    val appliedOemDeepSleepDisable: Boolean = false,
    val appliedOomScoreAdj: Boolean = false,
    val appliedNotificationListener: Boolean = false,
    val watchdogStarted: Boolean = false,
    val watchdogStopped: Boolean = false,
    val status: RootKeepAliveStatus = RootKeepAliveStatus(rootGranted = rootGranted),
    val errorMessage: String? = null
) {
    val isSuccess: Boolean
        get() = rootGranted && errorMessage == null
}
