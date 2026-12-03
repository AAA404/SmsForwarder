package cn.ppps.forwarder.utils

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.workDataOf
import cn.ppps.forwarder.R
import cn.ppps.forwarder.core.Core
import cn.ppps.forwarder.database.entity.Logs
import cn.ppps.forwarder.database.entity.Msg
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.result.SendResponse
import cn.ppps.forwarder.workers.SendLogicWorker
import cn.ppps.forwarder.workers.SendWorker
import cn.ppps.forwarder.workers.UpdateLogsWorker
import com.google.gson.Gson
import com.xuexiang.xutil.resource.ResUtils
import com.xuexiang.xutil.security.CipherUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * WakeLock handle abstraction for JVM testability and safe Android PowerManager delegation.
 */
interface WakeLockHandle {
    val isHeld: Boolean
    fun acquire(timeoutMs: Long)
    fun release()
}

/**
 * Factory for creating PARTIAL_WAKE_LOCK handles.
 */
interface WakeLockProvider {
    fun createPartialWakeLock(tag: String): WakeLockHandle
}

/**
 * Thread-safe, idempotent wrapper around [BroadcastReceiver.PendingResult].
 */
interface PendingResultGuard {
    val isFinished: Boolean
    fun finishOnce(): Boolean
}

class BroadcastPendingResultGuard(
    private val pendingResult: BroadcastReceiver.PendingResult
) : PendingResultGuard {

    private val finished = AtomicBoolean(false)

    override val isFinished: Boolean
        get() = finished.get()

    override fun finishOnce(): Boolean {
        if (!finished.compareAndSet(false, true)) return false
        runCatching { pendingResult.finish() }
            .onFailure { Log.w(TAG, "PendingResult.finish() failed: ${it.message}") }
        return true
    }

    companion object {
        private const val TAG = "PendingResultGuard"

        fun from(receiver: BroadcastReceiver): PendingResultGuard? {
            val pendingResult = runCatching { receiver.goAsync() }.getOrNull() ?: return null
            return BroadcastPendingResultGuard(pendingResult)
        }
    }
}

class AndroidWakeLockProvider(context: Context) : WakeLockProvider {

    private val appContext: Context = context.applicationContext

    override fun createPartialWakeLock(tag: String): WakeLockHandle {
        val powerManager = runCatching {
            appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
        }.getOrNull()
        val wakeLock = runCatching {
            powerManager?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, tag)?.apply {
                // Manage ref-counting in WakeLockCoordinator so double-release can never throw.
                setReferenceCounted(false)
            }
        }.onFailure {
            Log.e(TAG, "Failed to create WakeLock($tag): ${it.message}")
        }.getOrNull()
        return AndroidWakeLockHandle(wakeLock)
    }

    private class AndroidWakeLockHandle(
        private val wakeLock: PowerManager.WakeLock?
    ) : WakeLockHandle {

        override val isHeld: Boolean
            get() = runCatching { wakeLock?.isHeld == true }.getOrDefault(false)

        override fun acquire(timeoutMs: Long) {
            runCatching {
                wakeLock?.acquire(timeoutMs)
            }.onFailure {
                Log.e(TAG, "WakeLock acquire($timeoutMs) failed: ${it.message}")
            }
        }

        override fun release() {
            runCatching {
                if (wakeLock?.isHeld == true) {
                    wakeLock.release()
                }
            }.onFailure {
                Log.e(TAG, "WakeLock release() failed: ${it.message}")
            }
        }
    }

    companion object {
        private const val TAG = "AndroidWakeLockProvider"
    }
}

/**
 * Token-based, reference-counted coordinator over a non-ref-counted PARTIAL_WAKE_LOCK.
 *
 * Guarantees:
 * - Every acquire uses a strictly bounded timeout in [minTimeoutMs, maxTimeoutMs].
 * - A shorter concurrent acquire never shrinks the OS WakeLock timeout below a longer active lease.
 * - Releasing the same token multiple times is an idempotent no-op.
 * - The underlying OS WakeLock is released exactly when the last active lease finishes.
 */
class WakeLockCoordinator(
    private val provider: WakeLockProvider,
    private val tag: String = SendDispatcher.WAKELOCK_TAG,
    private val minTimeoutMs: Long = SendDispatcher.MIN_WAKELOCK_TIMEOUT_MS,
    private val maxTimeoutMs: Long = SendDispatcher.MAX_WAKELOCK_TIMEOUT_MS,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private val lock = Any()
    private val wakeLock: WakeLockHandle by lazy { provider.createPartialWakeLock(tag) }
    private val activeDeadlines = LinkedHashMap<String, Long>()
    private val tokenSeq = AtomicLong(0L)

    val activeLeaseCount: Int
        get() = synchronized(lock) { activeDeadlines.size }

    val isHeld: Boolean
        get() = synchronized(lock) { activeDeadlines.isNotEmpty() && wakeLock.isHeld }

    fun hasToken(token: String): Boolean = synchronized(lock) { activeDeadlines.containsKey(token) }

    fun acquire(reason: String, timeoutMs: Long = SendDispatcher.DEFAULT_OUTER_DISPATCH_TIMEOUT_MS): String {
        val bounded = timeoutMs.coerceIn(minTimeoutMs, maxTimeoutMs)
        val token = "$reason#${tokenSeq.incrementAndGet()}"
        synchronized(lock) {
            val now = clockMs()
            val deadline = now + bounded
            activeDeadlines[token] = deadline
            val furthestDeadline = activeDeadlines.values.maxOrNull() ?: deadline
            val effectiveTimeout = (furthestDeadline - now).coerceIn(minTimeoutMs, maxTimeoutMs)
            wakeLock.acquire(effectiveTimeout)
        }
        return token
    }

    fun release(token: String): Boolean {
        synchronized(lock) {
            if (activeDeadlines.remove(token) == null) return false
            if (activeDeadlines.isEmpty()) {
                wakeLock.release()
            }
            return true
        }
    }
}

