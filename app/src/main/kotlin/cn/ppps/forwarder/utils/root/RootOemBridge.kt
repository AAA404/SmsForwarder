package cn.ppps.forwarder.utils.root

import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import java.io.File
import java.io.PrintStream
import java.io.RandomAccessFile

/**
 * Abstraction for external ContentProvider IPC calls, allowing pure-JVM unit tests
 * of [RootOemBridge] command logic without an Android Binder runtime.
 */
interface ExternalProviderCaller {
    fun call(
        authority: String,
        method: String,
        arg: String? = null,
        extras: Bundle? = null,
        userId: Int = 0
    ): Bundle?
}

/**
 * Abstraction for reading root-accessible OEM config files during diagnostics and sync.
 */
interface OemFileReader {
    fun isDirectory(path: String): Boolean
    fun readTextIfExists(path: String): String?
}

/**
 * Abstraction for writing/deleting root-accessible OEM config and boot-state files.
 */
interface OemFileWriter {
    fun writeTextInPlace(path: String, content: String): Boolean
    fun deleteIfExists(path: String): Boolean
}

/**
 * Abstraction over ColorOS / Realme UI / OxygenOS `com.oplus.util.OplusCommonConfig` IPC
 * (`OplusListManagerImpl` inside `system_server`), typed cleanly so JVM unit tests can assert
 * exact payloads without relying on stubbed Android `Bundle` instances.
 */
interface OplusCommonConfigBridge {
    fun setHansKeepAlive(packageName: String, keepAlive: Boolean): Boolean
    fun queryHansKeepAlive(packageName: String): Boolean? = null
    fun putBackgroundProtectList(allowList: List<String>): Boolean
    fun getBackgroundProtectList(): List<String>? = null
}

/**
 * Abstraction over Android `IDeviceIdleController` (`deviceidle` system service) used to
 * purge ColorOS's `OplusDeviceIdleHelper` `mInvalidWhiteList` trap before delegating to
 * `BatteryStatsProvider`.
 */
interface DeviceIdleBridge {
    fun isPowerSaveWhitelistApp(packageName: String): Boolean?
    fun removePowerSaveWhitelistApp(packageName: String): Boolean
    fun addPowerSaveWhitelistApp(packageName: String): Boolean
}

/**
 * Parsed representation of ColorOS `allow_prohibit_app.xml` (`Battery.apk` `Lr5/g;.B4`/`V1`).
 */
internal data class AllowProhibitLists(
    val allow: List<String> = emptyList(),
    val prohibit: List<String> = emptyList(),
    val intelligent: List<String> = emptyList(),
    val filterName: String = RootOemBridge.DEFAULT_ALLOW_PROHIBIT_FILTER_NAME,
    val extraLines: List<String> = emptyList()
)

/**
 * Standalone helper executed under root (`UID 0`) via `app_process`:
 *
 * ```sh
 * CLASSPATH="$APK_PATH" app_process /system/bin \
 *     cn.ppps.forwarder.utils.root.RootOemBridge <cmd> <packageName> [userId] [workDir]
 * ```
 *
 * Bridges ColorOS / Realme UI / OxygenOS official `system_server` & `ContentProvider` APIs
 * under `UID 0`:
 *
 * - `com.oplus.util.OplusCommonConfig` (`OplusListManagerImpl` in `system_server`):
 *   - `"hans_airview_keep_alive"` (`pkgName`, `keepAlive`, flag `1` / `TO_AMS`) -> invokes
 *     `IOplusHansManager.addHansKeepAliveApp` + `mKeepAliveList`, exempting the app in
 *     `OplusHansImportance.isHansImportantCaseLocked` and `OplusNetworkPolicyManagerServiceEx`
 *     across all HANS scenes (`LcdOn`, `LcdOff`, `FastFreezer`, `DeepSleep`).
 *   - `"background_protect_list"` (`ArrayList<String>`, flag `1`) -> Settings UI parity.
 * - `deviceidle` (`IDeviceIdleController` / `OplusDeviceIdleHelper`):
 *   - Purges `/data/system/doze_wl_invalid.xml` (`mInvalidWhiteList`) before invoking
 *     `BatteryStatsProvider`, preventing China-mode HANS from ignoring Doze exemption.
 * - `content://com.oplus.powermanager` (`BatteryStatsProvider`):
 *   - `power_control_add_white_list` / `power_control_remove_white_list` (`pc_white_list: ArrayList<String>`)
 *   - `getPowerControlList` (`allow_list`, `prohibit_list`)
 *   - Syncs `/data/oplus/os/battery/allow_prohibit_app.xml` in-place (preserving existing entries
 *     and inode ownership/SELinux label) to achieve full ColorOS Settings UI parity.
 * - `content://com.oplus.startup.provider` (`StartupProvider`):
 *   - `setStartupState` / `setAssociateStartState` / `getStartupState` (`packageList: ArrayList<String>`)
 *
 * Intentionally avoids any compile-time hidden SDK references (pure reflection for Android 8–16)
 * and catches all [Throwable]s so non-OPlus ROMs and future OEM changes degrade softly.
 */
object RootOemBridge {

    const val CMD_OPLUS_ALLOW = "oplus-allow"
    const val CMD_OPLUS_KEEPALIVE = "oplus-keepalive"
    const val CMD_OPLUS_REMOVE = "oplus-remove"
    const val CMD_OPLUS_STATUS = "oplus-status"

    const val AUTHORITY_OPLUS_POWER = "com.oplus.powermanager"
    const val AUTHORITY_OPLUS_STARTUP = "com.oplus.startup.provider"

    const val METHOD_POWER_ADD_WHITELIST = "power_control_add_white_list"
    const val METHOD_POWER_REMOVE_WHITELIST = "power_control_remove_white_list"
    const val METHOD_POWER_GET_LIST = "getPowerControlList"

    const val METHOD_STARTUP_SET = "setStartupState"
    const val METHOD_STARTUP_SET_ASSOCIATE = "setAssociateStartState"
    const val METHOD_STARTUP_GET = "getStartupState"

