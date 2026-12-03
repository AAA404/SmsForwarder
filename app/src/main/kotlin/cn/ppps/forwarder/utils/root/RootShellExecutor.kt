package cn.ppps.forwarder.utils.root

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Result of executing a root shell script via `su`.
 */
data class ShellResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
    val error: String? = null
) {
    val isSuccess: Boolean
        get() = !timedOut && error == null && exitCode == 0
}

/**
 * Injectable abstraction for root shell command execution.
 */
interface ShellExecutor {
    /**
     * Fast, non-intrusive heuristic check for a visible `su` binary on disk or in `$PATH`.
     *
     * Note: KernelSU and APatch may hide `su` from `stat()` for non-allowlisted apps,
     * so callers must NOT use this as a hard gate blocking [execRoot] or [checkRootAccess].
     */
    fun hasSuBinaryHint(): Boolean

    /**
     * Executes [script] inside a `su` shell via stdin with a strict [timeoutMs] guard.
     * Never throws on missing `su`, permission denial, or timeout; encodes failures in [ShellResult].
     */
    suspend fun execRoot(
        script: String,
        timeoutMs: Long = RootKeepAliveConstants.DEFAULT_COMMAND_TIMEOUT_MS
    ): ShellResult

    /**
     * Actively probes root privileges by running `id` through `su` and verifying `uid=0`.
     */
    suspend fun checkRootAccess(
        timeoutMs: Long = RootKeepAliveConstants.INTERACTIVE_ROOT_CHECK_TIMEOUT_MS
    ): Boolean
}

/**
 * Production [ShellExecutor] compatible with Magisk, KernelSU, APatch, and SuperSU across
 * Android API 19–35 (targeting Android 8–15 root keep-alive).
 *
 * Design highlights:
 * - Pipes UTF-8 commands via `su` stdin (`\nexit\n`) instead of `su -c` to avoid quoting
 *   and argv-handling discrepancies across root managers.
 * - Drains `stdout` and `stderr` concurrently on bounded daemon threads to eliminate
 *   64 KB pipe buffer deadlocks and OOM risks.
 * - Enforces timeouts via [Future.get] wrapping `Process.waitFor()`, remaining compatible
 *   with `minSdk 19` (unlike `Process.waitFor(timeout, unit)` which requires API 26).
 */
