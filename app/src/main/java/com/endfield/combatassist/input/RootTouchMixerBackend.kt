package com.endfield.combatassist.input

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Connects to the Root C++ touch_mixer daemon over STDIN/STDOUT pipes.
 * Serializes start() via Mutex, closes previous streams cleanly, and waits for stdout EOF
 * before flipping alive=false so emergency_stop notifications never lose a race against process exit.
 */
class RootTouchMixerBackend(
    private val context: Context,
) : TouchBackend {

    override val name: String = "RootTouchMixer"

    private val startMutex = Mutex()
    private val writeLock = ReentrantLock()
    @Volatile
    private var process: Process? = null
    private var writer: BufferedWriter? = null
    private var inputStream: InputStream? = null

    @Volatile
    private var alive: Boolean = false

    @Volatile
    var emergencyStopped: Boolean = false
        private set

    override suspend fun start(): Result<Unit> = startMutex.withLock {
        withContext(Dispatchers.IO) {
            stop()
            runCatching {
                val binPath = File(context.applicationInfo.nativeLibraryDir, "libtouch_mixer.so")
                require(binPath.isFile) { "未找到 libtouch_mixer.so: ${binPath.absolutePath}" }
                val absPath = binPath.absolutePath
                require(!absPath.contains('\'')) { "可执行路径包含非法字符" }

                val pb = ProcessBuilder(
                    "su",
                    "-c",
                    "(chmod 755 '$absPath' 2>/dev/null || true); exec '$absPath'",
                )
                pb.redirectErrorStream(true)
                val proc = pb.start()
                writeLock.withLock {
                    runCatching { writer?.close() }
                    runCatching { inputStream?.close() }
                    runCatching { process?.destroy() }
                    emergencyStopped = false
                    process = proc
                    writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
                    inputStream = proc.inputStream
                }
                val ready = CompletableDeferred<Unit>()
                Thread({
                    try {
                        BufferedReader(InputStreamReader(proc.inputStream)).use { reader ->
                            val first = reader.readLine()
                                ?: error("touch_mixer 启动后立即退出（请检查 Root 权限与 /dev/uinput）")
                            check(first.contains("\"status\":\"ready\"")) { "touch_mixer 初始化失败: $first" }
                            writeLock.withLock {
                                check(process === proc) { "触控通道已停止" }
                                alive = true
                            }
                            ready.complete(Unit)
                            reader.forEachLine { line ->
                                if (line.contains("\"status\":\"emergency_stop\"")) {
                                    writeLock.withLock { if (process === proc) emergencyStopped = true }
                                }
                            }
                        }
                    } catch (e: Exception) {
                        ready.completeExceptionally(e)
                    } finally {
                        writeLock.withLock { if (process === proc) alive = false }
                    }
                }, "touch-mixer-drain").apply { isDaemon = true }.start()
                check(withTimeoutOrNull(30_000L) { ready.await(); true } == true) { "等待 Root 触控通道启动超时" }
                Unit
            }.onFailure {
                stop()
                if (it is CancellationException) throw it
            }
        }
    }

    override fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int) {
        if (!nx.isFinite() || !ny.isFinite()) return
        sendCommand(
            String.format(
                Locale.US,
                "TAP %d %.5f %.5f %d %d\n",
                slot.coerceIn(0, 5),
                nx.coerceIn(0f, 1f),
                ny.coerceIn(0f, 1f),
                durationMs.coerceIn(10, 5000),
                rotationDeg,
            ),
        )
    }

    override fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
        if (!nx.isFinite() || !ny.isFinite()) return
        sendCommand(
            String.format(
                Locale.US,
                "DOWN %d %.5f %.5f %d\n",
                slot.coerceIn(0, 5),
                nx.coerceIn(0f, 1f),
                ny.coerceIn(0f, 1f),
                rotationDeg,
            ),
        )
    }

    override fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
        if (!nx.isFinite() || !ny.isFinite()) return
        sendCommand(
            String.format(
                Locale.US,
                "MOVE %d %.5f %.5f %d\n",
                slot.coerceIn(0, 5),
                nx.coerceIn(0f, 1f),
                ny.coerceIn(0f, 1f),
                rotationDeg,
            ),
        )
    }

    override fun up(slot: Int) {
        sendCommand("UP ${slot.coerceIn(0, 5)}\n")
    }

    override fun releaseAll() {
        sendCommand("RELEASE_ALL\n")
    }

    /**
     * Driven strictly by the stdout drain thread reaching EOF (or explicit stop()) so
     * emergency_stop is always parsed before callers observe !isAlive() (H-P6).
     */
    override fun isAlive(): Boolean = alive

    override fun stop() {
        writeLock.withLock {
            alive = false
            runCatching { writer?.close() }
            runCatching { inputStream?.close() }
            runCatching { process?.destroy() }
            writer = null
            inputStream = null
            process = null
        }
    }

    private fun sendCommand(cmd: String) {
        if (!alive) return
        writeLock.withLock {
            val w = writer ?: return
            try {
                w.write(cmd)
                w.flush()
            } catch (_: Throwable) {
                // Close stdin pipe without flipping `alive` here so the stdout drain thread
                // finishes parsing {"status":"emergency_stop"} before EOF sets alive = false.
                runCatching { w.close() }
                writer = null
            }
        }
    }
}
