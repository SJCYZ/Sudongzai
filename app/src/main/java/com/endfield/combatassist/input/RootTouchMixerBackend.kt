package com.endfield.combatassist.input

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Connects to the Root C++ touch_mixer daemon over STDIN/STDOUT pipes.
 * Using STDIN pipe avoids SELinux socket peer restrictions across Magisk/KernelSU/APatch
 * and triggers instant kernel EPOLLHUP ungrab if the app process dies.
 */
class RootTouchMixerBackend(
    private val context: Context,
) : TouchBackend {

    override val name: String = "RootTouchMixer"

    private val writeLock = ReentrantLock()
    private var process: Process? = null
    private var writer: BufferedWriter? = null

    @Volatile
    private var alive: Boolean = false

    override suspend fun start(): Result<Unit> = withContext(Dispatchers.IO) {
        stop()
        runCatching {
            val binPath = File(context.applicationInfo.nativeLibraryDir, "libtouch_mixer.so")
            require(binPath.isFile) { "未找到 libtouch_mixer.so: ${binPath.absolutePath}" }

            val pb = ProcessBuilder("su", "-c", "chmod 755 '${binPath.absolutePath}' && exec '${binPath.absolutePath}'")
            pb.redirectErrorStream(true)
            val proc = pb.start()
            process = proc

            val reader = BufferedReader(InputStreamReader(proc.inputStream))
            val readyLine = reader.readLine()
                ?: error("touch_mixer 启动后立即退出（请检查 Root 权限与 /dev/uinput）")
            if (!readyLine.contains("\"status\":\"ready\"")) {
                error("touch_mixer 初始化失败: $readyLine")
            }

            // Drain daemon stdout (e.g. PONG) in background so pipe never stalls.
            Thread({
                runCatching {
                    while (reader.readLine() != null) {
                        // discard
                    }
                }.also {
                    alive = false
                }
            }, "touch-mixer-drain").apply { isDaemon = true }.start()

            writer = BufferedWriter(OutputStreamWriter(proc.outputStream))
            alive = true
        }.onFailure {
            stop()
        }
    }

    override fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int) {
        sendCommand(
            String.format(
                Locale.US,
                "TAP %d %.5f %.5f %d %d\n",
                slot.coerceIn(0, 5),
                nx.coerceIn(0f, 1f),
                ny.coerceIn(0f, 1f),
                durationMs.coerceIn(10, 5000),
                rotationDeg,
            )
        )
    }

    override fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
        sendCommand(
            String.format(
                Locale.US,
                "DOWN %d %.5f %.5f %d\n",
                slot.coerceIn(0, 5),
                nx.coerceIn(0f, 1f),
                ny.coerceIn(0f, 1f),
                rotationDeg,
            )
        )
    }

    override fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
        sendCommand(
            String.format(
                Locale.US,
                "MOVE %d %.5f %.5f %d\n",
                slot.coerceIn(0, 5),
                nx.coerceIn(0f, 1f),
                ny.coerceIn(0f, 1f),
                rotationDeg,
            )
        )
    }

    override fun up(slot: Int) {
        sendCommand("UP ${slot.coerceIn(0, 5)}\n")
    }

    override fun releaseAll() {
        sendCommand("RELEASE_ALL\n")
    }

    override fun isAlive(): Boolean = alive && process?.isAlive == true

    override fun stop() {
        alive = false
        writeLock.withLock {
            runCatching {
                writer?.write("QUIT\n")
                writer?.flush()
            }
            runCatching { writer?.close() }
            runCatching { process?.destroy() }
            writer = null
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
                alive = false
            }
        }
    }
}
