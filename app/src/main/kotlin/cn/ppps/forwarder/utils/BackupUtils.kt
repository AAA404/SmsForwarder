package cn.ppps.forwarder.utils

import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.AppDatabase
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.entity.CloneInfo
import com.xuexiang.xutil.resource.ResUtils.getString
import java.util.Date

/**
 * 离线配置备份与恢复工具类（仅导出/导入核心设置、发送通道和转发规则）
 */
object BackupUtils {

    private const val TAG = "BackupUtils"

    internal data class PreparedRestore(
        val settingsMap: Map<String, Any>,
        val senders: List<Sender>,
        val rules: List<Rule>,
    )

    // 本地版本 -> 允许的备份版本范围
    private val VERSION_COMPAT_MAP: Map<Int, IntRange> = mapOf(
        55 to (54..55),
        56 to (54..56),
        57 to (54..57),
    )

    //判断备份版本是否兼容
    fun compareVersion(cloneInfo: CloneInfo?) {
        if (cloneInfo == null) {
            throw IllegalArgumentException(getString(R.string.import_failed))
        }
        val versionCode = cloneInfo.versionCode
        if (versionCode == 0) {
            throw IllegalArgumentException(getString(R.string.version_code_required))
        }

        val requestVersion = versionCode % 100000
        val localVersion = AppUtils.getAppVersionCode() % 100000
        val compatibleRange = VERSION_COMPAT_MAP[localVersion]
        Log.d(TAG, "compareVersion: localVersion=$localVersion, requestVersion=$requestVersion, compatibleRange=$compatibleRange")
        val isCompatible = if (compatibleRange != null) {
            requestVersion in compatibleRange
        } else {
            requestVersion == localVersion
        }
        if (!isCompatible) {
            throw IllegalArgumentException(getString(R.string.inconsistent_version))
        }
    }

    //导出设置、发送通道与转发规则
    fun exportSettings(): CloneInfo {
        return CloneInfo(
            versionCode = AppUtils.getAppVersionCode(),
            versionName = AppUtils.getAppVersionName(),
            settings = SharedPreference.exportPreference(),
            senderList = Core.sender.getAllNonCache(),
            ruleList = Core.rule.getAllNonCache(),
        )
    }