sealed class DispatchOutcome {
    data class Dispatched(val msgId: Long = 0L, val dispatchedCount: Int = 0) : DispatchOutcome()
    data class Skipped(val reason: String) : DispatchOutcome()
}

/**
 * Environment adapter decoupling core forwarding orchestration from Android / Room / WorkManager
 * singletons for deterministic pure-JVM unit testing.
 */
interface ForwardingEnvironment {
    fun silentPeriodStart(): Int
    fun silentPeriodEnd(): Int
    fun isCurrentTimeInPeriod(start: Int, end: Int): Boolean
    fun enableSilentPeriodLogs(): Boolean
    fun silentTimePeriodText(): String
    fun duplicateMessagesLimitSeconds(): Int
    fun checkAndRecordDuplicate(msgInfo: MsgInfo, limitMillis: Long): Boolean
    fun getEnabledRules(type: String, simSlot: String): List<Rule>
    fun matchesRule(rule: Rule, msgInfo: MsgInfo): Boolean
    suspend fun insertMsg(msg: Msg): Long
    suspend fun insertLog(log: Logs): Long
    fun updateLogStatus(logId: Long, status: Int, response: String)
    fun updateLogResponse(logId: Long, response: String)
    fun formatTimestamp(nowMillis: Long): String
    fun requestTimeoutSeconds(): Int
    fun requestRetryTimes(): Int
    fun requestDelayTimeSeconds(): Int
    fun sendViaSender(msgInfo: MsgInfo, rule: Rule, senderIndex: Int, logId: Long, msgId: Long)
    fun enqueueSendWorkerFallback(msgInfo: MsgInfo, delayMillis: Long, expedited: Boolean)
    fun enqueueSendLogicWorkerFallback(msgInfo: MsgInfo, rule: Rule, senderIndex: Int, msgId: Long, delayMillis: Long, expedited: Boolean)
    fun enqueueUpdateLogsWorkerFallback(sendResponse: SendResponse, delayMillis: Long, expedited: Boolean)
}

class DefaultForwardingEnvironment(context: Context) : ForwardingEnvironment {

    private val appContext: Context = context.applicationContext
    private val gson = Gson()
    private val dedupLock = Any()

    override fun silentPeriodStart(): Int = SettingUtils.silentPeriodStart

    override fun silentPeriodEnd(): Int = SettingUtils.silentPeriodEnd

    override fun isCurrentTimeInPeriod(start: Int, end: Int): Boolean =
        DataProvider.isCurrentTimeInPeriod(start, end)

    override fun enableSilentPeriodLogs(): Boolean = SettingUtils.enableSilentPeriodLogs

    override fun silentTimePeriodText(): String = ResUtils.getString(R.string.silent_time_period)

    override fun duplicateMessagesLimitSeconds(): Int = SettingUtils.duplicateMessagesLimits

    override fun checkAndRecordDuplicate(msgInfo: MsgInfo, limitMillis: Long): Boolean {
        synchronized(dedupLock) {
            val key = CipherUtils.md5(msgInfo.type + msgInfo.from + msgInfo.content)
            val timestamp = System.currentTimeMillis()
            var timestampPrev: Long by HistoryUtils(key, 0L)
            Log.d(
                TAG,
                "duplicateMessagesLimits=$limitMillis, timestamp=$timestamp, timestampPrev=$timestampPrev, type=${msgInfo.type}, from=${msgInfo.from}"
            )
            if (isDuplicateTimestamp(timestampPrev, timestamp, limitMillis)) {
                timestampPrev = timestamp
                HistoryUtils.pruneExpiredIfNeeded(timestamp, limitMillis)
                return true
            }
            timestampPrev = timestamp
            HistoryUtils.pruneExpiredIfNeeded(timestamp, limitMillis)
            return false
        }
    }

    override fun getEnabledRules(type: String, simSlot: String): List<Rule> =
        Core.rule.getRuleList(type, 1, simSlot)

    override fun matchesRule(rule: Rule, msgInfo: MsgInfo): Boolean = rule.checkMsg(msgInfo)

    override suspend fun insertMsg(msg: Msg): Long = Core.msg.insert(msg)

    override suspend fun insertLog(log: Logs): Long = Core.logs.insert(log)

    override fun updateLogStatus(logId: Long, status: Int, response: String) {
        Core.logs.updateStatus(logId, status, response)
    }

    override fun updateLogResponse(logId: Long, response: String) {
        Core.logs.updateResponse(logId, response)
    }