class RootShellExecutor(
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxOutputBytes: Int = DEFAULT_MAX_OUTPUT_BYTES,
    private val knownSuPaths: List<String> = DEFAULT_SU_PATHS,
    private val processStarter: (List<String>) -> Process = { cmd -> ProcessBuilder(cmd).start() }
) : ShellExecutor {

    override fun hasSuBinaryHint(): Boolean {
        try {
            if (knownSuPaths.any { path -> File(path).exists() }) {
                return true
            }
            val envPath = System.getenv("PATH") ?: return false
            return envPath.split(File.pathSeparatorChar)
                .asSequence()
                .filter { it.isNotBlank() }
                .any { dir -> File(dir, "su").exists() }
        } catch (_: Throwable) {
            return false
        }
    }

    override suspend fun checkRootAccess(timeoutMs: Long): Boolean {
        val result = execRoot(RootKeepAliveCommands.buildRootCheckCommand(), timeoutMs)
        return RootKeepAliveCommands.parseRootCheckOutput(result)
    }

    override suspend fun execRoot(script: String, timeoutMs: Long): ShellResult =
        withContext(ioDispatcher) {
            val safeTimeoutMs = timeoutMs.coerceAtLeast(MIN_TIMEOUT_MS)
            val process = try {
                startSuProcess()
            } catch (e: IOException) {
                return@withContext ShellResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    error = "su unavailable: ${e.message ?: e.javaClass.simpleName}"
                )
            } catch (e: SecurityException) {
                return@withContext ShellResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    error = "su blocked: ${e.message ?: e.javaClass.simpleName}"
                )
            }

            val stdoutFuture: Future<String>
            val stderrFuture: Future<String>
            val waitFuture: Future<Int>
            try {
                stdoutFuture = streamExecutor.submit(Callable {
                    readStreamBounded(process.inputStream, maxOutputBytes)
                })
                stderrFuture = streamExecutor.submit(Callable {
                    readStreamBounded(process.errorStream, maxOutputBytes)
                })
                waitFuture = streamExecutor.submit(Callable { process.waitFor() })
            } catch (e: RejectedExecutionException) {
                destroyProcessQuietly(process)
                closeQuietly(process.inputStream)
                closeQuietly(process.errorStream)
                closeQuietly(process.outputStream)
                return@withContext ShellResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    error = "Root shell pool busy: ${e.message ?: e.javaClass.simpleName}"
                )
            }

            try {
                try {
                    process.outputStream.use { os ->
                        val payload = buildString(script.length + 8) {
                            append(script)
                            if (script.isNotEmpty() && !script.endsWith('\n')) {
                                append('\n')
                            }
                            append("exit\n")
                        }
                        os.write(payload.toByteArray(Charsets.UTF_8))
                        os.flush()
                    }
                } catch (_: IOException) {
                    // Expected when `su` rejects/exits immediately before stdin finishes (broken pipe);
                    // continue waiting so we capture the real exit code and stderr.
                }

                val exitCode = waitFuture.get(safeTimeoutMs, TimeUnit.MILLISECONDS)
                val stdout = collectOutput(stdoutFuture, OUTPUT_COLLECT_GRACE_MS)
                val stderr = collectOutput(stderrFuture, OUTPUT_COLLECT_GRACE_MS)

                ShellResult(
                    exitCode = exitCode,
                    stdout = stdout,
                    stderr = stderr
                )
            } catch (e: TimeoutException) {
                waitFuture.cancel(true)
                destroyProcessQuietly(process)
                // Close pipes BEFORE draining so blocked InputStream.read() returns buffered bytes immediately.
                closeQuietly(process.inputStream)
                closeQuietly(process.errorStream)
                closeQuietly(process.outputStream)
                val stdout = collectOutput(stdoutFuture, TIMEOUT_DRAIN_GRACE_MS)
                val stderr = collectOutput(stderrFuture, TIMEOUT_DRAIN_GRACE_MS)
                ShellResult(
                    exitCode = -1,
                    stdout = stdout,
                    stderr = stderr,
                    timedOut = true,
                    error = "Root command timed out after ${safeTimeoutMs}ms"
                )
            } catch (e: CancellationException) {
                waitFuture.cancel(true)
                destroyProcessQuietly(process)
                closeQuietly(process.inputStream)
                closeQuietly(process.errorStream)
                closeQuietly(process.outputStream)
                stdoutFuture.cancel(true)
                stderrFuture.cancel(true)
                throw e
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                waitFuture.cancel(true)
                destroyProcessQuietly(process)
                closeQuietly(process.inputStream)
                closeQuietly(process.errorStream)
                closeQuietly(process.outputStream)
                stdoutFuture.cancel(true)
                stderrFuture.cancel(true)
                ShellResult(
                    exitCode = -1,
                    stdout = "",
                    stderr = "",
                    error = "Interrupted while waiting for su"
                )
            } catch (e: Throwable) {
                waitFuture.cancel(true)
                destroyProcessQuietly(process)
                closeQuietly(process.inputStream)
                closeQuietly(process.errorStream)
                closeQuietly(process.outputStream)
                val stdout = collectOutput(stdoutFuture, TIMEOUT_DRAIN_GRACE_MS)
                val stderr = collectOutput(stderrFuture, TIMEOUT_DRAIN_GRACE_MS)
                ShellResult(
                    exitCode = -1,
                    stdout = stdout,
                    stderr = stderr,
                    error = e.message ?: e.javaClass.simpleName
                )
            } finally {
                closeQuietly(process.inputStream)
                closeQuietly(process.errorStream)
                closeQuietly(process.outputStream)
            }
        }

    private fun startSuProcess(): Process {
        val firstError: IOException = try {
            return processStarter(listOf("su"))
        } catch (e: IOException) {
            e
        }

        for (candidate in knownSuPaths) {
            try {
                // Invoke directly without gating on File.exists() so KernelSU / APatch stat()-hidden su still works.
                return processStarter(listOf(candidate))
            } catch (_: IOException) {
                // Try next known candidate path.
            } catch (_: SecurityException) {
                // Ignore restricted paths.
            }
        }
        throw firstError
    }

    private fun collectOutput(future: Future<String>, graceMs: Long): String {
        return try {
            future.get(graceMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            future.cancel(true)
            ""
        }
    }

    private fun readStreamBounded(input: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        var captured = 0
        try {
            while (true) {
                val read = input.read(buffer)
                if (read == -1) break
                if (captured < maxBytes) {
                    val toWrite = minOf(read, maxBytes - captured)
                    out.write(buffer, 0, toWrite)
                    captured += toWrite
                }
                // Continue draining even after cap so the child process never blocks on a full pipe.
            }
        } catch (_: IOException) {
            // Stream closed when process exits or is destroyed.
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun destroyProcessQuietly(process: Process) {
        try {
            process.destroy()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                process.destroyForcibly()
            }
        } catch (_: Throwable) {
            // Best-effort teardown.
        }
    }

    private fun closeQuietly(closeable: java.io.Closeable?) {
        try {
            closeable?.close()
        } catch (_: Throwable) {
            // Ignore close errors.
        }
    }

    companion object {
        private const val DEFAULT_MAX_OUTPUT_BYTES = 256 * 1024
        private const val MIN_TIMEOUT_MS = 500L
        private const val OUTPUT_COLLECT_GRACE_MS = 1_000L
        private const val TIMEOUT_DRAIN_GRACE_MS = 250L

        val DEFAULT_SU_PATHS: List<String> = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/su/bin/su",
            "/vendor/bin/su",
            "/debug_ramdisk/su",
            "/data/adb/ksu/bin/su",
            "/data/adb/ap/bin/su"
        )

        private const val STREAM_CORE_THREADS = 12
        private const val STREAM_MAX_THREADS = 24
        private const val STREAM_KEEP_ALIVE_SECONDS = 60L
        private const val STREAM_QUEUE_CAPACITY = 64

        private val threadCounter = AtomicInteger(1)
        private val streamExecutor: ExecutorService = ThreadPoolExecutor(
            STREAM_CORE_THREADS,
            STREAM_MAX_THREADS,
            STREAM_KEEP_ALIVE_SECONDS,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(STREAM_QUEUE_CAPACITY),
            ThreadFactory { runnable ->
                Thread(runnable, "RootShell-IO-${threadCounter.getAndIncrement()}").apply {
                    isDaemon = true
                }
            }
        ).apply {
            allowCoreThreadTimeOut(true)
        }
    }
}