    /**
     * 预校验并规范化导入数据（防止 Gson 绕过 Kotlin 非空构造导致 NPE，并在任何写库前拦截无效外键或损坏配置）
     */
    @Suppress("USELESS_ELVIS", "SENSELESS_COMPARISON")
    internal fun validateAndPrepareRestore(cloneInfo: CloneInfo?): PreparedRestore {
        if (cloneInfo == null) {
            throw IllegalArgumentException("Backup payload is null")
        }

        val rawSettings: String = cloneInfo.settings ?: ""
        val settingsMap = if (rawSettings.isNotBlank()) {
            SharedPreference.parseImportData(rawSettings)
        } else {
            emptyMap()
        }

        val sanitizedSenders = mutableListOf<Sender>()
        val senderById = LinkedHashMap<Long, Sender>()
        cloneInfo.senderList.orEmpty().forEach { sender ->
            if (sender != null) {
                val cleanSender = Sender(
                    id = sender.id,
                    type = sender.type,
                    name = sender.name ?: "",
                    jsonSetting = sender.jsonSetting ?: "{}",
                    status = sender.status,
                    time = sender.time ?: Date(),
                )
                sanitizedSenders.add(cleanSender)
                senderById[cleanSender.id] = cleanSender
            }
        }

        val sanitizedRules = mutableListOf<Rule>()
        cloneInfo.ruleList.orEmpty().forEach { rule ->
            if (rule != null) {
                val validSenderList = rule.senderList.orEmpty()
                    .filterNotNull()
                    .mapNotNull { senderById[it.id] }
                val resolvedSenderId = when {
                    rule.senderId in senderById -> rule.senderId
                    validSenderList.isNotEmpty() -> validSenderList.first().id
                    else -> throw IllegalArgumentException(
                        "Invalid backup: Rule(id=${rule.id}) references missing sender_id=${rule.senderId}"
                    )
                }
                val finalSenderList = if (validSenderList.isNotEmpty()) {
                    validSenderList
                } else {
                    listOfNotNull(senderById[resolvedSenderId])
                }
                val cleanRule = Rule(
                    id = rule.id,
                    type = (rule.type ?: "sms").ifBlank { "sms" },
                    filed = (rule.filed ?: FILED_TRANSPOND_ALL).ifBlank { FILED_TRANSPOND_ALL },
                    check = (rule.check ?: CHECK_IS).ifBlank { CHECK_IS },
                    value = rule.value ?: "",
                    senderId = resolvedSenderId,
                    smsTemplate = rule.smsTemplate ?: "",
                    regexReplace = rule.regexReplace ?: "",
                    simSlot = (rule.simSlot ?: CHECK_SIM_SLOT_ALL).ifBlank { CHECK_SIM_SLOT_ALL },
                    status = rule.status,
                    time = rule.time ?: Date(),
                    senderList = finalSenderList,
                    senderLogic = (rule.senderLogic ?: SENDER_LOGIC_ALL).ifBlank { SENDER_LOGIC_ALL },
                    silentPeriodStart = rule.silentPeriodStart,
                    silentPeriodEnd = rule.silentPeriodEnd,
                    silentDayOfWeek = rule.silentDayOfWeek ?: "",
                    title = rule.title ?: "",
                )
                sanitizedRules.add(cleanRule)
            }
        }

        return PreparedRestore(
            settingsMap = settingsMap,
            senders = sanitizedSenders,
            rules = sanitizedRules,
        )
    }

    //还原设置、发送通道与转发规则（先全量校验 -> Room 事务原子替换 -> 成功后原子写入 SharedPreferences）
    fun restoreSettings(cloneInfo: CloneInfo): Boolean {
        return try {
            // 1. 预校验所有配置与外键关系，任何异常均在修改本地数据之前抛出
            val prepared = validateAndPrepareRestore(cloneInfo)

            // 2. 保留当前设备专属配置：设备名称、SIM卡主键/备注
            val extraDeviceMark = SettingUtils.extraDeviceMark
            val subidSim1 = SettingUtils.subidSim1
            val extraSim1 = SettingUtils.extraSim1
            val subidSim2 = SettingUtils.subidSim2
            val extraSim2 = SettingUtils.extraSim2

            // 3. 在 Room 事务内原子替换数据库内容，失败自动回滚，避免半清库损坏
            AppDatabase.getInstance(Core.app).runInTransaction {
                Core.logs.deleteAll()
                Core.msg.deleteAll()
                Core.rule.deleteAll()
                Core.sender.deleteAll()

                for (sender in prepared.senders) {
                    Core.sender.insert(sender)
                }
                for (rule in prepared.rules) {
                    Core.rule.insert(rule)
                }
            }

            // 4. 数据库事务提交成功后，单次原子提交 SharedPreferences，保留设备专属项并强制关闭 Root 保活
            SharedPreference.replaceAllPreferences(prepared.settingsMap) { editor ->
                editor.putString(SP_EXTRA_DEVICE_MARK, extraDeviceMark)
                editor.putInt(SP_SUBID_SIM1, subidSim1)
                editor.putString(SP_EXTRA_SIM1, extraSim1)
                editor.putInt(SP_SUBID_SIM2, subidSim2)
                editor.putString(SP_EXTRA_SIM2, extraSim2)
                //安全策略：导入备份后不自动启用 Root 后台保活，避免在新设备上未经确认触发 su
                editor.putBoolean(SP_ENABLE_ROOT_KEEP_ALIVE, false)
            }

            true
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e(TAG, "restoreSettings failed: ${e.message}")
            throw IllegalStateException(e.message ?: getString(R.string.import_failed), e)
        }
    }
}