    const val KEY_PC_WHITE_LIST = "pc_white_list"
    const val KEY_ALLOW_LIST = "allow_list"
    const val KEY_PROHIBIT_LIST = "prohibit_list"
    const val KEY_PACKAGE_LIST = "packageList"

    const val CONFIG_HANS_KEEP_ALIVE = "hans_airview_keep_alive"
    const val CONFIG_BACKGROUND_PROTECT_LIST = "background_protect_list"
    const val KEY_HANS_PKG_NAME = "pkgName"
    const val KEY_HANS_KEEP_ALIVE = "keepAlive"
    const val OPLUS_COMMON_CONFIG_FLAG_TO_AMS = 1

    const val INVALID_DOZE_WHITELIST_FILE = "/data/system/doze_wl_invalid.xml"
    const val KERNEL_BOOT_ID_FILE = "/proc/sys/kernel/random/boot_id"

    internal const val BPM_VERIFY_WAIT_MS = 500L
    internal const val BPM_RETRY_WAIT_MS = 300L
    internal const val DEFAULT_ALLOW_PROHIBIT_FILTER_NAME = "allow_prohibit"

    private val OPLUS_BPM_FILES = listOf(
        "/data/oplus/os/bpm/bpm.xml",
        "/data/oppo/coloros/bpm/bpm.xml"
    )

    private val OPLUS_ALLOW_PROHIBIT_FILES = listOf(
        "/data/oplus/os/battery/allow_prohibit_app.xml",
        "/data/oppo/coloros/battery/allow_prohibit_app.xml"
    )

    private val OPLUS_POWER_CONTROL_WHITELIST_FILES = listOf(
        "/data/oplus/os/battery/power_control_white_list",
        "/data/oppo/coloros/battery/power_control_white_list"
    )

    private val OPLUS_INDICATOR_DIRS = listOf(
        "/data/oplus/os/battery",
        "/data/oplus/os/bpm",
        "/data/oppo/coloros/battery",
        "/data/oppo/coloros/bpm"
    )

    private val XML_FILTER_NAME_REGEX = Regex("""<filter-name>([^<]+)</filter-name>""")
    private val XML_ALLOW_REGEX = Regex("""<allow>([^<]+)</allow>""")
    private val XML_PROHIBIT_REGEX = Regex("""<prohibit>([^<]+)</prohibit>""")
    private val XML_INTELLIGENT_REGEX = Regex("""<intelligent>([^<]+)</intelligent>""")
    private val XML_GS_BODY_REGEX = Regex("""<gs\b[^>]*>([\s\S]*?)</gs>""")
    private val XML_KNOWN_ENTRY_REGEX = Regex("""<(?:filter-name|allow|prohibit|intelligent)>[^<]*</(?:filter-name|allow|prohibit|intelligent)>""")

    private val defaultFileReader = object : OemFileReader {
        override fun isDirectory(path: String): Boolean = try {
            File(path).isDirectory
        } catch (_: Throwable) {
            false
        }

        override fun readTextIfExists(path: String): String? = try {
            val f = File(path)
            if (f.isFile && f.canRead()) f.readText(Charsets.UTF_8) else null
        } catch (_: Throwable) {
            null
        }
    }

    private val defaultFileWriter = object : OemFileWriter {
        override fun writeTextInPlace(path: String, content: String): Boolean = try {
            val file = File(path)
            if (file.exists() && file.isFile) {
                // Overwrite in-place under an exclusive FileChannel lock without upfront 0-byte truncation,
                // keeping existing inode uid/gid and SELinux security context intact.
                RandomAccessFile(file, "rw").use { raf ->
                    val lock = try {
                        raf.channel.lock()
                    } catch (_: Throwable) {
                        null
                    }
                    try {
                        val bytes = content.toByteArray(Charsets.UTF_8)
                        raf.seek(0L)
                        raf.write(bytes)
                        raf.setLength(bytes.size.toLong())
                        raf.fd.sync()
                    } finally {
                        try {
                            lock?.release()
                        } catch (_: Throwable) {
                            // Ignore unlock errors on teardown.
                        }
                    }
                }
                true
            } else {
                val parent = file.parentFile
                if (parent != null && parent.isDirectory) {
                    file.writeText(content, Charsets.UTF_8)
                    file.setReadable(true, true)
                    true
                } else {
                    false
                }
            }
        } catch (_: Throwable) {
            false
        }

        override fun deleteIfExists(path: String): Boolean = try {
            val file = File(path)
            !file.exists() || file.delete()
        } catch (_: Throwable) {
            false
        }
    }

    private object NoOpOplusCommonConfigBridge : OplusCommonConfigBridge {
        override fun setHansKeepAlive(packageName: String, keepAlive: Boolean): Boolean = false
        override fun putBackgroundProtectList(allowList: List<String>): Boolean = false
    }

    private object NoOpDeviceIdleBridge : DeviceIdleBridge {
        override fun isPowerSaveWhitelistApp(packageName: String): Boolean? = null
        override fun removePowerSaveWhitelistApp(packageName: String): Boolean = false
        override fun addPowerSaveWhitelistApp(packageName: String): Boolean = false
    }

    private object NoOpFileWriter : OemFileWriter {
        override fun writeTextInPlace(path: String, content: String): Boolean = false
        override fun deleteIfExists(path: String): Boolean = false
    }

    @JvmStatic
    fun main(args: Array<String>) {
        var exitCode = 1
        try {
            exitCode = runCommand(
                args = args,
                caller = AndroidExternalProviderCaller,
                fileReader = defaultFileReader,
                out = System.out,
                fileWriter = defaultFileWriter,
                commonConfig = AndroidOplusCommonConfigBridge,
                deviceIdle = AndroidDeviceIdleBridge,
                bootIdProvider = { readKernelBootId(defaultFileReader) },
                sleeper = { ms ->
                    try {
                        Thread.sleep(ms)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                    }
                }
            )
        } catch (_: Throwable) {
            exitCode = 1
        } finally {
            try {
                System.out.flush()
            } catch (_: Throwable) {
                // Ignore flush failures during teardown.
            }
            // Explicit exit ensures lingering Binder threads do not stall `app_process`.
            System.exit(exitCode)
        }
    }

