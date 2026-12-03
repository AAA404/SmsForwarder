package cn.ppps.forwarder.utils.root

/**
 * Pure-Kotlin command builders, POSIX/mksh watchdog script generator, and output parsers
 * for the Root Background Keep-Alive subsystem (Android 8–15 / API 26–35).
 *
 * Intentionally free of Android framework imports so every generated command, script, and
 * parser can be thoroughly verified with plain JVM JUnit 4 unit tests.
 */
object RootKeepAliveCommands {

    private val PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z0-9_]+)+$")
    private val COMPONENT_NAME_REGEX = Regex("^[a-zA-Z0-9._/]+$")
    private val ACTION_REGEX = Regex("^[a-zA-Z0-9._-]+$")
    private val PROCESS_SUFFIX_REGEX = Regex("^:[a-zA-Z0-9._-]+$")
    private val ROOT_UID_REGEX = Regex("""\buid=0(?:\D|$)""")
    private val APPOPS_DENIED_REGEX = Regex("""\b(ignore|deny|errored)\b""")
    private val APPOPS_ALLOWED_REGEX = Regex("""\ballow\b""")
    private val APPOPS_NO_OPS_REGEX = Regex("""\bno operations\b""")

    const val SENTINEL_UID = "SMSF_UID"
    const val SENTINEL_ROOT = "SMSF_ROOT"
    const val SENTINEL_WD_ALIVE = "SMSF_WD_ALIVE"
    const val SENTINEL_WD_PID = "SMSF_WD_PID"
    const val SENTINEL_WD_HEARTBEAT = "SMSF_WD_HEARTBEAT"
    const val SENTINEL_OOM_ADJ = "SMSF_OOM_ADJ"
    const val SENTINEL_FROZEN = "SMSF_FROZEN"
    const val SENTINEL_DOZE = "SMSF_DOZE"
    const val SENTINEL_APPOPS = "SMSF_APPOPS"
    const val SENTINEL_OEM_OPLUS_BG = "SMSF_OEM_OPLUS_BG"
    const val SENTINEL_OEM_OPLUS_STARTUP = "SMSF_OEM_OPLUS_STARTUP"
    const val SENTINEL_OEM_OPLUS_ALLOW = "SMSF_OEM_OPLUS_ALLOW"
    const val SENTINEL_OEM_OPLUS_REMOVE = "SMSF_OEM_OPLUS_REMOVE"
    const val SENTINEL_OEM_HANS_KA = "SMSF_OEM_HANS_KA"
    const val SENTINEL_OEM_INVALID_DOZE = "SMSF_OEM_INVALID_DOZE"
    const val SENTINEL_OEM_DEEPSLEEP_CUT = "SMSF_OEM_DEEPSLEEP_CUT"
    const val SENTINEL_APPLY_DOZE = "SMSF_APPLY_DOZE"
    const val SENTINEL_APPLY_OEM_DEEPSLEEP = "SMSF_APPLY_OEM_DEEPSLEEP"
    const val SENTINEL_APPLY_NOTIF = "SMSF_APPLY_NOTIF"
    const val SENTINEL_APPLY_OOM = "SMSF_APPLY_OOM"
    const val SENTINEL_APPLY_WD_START = "SMSF_APPLY_WD_START"
    const val SENTINEL_APPLY_WD_STOP = "SMSF_APPLY_WD_STOP"

    private const val OPLUS_DETECT_CONDITION =
        "[ -d /data/oplus/os/battery ] || [ -d /data/oplus/os/bpm ] || [ -d /data/oppo/coloros/battery ] || [ -d /data/oppo/coloros/bpm ] || [ -n \"\$(pm path com.oplus.battery 2>/dev/null)\" ]"

    private val ALLOWED_OEM_BRIDGE_COMMANDS = setOf(
        RootOemBridge.CMD_OPLUS_ALLOW,
        RootOemBridge.CMD_OPLUS_KEEPALIVE,
        RootOemBridge.CMD_OPLUS_REMOVE,
        RootOemBridge.CMD_OPLUS_STATUS
    )

    fun validatePackageName(packageName: String): String {
        require(PACKAGE_NAME_REGEX.matches(packageName)) {
            "Invalid Android package name: $packageName"
        }
        return packageName
    }

    fun validateComponentName(component: String): String {
        require(COMPONENT_NAME_REGEX.matches(component) && component.contains('/')) {
            "Invalid Android component name: $component"
        }
        return component
    }

    fun validateAction(action: String): String {
        require(ACTION_REGEX.matches(action)) {
            "Invalid Intent action: $action"
        }
        return action
    }

    fun validateWorkDir(workDir: String): String {
        require(
            workDir.isNotBlank() &&
                !workDir.contains('\u0000') &&
                !workDir.contains('\n') &&
                !workDir.contains('\r')
        ) {
            "Invalid work directory path"
        }
        return workDir.trimEnd('/').ifEmpty { "/" }
    }

    fun validateProcessSuffixes(suffixes: List<String>): List<String> {
        return suffixes.distinct().map { suffix ->
            require(PROCESS_SUFFIX_REGEX.matches(suffix)) {
                "Invalid process suffix: $suffix"
            }
            suffix
        }
    }

    /**
     * Escapes an arbitrary string as a single-quoted POSIX shell literal.
     */
    fun shellQuote(value: String): String = "'" + value.replace("'", "'\"'\"'") + "'"

    /**
     * Builds a full `package/class` component string.
     */
    fun buildComponentName(packageName: String, className: String): String {
        val pkg = validatePackageName(packageName)
        val fullClass = if (className.startsWith(".")) "$pkg$className" else className
        return validateComponentName("$pkg/$fullClass")
    }

    /**
     * Builds the short `package/.RelativeClass` component string used by `dumpsys activity services`.
     */
    fun buildShortComponentName(packageName: String, className: String): String {
        val pkg = validatePackageName(packageName)
        val shortClass = when {
            className.startsWith(".") -> className
            className.startsWith("$pkg.") -> className.removePrefix(pkg)
            else -> className
        }
        return validateComponentName("$pkg/$shortClass")
    }

    fun buildRootCheckCommand(): String = "id"

    fun parseRootCheckOutput(result: ShellResult): Boolean {
        return result.isSuccess && ROOT_UID_REGEX.containsMatchIn(result.stdout)
    }

    /**
     * Builds Layer 1 Doze, AppOps, Standby Bucket, and App Hibernation exemption commands.
     *
     * Every command is version-gated and soft-failing (`2>/dev/null || true`) so differences
     * across Android 8–15 and OEM ROMs never abort subsequent exemptions.
     */
    fun buildDozeAndAppOpsCommands(
        packageName: String,
        userId: Int,
        sdkInt: Int
    ): List<String> {
        val pkg = validatePackageName(packageName)
        val safeUserId = userId.coerceAtLeast(0)
        val commands = mutableListOf<String>()

        if (sdkInt >= 23) {
            commands += "dumpsys deviceidle whitelist +$pkg 2>/dev/null || cmd deviceidle whitelist +$pkg 2>/dev/null || true"
            commands += "am set-inactive --user $safeUserId $pkg false 2>/dev/null || true"
        }
        if (sdkInt >= 24) {
            commands += "cmd appops set --user $safeUserId $pkg RUN_IN_BACKGROUND allow 2>/dev/null || true"
            commands += "cmd appops set --user $safeUserId $pkg WAKE_LOCK allow 2>/dev/null || true"
            commands += "cmd appops set --user $safeUserId $pkg BOOT_COMPLETED allow 2>/dev/null || true"
        }
        if (sdkInt >= 28) {
            commands += "cmd appops set --user $safeUserId $pkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null || true"
            commands += "cmd appops set --user $safeUserId $pkg START_FOREGROUND allow 2>/dev/null || true"
            commands += "am set-standby-bucket --user $safeUserId $pkg active 2>/dev/null || true"
        }
        if (sdkInt >= 30) {
            // For AUTO_REVOKE_PERMISSIONS_IF_UNUSED, `ignore` disables auto-revocation.
            commands += "cmd appops set --user $safeUserId $pkg AUTO_REVOKE_PERMISSIONS_IF_UNUSED ignore 2>/dev/null || true"
        }
        if (sdkInt >= 31) {
            commands += "cmd app_hibernation set-state --user $safeUserId $pkg false 2>/dev/null || true"
            commands += "cmd appops set --user $safeUserId $pkg SCHEDULE_EXACT_ALARM allow 2>/dev/null || true"
        }
        if (sdkInt >= 33) {
            commands += "cmd appops set --user $safeUserId $pkg SYSTEM_EXEMPT_FROM_POWER_RESTRICTIONS allow 2>/dev/null || true"
            // Unlocks Android 13–16 sideloaded Restricted Settings (Notification Access / Enhanced Confirmation Mode).
            commands += "cmd appops set --user $safeUserId $pkg ACCESS_RESTRICTED_SETTINGS allow 2>/dev/null || true"
        }
        if (sdkInt >= 35) {
            // Mitigates Android 15–16 OTP/2FA notification content redaction for NotificationListenerService.
            commands += "cmd appops set --user $safeUserId $pkg RECEIVE_SENSITIVE_NOTIFICATIONS allow 2>/dev/null || true"
        }

        return commands
    }

    /**
     * Builds the `cmd notification allow_listener` command for Android 8+ (API 26–35).
     * Note: AOSP `allow_listener` expects optional `USER_ID` as a positional 2nd argument, not `--user`.
     */
    fun buildAllowNotificationListenerCommand(
        component: String,
        userId: Int,
        sdkInt: Int
    ): String? {
        if (sdkInt < 26) return null
        val comp = validateComponentName(component)
        val safeUserId = userId.coerceAtLeast(0)
        return if (safeUserId > 0) {
            "cmd notification allow_listener $comp $safeUserId 2>/dev/null || cmd notification allow_listener $comp 2>/dev/null || true"
        } else {
            "cmd notification allow_listener $comp 2>/dev/null || true"
        }
    }

    /**
     * Builds the `am start-foreground-service` / `am startservice` command with explicit `-a <action>`
     * and `FLAG_INCLUDE_STOPPED_PACKAGES` (`0x00000020`) so recovery succeeds even after `am force-stop`.
     */
    fun buildStartForegroundServiceCommand(
        component: String,
        action: String = RootKeepAliveConstants.DEFAULT_START_ACTION,
        userId: Int,
        sdkInt: Int
    ): String {
        val comp = validateComponentName(component)
        val safeAction = validateAction(action)
        val safeUserId = userId.coerceAtLeast(0)
        return if (sdkInt >= 26) {
            "am start-foreground-service --user $safeUserId -n $comp -a $safeAction -f 0x00000020 2>/dev/null || am startservice --user $safeUserId -n $comp -a $safeAction -f 0x00000020 2>/dev/null || true"
        } else {
            "am startservice --user $safeUserId -n $comp -a $safeAction -f 0x00000020 2>/dev/null || true"
        }
    }

    /**
     * Builds a soft-failing shell snippet that invokes [RootOemBridge] via `app_process` (UID 0)
     * on OPlus / ColorOS / Realme UI / OxygenOS devices.
     *
     * Dynamically resolves `APK_PATH` via `pm path` so APK updates never stale the classpath,
     * and skips cleanly with zero `app_process` overhead on non-OPlus ROMs.
     */
    fun buildOemBridgeCommand(
        command: String,
        packageName: String,
        userId: Int,
        workDir: String? = null
    ): String {
        require(command in ALLOWED_OEM_BRIDGE_COMMANDS) {
            "Unsupported OEM bridge command: $command"
        }
        val pkg = validatePackageName(packageName)
        val safeUserId = userId.coerceAtLeast(0)
        val safeWorkDirArg = workDir?.let { " ${shellQuote(validateWorkDir(it))}" }.orEmpty()
        val bridgeClass = RootKeepAliveConstants.OEM_BRIDGE_CLASS
        return buildString {
            appendLine("if $OPLUS_DETECT_CONDITION; then")
            if (safeUserId > 0) {
                appendLine("    _PM_OUT=\$(pm path --user $safeUserId ${shellQuote(pkg)} 2>/dev/null)")
                appendLine("    [ -n \"\$_PM_OUT\" ] || _PM_OUT=\$(pm path ${shellQuote(pkg)} 2>/dev/null)")
            } else {
                appendLine("    _PM_OUT=\$(pm path ${shellQuote(pkg)} 2>/dev/null)")
            }
            appendLine("    APK_PATH=\$(printf '%s\\n' \"\$_PM_OUT\" | tr -d '\\r' | {")
            appendLine("        _FIRST=\"\"")
            appendLine("        while IFS= read -r _P; do")
            appendLine("            _P=\${_P#package:}")
            appendLine("            if [ \"\${_P%/base.apk}\" != \"\$_P\" ]; then")
            appendLine("                _FIRST=\"\$_P\"")
            appendLine("                break")
            appendLine("            elif [ -z \"\$_FIRST\" ] && [ \"\${_P%.apk}\" != \"\$_P\" ]; then")
            appendLine("                _FIRST=\"\$_P\"")
            appendLine("            fi")
            appendLine("        done")
            appendLine("        printf '%s' \"\$_FIRST\"")
            appendLine("    })")
            appendLine("    APP_PROC=\$(command -v app_process 2>/dev/null || echo /system/bin/app_process)")
            appendLine("    if [ -n \"\$APK_PATH\" ] && [ -r \"\$APK_PATH\" ] && [ -x \"\$APP_PROC\" ]; then")
            appendLine("        CLASSPATH=\"\$APK_PATH\" \"\$APP_PROC\" /system/bin $bridgeClass ${shellQuote(command)} ${shellQuote(pkg)} $safeUserId$safeWorkDirArg 2>/dev/null || true")
            appendLine("    fi")
            appendLine("fi")
        }
    }

    /**
     * Builds a one-shot Layer 2 shell snippet that pins `/proc/<pid>/oom_score_adj` and
     * thaws cgroup v2 / v1 / SIGSTOP-frozen processes for the app and its sub-processes.
     */
    fun buildPinOomAndUnfreezeScript(
        packageName: String,
        appUid: Int,
        oomScoreAdj: Int = RootKeepAliveConstants.DEFAULT_OOM_SCORE_ADJ,
        enableOomAdj: Boolean = true,
        enableUnfreeze: Boolean = true,
        extraProcessSuffixes: List<String> = listOf(":bg")
    ): String {
        val pkg = validatePackageName(packageName)
        val safeUid = appUid.coerceAtLeast(0)
        val safeOom = oomScoreAdj.coerceIn(
            RootKeepAliveConstants.MIN_OOM_SCORE_ADJ,
            RootKeepAliveConstants.MAX_OOM_SCORE_ADJ
        )
        val pidofTargets = buildPidofTargets(pkg, validateProcessSuffixes(extraProcessSuffixes))

        return buildString {
            appendLine("PKG=${shellQuote(pkg)}")
            appendLine("APP_UID=$safeUid")
            appendLine("OOM_ADJ=$safeOom")
            appendLine("ENABLE_OOM_ADJ=${if (enableOomAdj) 1 else 0}")
            appendLine("ENABLE_UNFREEZE=${if (enableUnfreeze) 1 else 0}")
            append(buildProcessProtectionFunctions(pidofTargets))
            appendLine("for P in \$(find_all_app_pids); do")
            appendLine("    protect_pid \"\$P\"")
            appendLine("done")
        }
    }

    /**
     * Generates the detached POSIX/mksh watchdog daemon script (`smsf_root_watchdog.sh`).
     *
     * Uses only POSIX sh builtins and universal Android toybox/toolbox utilities
     * (no `awk`, `pgrep`, `flock`, or fractional `sleep`).
     */
    fun buildWatchdogScript(spec: WatchdogScriptSpec): String {
        val pkg = validatePackageName(spec.packageName)
        val safeUserId = spec.userId.coerceAtLeast(0)
        val safeAppUid = spec.appUid.coerceAtLeast(0)
        val safeSdkInt = spec.sdkInt.coerceAtLeast(19)
        val workDir = validateWorkDir(spec.workDir)
        val serviceComp = validateComponentName(spec.foregroundServiceComponent)
        val shortServiceComp = validateComponentName(spec.shortForegroundServiceComponent)
        val actionStart = validateAction(spec.startAction)
        val notifComp = validateComponentName(spec.notificationServiceComponent)
        val shortNotifComp = if (spec.shortNotificationServiceComponent.isNotBlank()) {
            validateComponentName(spec.shortNotificationServiceComponent)
        } else {
            buildShortComponentName(pkg, notifComp.substringAfter('/'))
        }
        val interval = spec.intervalSeconds.coerceIn(
            RootKeepAliveConstants.MIN_WATCHDOG_INTERVAL_SECONDS,
            RootKeepAliveConstants.MAX_WATCHDOG_INTERVAL_SECONDS
        )
        val oomAdj = spec.oomScoreAdj.coerceIn(
            RootKeepAliveConstants.MIN_OOM_SCORE_ADJ,
            RootKeepAliveConstants.MAX_OOM_SCORE_ADJ
        )
        val pidofTargets = buildPidofTargets(pkg, validateProcessSuffixes(spec.extraProcessSuffixes))

        return buildString {
            appendLine("#!/system/bin/sh")
            appendLine("# Auto-generated by SmsForwarder Root Keep-Alive. Do not edit manually.")
            appendLine("PKG=${shellQuote(pkg)}")
            appendLine("USER_ID=$safeUserId")
            appendLine("APP_UID=$safeAppUid")
            appendLine("SDK_INT=$safeSdkInt")
            appendLine("SERVICE_COMP=${shellQuote(serviceComp)}")
            appendLine("SHORT_SERVICE_COMP=${shellQuote(shortServiceComp)}")
            appendLine("ACTION_START=${shellQuote(actionStart)}")
            appendLine("NOTIF_COMP=${shellQuote(notifComp)}")
            appendLine("SHORT_NOTIF_COMP=${shellQuote(shortNotifComp)}")
            appendLine("WORK_DIR=${shellQuote(workDir)}")
            appendLine("SCRIPT_TAG=${shellQuote(RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME)}")
            appendLine("PID_FILE=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_PID_FILE}\"")
            appendLine("LOCK_DIR=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_LOCK_DIR}\"")
            appendLine("STOP_FILE=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_STOP_FILE}\"")
            appendLine("HEARTBEAT_FILE=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_HEARTBEAT_FILE}\"")
            appendLine("INTERVAL=$interval")
            appendLine("ENABLE_OOM_ADJ=${if (spec.enableOomScoreAdj) 1 else 0}")
            appendLine("OOM_ADJ=$oomAdj")
            appendLine("ENABLE_UNFREEZE=${if (spec.enableUnfreeze) 1 else 0}")
            appendLine("ENABLE_NOTIF_LISTENER=${if (spec.enableNotificationListenerGuard) 1 else 0}")
            appendLine("OEM_REENSURE_COOLDOWN=${RootKeepAliveConstants.WATCHDOG_OEM_REENSURE_COOLDOWN_SECONDS}")
            appendLine("OEM_KA_REFRESH_TICKS=${RootKeepAliveConstants.WATCHDOG_OEM_KEEPALIVE_REFRESH_TICKS}")
            appendLine("LAST_OEM_ENSURE_EPOCH=0")
            appendLine("ANY_FROZEN=0")
            appendLine()
            appendLine("SLEEP_PID=\"\"")
            appendLine("LOCK_OWNED=0")
            appendLine()
            appendLine("cleanup() {")
            appendLine("    if [ -n \"\$SLEEP_PID\" ]; then")
            appendLine("        kill \"\$SLEEP_PID\" 2>/dev/null")
            appendLine("    fi")
            appendLine("    CUR_PID=\$(cat \"\$PID_FILE\" 2>/dev/null)")
            appendLine("    if [ \"\$CUR_PID\" = \"\$\$\" ]; then")
            appendLine("        rm -f \"\$PID_FILE\" 2>/dev/null")
            appendLine("        rm -rf \"\$LOCK_DIR\" 2>/dev/null")
            appendLine("    elif [ \"\$LOCK_OWNED\" = \"1\" ] && [ -z \"\$CUR_PID\" ]; then")
            appendLine("        rm -rf \"\$LOCK_DIR\" 2>/dev/null")
            appendLine("    fi")
            appendLine("    exit 0")
            appendLine("}")
            appendLine("trap 'cleanup' TERM INT HUP")
            appendLine()
            appendLine("# Bail out if already stopped or uninstalled before lock acquisition")
            appendLine("[ -f \"\$STOP_FILE\" ] && exit 0")
            appendLine("[ -d \"\$WORK_DIR\" ] || exit 0")
            appendLine()
            appendLine("# Atomic single-instance lock with stale-PID recovery (guards empty-PID TOCTOU)")
            appendLine("if ! mkdir \"\$LOCK_DIR\" 2>/dev/null; then")
            appendLine("    OLD_PID=\$(cat \"\$PID_FILE\" 2>/dev/null)")
            appendLine("    if [ -z \"\$OLD_PID\" ]; then")
            appendLine("        sleep 1")
            appendLine("        OLD_PID=\$(cat \"\$PID_FILE\" 2>/dev/null)")
            appendLine("    fi")
            appendLine("    if [ -n \"\$OLD_PID\" ] && [ \"\$OLD_PID\" != \"\$\$\" ] && kill -0 \"\$OLD_PID\" 2>/dev/null; then")
            appendLine("        OLD_CMD=\$(tr '\\0' ' ' < \"/proc/\$OLD_PID/cmdline\" 2>/dev/null)")
            appendLine("        case \"\$OLD_CMD\" in")
            appendLine("            *\"\$SCRIPT_TAG\"*) exit 0 ;;")
            appendLine("        esac")
            appendLine("    fi")
            appendLine("    rm -rf \"\$LOCK_DIR\" 2>/dev/null")
            appendLine("    mkdir \"\$LOCK_DIR\" 2>/dev/null || exit 0")
            appendLine("fi")
            appendLine("LOCK_OWNED=1")
            appendLine()
            appendLine("echo \"\$\$\" > \"\$PID_FILE\"")
            appendLine("chmod 644 \"\$PID_FILE\" 2>/dev/null")
            appendLine("echo -900 > \"/proc/\$\$/oom_score_adj\" 2>/dev/null")
            appendLine()
            append(buildProcessProtectionFunctions(pidofTargets))
            appendLine("find_main_pids() {")
            appendLine("    if command -v pidof >/dev/null 2>&1; then")
            appendLine("        for _P in \$(pidof \"\$PKG\" 2>/dev/null); do")
            appendLine("            pid_matches_uid \"\$_P\" && echo \"\$_P\"")
            appendLine("        done")
            appendLine("        return")
            appendLine("    fi")
            appendLine("    for f in /proc/[0-9]*/cmdline; do")
            appendLine("        [ -r \"\$f\" ] || continue")
            appendLine("        CMD=\$(tr '\\0' ' ' < \"\$f\" 2>/dev/null)")
            appendLine("        FIRST=\${CMD%% *}")
            appendLine("        if [ \"\$FIRST\" = \"\$PKG\" ]; then")
            appendLine("            DIR=\${f#/proc/}")
            appendLine("            _P=\"\${DIR%/cmdline}\"")
            appendLine("            pid_matches_uid \"\$_P\" && echo \"\$_P\"")
            appendLine("        fi")
            appendLine("    done")
            appendLine("}")
            appendLine()
            appendLine("start_foreground_service() {")
            appendLine("    if [ \"\$SDK_INT\" -ge 26 ]; then")
            appendLine("        am start-foreground-service --user \"\$USER_ID\" -n \"\$SERVICE_COMP\" -a \"\$ACTION_START\" -f 0x00000020 >/dev/null 2>&1 \\")
            appendLine("            || am startservice --user \"\$USER_ID\" -n \"\$SERVICE_COMP\" -a \"\$ACTION_START\" -f 0x00000020 >/dev/null 2>&1")
            appendLine("    else")
            appendLine("        am startservice --user \"\$USER_ID\" -n \"\$SERVICE_COMP\" -a \"\$ACTION_START\" -f 0x00000020 >/dev/null 2>&1")
            appendLine("    fi")
            appendLine("}")
            appendLine()
            appendLine("ensure_oplus_hans_keepalive() {")
            val kaLines = buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_KEEPALIVE, pkg, safeUserId, workDir)
                .trimEnd()
                .lines()
            for (line in kaLines) {
                appendLine("    $line")
            }
            appendLine("}")
            appendLine()
            appendLine("ensure_oplus_oem_exemption() {")
            val oemLines = buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_ALLOW, pkg, safeUserId, workDir)
                .trimEnd()
                .lines()
            for (line in oemLines) {
                appendLine("    $line")
            }
            appendLine("}")
            appendLine()
            appendLine("ensure_notif_listener() {")
            appendLine("    [ \"\$ENABLE_NOTIF_LISTENER\" = \"1\" ] || return")
            appendLine("    [ \"\$SDK_INT\" -ge 26 ] || return")
            appendLine("    FORCE=\"\${1:-0}\"")
            appendLine("    if [ \"\$FORCE\" != \"1\" ]; then")
            appendLine("        if [ \"\$USER_ID\" -gt 0 ]; then")
            appendLine("            ENABLED_NL=\$(settings --user \"\$USER_ID\" get secure enabled_notification_listeners 2>/dev/null || settings get secure enabled_notification_listeners 2>/dev/null)")
            appendLine("        else")
            appendLine("            ENABLED_NL=\$(settings get secure enabled_notification_listeners 2>/dev/null)")
            appendLine("        fi")
            appendLine("        ENABLED_NL=\$(printf '%s' \"\$ENABLED_NL\" | tr -d '\\r\\n')")
            appendLine("        NL_ENABLED=0")
            appendLine("        case \":\$ENABLED_NL:\" in")
            appendLine("            *\":\$NOTIF_COMP:\"*|*\":\$SHORT_NOTIF_COMP:\"*) NL_ENABLED=1 ;;")
            appendLine("        esac")
            appendLine("        if [ \"\$NL_ENABLED\" = \"1\" ]; then")
            appendLine("            NL_SVC=\$(dumpsys activity services \"\$SHORT_NOTIF_COMP\" 2>/dev/null)")
            appendLine("            if printf '%s\\n' \"\$NL_SVC\" | (")
            appendLine("                _IN_REC=0")
            appendLine("                _NL_BOUND=0")
            appendLine("                _NL_PROC=0")
            appendLine("                while IFS= read -r _SL; do")
            appendLine("                    case \"\$_SL\" in")
            appendLine("                        *\"ServiceRecord{\"*\" u\${USER_ID} \"*) _IN_REC=1 ;;")
            appendLine("                        *\"ServiceRecord{\"*) _IN_REC=0 ;;")
            appendLine("                    esac")
            appendLine("                    if [ \"\$_IN_REC\" = \"1\" ]; then")
            appendLine("                        case \"\$_SL\" in *\"hasBound=true\"*) _NL_BOUND=1 ;; esac")
            appendLine("                        case \"\$_SL\" in *\"app=ProcessRecord\"*) _NL_PROC=1 ;; esac")
            appendLine("                    fi")
            appendLine("                done")
            appendLine("                [ \"\$_NL_BOUND\" = \"1\" ] && [ \"\$_NL_PROC\" = \"1\" ]")
            appendLine("            ); then")
            appendLine("                return 0")
            appendLine("            fi")
            appendLine("        fi")
            appendLine("    fi")
            appendLine("    if [ \"\$USER_ID\" -gt 0 ]; then")
            appendLine("        cmd notification allow_listener \"\$NOTIF_COMP\" \"\$USER_ID\" >/dev/null 2>&1 \\")
            appendLine("            || cmd notification allow_listener \"\$NOTIF_COMP\" >/dev/null 2>&1")
            appendLine("    else")
            appendLine("        cmd notification allow_listener \"\$NOTIF_COMP\" >/dev/null 2>&1")
            appendLine("    fi")
            appendLine("}")
            appendLine()
            appendLine("TICK=0")
            appendLine("while true; do")
            appendLine("    [ -f \"\$STOP_FILE\" ] && break")
            appendLine("    [ -d \"\$WORK_DIR\" ] || break")
            appendLine()
            appendLine("    date +%s > \"\$HEARTBEAT_FILE\" 2>/dev/null")
            appendLine("    chmod 644 \"\$HEARTBEAT_FILE\" 2>/dev/null")
            appendLine()
            appendLine("    MAIN_PIDS=\$(find_main_pids)")
            appendLine("    RESTARTED=0")
            appendLine("    if [ -z \"\$MAIN_PIDS\" ]; then")
            appendLine("        start_foreground_service")
            appendLine("        RESTARTED=1")
            appendLine("        sleep 2")
            appendLine("    elif [ \$((TICK % 5)) -eq 0 ]; then")
            appendLine("        SVC_OUT=\$(dumpsys activity services \"\$SHORT_SERVICE_COMP\" 2>/dev/null)")
            appendLine("        if [ -n \"\$SVC_OUT\" ]; then")
            appendLine("            if ! printf '%s\\n' \"\$SVC_OUT\" | (")
            appendLine("                _IN_REC=0")
            appendLine("                _FG_OK=0")
            appendLine("                _PROC_OK=0")
            appendLine("                while IFS= read -r _SL; do")
            appendLine("                    case \"\$_SL\" in")
            appendLine("                        *\"ServiceRecord{\"*\" u\${USER_ID} \"*) _IN_REC=1 ;;")
            appendLine("                        *\"ServiceRecord{\"*) _IN_REC=0 ;;")
            appendLine("                    esac")
            appendLine("                    if [ \"\$_IN_REC\" = \"1\" ]; then")
            appendLine("                        case \"\$_SL\" in *\"isForeground=true\"*) _FG_OK=1 ;; esac")
            appendLine("                        case \"\$_SL\" in *\"app=ProcessRecord\"*) _PROC_OK=1 ;; esac")
            appendLine("                    fi")
            appendLine("                done")
            appendLine("                [ \"\$_FG_OK\" = \"1\" ] && [ \"\$_PROC_OK\" = \"1\" ]")
            appendLine("            ); then")
            appendLine("                start_foreground_service")
            appendLine("                RESTARTED=1")
            appendLine("                sleep 1")
            appendLine("            fi")
            appendLine("        fi")
            appendLine("    fi")
            appendLine()
            appendLine("    ANY_FROZEN=0")
            appendLine("    for P in \$(find_all_app_pids); do")
            appendLine("        protect_pid \"\$P\"")
            appendLine("    done")
            appendLine()
            appendLine("    KA_REFRESHED=0")
            appendLine("    if [ \"\$ENABLE_UNFREEZE\" = \"1\" ] && [ \"\$ANY_FROZEN\" = \"1\" ]; then")
            appendLine("        ensure_oplus_hans_keepalive >/dev/null 2>&1")
            appendLine("        KA_REFRESHED=1")
            appendLine("        NOW_EPOCH=\$(date +%s 2>/dev/null)")
            appendLine("        case \"\$NOW_EPOCH\" in")
            appendLine("            ''|*[!0-9]*) NOW_EPOCH=0 ;;")
            appendLine("        esac")
            appendLine("        if [ \"\$LAST_OEM_ENSURE_EPOCH\" -eq 0 ] || [ \"\$NOW_EPOCH\" -eq 0 ] || [ \$((NOW_EPOCH - LAST_OEM_ENSURE_EPOCH)) -ge \"\$OEM_REENSURE_COOLDOWN\" ]; then")
            appendLine("            ensure_oplus_oem_exemption >/dev/null 2>&1")
            appendLine("            if [ \"\$NOW_EPOCH\" -gt 0 ]; then")
            appendLine("                LAST_OEM_ENSURE_EPOCH=\"\$NOW_EPOCH\"")
            appendLine("            else")
            appendLine("                LAST_OEM_ENSURE_EPOCH=1")
            appendLine("            fi")
            appendLine("        fi")
            appendLine("    fi")
            appendLine()
            appendLine("    if [ \"\$ENABLE_UNFREEZE\" = \"1\" ] && [ \"\$KA_REFRESHED\" = \"0\" ]; then")
            appendLine("        if [ \"\$RESTARTED\" = \"1\" ]; then")
            appendLine("            ensure_oplus_hans_keepalive >/dev/null 2>&1")
            appendLine("        elif [ \"\$TICK\" -gt 0 ] && [ \$((TICK % OEM_KA_REFRESH_TICKS)) -eq 0 ]; then")
            appendLine("            ensure_oplus_hans_keepalive >/dev/null 2>&1")
            appendLine("        fi")
            appendLine("    fi")
            appendLine()
            appendLine("    if [ \"\$RESTARTED\" = \"1\" ]; then")
            appendLine("        ensure_notif_listener 1")
            appendLine("    elif [ \$((TICK % 10)) -eq 0 ]; then")
            appendLine("        ensure_notif_listener 0")
            appendLine("    fi")
            appendLine()
            appendLine("    TICK=\$((TICK + 1))")
            appendLine()
            appendLine("    sleep \"\$INTERVAL\" &")
            appendLine("    SLEEP_PID=\$!")
            appendLine("    wait \"\$SLEEP_PID\"")
            appendLine("    SLEEP_PID=\"\"")
            appendLine("done")
            appendLine()
            appendLine("cleanup")
        }
    }

    /**
     * Builds the shell snippet to cleanly terminate any running watchdog instance and remove locks.
     */
    fun buildStopWatchdogCommand(workDir: String): String {
        val safeDir = validateWorkDir(workDir)
        val scriptPath = "$safeDir/${RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME}"
        return buildString {
            appendLine("WORK_DIR=${shellQuote(safeDir)}")
            appendLine("SCRIPT_PATH=${shellQuote(scriptPath)}")
            appendLine("SCRIPT_TAG=${shellQuote(RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME)}")
            appendLine("PID_FILE=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_PID_FILE}\"")
            appendLine("LOCK_DIR=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_LOCK_DIR}\"")
            appendLine("STOP_FILE=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_STOP_FILE}\"")
            appendLine("HEARTBEAT_FILE=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_HEARTBEAT_FILE}\"")
            appendLine("[ -d \"\$WORK_DIR\" ] && touch \"\$STOP_FILE\" 2>/dev/null || true")
            appendLine("find_watchdog_pids() {")
            appendLine("    _FOUND_BY_PIDOF=0")
            appendLine("    if command -v pidof >/dev/null 2>&1; then")
            appendLine("        _SH_PIDS=\"\$(pidof sh 2>/dev/null) \$(pidof mksh 2>/dev/null)\"")
            appendLine("        case \"\$_SH_PIDS\" in")
            appendLine("            *[0-9]*)")
            appendLine("                _FOUND_BY_PIDOF=1")
            appendLine("                for _P in \$_SH_PIDS; do")
            appendLine("                    [ \"\$_P\" = \"\$\$\" ] && continue")
            appendLine("                    _PCMD=\$(tr '\\0' ' ' < \"/proc/\$_P/cmdline\" 2>/dev/null)")
            appendLine("                    case \"\$_PCMD\" in")
            appendLine("                        *\"\$SCRIPT_PATH\"*) echo \"\$_P\" ;;")
            appendLine("                    esac")
            appendLine("                done")
            appendLine("                ;;")
            appendLine("        esac")
            appendLine("    fi")
            appendLine("    if [ \"\$_FOUND_BY_PIDOF\" = \"0\" ]; then")
            appendLine("        for _PF in \$(grep -alF \"\$SCRIPT_PATH\" /proc/[0-9]*/cmdline 2>/dev/null); do")
            appendLine("            _PD=\${_PF#/proc/}")
            appendLine("            _P=\${_PD%/cmdline}")
            appendLine("            [ \"\$_P\" = \"\$\$\" ] && continue")
            appendLine("            kill -0 \"\$_P\" 2>/dev/null && echo \"\$_P\"")
            appendLine("        done")
            appendLine("    fi")
            appendLine("}")
            appendLine("KILLED_ANY=0")
            appendLine("if [ -r \"\$PID_FILE\" ]; then")
            appendLine("    OLD_PID=\$(cat \"\$PID_FILE\" 2>/dev/null)")
            appendLine("    if [ -n \"\$OLD_PID\" ] && [ \"\$OLD_PID\" != \"\$\$\" ] && kill -0 \"\$OLD_PID\" 2>/dev/null; then")
            appendLine("        OLD_CMD=\$(tr '\\0' ' ' < \"/proc/\$OLD_PID/cmdline\" 2>/dev/null)")
            appendLine("        case \"\$OLD_CMD\" in")
            appendLine("            *\"\$SCRIPT_TAG\"*)")
            appendLine("                kill -TERM -\"\$OLD_PID\" 2>/dev/null")
            appendLine("                kill -TERM \"\$OLD_PID\" 2>/dev/null")
            appendLine("                KILLED_ANY=1")
            appendLine("                ;;")
            appendLine("        esac")
            appendLine("    fi")
            appendLine("fi")
            appendLine("for P in \$(find_watchdog_pids); do")
            appendLine("    kill -TERM -\"\$P\" 2>/dev/null")
            appendLine("    kill -TERM \"\$P\" 2>/dev/null")
            appendLine("    KILLED_ANY=1")
            appendLine("done")
            appendLine("if [ \"\$KILLED_ANY\" = \"1\" ]; then")
            appendLine("    sleep 1")
            appendLine("    if [ -r \"\$PID_FILE\" ]; then")
            appendLine("        OLD_PID=\$(cat \"\$PID_FILE\" 2>/dev/null)")
            appendLine("        if [ -n \"\$OLD_PID\" ] && [ \"\$OLD_PID\" != \"\$\$\" ] && kill -0 \"\$OLD_PID\" 2>/dev/null; then")
            appendLine("            OLD_CMD=\$(tr '\\0' ' ' < \"/proc/\$OLD_PID/cmdline\" 2>/dev/null)")
            appendLine("            case \"\$OLD_CMD\" in")
            appendLine("                *\"\$SCRIPT_TAG\"*)")
            appendLine("                    kill -KILL -\"\$OLD_PID\" 2>/dev/null")
            appendLine("                    kill -KILL \"\$OLD_PID\" 2>/dev/null")
            appendLine("                    ;;")
            appendLine("            esac")
            appendLine("        fi")
            appendLine("    fi")
            appendLine("    for P in \$(find_watchdog_pids); do")
            appendLine("        kill -KILL -\"\$P\" 2>/dev/null")
            appendLine("        kill -KILL \"\$P\" 2>/dev/null")
            appendLine("    done")
            appendLine("fi")
            appendLine("rm -f \"\$PID_FILE\" \"\$HEARTBEAT_FILE\" 2>/dev/null")
            appendLine("rm -rf \"\$LOCK_DIR\" 2>/dev/null")
            appendLine("echo \"$SENTINEL_APPLY_WD_STOP=1\"")
        }
    }

    /**
     * Builds the disable/cleanup script that stops any running watchdog daemon and optionally
     * reverses OEM background-allow exemptions (e.g. ColorOS / Realme UI `power_control_remove_white_list`).
     */
    fun buildDisableAndCleanScript(
        packageName: String,
        userId: Int,
        workDir: String,
        removeOemWhitelist: Boolean = true
    ): String {
        val pkg = validatePackageName(packageName)
        val safeUserId = userId.coerceAtLeast(0)
        val safeDir = validateWorkDir(workDir)
        return buildString {
            append(buildStopWatchdogCommand(safeDir))
            append(buildRestoreOemDeepSleepSnippet(safeDir, safeUserId))
            if (removeOemWhitelist) {
                append(buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_REMOVE, pkg, safeUserId, safeDir))
            }
        }
    }

    /**
     * Builds the shell snippet that clears the stop flag and launches the detached watchdog daemon.
     * Redirects stdin/stdout/stderr to `/dev/null` so the launching `su` session exits immediately.
     */
    fun buildStartWatchdogCommand(workDir: String): String {
        val safeDir = validateWorkDir(workDir)
        val scriptPath = "$safeDir/${RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME}"
        return buildString {
            appendLine("WORK_DIR=${shellQuote(safeDir)}")
            appendLine("SCRIPT_PATH=${shellQuote(scriptPath)}")
            appendLine("STOP_FILE=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_STOP_FILE}\"")
            appendLine("rm -f \"\$STOP_FILE\" 2>/dev/null")
            appendLine("if [ -r \"\$SCRIPT_PATH\" ]; then")
            appendLine("    if command -v setsid >/dev/null 2>&1; then")
            appendLine("        setsid /system/bin/sh \"\$SCRIPT_PATH\" </dev/null >/dev/null 2>&1 &")
            appendLine("    elif command -v nohup >/dev/null 2>&1; then")
            appendLine("        nohup /system/bin/sh \"\$SCRIPT_PATH\" </dev/null >/dev/null 2>&1 &")
            appendLine("    else")
            appendLine("        /system/bin/sh \"\$SCRIPT_PATH\" </dev/null >/dev/null 2>&1 &")
            appendLine("    fi")
            appendLine("    echo \"$SENTINEL_APPLY_WD_START=1\"")
            appendLine("else")
            appendLine("    echo \"$SENTINEL_APPLY_WD_START=0\"")
            appendLine("fi")
        }
    }

    /**
     * Combines all enabled root keep-alive layers into a single batched `su` script, avoiding
     * repeated superuser toast notifications and multiple `su` fork round-trips.
     */
    fun buildBatchedApplyScript(
        packageName: String,
        userId: Int,
        appUid: Int,
        sdkInt: Int,
        workDir: String,
        config: RootKeepAliveConfig,
        alsoStartForegroundService: Boolean = false
    ): String {
        val pkg = validatePackageName(packageName)
        val safeUserId = userId.coerceAtLeast(0)
        val safeDir = validateWorkDir(workDir)
        val serviceComp = buildComponentName(pkg, config.foregroundServiceClass)
        val notifComp = buildComponentName(pkg, config.notificationServiceClass)

        return buildString {
            appendLine("echo \"$SENTINEL_UID=\$(id -u 2>/dev/null)\"")
            appendLine("mkdir -p ${shellQuote(safeDir)} 2>/dev/null || true")
            if (alsoStartForegroundService) {
                appendLine(
                    buildStartForegroundServiceCommand(
                        component = serviceComp,
                        action = config.startAction,
                        userId = safeUserId,
                        sdkInt = sdkInt
                    )
                )
            }
            if (config.enableDozeAndAppOps) {
                // On ColorOS / Realme UI / OxygenOS, purge any stale (potentially InvalidDozeWhitelist-
                // tainted) Doze entry BEFORE invoking RootOemBridge oplus-allow so Battery.apk executes
                // its own addPowerSaveWhitelistApp and clears OplusDeviceIdleHelper.mInvalidWhiteList.
                if (sdkInt >= 23) {
                    appendLine("if $OPLUS_DETECT_CONDITION; then")
                    appendLine("    dumpsys deviceidle whitelist -$pkg 2>/dev/null || cmd deviceidle whitelist -$pkg 2>/dev/null || true")
                    appendLine("fi")
                }
                append(buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_ALLOW, pkg, safeUserId, safeDir))
                for (cmd in buildDozeAndAppOpsCommands(pkg, safeUserId, sdkInt)) {
                    appendLine(cmd)
                }
                appendLine("echo \"$SENTINEL_APPLY_DOZE=1\"")
            } else if (config.enableUnfreeze) {
                // Even when Doze/AppOps sub-toggle is off, register lightweight ColorOS HANS keep-alive
                // if anti-freeze protection is enabled.
                append(buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_KEEPALIVE, pkg, safeUserId, safeDir))
            }
            append(buildApplyOemDeepSleepSnippet(safeDir, safeUserId, config.enableDisableOemDeepSleep))
            if (config.enableNotificationListenerGuard) {
                val notifCmd = buildAllowNotificationListenerCommand(notifComp, safeUserId, sdkInt)
                if (notifCmd != null) {
                    appendLine(notifCmd)
                    appendLine("echo \"$SENTINEL_APPLY_NOTIF=1\"")
                }
            }
            if (config.enableOomScoreAdj || config.enableUnfreeze) {
                append(
                    buildPinOomAndUnfreezeScript(
                        packageName = pkg,
                        appUid = appUid,
                        oomScoreAdj = config.clampedOomScoreAdj,
                        enableOomAdj = config.enableOomScoreAdj,
                        enableUnfreeze = config.enableUnfreeze,
                        extraProcessSuffixes = config.extraProcessSuffixes
                    )
                )
                appendLine("echo \"$SENTINEL_APPLY_OOM=1\"")
            }
            // Always stop any previous watchdog before either starting the updated one or leaving it off.
            append(buildStopWatchdogCommand(workDir))
            if (config.enableWatchdog) {
                append(buildStartWatchdogCommand(workDir))
            }
        }
    }

    /**
     * Builds a single read-only `su` diagnostic script emitting structured `SMSF_*=` key-value pairs.
     */
    fun buildStatusQueryScript(
        packageName: String,
        userId: Int,
        appPid: Int,
        sdkInt: Int,
        workDir: String,
        appUid: Int = 0
    ): String {
        val pkg = validatePackageName(packageName)
        val safeUserId = userId.coerceAtLeast(0)
        val safePid = appPid.coerceAtLeast(0)
        val safeUid = appUid.coerceAtLeast(0)
        val safeDir = validateWorkDir(workDir)

        return buildString {
            appendLine("PKG=${shellQuote(pkg)}")
            appendLine("USER_ID=$safeUserId")
            appendLine("APP_PID=$safePid")
            appendLine("APP_UID=$safeUid")
            appendLine("SDK_INT=$sdkInt")
            appendLine("WORK_DIR=${shellQuote(safeDir)}")
            appendLine("SCRIPT_TAG=${shellQuote(RootKeepAliveConstants.WATCHDOG_SCRIPT_NAME)}")
            appendLine("PID_FILE=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_PID_FILE}\"")
            appendLine("HEARTBEAT_FILE=\"\$WORK_DIR/${RootKeepAliveConstants.WATCHDOG_HEARTBEAT_FILE}\"")
            appendLine("UID_VAL=\$(id -u 2>/dev/null)")
            appendLine("if [ \"\$UID_VAL\" = \"0\" ]; then")
            appendLine("    echo \"$SENTINEL_ROOT=1\"")
            appendLine("else")
            appendLine("    echo \"$SENTINEL_ROOT=0\"")
            appendLine("fi")
            appendLine("W_PID=\$(cat \"\$PID_FILE\" 2>/dev/null)")
            appendLine("W_ALIVE=0")
            appendLine("if [ -n \"\$W_PID\" ] && kill -0 \"\$W_PID\" 2>/dev/null; then")
            appendLine("    W_CMD=\$(tr '\\0' ' ' < \"/proc/\$W_PID/cmdline\" 2>/dev/null)")
            appendLine("    case \"\$W_CMD\" in")
            appendLine("        *\"\$SCRIPT_TAG\"*) W_ALIVE=1 ;;")
            appendLine("    esac")
            appendLine("fi")
            appendLine("echo \"$SENTINEL_WD_ALIVE=\$W_ALIVE\"")
            appendLine("echo \"$SENTINEL_WD_PID=\$W_PID\"")
            appendLine("echo \"$SENTINEL_WD_HEARTBEAT=\$(cat \"\$HEARTBEAT_FILE\" 2>/dev/null)\"")
            appendLine("if [ \"\$APP_PID\" -gt 0 ] && [ -r \"/proc/\$APP_PID/oom_score_adj\" ]; then")
            appendLine("    echo \"$SENTINEL_OOM_ADJ=\$(cat \"/proc/\$APP_PID/oom_score_adj\" 2>/dev/null)\"")
            appendLine("else")
            appendLine("    echo \"$SENTINEL_OOM_ADJ=\"")
            appendLine("fi")
            appendLine("FRZ=\"unknown\"")
            appendLine("if [ \"\$APP_PID\" -gt 0 ] && [ -r \"/proc/\$APP_PID/cgroup\" ]; then")
            appendLine("    while IFS= read -r LINE; do")
            appendLine("        case \"\$LINE\" in")
            appendLine("            0::*)")
            appendLine("                CG=\${LINE#0::}")
            appendLine("                if [ -n \"\$CG\" ] && [ \"\$CG\" != \"/\" ]; then")
            appendLine("                    if [ -r \"/sys/fs/cgroup\${CG}/cgroup.events\" ]; then")
            appendLine("                        while IFS= read -r EVLINE; do")
            appendLine("                            case \"\$EVLINE\" in")
            appendLine("                                \"frozen 1\"*) FRZ=\"1\"; break ;;")
            appendLine("                                \"frozen 0\"*) [ \"\$FRZ\" = \"unknown\" ] && FRZ=\"0\" ;;")
            appendLine("                            esac")
            appendLine("                        done < \"/sys/fs/cgroup\${CG}/cgroup.events\"")
            appendLine("                    fi")
            appendLine("                    if [ \"\$FRZ\" != \"1\" ]; then")
            appendLine("                        CUR=\"\$CG\"")
            appendLine("                        while [ -n \"\$CUR\" ] && [ \"\$CUR\" != \"/\" ]; do")
            appendLine("                            if [ -r \"/sys/fs/cgroup\${CUR}/cgroup.freeze\" ]; then")
            appendLine("                                CVAL=\$(cat \"/sys/fs/cgroup\${CUR}/cgroup.freeze\" 2>/dev/null)")
            appendLine("                                if [ \"\$CVAL\" = \"1\" ]; then")
            appendLine("                                    FRZ=\"1\"")
            appendLine("                                    break")
            appendLine("                                elif [ \"\$CVAL\" = \"0\" ] && [ \"\$FRZ\" = \"unknown\" ]; then")
            appendLine("                                    FRZ=\"0\"")
            appendLine("                                fi")
            appendLine("                            fi")
            appendLine("                            NEXT=\${CUR%/*}")
            appendLine("                            [ \"\$NEXT\" = \"\$CUR\" ] && break")
            appendLine("                            CUR=\"\$NEXT\"")
            appendLine("                        done")
            appendLine("                    fi")
            appendLine("                fi")
            appendLine("                ;;")
            appendLine("            *:freezer:*)")
            appendLine("                CG=\${LINE#*:freezer:}")
            appendLine("                if [ \"\$FRZ\" != \"1\" ]; then")
            appendLine("                    for FROOT in /sys/fs/cgroup/freezer /dev/freezer; do")
            appendLine("                        if [ -r \"\${FROOT}\${CG}/freezer.state\" ]; then")
            appendLine("                            V1_FRZ=\$(cat \"\${FROOT}\${CG}/freezer.state\" 2>/dev/null)")
            appendLine("                            case \"\$V1_FRZ\" in")
            appendLine("                                FROZEN*|FREEZING*)")
            appendLine("                                    FRZ=\"\$V1_FRZ\"")
            appendLine("                                    break")
            appendLine("                                    ;;")
            appendLine("                                *)")
            appendLine("                                    [ \"\$FRZ\" = \"unknown\" ] && FRZ=\"\$V1_FRZ\"")
            appendLine("                                    ;;")
            appendLine("                            esac")
            appendLine("                        fi")
            appendLine("                    done")
            appendLine("                fi")
            appendLine("                ;;")
            appendLine("        esac")
            appendLine("    done < \"/proc/\$APP_PID/cgroup\"")
            appendLine("fi")
            appendLine("if [ \"\$FRZ\" != \"1\" ] && [ \"\$APP_UID\" -gt 0 ]; then")
            appendLine("    for UCG in \"/sys/fs/cgroup/apps/uid_\${APP_UID}/cgroup.freeze\" \"/sys/fs/cgroup/uid_\${APP_UID}/cgroup.freeze\"; do")
            appendLine("        if [ -r \"\$UCG\" ]; then")
            appendLine("            UVAL=\$(cat \"\$UCG\" 2>/dev/null)")
            appendLine("            if [ \"\$UVAL\" = \"1\" ]; then")
            appendLine("                FRZ=\"1\"")
            appendLine("                break")
            appendLine("            elif [ \"\$UVAL\" = \"0\" ] && [ \"\$FRZ\" = \"unknown\" ]; then")
            appendLine("                FRZ=\"0\"")
            appendLine("            fi")
            appendLine("        fi")
            appendLine("    done")
            appendLine("fi")
            appendLine("echo \"$SENTINEL_FROZEN=\$FRZ\"")
            val pkgRegex = pkg.replace(".", "\\.")
            appendLine("DOZE_OUT=\$(dumpsys deviceidle whitelist 2>/dev/null || cmd deviceidle whitelist 2>/dev/null)")
            appendLine("if echo \"\$DOZE_OUT\" | grep -Eq \"(^|,)$pkgRegex(,|\$)\"; then")
            appendLine("    echo \"$SENTINEL_DOZE=1\"")
            appendLine("else")
            appendLine("    echo \"$SENTINEL_DOZE=0\"")
            appendLine("fi")
            appendLine("if [ \"\$SDK_INT\" -ge 28 ]; then")
            appendLine("    APPOPS_OUT=\$(cmd appops get --user \"\$USER_ID\" \"\$PKG\" RUN_ANY_IN_BACKGROUND 2>/dev/null)")
            appendLine("else")
            appendLine("    APPOPS_OUT=\$(cmd appops get --user \"\$USER_ID\" \"\$PKG\" RUN_IN_BACKGROUND 2>/dev/null)")
            appendLine("fi")
            appendLine("APPOPS_ONE=\$(echo \"\$APPOPS_OUT\" | tr '\\n' ' ')")
            appendLine("echo \"$SENTINEL_APPOPS=\$APPOPS_ONE\"")
            append(buildOemDeepSleepStatusSnippet(safeUserId))
            append(buildOemBridgeCommand(RootOemBridge.CMD_OPLUS_STATUS, pkg, safeUserId, safeDir))
        }
    }

    /**
     * Extracts `SMSF_*=...` key-value sentinels from shell stdout, ignoring unrelated noise lines.
     */
    fun parseSentinelMap(stdout: String): Map<String, String> {
        val result = LinkedHashMap<String, String>()
        for (rawLine in stdout.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("SMSF_")) continue
            val idx = line.indexOf('=')
            if (idx <= 0) continue
            val key = line.substring(0, idx).trim()
            val value = line.substring(idx + 1).trim()
            result[key] = value
        }
        return result
    }

    /**
     * Parses the output of [buildStatusQueryScript] into a [RootKeepAliveStatus] snapshot.
     */
    fun parseStatusOutput(
        result: ShellResult,
        suBinaryDetected: Boolean = false,
        fallbackOomScoreAdj: Int? = null,
        fallbackDozeWhitelisted: Boolean? = null,
        checkedAtMs: Long = System.currentTimeMillis()
    ): RootKeepAliveStatus {
        val map = parseSentinelMap(result.stdout)
        val rootGranted = result.isSuccess && map[SENTINEL_ROOT] == "1"
        val watchdogAlive = rootGranted && map[SENTINEL_WD_ALIVE] == "1"
        val watchdogPid = if (watchdogAlive) {
            map[SENTINEL_WD_PID]?.toIntOrNull()?.takeIf { it > 0 }
        } else {
            null
        }
        val heartbeat = if (watchdogAlive) {
            map[SENTINEL_WD_HEARTBEAT]?.toLongOrNull()?.takeIf { it > 0L }
        } else {
            null
        }
        val oomScoreAdj = map[SENTINEL_OOM_ADJ]?.toIntOrNull() ?: fallbackOomScoreAdj
        val dozeWhitelisted = when {
            !rootGranted -> fallbackDozeWhitelisted
            map[SENTINEL_DOZE] == "1" -> true
            map[SENTINEL_DOZE] == "0" -> fallbackDozeWhitelisted ?: false
            else -> fallbackDozeWhitelisted
        }
        val appOpsRaw = map[SENTINEL_APPOPS].orEmpty().lowercase()
        val appOpsAllowed = when {
            !rootGranted || appOpsRaw.isEmpty() -> null
            APPOPS_DENIED_REGEX.containsMatchIn(appOpsRaw) -> false
            APPOPS_ALLOWED_REGEX.containsMatchIn(appOpsRaw) -> true
            APPOPS_NO_OPS_REGEX.containsMatchIn(appOpsRaw) -> true
            else -> null
        }
        val freezeRaw = map[SENTINEL_FROZEN].orEmpty().uppercase()
        val freezeState = when {
            !rootGranted -> FreezeState.UNKNOWN
            freezeRaw == "1" || freezeRaw.startsWith("FROZEN") || freezeRaw.startsWith("FREEZING") -> FreezeState.FROZEN
            freezeRaw == "0" || freezeRaw.startsWith("THAWED") -> FreezeState.UNFROZEN
            else -> FreezeState.UNKNOWN
        }
        val oemWhitelistActive = when {
            !rootGranted -> null
            map[SENTINEL_OEM_OPLUS_BG] == "1" -> true
            map[SENTINEL_OEM_OPLUS_BG] == "0" -> false
            else -> null
        }
        val oemHansKeepAliveActive = when {
            !rootGranted -> null
            map[SENTINEL_OEM_HANS_KA] == "1" -> true
            map[SENTINEL_OEM_HANS_KA] == "0" -> false
            else -> null
        }
        val inInvalidDozeWhitelist = when {
            !rootGranted -> null
            map[SENTINEL_OEM_INVALID_DOZE] == "1" -> true
            map[SENTINEL_OEM_INVALID_DOZE] == "0" -> false
            else -> null
        }
        val oemDeepSleepNetworkCut = when {
            !rootGranted -> null
            map[SENTINEL_OEM_DEEPSLEEP_CUT] == "1" -> true
            map[SENTINEL_OEM_DEEPSLEEP_CUT] == "0" -> false
            else -> null
        }
        val detail = when {
            result.error != null -> result.error
            !rootGranted && result.stderr.isNotBlank() -> result.stderr.trim()
            else -> null
        }

        return RootKeepAliveStatus(
            rootGranted = rootGranted,
            suBinaryDetected = suBinaryDetected || rootGranted,
            watchdogRunning = watchdogAlive,
            watchdogPid = watchdogPid,
            watchdogHeartbeatEpochSec = heartbeat,
            oomScoreAdj = oomScoreAdj,
            dozeWhitelisted = dozeWhitelisted,
            appOpsAllowed = appOpsAllowed,
            freezeState = freezeState,
            oemWhitelistActive = oemWhitelistActive,
            oemHansKeepAliveActive = oemHansKeepAliveActive,
            inInvalidDozeWhitelist = inInvalidDozeWhitelist,
            oemDeepSleepNetworkCut = oemDeepSleepNetworkCut,
            checkedAtMs = checkedAtMs,
            detailMessage = detail
        )
    }

    private fun buildSettingsGetSecureExpr(key: String, userId: Int): String {
        return if (userId > 0) {
            "settings --user $userId get secure $key 2>/dev/null || settings get secure $key 2>/dev/null"
        } else {
            "settings get secure $key 2>/dev/null"
        }
    }

    private fun buildSettingsPutSecureCmd(key: String, value: String, userId: Int): String {
        return if (userId > 0) {
            "settings --user $userId put secure $key $value 2>/dev/null || settings put secure $key $value 2>/dev/null"
        } else {
            "settings put secure $key $value 2>/dev/null"
        }
    }

    private fun buildSettingsDeleteSecureCmd(key: String, userId: Int): String {
        return if (userId > 0) {
            "settings --user $userId delete secure $key 2>/dev/null || settings delete secure $key 2>/dev/null"
        } else {
            "settings delete secure $key 2>/dev/null"
        }
    }

    private fun buildApplyOemDeepSleepSnippet(
        workDir: String,
        userId: Int,
        disableDeepSleep: Boolean
    ): String {
        if (!disableDeepSleep) {
            return buildRestoreOemDeepSleepSnippet(workDir, userId)
        }
        val prevFile = shellQuote("$workDir/${RootKeepAliveConstants.OEM_DEEPSLEEP_PREV_FILE}")
        val getExpr = buildSettingsGetSecureExpr("deepsleep_switch_state", userId)
        val putZero = buildSettingsPutSecureCmd("deepsleep_switch_state", "0", userId)
        return buildString {
            appendLine("if [ -n \"\$(pm path com.oplus.battery 2>/dev/null)\" ]; then")
            appendLine("    DS_PREV_FILE=$prevFile")
            appendLine("    DS_CREATED_PREV=0")
            appendLine("    if [ ! -f \"\$DS_PREV_FILE\" ]; then")
            appendLine("        if DS_CUR=\$($getExpr); then")
            appendLine("            DS_CUR=\$(printf '%s' \"\$DS_CUR\" | tr -d '\\r\\n')")
            appendLine("            if [ -n \"\$DS_CUR\" ]; then")
            appendLine("                if printf '%s\\n' \"\$DS_CUR\" > \"\$DS_PREV_FILE\" 2>/dev/null; then")
            appendLine("                    chmod 644 \"\$DS_PREV_FILE\" 2>/dev/null || true")
            appendLine("                    DS_CREATED_PREV=1")
            appendLine("                fi")
            appendLine("            fi")
            appendLine("        fi")
            appendLine("    fi")
            appendLine("    if $putZero; then")
            appendLine("        echo \"$SENTINEL_APPLY_OEM_DEEPSLEEP=1\"")
            appendLine("    else")
            appendLine("        [ \"\$DS_CREATED_PREV\" = \"1\" ] && rm -f \"\$DS_PREV_FILE\" 2>/dev/null || true")
            appendLine("        echo \"$SENTINEL_APPLY_OEM_DEEPSLEEP=0\"")
            appendLine("    fi")
            appendLine("fi")
        }
    }

    private fun buildRestoreOemDeepSleepSnippet(
        workDir: String,
        userId: Int
    ): String {
        val prevFile = shellQuote("$workDir/${RootKeepAliveConstants.OEM_DEEPSLEEP_PREV_FILE}")
        val putOne = buildSettingsPutSecureCmd("deepsleep_switch_state", "1", userId)
        val delKey = buildSettingsDeleteSecureCmd("deepsleep_switch_state", userId)
        return buildString {
            appendLine("DS_PREV_FILE=$prevFile")
            appendLine("if [ -f \"\$DS_PREV_FILE\" ]; then")
            appendLine("    if [ -n \"\$(pm path com.oplus.battery 2>/dev/null)\" ]; then")
            appendLine("        DS_PREV=\$(cat \"\$DS_PREV_FILE\" 2>/dev/null | tr -d '\\r\\n')")
            appendLine("        case \"\$DS_PREV\" in")
            appendLine("            \"\"|\"null\")")
            appendLine("                $delKey || true")
            appendLine("                ;;")
            appendLine("            \"1\")")
            appendLine("                $putOne || true")
            appendLine("                ;;")
            appendLine("            \"0\")")
            appendLine("                ;;")
            appendLine("            *)")
            appendLine("                ;;")
            appendLine("        esac")
            appendLine("    fi")
            appendLine("    rm -f \"\$DS_PREV_FILE\" 2>/dev/null || true")
            appendLine("fi")
        }
    }

    private fun buildOemDeepSleepStatusSnippet(userId: Int): String {
        val getExpr = buildSettingsGetSecureExpr("deepsleep_switch_state", userId)
        return buildString {
            appendLine("if [ -n \"\$(pm path com.oplus.battery 2>/dev/null)\" ]; then")
            appendLine("    if DS_VAL=\$($getExpr); then")
            appendLine("        DS_VAL=\$(printf '%s' \"\$DS_VAL\" | tr -d '\\r\\n')")
            appendLine("        if [ \"\$DS_VAL\" = \"0\" ]; then")
            appendLine("            echo \"$SENTINEL_OEM_DEEPSLEEP_CUT=0\"")
            appendLine("        elif [ -n \"\$DS_VAL\" ]; then")
            appendLine("            echo \"$SENTINEL_OEM_DEEPSLEEP_CUT=1\"")
            appendLine("        fi")
            appendLine("    fi")
            appendLine("fi")
        }
    }

    private fun buildPidofTargets(pkg: String, suffixes: List<String>): String {
        val names = buildList {
            add(shellQuote(pkg))
            for (suffix in suffixes) {
                add(shellQuote("$pkg$suffix"))
            }
        }
        return names.joinToString(" ")
    }

    private fun buildProcessProtectionFunctions(pidofTargets: String): String = buildString {
        appendLine("pid_matches_uid() {")
        appendLine("    [ \"\$APP_UID\" -gt 0 ] || return 0")
        appendLine("    [ -r \"/proc/\$1/status\" ] || return 1")
        appendLine("    while IFS= read -r _UL; do")
        appendLine("        case \"\$_UL\" in")
        appendLine("            Uid:*)")
        appendLine("                set -- \$_UL")
        appendLine("                [ \"\$2\" = \"\$APP_UID\" ] && return 0")
        appendLine("                return 1")
        appendLine("                ;;")
        appendLine("        esac")
        appendLine("    done < \"/proc/\$1/status\"")
        appendLine("    return 1")
        appendLine("}")
        appendLine()
        appendLine("find_all_app_pids() {")
        appendLine("    if command -v pidof >/dev/null 2>&1; then")
        appendLine("        for _P in \$(pidof $pidofTargets 2>/dev/null); do")
        appendLine("            pid_matches_uid \"\$_P\" && echo \"\$_P\"")
        appendLine("        done")
        appendLine("        return")
        appendLine("    fi")
        appendLine("    for f in /proc/[0-9]*/cmdline; do")
        appendLine("        [ -r \"\$f\" ] || continue")
        appendLine("        CMD=\$(tr '\\0' ' ' < \"\$f\" 2>/dev/null)")
        appendLine("        FIRST=\${CMD%% *}")
        appendLine("        case \"\$FIRST\" in")
        appendLine("            \"\$PKG\"|\"\$PKG\":*)")
        appendLine("                DIR=\${f#/proc/}")
        appendLine("                _P=\"\${DIR%/cmdline}\"")
        appendLine("                pid_matches_uid \"\$_P\" && echo \"\$_P\"")
        appendLine("                ;;")
        appendLine("        esac")
        appendLine("    done")
        appendLine("}")
        appendLine()
        appendLine("thaw_cgroup_v2_ancestors() {")
        appendLine("    CG_PATH=\"\$1\"")
        appendLine("    [ -n \"\$CG_PATH\" ] && [ \"\$CG_PATH\" != \"/\" ] || return")
        appendLine("    if [ -r \"/sys/fs/cgroup\${CG_PATH}/cgroup.events\" ]; then")
        appendLine("        while IFS= read -r EVLINE; do")
        appendLine("            case \"\$EVLINE\" in")
        appendLine("                \"frozen 1\"*)")
        appendLine("                    ANY_FROZEN=1")
        appendLine("                    break")
        appendLine("                    ;;")
        appendLine("            esac")
        appendLine("        done < \"/sys/fs/cgroup\${CG_PATH}/cgroup.events\"")
        appendLine("    fi")
        appendLine("    REM=\${CG_PATH#/}")
        appendLine("    PREFIX=\"\"")
        appendLine("    while [ -n \"\$REM\" ]; do")
        appendLine("        case \"\$REM\" in")
        appendLine("            */*)")
        appendLine("                SEG=\${REM%%/*}")
        appendLine("                REM=\${REM#*/}")
        appendLine("                ;;")
        appendLine("            *)")
        appendLine("                SEG=\"\$REM\"")
        appendLine("                REM=\"\"")
        appendLine("                ;;")
        appendLine("        esac")
        appendLine("        [ -n \"\$SEG\" ] || continue")
        appendLine("        PREFIX=\"\${PREFIX}/\${SEG}\"")
        appendLine("        if [ -r \"/sys/fs/cgroup\${PREFIX}/cgroup.freeze\" ]; then")
        appendLine("            FRZ=\$(cat \"/sys/fs/cgroup\${PREFIX}/cgroup.freeze\" 2>/dev/null)")
        appendLine("            if [ \"\$FRZ\" = \"1\" ]; then")
        appendLine("                ANY_FROZEN=1")
        appendLine("                [ -w \"/sys/fs/cgroup\${PREFIX}/cgroup.freeze\" ] && echo 0 > \"/sys/fs/cgroup\${PREFIX}/cgroup.freeze\" 2>/dev/null")
        appendLine("            fi")
        appendLine("        fi")
        appendLine("    done")
        appendLine("}")
        appendLine()
        appendLine("protect_pid() {")
        appendLine("    P=\"\$1\"")
        appendLine("    [ -d \"/proc/\$P\" ] || return")
        appendLine("    if [ \"\$ENABLE_OOM_ADJ\" = \"1\" ] && [ -w \"/proc/\$P/oom_score_adj\" ]; then")
        appendLine("        CUR=\$(cat \"/proc/\$P/oom_score_adj\" 2>/dev/null)")
        appendLine("        if [ \"\$CUR\" != \"\$OOM_ADJ\" ]; then")
        appendLine("            echo \"\$OOM_ADJ\" > \"/proc/\$P/oom_score_adj\" 2>/dev/null")
        appendLine("        fi")
        appendLine("    fi")
        appendLine("    if [ \"\$ENABLE_UNFREEZE\" = \"1\" ]; then")
        appendLine("        if [ -r \"/proc/\$P/cgroup\" ]; then")
        appendLine("            while IFS= read -r LINE; do")
        appendLine("                case \"\$LINE\" in")
        appendLine("                    0::*)")
        appendLine("                        CG_PATH=\${LINE#0::}")
        appendLine("                        thaw_cgroup_v2_ancestors \"\$CG_PATH\"")
        appendLine("                        ;;")
        appendLine("                    *:freezer:*)")
        appendLine("                        CG_PATH=\${LINE#*:freezer:}")
        appendLine("                        for FROOT in /sys/fs/cgroup/freezer /dev/freezer; do")
        appendLine("                            if [ -w \"\${FROOT}\${CG_PATH}/freezer.state\" ]; then")
        appendLine("                                FRZ=\$(cat \"\${FROOT}\${CG_PATH}/freezer.state\" 2>/dev/null)")
        appendLine("                                case \"\$FRZ\" in")
        appendLine("                                    FROZEN*|FREEZING*)")
        appendLine("                                        ANY_FROZEN=1")
        appendLine("                                        echo THAWED > \"\${FROOT}\${CG_PATH}/freezer.state\" 2>/dev/null")
        appendLine("                                        ;;")
        appendLine("                                esac")
        appendLine("                            fi")
        appendLine("                        done")
        appendLine("                        ;;")
        appendLine("                esac")
        appendLine("            done < \"/proc/\$P/cgroup\"")
        appendLine("        fi")
        appendLine("        if [ \"\$APP_UID\" -gt 0 ]; then")
        appendLine("            for UCG in \"/sys/fs/cgroup/apps/uid_\${APP_UID}/cgroup.freeze\" \"/sys/fs/cgroup/uid_\${APP_UID}/cgroup.freeze\"; do")
        appendLine("                if [ -r \"\$UCG\" ]; then")
        appendLine("                    FRZ=\$(cat \"\$UCG\" 2>/dev/null)")
        appendLine("                    if [ \"\$FRZ\" = \"1\" ]; then")
        appendLine("                        ANY_FROZEN=1")
        appendLine("                        [ -w \"\$UCG\" ] && echo 0 > \"\$UCG\" 2>/dev/null")
        appendLine("                    fi")
        appendLine("                fi")
        appendLine("            done")
        appendLine("        fi")
        appendLine("        if [ -r \"/proc/\$P/status\" ]; then")
        appendLine("            ST=\$(grep '^State:' \"/proc/\$P/status\" 2>/dev/null)")
        appendLine("            case \"\$ST\" in")
        appendLine("                *\"T (stopped)\"*)")
        appendLine("                    ANY_FROZEN=1")
        appendLine("                    kill -CONT \"\$P\" 2>/dev/null")
        appendLine("                    ;;")
        appendLine("            esac")
        appendLine("        fi")
        appendLine("    fi")
        appendLine("}")
        appendLine()
    }
}