    override fun formatTimestamp(nowMillis: Long): String =
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(nowMillis))

    override fun requestTimeoutSeconds(): Int = SettingUtils.requestTimeout

    override fun requestRetryTimes(): Int = SettingUtils.requestRetryTimes

    override fun requestDelayTimeSeconds(): Int = SettingUtils.requestDelayTime

    override fun sendViaSender(msgInfo: MsgInfo, rule: Rule, senderIndex: Int, logId: Long, msgId: Long) {
        SendUtils.sendMsgSender(msgInfo, rule, senderIndex, logId, msgId)
    }

    override fun enqueueSendWorkerFallback(msgInfo: MsgInfo, delayMillis: Long, expedited: Boolean) {
        val safeMsgJson = buildSafeMsgInfoJson(gson, msgInfo, MAX_WORK_DATA_PAYLOAD_BYTES)
        val builder = OneTimeWorkRequestBuilder<SendWorker>()
            .setInputData(workDataOf(Worker.SEND_MSG_INFO to safeMsgJson))
        if (delayMillis > 0L) {
            builder.setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
        } else if (expedited) {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        WorkManager.getInstance(appContext).enqueue(builder.build())
    }

    override fun enqueueSendLogicWorkerFallback(
        msgInfo: MsgInfo,
        rule: Rule,
        senderIndex: Int,
        msgId: Long,
        delayMillis: Long,
        expedited: Boolean
    ) {
        val (safeMsgJson, safeRuleJson, effectiveSenderIndex) = buildSafeSendLogicPayload(
            gson = gson,
            msgInfo = msgInfo,
            rule = rule,
            senderIndex = senderIndex,
            maxCombinedBytes = MAX_WORK_DATA_PAYLOAD_BYTES
        )
        val builder = OneTimeWorkRequestBuilder<SendLogicWorker>()
            .setInputData(
                workDataOf(
                    Worker.SEND_MSG_INFO to safeMsgJson,
                    Worker.RULE to safeRuleJson,
                    Worker.SENDER_INDEX to effectiveSenderIndex,
                    Worker.MSG_ID to msgId
                )
            )
        if (delayMillis > 0L) {
            builder.setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
        } else if (expedited) {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        WorkManager.getInstance(appContext).enqueue(builder.build())
    }

    override fun enqueueUpdateLogsWorkerFallback(
        sendResponse: SendResponse,
        delayMillis: Long,
        expedited: Boolean
    ) {
        val safeRespJson = buildSafeSendResponseJson(gson, sendResponse, MAX_WORK_DATA_PAYLOAD_BYTES)
        val builder = OneTimeWorkRequestBuilder<UpdateLogsWorker>()
            .setInputData(workDataOf(Worker.UPDATE_LOGS to safeRespJson))
        if (delayMillis > 0L) {
            builder.setInitialDelay(delayMillis, TimeUnit.MILLISECONDS)
        } else if (expedited) {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        }
        WorkManager.getInstance(appContext).enqueue(builder.build())
    }

    companion object {
        private const val TAG = "DefaultForwardingEnv"
        // AndroidX WorkManager Data.MAX_DATA_BYTES = 10240; leave comfortable headroom for key names & serialization overhead.
        internal const val MAX_WORK_DATA_PAYLOAD_BYTES = 8_000
        private const val TRUNCATION_SUFFIX = "...[truncated]"

        internal fun isDuplicateTimestamp(timestampPrev: Long, nowMillis: Long, limitMillis: Long): Boolean {
            if (timestampPrev <= 0L || limitMillis <= 0L) return false
            val delta = nowMillis - timestampPrev
            return delta in 0L..limitMillis
        }

        internal fun buildSafeMsgInfoJson(
            gson: Gson,
            msgInfo: MsgInfo,
            maxBytes: Int = MAX_WORK_DATA_PAYLOAD_BYTES
        ): String {
            val raw = gson.toJson(msgInfo)
            if (raw.toByteArray(Charsets.UTF_8).size <= maxBytes) return raw

            val emptyContentJson = gson.toJson(msgInfo.copy(content = ""))
            val overheadBytes = emptyContentJson.toByteArray(Charsets.UTF_8).size + 64
            val availableForContent = (maxBytes - overheadBytes).coerceAtLeast(0)
            val truncatedContent = truncateUtf8String(msgInfo.content, availableForContent)
            return gson.toJson(msgInfo.copy(content = truncatedContent))
        }

        internal fun buildSafeSendLogicPayload(
            gson: Gson,
            msgInfo: MsgInfo,
            rule: Rule,
            senderIndex: Int,
            maxCombinedBytes: Int = MAX_WORK_DATA_PAYLOAD_BYTES
        ): Triple<String, String, Int> {
            var ruleJson = gson.toJson(rule)
            var effectiveIndex = senderIndex
            var ruleBytes = ruleJson.toByteArray(Charsets.UTF_8).size

            // If full senderList makes Rule JSON oversized, keep only the remaining suffix starting at senderIndex
            // (and if still oversized, keep only the target sender) so WorkManager Data never throws IllegalStateException.
            if (ruleBytes > maxCombinedBytes / 2 && senderIndex in rule.senderList.indices) {
                val tailSenders = rule.senderList.subList(senderIndex, rule.senderList.size)
                val trimmedRule = rule.copy(senderList = tailSenders)
                val trimmedJson = gson.toJson(trimmedRule)
                if (trimmedJson.toByteArray(Charsets.UTF_8).size < ruleBytes) {
                    ruleJson = trimmedJson
                    effectiveIndex = 0
                    ruleBytes = ruleJson.toByteArray(Charsets.UTF_8).size
                }
                if (ruleBytes > maxCombinedBytes - 1024) {
                    val singleRule = rule.copy(senderList = listOf(rule.senderList[senderIndex]))
                    ruleJson = gson.toJson(singleRule)
                    effectiveIndex = 0
                    ruleBytes = ruleJson.toByteArray(Charsets.UTF_8).size
                }
            }

            val remainingForMsg = (maxCombinedBytes - ruleBytes).coerceAtLeast(512)
            val msgJson = buildSafeMsgInfoJson(gson, msgInfo, remainingForMsg)
            return Triple(msgJson, ruleJson, effectiveIndex)
        }

        internal fun buildSafeSendResponseJson(
            gson: Gson,
            sendResponse: SendResponse,
            maxBytes: Int = MAX_WORK_DATA_PAYLOAD_BYTES
        ): String {
            val raw = gson.toJson(sendResponse)
            if (raw.toByteArray(Charsets.UTF_8).size <= maxBytes) return raw
            val available = (maxBytes - 256).coerceAtLeast(64)
            return gson.toJson(sendResponse.copy(response = truncateUtf8String(sendResponse.response, available)))
        }

        private fun truncateUtf8String(text: String, maxBytes: Int): String {
            if (maxBytes <= 0) return ""
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size <= maxBytes) return text
            val suffixBytes = TRUNCATION_SUFFIX.toByteArray(Charsets.UTF_8)
            if (maxBytes <= suffixBytes.size) return TRUNCATION_SUFFIX.take(maxBytes)
            val limit = maxBytes - suffixBytes.size
            // Step back across UTF-8 continuation bytes (10xxxxxx) to never split a multibyte char
            var cut = limit
            while (cut > 0 && (bytes[cut].toInt() and 0xC0) == 0x80) {
                cut--
            }
            return String(bytes, 0, cut, Charsets.UTF_8) + TRUNCATION_SUFFIX
        }
    }
}