    /**
     * Backward-compatible overload for JVM tests that only supply provider caller & file reader.
     */
    internal fun runCommand(
        args: Array<String>,
        caller: ExternalProviderCaller,
        fileReader: OemFileReader = defaultFileReader,
        out: PrintStream = System.out
    ): Int = runCommand(
        args = args,
        caller = caller,
        fileReader = fileReader,
        out = out,
        fileWriter = NoOpFileWriter,
        commonConfig = NoOpOplusCommonConfigBridge,
        deviceIdle = NoOpDeviceIdleBridge,
        bootIdProvider = { null },
        sleeper = {}
    )

    /**
     * Executes a bridge command and writes `SMSF_OEM_*` sentinels to [out].
     * Separated from [main] so JVM unit tests can invoke it without triggering [System.exit].
     */
    internal fun runCommand(
        args: Array<String>,
        caller: ExternalProviderCaller,
        fileReader: OemFileReader = defaultFileReader,
        out: PrintStream = System.out,
        fileWriter: OemFileWriter = defaultFileWriter,
        commonConfig: OplusCommonConfigBridge = AndroidOplusCommonConfigBridge,
        deviceIdle: DeviceIdleBridge = AndroidDeviceIdleBridge,
        bootIdProvider: () -> String? = { readKernelBootId(fileReader) },
        sleeper: (Long) -> Unit = {}
    ): Int {
        if (args.size < 2) return 1
        val cmd = args[0].trim()
        val pkg = try {
            RootKeepAliveCommands.validatePackageName(args[1].trim())
        } catch (_: IllegalArgumentException) {
            return 1
        }
        val userId = args.getOrNull(2)?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val workDir = args.getOrNull(3)?.trim()?.takeIf { it.isNotEmpty() }?.let { raw ->
            try {
                RootKeepAliveCommands.validateWorkDir(raw)
            } catch (_: IllegalArgumentException) {
                return 1
            }
        }

        return when (cmd) {
            CMD_OPLUS_ALLOW -> handleOplusAllow(
                pkg = pkg,
                userId = userId,
                workDir = workDir,
                caller = caller,
                fileReader = fileReader,
                fileWriter = fileWriter,
                commonConfig = commonConfig,
                deviceIdle = deviceIdle,
                bootIdProvider = bootIdProvider,
                sleeper = sleeper,
                out = out
            )
            CMD_OPLUS_KEEPALIVE -> handleOplusKeepAlive(
                pkg = pkg,
                workDir = workDir,
                fileWriter = fileWriter,
                commonConfig = commonConfig,
                bootIdProvider = bootIdProvider,
                out = out
            )
            CMD_OPLUS_REMOVE -> handleOplusRemove(
                pkg = pkg,
                userId = userId,
                workDir = workDir,
                caller = caller,
                fileReader = fileReader,
                fileWriter = fileWriter,
                commonConfig = commonConfig,
                out = out
            )
            CMD_OPLUS_STATUS -> handleOplusStatus(
                pkg = pkg,
                userId = userId,
                workDir = workDir,
                caller = caller,
                fileReader = fileReader,
                commonConfig = commonConfig,
                bootIdProvider = bootIdProvider,
                out = out
            )
            else -> 1
        }
    }

    private fun handleOplusKeepAlive(
        pkg: String,
        workDir: String?,
        fileWriter: OemFileWriter,
        commonConfig: OplusCommonConfigBridge,
        bootIdProvider: () -> String?,
        out: PrintStream
    ): Int {
        val hansKaOk = safeCall { commonConfig.setHansKeepAlive(pkg, true) }
        if (hansKaOk) {
            recordHansKeepAliveBootMarker(workDir, bootIdProvider, fileWriter)
        }
        out.println("${RootKeepAliveCommands.SENTINEL_OEM_HANS_KA}=${if (hansKaOk) 1 else 0}")
        return if (hansKaOk) 0 else 1
    }

