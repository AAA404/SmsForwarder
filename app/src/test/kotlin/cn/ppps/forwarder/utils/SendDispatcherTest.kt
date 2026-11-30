package cn.ppps.forwarder.utils

import cn.ppps.forwarder.database.entity.Logs
import cn.ppps.forwarder.database.entity.Msg
import cn.ppps.forwarder.database.entity.Rule
import cn.ppps.forwarder.database.entity.Sender
import cn.ppps.forwarder.entity.MsgInfo
import cn.ppps.forwarder.entity.result.SendResponse
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.Date
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.CoroutineContext

class SendDispatcherTest {

    private val executorsToClose = mutableListOf<java.util.concurrent.ExecutorService>()
    private val scopesToCancel = mutableListOf<CoroutineScope>()

    @After
    fun tearDown() {
        scopesToCancel.forEach { it.cancel() }
        scopesToCancel.clear()
        executorsToClose.forEach { it.shutdownNow() }
        executorsToClose.clear()
    }

    private fun newTestDispatcher(threads: Int = 4): CoroutineDispatcher {
        val pool = Executors.newFixedThreadPool(threads)
        executorsToClose.add(pool)
        return pool.asCoroutineDispatcher()
    }

    private fun newEngine(
        env: FakeForwardingEnvironment,
        wakeLockHandle: FakeWakeLockHandle = FakeWakeLockHandle(),
        dispatcher: CoroutineDispatcher = newTestDispatcher(),
        outerDispatchTimeoutMs: Long = 5_000L,
        broadcastFinishGuardMs: Long = 2_000L,
        logStatusCommitDelayMs: Long = 10L,
        minSendLeaseTimeoutMs: Long = 2_000L,
        maxSendLeaseTimeoutMs: Long = 5_000L,
        minWakeLockTimeoutMs: Long = 50L,
        maxWakeLockTimeoutMs: Long = 10_000L,
        clockMs: () -> Long = System::currentTimeMillis
    ): Pair<SendDispatcherEngine, FakeWakeLockHandle> {
        val provider = FakeWakeLockProvider(wakeLockHandle)
        val coordinator = WakeLockCoordinator(
            provider = provider,
            tag = "Test:DirectSend",
            minTimeoutMs = minWakeLockTimeoutMs,
            maxTimeoutMs = maxWakeLockTimeoutMs,
            clockMs = clockMs
        )
        val scope = CoroutineScope(
            SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, _ -> }
        )
        scopesToCancel.add(scope)
        val engine = SendDispatcherEngine(
            env = env,
            wakeLockCoordinator = coordinator,
            ioDispatcher = dispatcher,
            scope = scope,
            outerDispatchTimeoutMs = outerDispatchTimeoutMs,
            broadcastFinishGuardMs = broadcastFinishGuardMs,
            logStatusCommitDelayMs = logStatusCommitDelayMs,
            minSendLeaseTimeoutMs = minSendLeaseTimeoutMs,
            maxSendLeaseTimeoutMs = maxSendLeaseTimeoutMs,
            clockMs = clockMs
        )
        return engine to wakeLockHandle
    }

    private fun sampleMsg(
        type: String = "sms",
        from: String = "10086",
        content: String = "Code 123456",
        simSlot: Int = 0
    ): MsgInfo = MsgInfo(
        type = type,
        from = from,
        content = content,
        date = Date(),
        simInfo = if (simSlot == 0) "SIM1" else "SIM2",
        simSlot = simSlot,
        subId = 1,
        callType = 0
    )

    private fun sampleSender(id: Long = 10L, name: String = "Webhook"): Sender = Sender(
        id = id,
        type = TYPE_WEBHOOK,
        name = name,
        jsonSetting = "{}",
        status = 1
    )

    private fun sampleRule(
        id: Long = 100L,
        type: String = "sms",
        senders: List<Sender> = listOf(sampleSender()),
        senderLogic: String = SENDER_LOGIC_ALL
    ): Rule = Rule(
        id = id,
        type = type,
        filed = FILED_TRANSPOND_ALL,
        check = CHECK_IS,
        value = "",
        senderId = senders.firstOrNull()?.id ?: 0L,
        simSlot = CHECK_SIM_SLOT_ALL,
        status = 1,
        senderList = senders,
        senderLogic = senderLogic
    )

    @Test
    fun wakeLockCoordinator_refCounting_boundedTimeouts_and_idempotentRelease() {
        var now = 1_000L
        val handle = FakeWakeLockHandle()
        val coordinator = WakeLockCoordinator(
            provider = FakeWakeLockProvider(handle),
            minTimeoutMs = 1_000L,
            maxTimeoutMs = 60_000L,
            clockMs = { now }
        )

        // Clamps above maxTimeoutMs
        val t1 = coordinator.acquire("long", timeoutMs = 500_000L)
        assertTrue(handle.isHeld)
        assertEquals(1, coordinator.activeLeaseCount)
        assertEquals(60_000L, handle.lastTimeoutMs)

        // Shorter concurrent lease must not shrink OS timeout below t1's remaining deadline
        now += 5_000L
        val t2 = coordinator.acquire("short", timeoutMs = 2_000L)
        assertEquals(2, coordinator.activeLeaseCount)
        assertEquals(55_000L, handle.lastTimeoutMs)

        // Releasing t1 keeps WakeLock held because t2 is still active
        assertTrue(coordinator.release(t1))
        assertTrue(handle.isHeld)
        assertEquals(1, coordinator.activeLeaseCount)
        assertEquals(0, handle.releaseCalls.get())

        // Releasing t1 again is an idempotent no-op
        assertFalse(coordinator.release(t1))
        assertTrue(handle.isHeld)
        assertEquals(0, handle.releaseCalls.get())

        // Releasing t2 releases the OS WakeLock once
        assertTrue(coordinator.release(t2))
        assertFalse(handle.isHeld)
        assertEquals(0, coordinator.activeLeaseCount)
        assertEquals(1, handle.releaseCalls.get())
        assertEquals(0, handle.underflowErrors.get())

        // Clamps below minTimeoutMs
        val t3 = coordinator.acquire("tiny", timeoutMs = 10L)
        assertEquals(1_000L, handle.lastTimeoutMs)
        assertTrue(coordinator.release(t3))
        assertFalse(handle.isHeld)
        assertEquals(0, handle.underflowErrors.get())
    }

    @Test
    fun dispatchMessage_acquiresWakeLockSynchronously_andHoldsAcrossAsyncSenderCallback() = runBlocking {
        val env = FakeForwardingEnvironment()
        val rule = sampleRule()
        env.rules.add(rule)

        val allowWorkerToProceed = CountDownLatch(1)
        val sendInvoked = CountDownLatch(1)
        val capturedLogId = AtomicLong(0L)
        env.onGetEnabledRules = { _, _ ->
            allowWorkerToProceed.await(3, TimeUnit.SECONDS)
        }
        env.onSendViaSender = { _, _, _, logId, _ ->
            capturedLogId.set(logId)
            sendInvoked.countDown()
            // Return immediately like async XHttp without calling updateLogs yet
        }

        val (engine, wakeLock) = newEngine(env, logStatusCommitDelayMs = 20L)
        val pendingResult = FakePendingResultGuard()

        val job = engine.dispatchMessage(sampleMsg(), pendingResult = pendingResult)
        assertNotNull(job)

        // Synchronously acquired BEFORE background coroutine even begins rule matching
        assertTrue("WakeLock must be held synchronously upon dispatchMessage return", wakeLock.isHeld)
        assertTrue(engine.wakeLockCoordinator.activeLeaseCount >= 1)
        assertFalse(pendingResult.isFinished)

        // Let dispatch run and return from async sendViaSender
        allowWorkerToProceed.countDown()
        assertTrue(sendInvoked.await(3, TimeUnit.SECONDS))
        job!!.join()

        // Outer dispatch finished & PendingResult finished, BUT per-logId async lease STILL holds WakeLock!
        assertEquals(1, pendingResult.finishCalls.get())
        val logId = capturedLogId.get()
        assertTrue(logId > 0L)
        assertEquals(1, engine.activeSendLeaseCount)
        assertTrue("WakeLock must stay held while async HTTP sender is in flight", wakeLock.isHeld)

        // Intermediate status = -1 log update must NOT release the per-logId send lease
        val interimJob = engine.dispatchLogUpdate(SendResponse(logId, -1, "HTTP 200 raw"))
        interimJob!!.join()
        assertEquals(1, engine.activeSendLeaseCount)
        assertTrue(wakeLock.isHeld)
        assertEquals(1, env.responseUpdates.size)

        // Terminal status = 2 log update releases per-logId lease and drops WakeLock cleanly
        val terminalJob = engine.dispatchLogUpdate(SendResponse(logId, 2, "OK"))
        terminalJob!!.join()

        assertEquals(0, engine.activeSendLeaseCount)
        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
        assertFalse("WakeLock must be released after terminal log update", wakeLock.isHeld)
        assertEquals(0, wakeLock.underflowErrors.get())
        assertEquals(1, env.statusUpdates.size)
        assertEquals(2, env.statusUpdates[0].status)
        assertTrue(env.statusUpdates[0].response.contains("OK\nAt "))
        assertTrue(env.sendWorkerFallbacks.isEmpty())
    }

    @Test
    fun multiSenderChain_hasZeroWakeLockGapAcrossHandoff() = runBlocking {
        val env = FakeForwardingEnvironment()
        val s1 = sampleSender(id = 11L, name = "Sender1")
        val s2 = sampleSender(id = 12L, name = "Sender2")
        val rule = sampleRule(id = 200L, senders = listOf(s1, s2), senderLogic = SENDER_LOGIC_ALL)
        env.rules.add(rule)

        val (engine, wakeLock) = newEngine(env, logStatusCommitDelayMs = 30L)
        val step1LogId = AtomicLong(0L)
        val step2LogId = AtomicLong(0L)
        val step2Started = CountDownLatch(1)

        env.onSendViaSender = { _, _, senderIndex, logId, _ ->
            if (senderIndex == 0) {
                step1LogId.set(logId)
            } else if (senderIndex == 1) {
                step2LogId.set(logId)
                step2Started.countDown()
            }
        }

        val msgInfo = sampleMsg()
        val dispatchJob = engine.dispatchMessage(msgInfo)!!
        dispatchJob.join()
        assertEquals(1, engine.activeSendLeaseCount)
        assertTrue(wakeLock.isHeld)
        assertEquals(0, wakeLock.releaseCalls.get())

        // Simulate async callback of Sender1 calling updateLogs(2) followed immediately by senderLogic -> dispatchSenderStep(index=1)
        val log1Job = engine.dispatchLogUpdate(SendResponse(step1LogId.get(), 2, "s1 ok"))!!
        val step2Job = engine.dispatchSenderStep(msgInfo, rule, senderIndex = 1, msgId = env.insertedMsgs.first().first)!!

        log1Job.join()
        assertTrue(step2Started.await(3, TimeUnit.SECONDS))
        step2Job.join()

        // WakeLock must NOT have dropped to zero during handoff
        assertEquals("WakeLock should never drop mid-chain", 0, wakeLock.releaseCalls.get())
        assertTrue(wakeLock.isHeld)
        assertEquals(1, engine.activeSendLeaseCount)

        // Complete Sender2
        val log2Job = engine.dispatchLogUpdate(SendResponse(step2LogId.get(), 2, "s2 ok"))!!
        log2Job.join()

        assertEquals(0, engine.activeSendLeaseCount)
        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
        assertFalse(wakeLock.isHeld)
        assertEquals(1, wakeLock.releaseCalls.get())
        assertEquals(2, env.statusUpdates.size)
    }

    @Test
    fun hungAsyncSender_autoReleasesAfterSafetyTimeout_andLateCallbackIsIdempotent() = runBlocking {
        val env = FakeForwardingEnvironment()
        env.rules.add(sampleRule())
        val capturedLogId = AtomicLong(0L)
        env.onSendViaSender = { _, _, _, logId, _ ->
            capturedLogId.set(logId)
            // Never calls updateLogs -> simulates hung third-party HTTP callback
        }

        val (engine, wakeLock) = newEngine(
            env = env,
            minSendLeaseTimeoutMs = 80L,
            maxSendLeaseTimeoutMs = 120L,
            minWakeLockTimeoutMs = 50L,
            logStatusCommitDelayMs = 10L
        )
        env.requestTimeoutSec = 5

        val job = engine.dispatchMessage(sampleMsg())!!
        job.join()
        assertEquals(1, engine.activeSendLeaseCount)
        assertTrue(wakeLock.isHeld)

        // Wait past safety timeout (max 120ms)
        waitUntil(timeoutMs = 2_000L) { !wakeLock.isHeld && engine.activeSendLeaseCount == 0 }
        assertEquals(0, engine.activeSendLeaseCount)
        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
        assertFalse(wakeLock.isHeld)

        // Late callback arriving after safety timeout still persists log and never under-locks
        val lateJob = engine.dispatchLogUpdate(SendResponse(capturedLogId.get(), 0, "late timeout"))!!
        lateJob.join()
        assertEquals(0, engine.activeSendLeaseCount)
        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
        assertFalse(wakeLock.isHeld)
        assertEquals(0, wakeLock.underflowErrors.get())
        assertEquals(1, env.statusUpdates.size)
    }

    @Test
    fun dispatchMessage_exceptionBeforePersist_releasesWakeLock_andFallsBackToExpeditedWorkManager() = runBlocking {
        val env = FakeForwardingEnvironment()
        env.onGetEnabledRules = { _, _ -> throw IllegalStateException("database locked") }

        val (engine, wakeLock) = newEngine(env)
        val pendingResult = FakePendingResultGuard()

        val job = engine.dispatchMessage(sampleMsg(), pendingResult = pendingResult)!!
        job.join()

        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
        assertFalse(wakeLock.isHeld)
        assertEquals(1, pendingResult.finishCalls.get())
        assertEquals(1, env.sendWorkerFallbacks.size)
        assertEquals(0L, env.sendWorkerFallbacks[0].delayMillis)
        assertTrue(env.sendWorkerFallbacks[0].expedited)
    }

    @Test
    fun dispatchMessage_launchFailure_releasesWakeLock_finishesPendingResult_andFallsBackToExpeditedWorkManager() {
        val env = FakeForwardingEnvironment()
        val rejectingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                throw RejectedExecutionException("pool saturated")
            }
        }
        val (engine, wakeLock) = newEngine(env, dispatcher = rejectingDispatcher)
        val pendingResult = FakePendingResultGuard()

        val job = engine.dispatchMessage(sampleMsg(), pendingResult = pendingResult)
        assertNull(job)

        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
        assertFalse(wakeLock.isHeld)
        assertEquals(1, pendingResult.finishCalls.get())
        assertEquals(1, env.sendWorkerFallbacks.size)
        assertEquals(0L, env.sendWorkerFallbacks[0].delayMillis)
        assertTrue(env.sendWorkerFallbacks[0].expedited)
    }

    @Test
    fun dispatchMessage_delayedWork_routesToNonExpeditedWorkManager_withoutWakeLock() {
        val env = FakeForwardingEnvironment()
        val (engine, wakeLock) = newEngine(env)
        val pendingResult = FakePendingResultGuard()

        val job = engine.dispatchMessage(sampleMsg(), delayMillis = 3_000L, pendingResult = pendingResult)
        assertNull(job)

        assertEquals(0, wakeLock.acquireCalls.get())
        assertFalse(wakeLock.isHeld)
        assertEquals(1, pendingResult.finishCalls.get())
        assertEquals(1, env.sendWorkerFallbacks.size)
        assertEquals(3_000L, env.sendWorkerFallbacks[0].delayMillis)
        assertFalse("Delayed work must never set expedited", env.sendWorkerFallbacks[0].expedited)
    }

    @Test
    fun dispatchSenderStep_delayedAndFailureFallbacks() = runBlocking {
        val env = FakeForwardingEnvironment()
        val rule = sampleRule(senders = listOf(sampleSender(1L), sampleSender(2L)))
        val (engine, wakeLock) = newEngine(env)

        // Delayed sender step -> non-expedited WorkManager, no WakeLock
        val delayedJob = engine.dispatchSenderStep(sampleMsg(), rule, senderIndex = 1, msgId = 42L, delayMillis = 1_500L)
        assertNull(delayedJob)
        assertEquals(0, wakeLock.acquireCalls.get())
        assertEquals(1, env.sendLogicFallbacks.size)
        assertEquals(1_500L, env.sendLogicFallbacks[0].delayMillis)
        assertFalse(env.sendLogicFallbacks[0].expedited)

        // Failure before send -> expedited WorkManager fallback and clean WakeLock release
        env.failInsertLog = true
        val failingJob = engine.dispatchSenderStep(sampleMsg(), rule, senderIndex = 1, msgId = 42L)!!
        failingJob.join()
        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
        assertFalse(wakeLock.isHeld)
        assertEquals(2, env.sendLogicFallbacks.size)
        assertEquals(0L, env.sendLogicFallbacks[1].delayMillis)
        assertTrue(env.sendLogicFallbacks[1].expedited)
    }

    @Test
    fun pendingResultGuard_anrWatchdogFinishesEarly_whileWakeLockStaysHeldForSlowSyncSender() = runBlocking {
        val env = FakeForwardingEnvironment()
        env.rules.add(sampleRule())

        val senderStarted = CountDownLatch(1)
        val releaseSender = CountDownLatch(1)
        val heldDuringSlowSend = AtomicBoolean(false)
        val (engine, wakeLock) = newEngine(env, broadcastFinishGuardMs = 60L, logStatusCommitDelayMs = 10L)

        env.onSendViaSender = { _, _, _, logId, _ ->
            senderStarted.countDown()
            releaseSender.await(3, TimeUnit.SECONDS)
            heldDuringSlowSend.set(wakeLock.isHeld)
            // Synchronous completion calls dispatchLogUpdate
            engine.dispatchLogUpdate(SendResponse(logId, 2, "sync ok"))
        }

        val pendingResult = FakePendingResultGuard()
        val job = engine.dispatchMessage(sampleMsg(), pendingResult = pendingResult)!!
        assertTrue(senderStarted.await(3, TimeUnit.SECONDS))

        // Wait for 60ms ANR watchdog to finish PendingResult while sender is still blocked
        waitUntil(timeoutMs = 2_000L) { pendingResult.isFinished }
        assertEquals(1, pendingResult.finishCalls.get())
        assertTrue("WakeLock must remain held even after ANR guard finishes PendingResult", wakeLock.isHeld)

        // Now release slow sync sender
        releaseSender.countDown()
        job.join()
        waitUntil(timeoutMs = 2_000L) { !wakeLock.isHeld && engine.activeSendLeaseCount == 0 }

        assertTrue(heldDuringSlowSend.get())
        assertEquals("PendingResult must never be finished more than once", 1, pendingResult.finishCalls.get())
        assertFalse(wakeLock.isHeld)
        assertEquals(0, wakeLock.underflowErrors.get())
    }

    @Test
    fun processMessage_silentPeriod_dedup_andNoMatch_releaseWakeLockCleanly() = runBlocking {
        val env = FakeForwardingEnvironment()
        val rule = sampleRule()
        env.rules.add(rule)
        val (engine, wakeLock) = newEngine(env)

        // 1. Silent period without logging
        env.silentStart = 1
        env.silentEnd = 2
        env.inSilentPeriod = true
        env.enableSilentLogs = false
        engine.dispatchMessage(sampleMsg())!!.join()
        assertEquals(0, env.insertedMsgs.size)
        assertEquals(0, env.sentCalls.size)
        assertFalse(wakeLock.isHeld)

        // 2. Silent period WITH logging -> inserts msg + status=0 silent log, skips sender
        env.enableSilentLogs = true
        engine.dispatchMessage(sampleMsg())!!.join()
        assertEquals(1, env.insertedMsgs.size)
        assertEquals(1, env.insertedLogs.size)
        assertEquals(0, env.insertedLogs[0].second.forwardStatus)
        assertEquals("silent_period_text", env.insertedLogs[0].second.forwardResponse)
        assertEquals(0, env.sentCalls.size)
        assertFalse(wakeLock.isHeld)

        // 3. Duplicate message skipped
        env.inSilentPeriod = false
        env.duplicateLimitSeconds = 60
        env.isDuplicate = true
        engine.dispatchMessage(sampleMsg())!!.join()
        assertEquals(1, env.insertedMsgs.size)
        assertEquals(0, env.sentCalls.size)
        assertFalse(wakeLock.isHeld)

        // 4. Rule does not match
        env.isDuplicate = false
        env.matchAllRules = false
        engine.dispatchMessage(sampleMsg())!!.join()
        assertEquals(1, env.insertedMsgs.size)
        assertEquals(0, env.sentCalls.size)
        assertFalse(wakeLock.isHeld)
        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
    }

    @Test
    fun dispatchLogUpdate_ordering_noContentDelay_andErrorFallback() = runBlocking {
        val env = FakeForwardingEnvironment()
        val (engine, wakeLock) = newEngine(env, logStatusCommitDelayMs = 60L)

        // Launch terminal status=2 first, then status=-1 right after:
        // status=-1 must commit BEFORE status=2 because delay happens outside logUpdateMutex
        val terminalJob = engine.dispatchLogUpdate(SendResponse(10L, 2, "done"))!!
        val interimJob = engine.dispatchLogUpdate(SendResponse(10L, -1, "raw body"))!!
        interimJob.join()
        terminalJob.join()

        assertEquals(listOf("resp:10", "status:10:2"), env.logEvents)
        assertFalse(wakeLock.isHeld)

        // NoContentInterceptor-style delayed direct log update (200ms) bypasses WorkManager
        val noContentJob = engine.dispatchLogUpdate(SendResponse(11L, 2, "HTTP Status 204"), delayMillis = 80L)!!
        noContentJob.join()
        assertTrue(env.updateLogsFallbacks.isEmpty())
        assertTrue(env.logEvents.contains("status:11:2"))
        assertFalse(wakeLock.isHeld)

        // DB error during updateLogStatus falls back to expedited UpdateLogsWorker and releases WakeLock
        env.failUpdateLog = true
        val failingJob = engine.dispatchLogUpdate(SendResponse(12L, 0, "err"))!!
        failingJob.join()
        assertEquals(1, env.updateLogsFallbacks.size)
        assertEquals(0L, env.updateLogsFallbacks[0].delayMillis)
        assertTrue(env.updateLogsFallbacks[0].expedited)
        assertFalse(wakeLock.isHeld)
        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
    }

    @Test
    fun dispatchReceiverTask_offloadsWorkAndCleansUpOnSuccessAndFailure() = runBlocking {
        val env = FakeForwardingEnvironment()
        val (engine, wakeLock) = newEngine(env)
        val callerThread = Thread.currentThread().name
        val workerThread = AtomicBoolean(false)

        val pendingOk = FakePendingResultGuard()
        val okJob = engine.dispatchReceiverTask("call-msg:1", pendingOk) {
            delay(20L)
            workerThread.set(Thread.currentThread().name != callerThread)
            assertTrue(wakeLock.isHeld)
        }!!
        assertTrue(wakeLock.isHeld)
        okJob.join()
        assertTrue("Receiver task must execute off caller thread", workerThread.get())
        assertEquals(1, pendingOk.finishCalls.get())
        assertFalse(wakeLock.isHeld)

        // Exception inside receiver task still cleans up WakeLock & PendingResult
        val pendingFail = FakePendingResultGuard()
        val failJob = engine.dispatchReceiverTask("call-msg:2", pendingFail) {
            throw RuntimeException("simulated call-log query error")
        }!!
        failJob.join()
        assertEquals(1, pendingFail.finishCalls.get())
        assertFalse(wakeLock.isHeld)
        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
    }

    @Test
    fun concurrentStressTest_mixedSyncAsyncAndFailurePaths_neverLeaksWakeLock() = runBlocking {
        val env = FakeForwardingEnvironment()
        val rule = sampleRule()
        env.rules.add(rule)

        val (engine, wakeLock) = newEngine(
            env = env,
            dispatcher = newTestDispatcher(threads = 8),
            logStatusCommitDelayMs = 5L,
            broadcastFinishGuardMs = 500L
        )

        val asyncCallbackJobs = CopyOnWriteArrayList<Job>()
        val asyncPool = Executors.newFixedThreadPool(4)
        executorsToClose.add(asyncPool)

        env.onSendViaSender = { _, _, _, logId, _ ->
            when ((logId % 3).toInt()) {
                0 -> {
                    // Synchronous completion
                    engine.dispatchLogUpdate(SendResponse(logId, 2, "sync-$logId"))?.let { asyncCallbackJobs.add(it) }
                }
                1 -> {
                    // Async completion on separate thread
                    asyncPool.submit {
                        Thread.sleep(15L)
                        engine.dispatchLogUpdate(SendResponse(logId, -1, "interim-$logId"))?.let { asyncCallbackJobs.add(it) }
                        Thread.sleep(10L)
                        engine.dispatchLogUpdate(SendResponse(logId, 2, "async-$logId"))?.let { asyncCallbackJobs.add(it) }
                    }
                }
                else -> {
                    // Async failure completion
                    asyncPool.submit {
                        Thread.sleep(20L)
                        engine.dispatchLogUpdate(SendResponse(logId, 0, "fail-$logId"))?.let { asyncCallbackJobs.add(it) }
                    }
                }
            }
        }

        val totalDispatches = 48
        val pendingGuards = mutableListOf<FakePendingResultGuard>()
        val jobs = mutableListOf<Job>()

        for (i in 0 until totalDispatches) {
            val guard = FakePendingResultGuard()
            pendingGuards.add(guard)
            val msg = sampleMsg(content = "burst-$i", simSlot = i % 2)
            engine.dispatchMessage(msg, pendingResult = guard)?.let { jobs.add(it) }
        }

        jobs.forEach { it.join() }
        // Wait for async pool callbacks to enqueue and complete
        waitUntil(timeoutMs = 5_000L) {
            env.statusUpdates.size == totalDispatches &&
                engine.activeSendLeaseCount == 0 &&
                engine.wakeLockCoordinator.activeLeaseCount == 0 &&
                !wakeLock.isHeld
        }
        asyncCallbackJobs.forEach { it.join() }

        assertEquals(totalDispatches, env.statusUpdates.size)
        assertEquals(0, engine.activeSendLeaseCount)
        assertEquals(0, engine.wakeLockCoordinator.activeLeaseCount)
        assertFalse(wakeLock.isHeld)
        assertEquals(0, wakeLock.underflowErrors.get())
        assertTrue(pendingGuards.all { it.finishCalls.get() == 1 })
        assertNotEquals(0, wakeLock.acquireCalls.get())
    }

    private suspend fun waitUntil(timeoutMs: Long, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return
            delay(10L)
        }
    }

    // ---- Test Fakes ----

    private class FakeWakeLockHandle : WakeLockHandle {
        private val lock = Any()
        @Volatile
        private var held: Boolean = false
        @Volatile
        var lastTimeoutMs: Long = -1L
        val acquireCalls = AtomicInteger(0)
        val releaseCalls = AtomicInteger(0)
        val underflowErrors = AtomicInteger(0)

        override val isHeld: Boolean
            get() = held

        override fun acquire(timeoutMs: Long) {
            synchronized(lock) {
                held = true
                lastTimeoutMs = timeoutMs
                acquireCalls.incrementAndGet()
            }
        }

        override fun release() {
            synchronized(lock) {
                if (!held) {
                    underflowErrors.incrementAndGet()
                    throw IllegalStateException("WakeLock under-locked")
                }
                held = false
                releaseCalls.incrementAndGet()
            }
        }
    }

    private class FakeWakeLockProvider(
        private val handle: FakeWakeLockHandle
    ) : WakeLockProvider {
        override fun createPartialWakeLock(tag: String): WakeLockHandle = handle
    }

    private class FakePendingResultGuard : PendingResultGuard {
        private val finished = AtomicBoolean(false)
        val finishCalls = AtomicInteger(0)

        override val isFinished: Boolean
            get() = finished.get()

        override fun finishOnce(): Boolean {
            if (!finished.compareAndSet(false, true)) return false
            finishCalls.incrementAndGet()
            return true
        }
    }

    private data class SendFallbackCall(val msgInfo: MsgInfo, val delayMillis: Long, val expedited: Boolean)
    private data class SendLogicFallbackCall(val msgInfo: MsgInfo, val rule: Rule, val senderIndex: Int, val msgId: Long, val delayMillis: Long, val expedited: Boolean)
    private data class UpdateLogsFallbackCall(val sendResponse: SendResponse, val delayMillis: Long, val expedited: Boolean)
    private data class StatusUpdateCall(val logId: Long, val status: Int, val response: String)
    private data class SentCall(val msgInfo: MsgInfo, val rule: Rule, val senderIndex: Int, val logId: Long, val msgId: Long)

    private class FakeForwardingEnvironment : ForwardingEnvironment {
        var silentStart = 0
        var silentEnd = 0
        var inSilentPeriod = false
        var enableSilentLogs = false
        var duplicateLimitSeconds = 0
        var isDuplicate = false
        var matchAllRules = true
        var requestTimeoutSec = 10
        var requestRetryCount = 0
        var requestDelaySec = 1
        var failInsertLog = false
        var failUpdateLog = false

        val rules = CopyOnWriteArrayList<Rule>()
        val insertedMsgs = CopyOnWriteArrayList<Pair<Long, Msg>>()
        val insertedLogs = CopyOnWriteArrayList<Pair<Long, Logs>>()
        val sentCalls = CopyOnWriteArrayList<SentCall>()
        val statusUpdates = CopyOnWriteArrayList<StatusUpdateCall>()
        val responseUpdates = CopyOnWriteArrayList<Pair<Long, String>>()
        val logEvents: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val sendWorkerFallbacks = CopyOnWriteArrayList<SendFallbackCall>()
        val sendLogicFallbacks = CopyOnWriteArrayList<SendLogicFallbackCall>()
        val updateLogsFallbacks = CopyOnWriteArrayList<UpdateLogsFallbackCall>()

        var onGetEnabledRules: ((String, String) -> Unit)? = null
        var onSendViaSender: ((MsgInfo, Rule, Int, Long, Long) -> Unit)? = null

        private val msgIdSeq = AtomicLong(0L)
        private val logIdSeq = AtomicLong(0L)

        override fun silentPeriodStart(): Int = silentStart
        override fun silentPeriodEnd(): Int = silentEnd
        override fun isCurrentTimeInPeriod(start: Int, end: Int): Boolean = inSilentPeriod
        override fun enableSilentPeriodLogs(): Boolean = enableSilentLogs
        override fun silentTimePeriodText(): String = "silent_period_text"
        override fun duplicateMessagesLimitSeconds(): Int = duplicateLimitSeconds
        override fun checkAndRecordDuplicate(msgInfo: MsgInfo, limitMillis: Long): Boolean = isDuplicate

        override fun getEnabledRules(type: String, simSlot: String): List<Rule> {
            onGetEnabledRules?.invoke(type, simSlot)
            return rules.toList()
        }

        override fun matchesRule(rule: Rule, msgInfo: MsgInfo): Boolean = matchAllRules

        override suspend fun insertMsg(msg: Msg): Long {
            val id = msgIdSeq.incrementAndGet()
            insertedMsgs.add(id to msg)
            return id
        }

        override suspend fun insertLog(log: Logs): Long {
            if (failInsertLog) throw IllegalStateException("simulated insertLog failure")
            val id = logIdSeq.incrementAndGet()
            insertedLogs.add(id to log)
            return id
        }

        override fun updateLogStatus(logId: Long, status: Int, response: String) {
            if (failUpdateLog) throw IllegalStateException("simulated updateLogStatus failure")
            statusUpdates.add(StatusUpdateCall(logId, status, response))
            logEvents.add("status:$logId:$status")
        }

        override fun updateLogResponse(logId: Long, response: String) {
            if (failUpdateLog) throw IllegalStateException("simulated updateLogResponse failure")
            responseUpdates.add(logId to response)
            logEvents.add("resp:$logId")
        }

        override fun formatTimestamp(nowMillis: Long): String = "2026-11-30 18:00:00"
        override fun requestTimeoutSeconds(): Int = requestTimeoutSec
        override fun requestRetryTimes(): Int = requestRetryCount
        override fun requestDelayTimeSeconds(): Int = requestDelaySec

        override fun sendViaSender(msgInfo: MsgInfo, rule: Rule, senderIndex: Int, logId: Long, msgId: Long) {
            sentCalls.add(SentCall(msgInfo, rule, senderIndex, logId, msgId))
            onSendViaSender?.invoke(msgInfo, rule, senderIndex, logId, msgId)
        }

        override fun enqueueSendWorkerFallback(msgInfo: MsgInfo, delayMillis: Long, expedited: Boolean) {
            sendWorkerFallbacks.add(SendFallbackCall(msgInfo, delayMillis, expedited))
        }

        override fun enqueueSendLogicWorkerFallback(
            msgInfo: MsgInfo,
            rule: Rule,
            senderIndex: Int,
            msgId: Long,
            delayMillis: Long,
            expedited: Boolean
        ) {
            sendLogicFallbacks.add(SendLogicFallbackCall(msgInfo, rule, senderIndex, msgId, delayMillis, expedited))
        }

        override fun enqueueUpdateLogsWorkerFallback(
            sendResponse: SendResponse,
            delayMillis: Long,
            expedited: Boolean
        ) {
            updateLogsFallbacks.add(UpdateLogsFallbackCall(sendResponse, delayMillis, expedited))
        }
    }
}