/**
 * Core WakeLock-guarded forwarding dispatcher engine.
 *
 * Bypasses WorkManager / JobScheduler on the immediate forwarding hot path so screen-off OEM
 * job-proxy/deep-sleep throttling (e.g. ColorOS TimeController / OplusDeepSleep) cannot stall
 * SMS, Call, or App Notification forwarding, while retaining full WakeLock protection across
 * asynchronous HTTP sender callbacks and clean fallback to WorkManager for delayed work or
 * unexpected dispatch failures.
 */
class SendDispatcherEngine(
    private val env: ForwardingEnvironment,
    val wakeLockCoordinator: WakeLockCoordinator,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + ioDispatcher + CoroutineExceptionHandler { _, throwable ->
            Log.e(TAG, "Uncaught dispatcher coroutine error: ${throwable.message}")
        }
    ),
    private val outerDispatchTimeoutMs: Long = SendDispatcher.DEFAULT_OUTER_DISPATCH_TIMEOUT_MS,
    private val broadcastFinishGuardMs: Long = SendDispatcher.DEFAULT_BROADCAST_FINISH_GUARD_MS,
    private val logStatusCommitDelayMs: Long = SendDispatcher.DEFAULT_LOG_STATUS_COMMIT_DELAY_MS,
    private val minSendLeaseTimeoutMs: Long = SendDispatcher.DEFAULT_OUTER_DISPATCH_TIMEOUT_MS,
    private val maxSendLeaseTimeoutMs: Long = SendDispatcher.MAX_WAKELOCK_TIMEOUT_MS,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    private data class SendLeaseEntry(
        val token: String,
        val timeoutJob: Job
    )

    private val sendLeases = ConcurrentHashMap<Long, SendLeaseEntry>()
    private val logUpdateMutex = Mutex()

    val activeSendLeaseCount: Int
        get() = sendLeases.size

    fun computeSendLeaseTimeoutMs(): Long {
        val retries = env.requestRetryTimes().coerceAtLeast(0)
        val timeoutSec = env.requestTimeoutSeconds().coerceAtLeast(5)
        val delaySec = env.requestDelayTimeSeconds().coerceAtLeast(0)
        val estimatedMs = (retries + 1L) * (timeoutSec + delaySec) * 1000L + 15_000L
        return estimatedMs.coerceIn(minSendLeaseTimeoutMs, maxSendLeaseTimeoutMs)
    }

    /**
     * Dispatches an incoming [MsgInfo] immediately on [Dispatchers.IO] under a synchronously
     * acquired PARTIAL_WAKE_LOCK, or routes to delayed (non-expedited) WorkManager if
     * [delayMillis] > 0.
     */
    fun dispatchMessage(
        msgInfo: MsgInfo,
        delayMillis: Long = 0L,
        pendingResult: PendingResultGuard? = null
    ): Job? {
        if (delayMillis > 0L) {
            try {
                runCatching {
                    env.enqueueSendWorkerFallback(msgInfo, delayMillis = delayMillis, expedited = false)
                }.onFailure { err ->
                    Log.e(TAG, "Delayed SendWorker enqueue failed: ${err.message}")
                }
            } finally {
                pendingResult?.finishOnce()
            }
            return null
        }

        val reason = "dispatch:${msgInfo.type}"
        val token = wakeLockCoordinator.acquire(reason, outerDispatchTimeoutMs)
        val guardJob = startPendingResultGuard(reason, pendingResult)
        return try {
            scope.launch {
                try {
                    executeMessageWithFallback(msgInfo, acquirePerSendLease = true)
                } finally {
                    guardJob?.cancel()
                    pendingResult?.finishOnce()
                    wakeLockCoordinator.release(token)
                }
            }
        } catch (t: Throwable) {
            guardJob?.cancel()
            pendingResult?.finishOnce()
            wakeLockCoordinator.release(token)
            Log.e(TAG, "Direct dispatch launch failed ($reason), falling back to WorkManager: ${t.message}")
            runCatching {
                env.enqueueSendWorkerFallback(msgInfo, delayMillis = 0L, expedited = true)
            }.onFailure { fallbackErr ->
                Log.e(TAG, "Expedited SendWorker fallback failed: ${fallbackErr.message}")
            }
            null
        }
    }

    /**
     * Runs [processMessage] inside an already WakeLock-guarded background coroutine and falls back
     * to expedited [SendWorker] if an unexpected error occurs before the message is persisted.
     */
    suspend fun executeMessageWithFallback(
        msgInfo: MsgInfo,
        acquirePerSendLease: Boolean = true
    ): DispatchOutcome {
        var msgPersisted = false
        return try {
            processMessage(
                msgInfo = msgInfo,
                acquirePerSendLease = acquirePerSendLease,
                onMsgPersisted = { msgPersisted = true }
            )
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            Log.e(TAG, "Direct processMessage failed (msgPersisted=$msgPersisted): ${t.message}")
            if (!msgPersisted) {
                runCatching {
                    env.enqueueSendWorkerFallback(msgInfo, delayMillis = 0L, expedited = true)
                }.onFailure { fallbackErr ->
                    Log.e(TAG, "Expedited SendWorker fallback failed: ${fallbackErr.message}")
                }
            }
            DispatchOutcome.Skipped("error:${t.message}")
        }
    }

    /**
     * Core rule matching, silent-period check, deduplication, DB persistence, and first-sender
     * execution shared identically between direct dispatch and [SendWorker].
     */
    suspend fun processMessage(
        msgInfo: MsgInfo,
        acquirePerSendLease: Boolean = true,
        onMsgPersisted: (() -> Unit)? = null
    ): DispatchOutcome {
        //【注意】卡槽id：-1=获取失败、0=卡槽1、1=卡槽2，但是 Rule 表里存的是 SIM1/SIM2
        val simSlot = "SIM" + (msgInfo.simSlot + 1)

        // 免打扰(禁用转发)时间段
        var isSilentPeriod = false
        val silentStart = env.silentPeriodStart()
        val silentEnd = env.silentPeriodEnd()
        Log.d(TAG, "silentPeriodStart = $silentStart, silentPeriodEnd = $silentEnd")
        if (silentStart != silentEnd) {
            isSilentPeriod = env.isCurrentTimeInPeriod(silentStart, silentEnd)
            val enableSilentLogs = env.enableSilentPeriodLogs()
            Log.d(TAG, "isSilentPeriod = $isSilentPeriod, enableSilentPeriodLogs = $enableSilentLogs")
            if (isSilentPeriod && !enableSilentLogs) {
                Log.e(TAG, "免打扰(禁用转发)时间段")
                return DispatchOutcome.Skipped("silent_period")
            }
        }

        // 过滤重复消息机制
        val duplicateMessagesLimits = env.duplicateMessagesLimitSeconds() * 1000L
        if (duplicateMessagesLimits > 0L) {
            if (env.checkAndRecordDuplicate(msgInfo, duplicateMessagesLimits)) {
                Log.e(TAG, "过滤重复消息机制")
                return DispatchOutcome.Skipped("duplicate_message")
            }
        }

        val ruleList: List<Rule> = env.getEnabledRules(msgInfo.type, simSlot)
        if (ruleList.isEmpty()) {
            return DispatchOutcome.Skipped("no_rules")
        }

        val ruleListMatched: MutableList<Rule> = mutableListOf()
        for (rule in ruleList) {
            Log.d(TAG, rule.toString())
            if (env.matchesRule(rule, msgInfo)) {
                ruleListMatched.add(rule)
            }
        }
        if (ruleListMatched.isEmpty()) {
            return DispatchOutcome.Skipped("no_matching_rules")
        }

        val msg = Msg(
            0,
            msgInfo.type,
            msgInfo.from,
            msgInfo.content,
            msgInfo.simSlot,
            msgInfo.simInfo,
            msgInfo.subId,
            msgInfo.callType
        )
        val msgId = env.insertMsg(msg)
        onMsgPersisted?.invoke()

        var dispatchedCount = 0
        for (rule in ruleListMatched) {
            if (rule.senderList.isEmpty()) {
                Log.w(TAG, "Rule id=${rule.id} has empty senderList, skipping")
                continue
            }
            val sender = rule.senderList[0]
            if (isSilentPeriod) {
                val log = Logs(0, msgInfo.type, msgId, rule.id, sender.id, 0, env.silentTimePeriodText())
                env.insertLog(log)
                continue
            }
            val log = Logs(0, msgInfo.type, msgId, rule.id, sender.id)
            val logId = env.insertLog(log)
            if (acquirePerSendLease && logId > 0L) {
                acquireSendLease(logId, computeSendLeaseTimeoutMs())
            }
            try {
                env.sendViaSender(msgInfo, rule, 0, logId, msgId)
                dispatchedCount++
            } catch (t: Throwable) {
                if (acquirePerSendLease && logId > 0L) {
                    releaseSendLease(logId)
                }
                throw t
            }
        }

        return DispatchOutcome.Dispatched(msgId = msgId, dispatchedCount = dispatchedCount)
    }

    /**
     * Dispatches the next sender in a multi-sender rule chain directly under WakeLock, or routes
     * to delayed WorkManager if [delayMillis] > 0.
     */
    fun dispatchSenderStep(
        msgInfo: MsgInfo,
        rule: Rule,
        senderIndex: Int,
        msgId: Long,
        delayMillis: Long = 0L
    ): Job? {
        if (delayMillis > 0L) {
            runCatching {
                env.enqueueSendLogicWorkerFallback(
                    msgInfo = msgInfo,
                    rule = rule,
                    senderIndex = senderIndex,
                    msgId = msgId,
                    delayMillis = delayMillis,
                    expedited = false
                )
            }.onFailure { err ->
                Log.e(TAG, "Delayed SendLogicWorker enqueue failed: ${err.message}")
            }
            return null
        }

        val reason = "sender-step:${rule.id}:$senderIndex"
        val token = wakeLockCoordinator.acquire(reason, outerDispatchTimeoutMs)
        return try {
            scope.launch {
                var sendInvoked = false
                try {
                    processSenderStep(
                        msgInfo = msgInfo,
                        rule = rule,
                        senderIndex = senderIndex,
                        msgId = msgId,
                        acquirePerSendLease = true,
                        onBeforeSend = { sendInvoked = true }
                    )
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    Log.e(TAG, "Direct sender step failed ($reason, sendInvoked=$sendInvoked): ${t.message}")
                    if (!sendInvoked) {
                        runCatching {
                            env.enqueueSendLogicWorkerFallback(
                                msgInfo = msgInfo,
                                rule = rule,
                                senderIndex = senderIndex,
                                msgId = msgId,
                                delayMillis = 0L,
                                expedited = true
                            )
                        }.onFailure { fallbackErr ->
                            Log.e(TAG, "Expedited SendLogicWorker fallback failed: ${fallbackErr.message}")
                        }
                    }
                } finally {
                    wakeLockCoordinator.release(token)
                }
            }
        } catch (t: Throwable) {
            wakeLockCoordinator.release(token)
            Log.e(TAG, "Direct sender step launch failed ($reason), falling back to WorkManager: ${t.message}")
            runCatching {
                env.enqueueSendLogicWorkerFallback(
                    msgInfo = msgInfo,
                    rule = rule,
                    senderIndex = senderIndex,
                    msgId = msgId,
                    delayMillis = 0L,
                    expedited = true
                )
            }.onFailure { fallbackErr ->
                Log.e(TAG, "Expedited SendLogicWorker fallback failed: ${fallbackErr.message}")
            }
            null
        }
    }

    /**
     * Core multi-sender chain step logic shared identically between direct dispatch and
     * [SendLogicWorker].
     */
    suspend fun processSenderStep(
        msgInfo: MsgInfo,
        rule: Rule,
        senderIndex: Int,
        msgId: Long,
        acquirePerSendLease: Boolean = true,
        onBeforeSend: (() -> Unit)? = null
    ): DispatchOutcome {
        if (senderIndex < 0 || senderIndex >= rule.senderList.size) {
            return DispatchOutcome.Skipped("invalid_sender_index")
        }
        val sender = rule.senderList[senderIndex]
        var logId = 0L
        if (msgId > 0 && rule.id > 0) {
            val log = Logs(0, rule.type, msgId, rule.id, sender.id)
            logId = env.insertLog(log)
        } else if (msgId == -1L) {
            //自动任务的不需要吐司或者更新日志，特殊处理 logId = -1，msgId = -1
            logId = -1L
        }

        if (acquirePerSendLease && logId > 0L) {
            acquireSendLease(logId, computeSendLeaseTimeoutMs())
        }
        onBeforeSend?.invoke()
        try {
            env.sendViaSender(msgInfo, rule, senderIndex, logId, msgId)
        } catch (t: Throwable) {
            if (acquirePerSendLease && logId > 0L) {
                releaseSendLease(logId)
            }
            throw t
        }
        return DispatchOutcome.Dispatched(msgId = msgId, dispatchedCount = 1)
    }

    /**
     * Dispatches a manual retry on [Dispatchers.IO] under both an outer WakeLock and a per-logId
     * async send lease.
     */
    fun dispatchRetry(
        msgInfo: MsgInfo,
        rule: Rule,
        senderIndex: Int,
        logId: Long,
        msgId: Long
    ): Job? {
        val reason = "retry:$logId"
        val token = wakeLockCoordinator.acquire(reason, outerDispatchTimeoutMs)
        return try {
            scope.launch {
                try {
                    processRetryDirect(msgInfo, rule, senderIndex, logId, msgId)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    Log.e(TAG, "Direct retry failed ($reason): ${t.message}")
                } finally {
                    wakeLockCoordinator.release(token)
                }
            }
        } catch (t: Throwable) {
            wakeLockCoordinator.release(token)
            Log.e(TAG, "Direct retry launch failed ($reason): ${t.message}")
            null
        }
    }

    fun processRetryDirect(
        msgInfo: MsgInfo,
        rule: Rule,
        senderIndex: Int,
        logId: Long,
        msgId: Long
    ) {
        if (logId > 0L) {
            acquireSendLease(logId, computeSendLeaseTimeoutMs())
        }
        try {
            env.sendViaSender(msgInfo, rule, senderIndex, logId, msgId)
        } catch (t: Throwable) {
            if (logId > 0L) {
                releaseSendLease(logId)
            }
            throw t
        }
    }

    /**
     * Updates a forwarding log record directly on [Dispatchers.IO] without going through
     * WorkManager, and releases the per-logId async send WakeLock lease once a terminal status
     * (`status >= 0`) has been processed.
     */
    fun dispatchLogUpdate(sendResponse: SendResponse, delayMillis: Long = 0L): Job? {
        if (sendResponse.logId <= 0L) {
            Log.e(TAG, "dispatchLogUpdate ignored invalid logId=${sendResponse.logId}")
            return null
        }

        val reason = "log-update:${sendResponse.logId}"
        val leaseTimeoutMs = (delayMillis.coerceAtLeast(0L) + logStatusCommitDelayMs + 15_000L)
            .coerceAtMost(maxSendLeaseTimeoutMs)
        val token = wakeLockCoordinator.acquire(reason, leaseTimeoutMs)
        return try {
            scope.launch {
                try {
                    if (delayMillis > 0L) {
                        delay(delayMillis)
                    }
                    applyLogUpdate(sendResponse)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    Log.e(TAG, "Direct log update failed ($reason), falling back to WorkManager: ${t.message}")
                    runCatching {
                        env.enqueueUpdateLogsWorkerFallback(
                            sendResponse = sendResponse,
                            delayMillis = 0L,
                            expedited = true
                        )
                    }.onFailure { fallbackErr ->
                        Log.e(TAG, "Expedited UpdateLogsWorker fallback failed: ${fallbackErr.message}")
                    }
                } finally {
                    if (sendResponse.status >= 0) {
                        releaseSendLease(sendResponse.logId)
                    }
                    wakeLockCoordinator.release(token)
                }
            }
        } catch (t: Throwable) {
            if (sendResponse.status >= 0) {
                releaseSendLease(sendResponse.logId)
            }
            wakeLockCoordinator.release(token)
            Log.e(TAG, "Direct log update launch failed ($reason), falling back to WorkManager: ${t.message}")
            runCatching {
                env.enqueueUpdateLogsWorkerFallback(
                    sendResponse = sendResponse,
                    delayMillis = delayMillis.coerceAtLeast(0L),
                    expedited = delayMillis <= 0L
                )
            }.onFailure { fallbackErr ->
                Log.e(TAG, "UpdateLogsWorker fallback failed: ${fallbackErr.message}")
            }
            null
        }
    }

    /**
     * Core log persistence logic shared identically between direct log dispatch and
     * [UpdateLogsWorker]. Non-blocking delay happens outside [logUpdateMutex] so intermediate
     * `status == -1` logs commit ahead of terminal `status >= 0` updates.
     */
    suspend fun applyLogUpdate(sendResponse: SendResponse): Boolean {
        if (sendResponse.logId == 0L) {
            Log.e(TAG, "applyLogUpdate error: logId is 0")
            return false
        }
        if (sendResponse.status >= 0) {
            val response = sendResponse.response + "\nAt " + env.formatTimestamp(clockMs())
            if (logStatusCommitDelayMs > 0L) {
                delay(logStatusCommitDelayMs) // 让 status=-1 的日志先更新
            }
            logUpdateMutex.withLock {
                env.updateLogStatus(sendResponse.logId, sendResponse.status, response)
            }
        } else {
            logUpdateMutex.withLock {
                env.updateLogResponse(sendResponse.logId, sendResponse.response)
            }
        }
        return true
    }

    /**
     * Runs a BroadcastReceiver background task (e.g. CallReceiver call-log lookup + dispatch)
     * off the main thread under a synchronously acquired PARTIAL_WAKE_LOCK and a bounded
     * [PendingResultGuard] ANR watchdog.
     */
    fun dispatchReceiverTask(
        reason: String,
        pendingResult: PendingResultGuard? = null,
        timeoutMs: Long = outerDispatchTimeoutMs,
        block: suspend () -> Unit
    ): Job? {
        val token = wakeLockCoordinator.acquire(reason, timeoutMs)
        val guardJob = startPendingResultGuard(reason, pendingResult)
        return try {
            scope.launch {
                try {
                    block()
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    Log.e(TAG, "Receiver task failed ($reason): ${t.message}")
                } finally {
                    guardJob?.cancel()
                    pendingResult?.finishOnce()
                    wakeLockCoordinator.release(token)
                }
            }
        } catch (t: Throwable) {
            guardJob?.cancel()
            pendingResult?.finishOnce()
            wakeLockCoordinator.release(token)
            Log.e(TAG, "Receiver task launch failed ($reason): ${t.message}")
            null
        }
    }

    /**
     * Runs a short WakeLock-guarded background I/O task (e.g. manual retry DB lookup + send).
     */
    fun dispatchIoTask(
        reason: String,
        timeoutMs: Long = outerDispatchTimeoutMs,
        block: suspend () -> Unit
    ): Job? = dispatchReceiverTask(
        reason = reason,
        pendingResult = null,
        timeoutMs = timeoutMs,
        block = block
    )

    private fun startPendingResultGuard(reason: String, pendingResult: PendingResultGuard?): Job? {
        if (pendingResult == null || broadcastFinishGuardMs <= 0L) return null
        return runCatching {
            scope.launch {
                delay(broadcastFinishGuardMs)
                if (pendingResult.finishOnce()) {
                    Log.w(TAG, "PendingResult finished by ${broadcastFinishGuardMs}ms ANR guard ($reason); WakeLock stays active")
                }
            }
        }.onFailure {
            Log.w(TAG, "Failed to start PendingResult guard ($reason): ${it.message}")
        }.getOrNull()
    }

    private fun acquireSendLease(logId: Long, timeoutMs: Long) {
        val token = wakeLockCoordinator.acquire("send:$logId", timeoutMs)
        lateinit var entry: SendLeaseEntry
        val timeoutJob = runCatching {
            scope.launch(start = CoroutineStart.LAZY) {
                delay(timeoutMs)
                if (sendLeases.remove(logId, entry)) {
                    Log.w(TAG, "Send WakeLock lease auto-released after ${timeoutMs}ms safety timeout (logId=$logId)")
                    wakeLockCoordinator.release(entry.token)
                }
            }
        }.getOrElse { err ->
            Log.w(TAG, "Failed to launch send lease safety timer (logId=$logId): ${err.message}")
            wakeLockCoordinator.release(token)
            return
        }
        entry = SendLeaseEntry(token = token, timeoutJob = timeoutJob)
        val previous = sendLeases.put(logId, entry)
        if (previous != null) {
            previous.timeoutJob.cancel()
            wakeLockCoordinator.release(previous.token)
        }
        if (sendLeases[logId] === entry) {
            timeoutJob.start()
        } else {
            timeoutJob.cancel()
        }
    }

    fun releaseSendLease(logId: Long): Boolean {
        val entry = sendLeases.remove(logId) ?: return false
        entry.timeoutJob.cancel()
        return wakeLockCoordinator.release(entry.token)
    }

    companion object {
        private const val TAG = "SendDispatcherEngine"
    }
}