    private fun handleOplusAllow(
        pkg: String,
        userId: Int,
        workDir: String?,
        caller: ExternalProviderCaller,
        fileReader: OemFileReader,
        fileWriter: OemFileWriter,
        commonConfig: OplusCommonConfigBridge,
        deviceIdle: DeviceIdleBridge,
        bootIdProvider: () -> String?,
        sleeper: (Long) -> Unit,
        out: PrintStream
    ): Int {
        // 1. Native ColorOS OplusListManager HANS keep-alive registration (in-memory, UID 0).
        //    Exempts the app across LcdOn, LcdOff, FastFreezer, DeepSleep, and OplusNetworkPolicy.
        val hansKaOk = safeCall { commonConfig.setHansKeepAlive(pkg, true) }
        if (hansKaOk) {
            recordHansKeepAliveBootMarker(workDir, bootIdProvider, fileWriter)
        }
        out.println("${RootKeepAliveCommands.SENTINEL_OEM_HANS_KA}=${if (hansKaOk) 1 else 0}")

        // 2. Purge ColorOS InvalidDozeWhitelist trap BEFORE invoking BatteryStatsProvider so
        //    Battery.apk's Ls4/c$c executes Lm8/c;.a(deviceIdle, pkg, ctx) instead of skipping it.
        val inInvalidDoze = fileReader.readTextIfExists(INVALID_DOZE_WHITELIST_FILE)
            ?.let { containsPackageToken(it, pkg) } == true
        val oplusFsPresent = OPLUS_INDICATOR_DIRS.any { fileReader.isDirectory(it) } ||
            OPLUS_BPM_FILES.any { fileReader.readTextIfExists(it) != null } ||
            OPLUS_ALLOW_PROHIBIT_FILES.any { fileReader.readTextIfExists(it) != null }
        var removedDozeForPurge = false
        if (inInvalidDoze || ((hansKaOk || oplusFsPresent) && safeNullable { deviceIdle.isPowerSaveWhitelistApp(pkg) } == true)) {
            removedDozeForPurge = safeCall { deviceIdle.removePowerSaveWhitelistApp(pkg) }
        }

        // 3. Call BatteryStatsProvider.power_control_add_white_list.
        //    If Athena's bpm.xml exists on disk and didn't receive `pkg` after 500ms (e.g., due to
        //    Battery.apk's 300ms RemoteGuardElfService cold-bind timeout in Ls4/c;.w), retry once.
        val powerOk = callPowerControlAddWhiteList(pkg, userId, caller)
        if (powerOk) {
            val initialBpm = readExistingBpmFiles(fileReader)
            if (initialBpm.isNotEmpty() && initialBpm.none { containsPackageToken(it, pkg) }) {
                sleeper(BPM_VERIFY_WAIT_MS)
                val afterWaitBpm = readExistingBpmFiles(fileReader)
                if (afterWaitBpm.none { containsPackageToken(it, pkg) }) {
                    callPowerControlAddWhiteList(pkg, userId, caller)
                    sleeper(BPM_RETRY_WAIT_MS)
                }
            }
        }
        out.println("${RootKeepAliveCommands.SENTINEL_OEM_OPLUS_ALLOW}=${if (powerOk) 1 else 0}")

        // 4. ColorOS Settings UI parity: sync allow_prohibit_app.xml in-place and publish merged
        //    allow list via OplusCommonConfig("background_protect_list", ..., TO_AMS).
        if (powerOk || hansKaOk || oplusFsPresent) {
            syncAllowProhibitAndBackgroundProtectList(
                pkg = pkg,
                addToAllow = true,
                userId = userId,
                caller = caller,
                fileReader = fileReader,
                fileWriter = fileWriter,
                commonConfig = commonConfig
            )
        }

        // 5. ColorOS StartupProvider auto-start + associate-start permissions.
        val startupOk = safeCall {
            val startupExtras = Bundle().apply {
                putStringArrayList(KEY_PACKAGE_LIST, arrayListOf(pkg))
                putBoolean(pkg, true)
            }
            val autoRes = caller.call(
                AUTHORITY_OPLUS_STARTUP,
                METHOD_STARTUP_SET,
                null,
                startupExtras,
                userId
            )
            val assocExtras = Bundle().apply {
                putStringArrayList(KEY_PACKAGE_LIST, arrayListOf(pkg))
                putBoolean(pkg, true)
            }
            val assocRes = caller.call(
                AUTHORITY_OPLUS_STARTUP,
                METHOD_STARTUP_SET_ASSOCIATE,
                null,
                assocExtras,
                userId
            )
            autoRes != null || assocRes != null
        }
        if (startupOk) {
            out.println("${RootKeepAliveCommands.SENTINEL_OEM_OPLUS_STARTUP}=1")
        }

        // 6. Safety net: if we removed pkg from Doze to purge mInvalidWhiteList and Battery.apk's
        //    async Handler has not re-added it yet, re-add under UID 0 (never triggers the
        //    `com.android.settings` InvalidDozeWhitelist check).
        if (removedDozeForPurge && safeNullable { deviceIdle.isPowerSaveWhitelistApp(pkg) } == false) {
            safeCall { deviceIdle.addPowerSaveWhitelistApp(pkg) }
        }

        return if (powerOk || hansKaOk || startupOk) 0 else 1
    }

    private fun handleOplusRemove(
        pkg: String,
        userId: Int,
        workDir: String?,
        caller: ExternalProviderCaller,
        fileReader: OemFileReader,
        fileWriter: OemFileWriter,
        commonConfig: OplusCommonConfigBridge,
        out: PrintStream
    ): Int {
        val hansCleared = safeCall { commonConfig.setHansKeepAlive(pkg, false) }
        deleteHansKeepAliveBootMarker(workDir, fileWriter)
        if (hansCleared) {
            out.println("${RootKeepAliveCommands.SENTINEL_OEM_HANS_KA}=0")
        }

        val removed = safeCall {
            val extras = Bundle().apply {
                putStringArrayList(KEY_PC_WHITE_LIST, arrayListOf(pkg))
            }
            caller.call(AUTHORITY_OPLUS_POWER, METHOD_POWER_REMOVE_WHITELIST, null, extras, userId) != null
        }

        val oplusFsPresent = OPLUS_ALLOW_PROHIBIT_FILES.any { fileReader.readTextIfExists(it) != null }
        if (removed || hansCleared || oplusFsPresent) {
            syncAllowProhibitAndBackgroundProtectList(
                pkg = pkg,
                addToAllow = false,
                userId = userId,
                caller = caller,
                fileReader = fileReader,
                fileWriter = fileWriter,
                commonConfig = commonConfig
            )
        }

        val anyRemoved = removed || hansCleared
        out.println("${RootKeepAliveCommands.SENTINEL_OEM_OPLUS_REMOVE}=${if (anyRemoved) 1 else 0}")
        return if (anyRemoved) 0 else 1
    }

