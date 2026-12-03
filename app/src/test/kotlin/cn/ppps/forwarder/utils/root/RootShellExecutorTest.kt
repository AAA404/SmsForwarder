package cn.ppps.forwarder.utils.root

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean

class RootShellExecutorTest {

    private class FakeProcess(
        private val stdoutText: String = "",
        private val stderrText: String = "",
        private val exitCodeValue: Int = 0
    ) : Process() {
        val stdinBytes = ByteArrayOutputStream()
        val destroyed = AtomicBoolean(false)

        override fun getOutputStream(): OutputStream = stdinBytes
        override fun getInputStream(): InputStream = ByteArrayInputStream(stdoutText.toByteArray(Charsets.UTF_8))
        override fun getErrorStream(): InputStream = ByteArrayInputStream(stderrText.toByteArray(Charsets.UTF_8))
        override fun waitFor(): Int = exitCodeValue
        override fun exitValue(): Int = exitCodeValue
        override fun destroy() {
            destroyed.set(true)
        }
    }

    private class BlockingPipeInputStream(private val initialBytes: ByteArray) : InputStream() {
        private var sentInitial = false
        private val closed = AtomicBoolean(false)
        private val closeLatch = CountDownLatch(1)

        override fun read(): Int {
            val buf = ByteArray(1)
            val n = read(buf, 0, 1)
            return if (n <= 0) -1 else (buf[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed.get()) throw IOException("Stream closed")
            if (!sentInitial && initialBytes.isNotEmpty()) {
                sentInitial = true
                val n = minOf(len, initialBytes.size)
                System.arraycopy(initialBytes, 0, b, off, n)
                return n
            }
            try {
                closeLatch.await()
            } catch (_: InterruptedException) {
                throw IOException("Interrupted")
            }
            throw IOException("Stream closed")
        }

        override fun close() {
            if (closed.compareAndSet(false, true)) {
                closeLatch.countDown()
            }
        }
    }

    private class HangingProcess(partialStdout: String) : Process() {
        private val waitLatch = CountDownLatch(1)
        val destroyed = AtomicBoolean(false)
        private val stdoutStream = BlockingPipeInputStream(partialStdout.toByteArray(Charsets.UTF_8))
        private val stderrStream = BlockingPipeInputStream(ByteArray(0))
        private val stdinStream = ByteArrayOutputStream()

        override fun getOutputStream(): OutputStream = stdinStream
        override fun getInputStream(): InputStream = stdoutStream
        override fun getErrorStream(): InputStream = stderrStream

        override fun waitFor(): Int {
            waitLatch.await()
            return 143
        }

        override fun exitValue(): Int = 143

        override fun destroy() {
            destroyed.set(true)
            waitLatch.countDown()
        }
    }

    @Test
    fun execRoot_fallsBackToHiddenKnownSuPathsWithoutFileExistsGate() = runBlocking {
        val attempted = mutableListOf<String>()
        val hiddenSuPath = "/nonexistent/hidden/ksu/bin/su"
        val executor = RootShellExecutor(
            ioDispatcher = Dispatchers.Unconfined,
            knownSuPaths = listOf("/nonexistent/first/su", hiddenSuPath),
            processStarter = { cmd ->
                attempted += cmd.first()
                if (cmd.first() == hiddenSuPath) {
                    FakeProcess(stdoutText = "uid=0(root)\n", exitCodeValue = 0)
                } else {
                    throw IOException("No such file: ${cmd.first()}")
                }
            }
        )

        val granted = executor.checkRootAccess(timeoutMs = 1_000L)
        assertTrue("Expected root check to succeed via stat()-hidden fallback su path", granted)
        assertEquals(listOf("su", "/nonexistent/first/su", hiddenSuPath), attempted)
    }

    @Test
    fun execRoot_timeoutClosesStreamsBeforeDrainingAndAvoidsExtraStall() = runBlocking {
        val proc = HangingProcess(partialStdout = "SMSF_PARTIAL=1\n")
        val executor = RootShellExecutor(
            ioDispatcher = Dispatchers.Unconfined,
            processStarter = { proc }
        )

        val startMs = System.currentTimeMillis()
        val result = executor.execRoot("sleep 30", timeoutMs = 500L)
        val elapsedMs = System.currentTimeMillis() - startMs

        assertTrue(result.timedOut)
        assertTrue(proc.destroyed.get())
        assertEquals("SMSF_PARTIAL=1\n", result.stdout)
        // Closing pipes before draining unblocks immediately (well under 500ms + 450ms stall)
        assertTrue("Expected fast teardown without 500ms pipe-drain stall, elapsed=${elapsedMs}ms", elapsedMs < 900L)
    }
}