/**
 * Production facade for Layer 2 direct WakeLock-guarded forwarding dispatch.
 */
object SendDispatcher {

    const val WAKELOCK_TAG = "SmsForwarder:DirectSend"
    const val MIN_WAKELOCK_TIMEOUT_MS = 1_000L
    const val MAX_WAKELOCK_TIMEOUT_MS = 120_000L
    const val DEFAULT_OUTER_DISPATCH_TIMEOUT_MS = 60_000L
    const val DEFAULT_BROADCAST_FINISH_GUARD_MS = 5_000L
    const val DEFAULT_LOG_STATUS_COMMIT_DELAY_MS = 100L
    const val EXPEDITED_NOTIFY_ID = FRONT_NOTIFY_ID + 1

    @Volatile
    private var engine: SendDispatcherEngine? = null

    private fun getEngine(context: Context): SendDispatcherEngine {
        return engine ?: synchronized(this) {
            engine ?: SendDispatcherEngine(
                env = DefaultForwardingEnvironment(context.applicationContext),
                wakeLockCoordinator = WakeLockCoordinator(
                    provider = AndroidWakeLockProvider(context.applicationContext),
                    tag = WAKELOCK_TAG,
                    minTimeoutMs = MIN_WAKELOCK_TIMEOUT_MS,
                    maxTimeoutMs = MAX_WAKELOCK_TIMEOUT_MS
                ),
                ioDispatcher = Dispatchers.IO
            ).also { engine = it }
        }
    }