    private fun handleOplusStatus(
        pkg: String,
        userId: Int,
        workDir: String?,
        caller: ExternalProviderCaller,
        fileReader: OemFileReader,
        commonConfig: OplusCommonConfigBridge,
        bootIdProvider: () -> String?,
        out: PrintStream
    ): Int {
        var providerAvailable = false
        var inAllowList = false
        var inProhibitList = false

        try {
            val res = caller.call(AUTHORITY_OPLUS_POWER, METHOD_POWER_GET_LIST, null, Bundle(), userId)
            if (res != null) {
                providerAvailable = true
                val allowList = res.getStringArrayList(KEY_ALLOW_LIST).orEmpty()
                val prohibitList = res.getStringArrayList(KEY_PROHIBIT_LIST).orEmpty()
                inAllowList = allowList.contains(pkg)
                inProhibitList = prohibitList.contains(pkg)
            }
        } catch (_: Throwable) {
            // Non-OPlus ROM or provider unavailable.
        }

        val bpmContents = readExistingBpmFiles(fileReader)
        val allowProhibitContents = OPLUS_ALLOW_PROHIBIT_FILES.mapNotNull { fileReader.readTextIfExists(it) }
        val powerWhiteContents = OPLUS_POWER_CONTROL_WHITELIST_FILES.mapNotNull {
            fileReader.readTextIfExists(it)
        }
        val anyOplusDir = OPLUS_INDICATOR_DIRS.any { fileReader.isDirectory(it) }
        val liveBgProtectList = safeNullable { commonConfig.getBackgroundProtectList() }
        val liveHansKa = safeNullable { commonConfig.queryHansKeepAlive(pkg) }

        val oplusDetected = providerAvailable ||
            bpmContents.isNotEmpty() ||
            allowProhibitContents.isNotEmpty() ||
            powerWhiteContents.isNotEmpty() ||
            anyOplusDir ||
            liveBgProtectList != null ||
            liveHansKa != null

        if (oplusDetected) {
            val inBpm = bpmContents.any { containsPackageToken(it, pkg) }
            val inPowerWhite = powerWhiteContents.any { containsPackageToken(it, pkg) }
            val parsedAllowProhibit = allowProhibitContents.map { parseAllowProhibitXml(it) }
            val inAllowFile = parsedAllowProhibit.any { pkg in it.allow }
            val inProhibitFile = parsedAllowProhibit.any { pkg in it.prohibit }
            val inLiveBgProtect = liveBgProtectList?.contains(pkg) == true

            val allowed = evaluateOplusBackgroundAllowed(
                inAllowList = inAllowList || inAllowFile || inLiveBgProtect,
                inProhibitList = inProhibitList || inProhibitFile,
                bpmFilePresent = bpmContents.isNotEmpty(),
                inBpmWhitelist = inBpm,
                inPowerControlWhitelist = inPowerWhite
            )
            out.println("${RootKeepAliveCommands.SENTINEL_OEM_OPLUS_BG}=${if (allowed) 1 else 0}")

            val invalidDozeContent = fileReader.readTextIfExists(INVALID_DOZE_WHITELIST_FILE)
            val inInvalidDoze = invalidDozeContent != null && containsPackageToken(invalidDozeContent, pkg)
            out.println("${RootKeepAliveCommands.SENTINEL_OEM_INVALID_DOZE}=${if (inInvalidDoze) 1 else 0}")

            val hansKaActive = liveHansKa ?: isHansKeepAliveMarkerValidForCurrentBoot(
                workDir = workDir,
                fileReader = fileReader,
                bootIdProvider = bootIdProvider
            )
            out.println("${RootKeepAliveCommands.SENTINEL_OEM_HANS_KA}=${if (hansKaActive) 1 else 0}")
        }

        try {
            val startupExtras = Bundle().apply {
                putStringArrayList(KEY_PACKAGE_LIST, arrayListOf(pkg))
            }
            val startupRes = caller.call(
                AUTHORITY_OPLUS_STARTUP,
                METHOD_STARTUP_GET,
                null,
                startupExtras,
                userId
            )
            if (startupRes != null && startupRes.containsKey(pkg)) {
                val autoStartAllowed = startupRes.getBoolean(pkg, false)
                out.println("${RootKeepAliveCommands.SENTINEL_OEM_OPLUS_STARTUP}=${if (autoStartAllowed) 1 else 0}")
            }
        } catch (_: Throwable) {
            // StartupProvider optional (China ROMs / specific ColorOS builds).
        }

        return if (oplusDetected) 0 else 1
    }

    private fun callPowerControlAddWhiteList(
        pkg: String,
        userId: Int,
        caller: ExternalProviderCaller
    ): Boolean = safeCall {
        val extras = Bundle().apply {
            putStringArrayList(KEY_PC_WHITE_LIST, arrayListOf(pkg))
        }
        caller.call(AUTHORITY_OPLUS_POWER, METHOD_POWER_ADD_WHITELIST, null, extras, userId) != null
    }

    private fun readExistingBpmFiles(fileReader: OemFileReader): List<String> =
        OPLUS_BPM_FILES.mapNotNull { fileReader.readTextIfExists(it) }

    /**
     * Synchronizes ColorOS `allow_prohibit_app.xml` and `OplusCommonConfig("background_protect_list")`
     * with full Settings UI (`PowerControlPresenter` msg `1005`) parity while preserving all
     * existing package entries.
     */
    private fun syncAllowProhibitAndBackgroundProtectList(
        pkg: String,
        addToAllow: Boolean,
        userId: Int,
        caller: ExternalProviderCaller,
        fileReader: OemFileReader,
        fileWriter: OemFileWriter,
        commonConfig: OplusCommonConfigBridge
    ) {
        // Re-read existing OEM allow_prohibit_app.xml (never create a missing OEM file as root:root,
        // which would cause EACCES / SELinux denials for com.oplus.battery uid=1000).
        val existingEntry = OPLUS_ALLOW_PROHIBIT_FILES.firstNotNullOfOrNull { path ->
            fileReader.readTextIfExists(path)?.let { text -> path to text }
        }
        val existingPath = existingEntry?.first
        val rawXml = existingEntry?.second
        val parsed = if (rawXml != null) parseAllowProhibitXml(rawXml) else AllowProhibitLists()

        val allowSet = LinkedHashSet<String>(parsed.allow)
        val prohibitSet = LinkedHashSet<String>(parsed.prohibit)
        val intelligentSet = LinkedHashSet<String>(parsed.intelligent)

        // Merge any entries currently reported by BatteryStatsProvider.getPowerControlList so
        // we never drop packages present only in provider state.
        try {
            val res = caller.call(AUTHORITY_OPLUS_POWER, METHOD_POWER_GET_LIST, null, Bundle(), userId)
            if (res != null) {
                allowSet.addAll(res.getStringArrayList(KEY_ALLOW_LIST).orEmpty())
                prohibitSet.addAll(res.getStringArrayList(KEY_PROHIBIT_LIST).orEmpty())
            }
        } catch (_: Throwable) {
            // Optional merge.
        }
        safeNullable { commonConfig.getBackgroundProtectList() }?.let { allowSet.addAll(it) }

        val modified = if (addToAllow) {
            val added = allowSet.add(pkg)
            val rmProhibit = prohibitSet.remove(pkg)
            val rmIntel = intelligentSet.remove(pkg)
            added || rmProhibit || rmIntel
        } else {
            allowSet.remove(pkg)
        }

        // Skip redundant disk write when BatteryStatsProvider already synced `pkg` cleanly into the XML.
        val fileNeedsWrite = existingPath != null && if (addToAllow) {
            pkg !in parsed.allow || pkg in parsed.prohibit || pkg in parsed.intelligent
        } else {
            pkg in parsed.allow
        }

        if (existingPath != null && fileNeedsWrite) {
            val updatedXml = serializeAllowProhibitXml(
                AllowProhibitLists(
                    allow = allowSet.toList(),
                    prohibit = prohibitSet.toList(),
                    intelligent = intelligentSet.toList(),
                    filterName = parsed.filterName,
                    extraLines = parsed.extraLines
                )
            )
            safeCall { fileWriter.writeTextInPlace(existingPath, updatedXml) }
        }

        if (addToAllow || modified) {
            safeCall { commonConfig.putBackgroundProtectList(allowSet.toList()) }
        }
    }

