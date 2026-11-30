package cn.ppps.forwarder.utils.root

import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.Process
import java.io.File
import java.io.PrintStream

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
 * Abstraction for reading root-accessible OEM config files during diagnostics.
 */
interface OemFileReader {
    fun isDirectory(path: String): Boolean
    fun readTextIfExists(path: String): String?
}

/**
 * Standalone helper executed under root (`UID 0`) via `app_process`:
 *
 * ```sh
 * CLASSPATH="$APK_PATH" app_process /system/bin \
 *     cn.ppps.forwarder.utils.root.RootOemBridge <cmd> <packageName> [userId]
 * ```
 *
 * Bridges ColorOS / Realme UI / OxygenOS official `ContentProvider` APIs that require
 * `ArrayList<String>` Bundle extras (unsupported by Android's `/system/bin/content` CLI)
 * and `oplus.permission.OPLUS_COMPONENT_SAFE` (satisfied by `UID 0`):
 *
 * - `content://com.oplus.powermanager` (`BatteryStatsProvider`):
 *   - `power_control_add_white_list` / `power_control_remove_white_list` (`pc_white_list: ArrayList<String>`)
 *   - `getPowerControlList` (`allow_list`, `prohibit_list`)
 * - `content://com.oplus.startup.provider` (`StartupProvider`):
 *   - `setStartupState` / `setAssociateStartState` / `getStartupState` (`packageList: ArrayList<String>`)
 *
 * Intentionally avoids any compile-time hidden SDK references (pure reflection for Android 8–16
 * `IActivityManager.getContentProviderExternal` + `IContentProvider.call`) and catches all
 * [Throwable]s so non-OPlus ROMs and future OEM changes degrade softly without crashing.
 */
object RootOemBridge {

    const val CMD_OPLUS_ALLOW = "oplus-allow"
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

    private val OPLUS_BPM_FILES = listOf(
        "/data/oplus/os/bpm/bpm.xml",
        "/data/oppo/coloros/bpm/bpm.xml"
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

    @JvmStatic
    fun main(args: Array<String>) {
        var exitCode = 1
        try {
            exitCode = runCommand(
                args = args,
                caller = AndroidExternalProviderCaller,
                fileReader = defaultFileReader,
                out = System.out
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
     * Executes a bridge command and writes `SMSF_OEM_*` sentinels to [out].
     * Separated from [main] so JVM unit tests can invoke it without triggering [System.exit].
     */
    internal fun runCommand(
        args: Array<String>,
        caller: ExternalProviderCaller,
        fileReader: OemFileReader = defaultFileReader,
        out: PrintStream = System.out
    ): Int {
        if (args.size < 2) return 1
        val cmd = args[0].trim()
        val pkg = try {
            RootKeepAliveCommands.validatePackageName(args[1].trim())
        } catch (_: IllegalArgumentException) {
            return 1
        }
        val userId = args.getOrNull(2)?.trim()?.toIntOrNull()?.coerceAtLeast(0) ?: 0

        return when (cmd) {
            CMD_OPLUS_ALLOW -> handleOplusAllow(pkg, userId, caller, out)
            CMD_OPLUS_REMOVE -> handleOplusRemove(pkg, userId, caller, out)
            CMD_OPLUS_STATUS -> handleOplusStatus(pkg, userId, caller, fileReader, out)
            else -> 1
        }
    }

    private fun handleOplusAllow(
        pkg: String,
        userId: Int,
        caller: ExternalProviderCaller,
        out: PrintStream
    ): Int {
        val powerOk = safeCall {
            val extras = Bundle().apply {
                putStringArrayList(KEY_PC_WHITE_LIST, arrayListOf(pkg))
            }
            caller.call(AUTHORITY_OPLUS_POWER, METHOD_POWER_ADD_WHITELIST, null, extras, userId) != null
        }
        out.println("${RootKeepAliveCommands.SENTINEL_OEM_OPLUS_ALLOW}=${if (powerOk) 1 else 0}")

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
        return if (powerOk || startupOk) 0 else 1
    }

    private fun handleOplusRemove(
        pkg: String,
        userId: Int,
        caller: ExternalProviderCaller,
        out: PrintStream
    ): Int {
        val removed = safeCall {
            val extras = Bundle().apply {
                putStringArrayList(KEY_PC_WHITE_LIST, arrayListOf(pkg))
            }
            caller.call(AUTHORITY_OPLUS_POWER, METHOD_POWER_REMOVE_WHITELIST, null, extras, userId) != null
        }
        out.println("${RootKeepAliveCommands.SENTINEL_OEM_OPLUS_REMOVE}=${if (removed) 1 else 0}")
        return if (removed) 0 else 1
    }

    private fun handleOplusStatus(
        pkg: String,
        userId: Int,
        caller: ExternalProviderCaller,
        fileReader: OemFileReader,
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

        val bpmContents = OPLUS_BPM_FILES.mapNotNull { fileReader.readTextIfExists(it) }
        val powerWhiteContents = OPLUS_POWER_CONTROL_WHITELIST_FILES.mapNotNull {
            fileReader.readTextIfExists(it)
        }
        val anyOplusDir = OPLUS_INDICATOR_DIRS.any { fileReader.isDirectory(it) }

        val oplusDetected = providerAvailable || bpmContents.isNotEmpty() ||
            powerWhiteContents.isNotEmpty() || anyOplusDir

        if (oplusDetected) {
            val inBpm = bpmContents.any { containsPackageToken(it, pkg) }
            val inPowerWhite = powerWhiteContents.any { containsPackageToken(it, pkg) }
            val allowed = evaluateOplusBackgroundAllowed(
                inAllowList = inAllowList,
                inProhibitList = inProhibitList,
                bpmFilePresent = bpmContents.isNotEmpty(),
                inBpmWhitelist = inBpm,
                inPowerControlWhitelist = inPowerWhite
            )
            out.println("${RootKeepAliveCommands.SENTINEL_OEM_OPLUS_BG}=${if (allowed) 1 else 0}")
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

    /**
     * Combines `BatteryStatsProvider.getPowerControlList()` with Athena's `bpm.xml` (HANS
     * `ThirdWhiteAppList` backing file) and `power_control_white_list`.
     *
     * Note: `power_control_add_white_list` updates `bpm.xml` + `power_control_white_list` +
     * `power_consum_opt_status.xml`, whereas toggling the Settings UI also writes
     * `allow_prohibit_app.xml` (returned as `allow_list` by `getPowerControlList`).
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