    fun dispatchMessage(
        context: Context,
        msgInfo: MsgInfo,
        delayMillis: Long = 0L,
        pendingResult: PendingResultGuard? = null
    ): Job? = getEngine(context).dispatchMessage(msgInfo, delayMillis, pendingResult)

    suspend fun executeMessageWithFallback(
        context: Context,
        msgInfo: MsgInfo
    ): DispatchOutcome = getEngine(context).executeMessageWithFallback(msgInfo, acquirePerSendLease = true)

    suspend fun processMessageDirect(
        context: Context,
        msgInfo: MsgInfo
    ): DispatchOutcome = getEngine(context).processMessage(msgInfo, acquirePerSendLease = true)

    fun dispatchSenderStep(
        context: Context,
        msgInfo: MsgInfo,
        rule: Rule,
        senderIndex: Int,
        msgId: Long,
        delayMillis: Long = 0L
    ): Job? = getEngine(context).dispatchSenderStep(msgInfo, rule, senderIndex, msgId, delayMillis)

    suspend fun processSenderStepDirect(
        context: Context,
        msgInfo: MsgInfo,
        rule: Rule,
        senderIndex: Int,
        msgId: Long
    ): DispatchOutcome = getEngine(context).processSenderStep(
        msgInfo = msgInfo,
        rule = rule,
        senderIndex = senderIndex,
        msgId = msgId,
        acquirePerSendLease = true
    )