    private fun hansKeepAliveMarkerPath(workDir: String): String =
        "$workDir/${RootKeepAliveConstants.OEM_HANS_KA_BOOT_FILE}"

    private fun recordHansKeepAliveBootMarker(
        workDir: String?,
        bootIdProvider: () -> String?,
        fileWriter: OemFileWriter
    ) {
        if (workDir == null) return
        val bootId = bootIdProvider()?.trim()?.takeIf { it.isNotEmpty() } ?: return
        safeCall { fileWriter.writeTextInPlace(hansKeepAliveMarkerPath(workDir), "$bootId\n") }
    }

    private fun deleteHansKeepAliveBootMarker(
        workDir: String?,
        fileWriter: OemFileWriter
    ) {
        if (workDir == null) return
        safeCall { fileWriter.deleteIfExists(hansKeepAliveMarkerPath(workDir)) }
    }

    private fun isHansKeepAliveMarkerValidForCurrentBoot(
        workDir: String?,
        fileReader: OemFileReader,
        bootIdProvider: () -> String?
    ): Boolean {
        if (workDir == null) return false
        val currentBootId = bootIdProvider()?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val recorded = fileReader.readTextIfExists(hansKeepAliveMarkerPath(workDir))?.trim()
        return !recorded.isNullOrEmpty() && recorded == currentBootId
    }

    private fun readKernelBootId(fileReader: OemFileReader): String? =
        fileReader.readTextIfExists(KERNEL_BOOT_ID_FILE)?.trim()?.takeIf { it.isNotEmpty() }

    /**
     * Parses ColorOS `allow_prohibit_app.xml` (`<allow>`, `<prohibit>`, `<intelligent>` tags)
     * while preserving `<filter-name>` and any unrecognized OEM tags inside `<gs>...</gs>`.
     */
    internal fun parseAllowProhibitXml(xml: String): AllowProhibitLists {
        if (xml.isBlank()) return AllowProhibitLists()
        val allow = LinkedHashSet<String>()
        val prohibit = LinkedHashSet<String>()
        val intelligent = LinkedHashSet<String>()
        val filterName = XML_FILTER_NAME_REGEX.find(xml)?.groupValues?.get(1)?.trim()
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_ALLOW_PROHIBIT_FILTER_NAME
        for (m in XML_ALLOW_REGEX.findAll(xml)) {
            val v = m.groupValues[1].trim()
            if (v.isNotEmpty()) allow.add(v)
        }
        for (m in XML_PROHIBIT_REGEX.findAll(xml)) {
            val v = m.groupValues[1].trim()
            if (v.isNotEmpty()) prohibit.add(v)
        }
        for (m in XML_INTELLIGENT_REGEX.findAll(xml)) {
            val v = m.groupValues[1].trim()
            if (v.isNotEmpty()) intelligent.add(v)
        }
        val extraLines = XML_GS_BODY_REGEX.find(xml)?.groupValues?.get(1)?.let { body ->
            XML_KNOWN_ENTRY_REGEX.replace(body, "")
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .toList()
        }.orEmpty()
        return AllowProhibitLists(
            allow = allow.toList(),
            prohibit = prohibit.toList(),
            intelligent = intelligent.toList(),
            filterName = filterName,
            extraLines = extraLines
        )
    }

    /**
     * Serializes [lists] into the exact XML schema produced by `Battery.apk` `Lr5/g;.B4`,
     * retaining any preserved unknown OEM tags in [AllowProhibitLists.extraLines].
     */
    internal fun serializeAllowProhibitXml(lists: AllowProhibitLists): String = buildString {
        appendLine("<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>")
        appendLine("<gs>")
        append("    <filter-name>").append(escapeXmlText(lists.filterName)).appendLine("</filter-name>")
        for (pkg in lists.allow) {
            append("    <allow>").append(escapeXmlText(pkg)).appendLine("</allow>")
        }
        for (pkg in lists.prohibit) {
            append("    <prohibit>").append(escapeXmlText(pkg)).appendLine("</prohibit>")
        }
        for (pkg in lists.intelligent) {
            append("    <intelligent>").append(escapeXmlText(pkg)).appendLine("</intelligent>")
        }
        for (extra in lists.extraLines) {
            append("    ").appendLine(extra)
        }
        appendLine("</gs>")
    }

