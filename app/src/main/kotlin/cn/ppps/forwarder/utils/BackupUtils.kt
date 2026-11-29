package cn.ppps.forwarder.utils

import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.entity.CloneInfo
import com.xuexiang.xutil.resource.ResUtils.getString

/**
 * 离线配置备份与恢复工具类（仅导出/导入核心设置、发送通道和转发规则）
 */
object BackupUtils {

    private const val TAG = "BackupUtils"

    // 本地版本 -> 允许的备份版本范围
    private val VERSION_COMPAT_MAP: Map<Int, IntRange> = mapOf(
        55 to (54..55),
        56 to (54..56),
    )

    //判断备份版本是否兼容
    fun compareVersion(cloneInfo: CloneInfo) {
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

    //还原设置、发送通道与转发规则
    fun restoreSettings(cloneInfo: CloneInfo): Boolean {
        return try {
            //保留当前设备专属配置：设备名称、SIM卡主键/备注
            val extraDeviceMark = SettingUtils.extraDeviceMark
            val subidSim1 = SettingUtils.subidSim1
            val extraSim1 = SettingUtils.extraSim1
            val subidSim2 = SettingUtils.subidSim2
            val extraSim2 = SettingUtils.extraSim2

            //应用配置
            SharedPreference.clearPreference()
            if (cloneInfo.settings.isNotEmpty()) {
                SharedPreference.importPreference(cloneInfo.settings)
            }

            //恢复当前设备专属配置
            SettingUtils.extraDeviceMark = extraDeviceMark
            SettingUtils.subidSim1 = subidSim1
            SettingUtils.extraSim1 = extraSim1
            SettingUtils.subidSim2 = subidSim2
            SettingUtils.extraSim2 = extraSim2

            //安全策略：导入备份后不自动启用 Root 后台保活，避免在新设备上未经确认触发 su
            SharedPreference.preference.edit().putBoolean(SP_ENABLE_ROOT_KEEP_ALIVE, false).apply()

            //删除旧消息与转发日志
            Core.logs.deleteAll()
            Core.msg.deleteAll()

            //恢复发送通道
            Core.sender.deleteAll()
            if (!cloneInfo.senderList.isNullOrEmpty()) {
                for (sender in cloneInfo.senderList!!) {
                    Core.sender.insert(sender)
                }
            }

            //恢复转发规则
            Core.rule.deleteAll()
            if (!cloneInfo.ruleList.isNullOrEmpty()) {
                for (rule in cloneInfo.ruleList!!) {
                    if (rule.title.isNullOrEmpty()) rule.title = "" //兼容旧版本
                    Core.rule.insert(rule)
                }
            }

            true
        } catch (e: Exception) {
            e.printStackTrace()
            Log.e(TAG, "restoreSettings failed: ${e.message}")
            throw IllegalStateException(e.message ?: getString(R.string.import_failed), e)
        }
    }
}