    fun dispatchRetry(
        context: Context,
        msgInfo: MsgInfo,
        rule: Rule,
        senderIndex: Int,
        logId: Long,
        msgId: Long
    ): Job? = getEngine(context).dispatchRetry(msgInfo, rule, senderIndex, logId, msgId)

    fun processRetryDirect(
        context: Context,
        msgInfo: MsgInfo,
        rule: Rule,
        senderIndex: Int,
        logId: Long,
        msgId: Long
    ) = getEngine(context).processRetryDirect(msgInfo, rule, senderIndex, logId, msgId)

    fun dispatchLogUpdate(
        context: Context,
        sendResponse: SendResponse,
        delayMillis: Long = 0L
    ): Job? = getEngine(context).dispatchLogUpdate(sendResponse, delayMillis)

    suspend fun applyLogUpdateDirect(
        context: Context,
        sendResponse: SendResponse
    ): Boolean {
        val currentEngine = getEngine(context)
        return try {
            currentEngine.applyLogUpdate(sendResponse)
        } finally {
            if (sendResponse.status >= 0 && sendResponse.logId > 0L) {
                currentEngine.releaseSendLease(sendResponse.logId)
            }
        }
    }

    fun dispatchReceiverTask(
        context: Context,
        reason: String,
        pendingResult: PendingResultGuard? = null,
        block: suspend () -> Unit
    ): Job? = getEngine(context).dispatchReceiverTask(
        reason = reason,
        pendingResult = pendingResult,
        block = block
    )