    private fun escapeXmlText(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")

    /**
     * Combines `BatteryStatsProvider.getPowerControlList()`, `allow_prohibit_app.xml`, Athena's
     * `bpm.xml` (HANS `ThirdWhiteAppList` backing file), and `power_control_white_list`.
     */
    internal fun evaluateOplusBackgroundAllowed(
        inAllowList: Boolean,
        inProhibitList: Boolean,
        bpmFilePresent: Boolean,
        inBpmWhitelist: Boolean,
        inPowerControlWhitelist: Boolean
    ): Boolean {
        if (inProhibitList) return false
        return if (bpmFilePresent) {
            inAllowList || inBpmWhitelist
        } else {
            inAllowList || inPowerControlWhitelist
        }
    }

    /**
     * Checks whether [content] contains [pkg] as a standalone token (avoiding prefix/substring
     * false positives like `cn.ppps.forwarder.debug` matching `cn.ppps.forwarder`).
     */
    internal fun containsPackageToken(content: String, pkg: String): Boolean {
        if (content.isEmpty() || pkg.isEmpty()) return false
        val pattern = Regex("""(?:^|["'>\s,=;])${Regex.escape(pkg)}(?:["'<\s,=;]|$)""")
        return pattern.containsMatchIn(content)
    }

    private inline fun safeCall(block: () -> Boolean): Boolean = try {
        block()
    } catch (_: Throwable) {
        false
    }

    private inline fun <T> safeNullable(block: () -> T?): T? = try {
        block()
    } catch (_: Throwable) {
        null
    }

    /**
     * Reflection bridge to `com.oplus.util.OplusCommonConfig` (`OplusListManagerImpl` inside
     * `system_server`). Safe on non-OPlus ROMs (returns `false` / `null`).
     */
    private object AndroidOplusCommonConfigBridge : OplusCommonConfigBridge {
        private const val CLASS_OPLUS_COMMON_CONFIG = "com.oplus.util.OplusCommonConfig"

        private fun getInstance(): Any? = try {
            val cls = Class.forName(CLASS_OPLUS_COMMON_CONFIG)
            cls.getMethod("getInstance").invoke(null)
        } catch (_: Throwable) {
            null
        }

        private fun putConfigInfo(configName: String, bundle: Bundle, flag: Int): Boolean {
            val instance = getInstance() ?: return false
            return try {
                val method = instance.javaClass.getMethod(
                    "putConfigInfo",
                    String::class.java,
                    Bundle::class.java,
                    Int::class.javaPrimitiveType
                )
                (method.invoke(instance, configName, bundle, flag) as? Boolean) == true
            } catch (_: Throwable) {
                false
            }
        }

        private fun getConfigInfo(configName: String, flag: Int): Bundle? {
            val instance = getInstance() ?: return null
            return try {
                val method = instance.javaClass.getMethod(
                    "getConfigInfo",
                    String::class.java,
                    Int::class.javaPrimitiveType
                )
                method.invoke(instance, configName, flag) as? Bundle
            } catch (_: Throwable) {
                null
            }
        }

        override fun setHansKeepAlive(packageName: String, keepAlive: Boolean): Boolean {
            val bundle = Bundle().apply {
                putString(KEY_HANS_PKG_NAME, packageName)
                putBoolean(KEY_HANS_KEEP_ALIVE, keepAlive)
            }
            return putConfigInfo(CONFIG_HANS_KEEP_ALIVE, bundle, OPLUS_COMMON_CONFIG_FLAG_TO_AMS)
        }

        override fun queryHansKeepAlive(packageName: String): Boolean? {
            val bundle = getConfigInfo(CONFIG_HANS_KEEP_ALIVE, OPLUS_COMMON_CONFIG_FLAG_TO_AMS)
                ?: return null
            bundle.getStringArrayList(CONFIG_HANS_KEEP_ALIVE)?.let { return it.contains(packageName) }
            bundle.getStringArrayList(KEY_HANS_PKG_NAME)?.let { return it.contains(packageName) }
            if (bundle.containsKey(packageName)) {
                return bundle.getBoolean(packageName, false)
            }
            return null
        }

        override fun putBackgroundProtectList(allowList: List<String>): Boolean {
            val bundle = Bundle().apply {
                putStringArrayList(CONFIG_BACKGROUND_PROTECT_LIST, ArrayList(allowList))
            }
            return putConfigInfo(
                CONFIG_BACKGROUND_PROTECT_LIST,
                bundle,
                OPLUS_COMMON_CONFIG_FLAG_TO_AMS
            )
        }

        override fun getBackgroundProtectList(): List<String>? {
            val bundle = getConfigInfo(
                CONFIG_BACKGROUND_PROTECT_LIST,
                OPLUS_COMMON_CONFIG_FLAG_TO_AMS
            ) ?: return null
            return bundle.getStringArrayList(CONFIG_BACKGROUND_PROTECT_LIST)
        }
    }

    /**
     * Reflection bridge to Android `IDeviceIdleController` (`deviceidle` system service).
     */
    private object AndroidDeviceIdleBridge : DeviceIdleBridge {
        private fun getController(): Any? {
            return try {
                val smCls = Class.forName("android.os.ServiceManager")
                val binder = smCls.getMethod("getService", String::class.java)
                    .invoke(null, "deviceidle") as? IBinder ?: return null
                val stubCls = Class.forName("android.os.IDeviceIdleController\$Stub")
                stubCls.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            } catch (_: Throwable) {
                null
            }
        }

        override fun isPowerSaveWhitelistApp(packageName: String): Boolean? {
            val ctrl = getController() ?: return null
            return try {
                ctrl.javaClass.getMethod("isPowerSaveWhitelistApp", String::class.java)
                    .invoke(ctrl, packageName) as? Boolean
            } catch (_: Throwable) {
                null
            }
        }

        override fun removePowerSaveWhitelistApp(packageName: String): Boolean {
            val ctrl = getController() ?: return false
            return try {
                ctrl.javaClass.getMethod("removePowerSaveWhitelistApp", String::class.java)
                    .invoke(ctrl, packageName)
                true
            } catch (_: Throwable) {
                false
            }
        }

        override fun addPowerSaveWhitelistApp(packageName: String): Boolean {
            val ctrl = getController() ?: return false
            return try {
                ctrl.javaClass.getMethod("addPowerSaveWhitelistApp", String::class.java)
                    .invoke(ctrl, packageName)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    /**
     * Reflection-based external ContentProvider IPC matching Android's own
     * `com.android.commands.content.Content$CallCommand` across API 26–36.
     */
    private object AndroidExternalProviderCaller : ExternalProviderCaller {
        private const val TAG_EXTERNAL = "smsf_root_oem"

        override fun call(
            authority: String,
            method: String,
            arg: String?,
            extras: Bundle?,
            userId: Int
        ): Bundle? {
            val am = getActivityManagerService() ?: return null
            val token: IBinder = Binder()
            val holder = acquireExternalProvider(am, authority, userId, token) ?: return null
            return try {
                val provider = holder.javaClass.getField("provider").get(holder) ?: return null
                invokeProviderCall(provider, authority, method, arg, extras)
            } finally {
                releaseExternalProvider(am, authority, token, userId)
            }
        }

        private fun getActivityManagerService(): Any? {
            return try {
                Class.forName("android.app.ActivityManager")
                    .getMethod("getService")
                    .invoke(null)
            } catch (_: Throwable) {
                try {
                    Class.forName("android.app.ActivityManagerNative")
                        .getMethod("getDefault")
                        .invoke(null)
                } catch (_: Throwable) {
                    null
                }
            }
        }

        private fun acquireExternalProvider(
            am: Any,
            authority: String,
            userId: Int,
            token: IBinder
        ): Any? {
            val cls = am.javaClass
            // Android 10–16 (API 29–36): (String, int, IBinder, String)
            try {
                val m4 = cls.getMethod(
                    "getContentProviderExternal",
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    IBinder::class.java,
                    String::class.java
                )
                return m4.invoke(am, authority, userId, token, TAG_EXTERNAL)
            } catch (_: NoSuchMethodException) {
                // Fall back to API 26–28 3-arg signature below.
            }
            val m3 = cls.getMethod(
                "getContentProviderExternal",
                String::class.java,
                Int::class.javaPrimitiveType,
                IBinder::class.java
            )
            return m3.invoke(am, authority, userId, token)
        }

        private fun releaseExternalProvider(
            am: Any,
            authority: String,
            token: IBinder,
            userId: Int
        ) {
            val cls = am.javaClass
            try {
                val m = cls.getMethod(
                    "removeContentProviderExternalAsUser",
                    String::class.java,
                    IBinder::class.java,
                    Int::class.javaPrimitiveType
                )
                m.invoke(am, authority, token, userId)
                return
            } catch (_: Throwable) {
                // Fallback below.
            }
            try {
                val m = cls.getMethod(
                    "removeContentProviderExternal",
                    String::class.java,
                    IBinder::class.java
                )
                m.invoke(am, authority, token)
            } catch (_: Throwable) {
                // Ignore cleanup failure.
            }
        }

        private fun invokeProviderCall(
            provider: Any,
            authority: String,
            methodName: String,
            arg: String?,
            extras: Bundle?
        ): Bundle? {
            val uid = try {
                Process.myUid()
            } catch (_: Throwable) {
                0
            }
            val callingPkg = when (uid) {
                0 -> "root"
                2000 -> "com.android.shell"
                else -> "root"
            }

            val candidates = provider.javaClass.methods.filter { it.name == "call" }

            // 1. Android 12–16 (API 31–36): call(AttributionSource, String, String, String, Bundle)
            candidates.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 5 &&
                    p[0].name == "android.content.AttributionSource" &&
                    p[1] == String::class.java &&
                    p[2] == String::class.java &&
                    p[3] == String::class.java &&
                    p[4] == Bundle::class.java
            }?.let { m ->
                val attrSource = createAttributionSource(uid, callingPkg) ?: return null
                m.isAccessible = true
                return m.invoke(provider, attrSource, authority, methodName, arg, extras) as? Bundle
            }

            // 2. Android 11 (API 30): call(String callingPkg, String attributionTag, String authority, String method, String arg, Bundle)
            candidates.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 6 &&
                    p[0] == String::class.java &&
                    p[1] == String::class.java &&
                    p[2] == String::class.java &&
                    p[3] == String::class.java &&
                    p[4] == String::class.java &&
                    p[5] == Bundle::class.java
            }?.let { m ->
                m.isAccessible = true
                return m.invoke(provider, callingPkg, null, authority, methodName, arg, extras) as? Bundle
            }

            // 3. Android 10 (API 29): call(String callingPkg, String authority, String method, String arg, Bundle)
            candidates.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 5 &&
                    p[0] == String::class.java &&
                    p[1] == String::class.java &&
                    p[2] == String::class.java &&
                    p[3] == String::class.java &&
                    p[4] == Bundle::class.java
            }?.let { m ->
                m.isAccessible = true
                return m.invoke(provider, callingPkg, authority, methodName, arg, extras) as? Bundle
            }

            // 4. Android 8–9 (API 26–28): call(String callingPkg, String method, String arg, Bundle)
            candidates.firstOrNull { m ->
                val p = m.parameterTypes
                p.size == 4 &&
                    p[0] == String::class.java &&
                    p[1] == String::class.java &&
                    p[2] == String::class.java &&
                    p[3] == Bundle::class.java
            }?.let { m ->
                m.isAccessible = true
                return m.invoke(provider, callingPkg, methodName, arg, extras) as? Bundle
            }

            return null
        }

        private fun createAttributionSource(uid: Int, callingPkg: String): Any? {
            // Public SDK API on API 31+: AttributionSource.Builder(uid).setPackageName(pkg).build()
            try {
                val builderCls = Class.forName("android.content.AttributionSource\$Builder")
                val builder = builderCls
                    .getConstructor(Int::class.javaPrimitiveType)
                    .newInstance(uid)
                builderCls.getMethod("setPackageName", String::class.java)
                    .invoke(builder, callingPkg)
                return builderCls.getMethod("build").invoke(builder)
            } catch (_: Throwable) {
                // Fallback to direct 3-arg constructor used by framework Content$CallCommand.
            }
            return try {
                val attrCls = Class.forName("android.content.AttributionSource")
                attrCls.getConstructor(
                    Int::class.javaPrimitiveType,
                    String::class.java,
                    String::class.java
                ).newInstance(uid, callingPkg, null)
            } catch (_: Throwable) {
                null
            }
        }
    }
}