    fun dispatchIoTask(
        context: Context,
        reason: String,
        block: suspend () -> Unit
    ): Job? = getEngine(context).dispatchIoTask(reason = reason, block = block)

    /**
     * Builds a [ForegroundInfo] with a distinct notification ID ([EXPEDITED_NOTIFY_ID]) for
     * expedited fallback workers on Android < 12 so WorkManager stopping its foreground service
     * never dismisses [cn.ppps.forwarder.service.ForegroundService]'s ongoing notification.
     */
    fun createExpeditedForegroundInfo(context: Context): ForegroundInfo {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = appContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (manager != null && manager.getNotificationChannel(FRONT_CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    FRONT_CHANNEL_ID,
                    FRONT_CHANNEL_NAME,
                    NotificationManager.IMPORTANCE_LOW
                )
                channel.description = appContext.getString(R.string.notification_content)
                manager.createNotificationChannel(channel)
            }
        }

        val contentText = runCatching { SettingUtils.notifyContent }
            .getOrDefault("")
            .ifBlank { appContext.getString(R.string.notification_content) }

        val notification = NotificationCompat.Builder(appContext, FRONT_CHANNEL_ID)
            .setContentTitle(appContext.getString(R.string.app_name))
            .setContentText(contentText)
            .setSmallIcon(R.drawable.ic_forwarder)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        return ForegroundInfo(EXPEDITED_NOTIFY_ID, notification)
    }
}
