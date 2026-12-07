package com.endfield.combatassist.input

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.RemoteException
import com.endfield.combatassist.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

class ShizukuTouchBackend(
    private val context: Context,
    private val screenSizeProvider: () -> Pair<Int, Int>,
) : TouchBackend {

    override val name: String = "ShizukuInject"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tapJobs = mutableMapOf<Int, Job>()
    private val lastPoints = mutableMapOf<Int, Pair<Float, Float>>()

    @Volatile
    private var service: IShizukuInputService? = null
    private var serviceArgs: Shizuku.UserServiceArgs? = null
    private var connection: ServiceConnection? = null

    override suspend fun start(): Result<Unit> {
        stop()
        return runCatching {
            require(Shizuku.pingBinder()) { "Shizuku 服务未运行" }
            require(Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) { "未授予 Shizuku 权限" }

            val ready = CompletableDeferred<IShizukuInputService>()
            val args = Shizuku.UserServiceArgs(ComponentName(context, ShizukuInputService::class.java))
                .daemon(false)
                .processNameSuffix("input")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE)

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    synchronized(this@ShizukuTouchBackend) {
                        if (connection !== this) return
                        val stub = IShizukuInputService.Stub.asInterface(binder) ?: return
                        service = stub
                        ready.complete(stub)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    synchronized(this@ShizukuTouchBackend) {
                        if (connection === this) service = null
                    }
                }
            }
            synchronized(this) {
                serviceArgs = args
                connection = conn
                Shizuku.bindUserService(args, conn)
            }
            checkNotNull(withTimeoutOrNull(5000L) { ready.await() }) { "等待 Shizuku 触控服务超时" }
            Unit
        }.onFailure {
            stop()
            if (it is CancellationException) throw it
        }
    }

    @Synchronized
    override fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int) {
        tapJobs.remove(slot)?.cancel()
        val (px, py) = toScreenPixels(nx, ny)
        lastPoints[slot] = px to py
        val svc = service ?: return
        svc.injectTouch(slot, ShizukuInputService.ACTION_DOWN, px, py)
        tapJobs[slot] = scope.launch {
            delay(durationMs.coerceIn(10, 5000).toLong())
            synchronized(this@ShizukuTouchBackend) {
                if (service === svc && tapJobs[slot] === coroutineContext[Job]) {
                    tapJobs.remove(slot)
                    lastPoints.remove(slot)
                    try {
                        svc.injectTouch(slot, ShizukuInputService.ACTION_UP, px, py)
                    } catch (_: RemoteException) {
                        service = null
                    }
                }
            }
        }
    }

    @Synchronized
    override fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
        tapJobs.remove(slot)?.cancel()
        val (px, py) = toScreenPixels(nx, ny)
        lastPoints[slot] = px to py
        service?.injectTouch(slot, ShizukuInputService.ACTION_DOWN, px, py)
    }

    @Synchronized
    override fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
        val (px, py) = toScreenPixels(nx, ny)
        lastPoints[slot] = px to py
        service?.injectTouch(slot, ShizukuInputService.ACTION_MOVE, px, py)
    }

    @Synchronized
    override fun up(slot: Int) {
        tapJobs.remove(slot)?.cancel()
        val (px, py) = lastPoints.remove(slot) ?: (0f to 0f)
        service?.injectTouch(slot, ShizukuInputService.ACTION_UP, px, py)
    }

    @Synchronized
    override fun releaseAll() {
        tapJobs.values.forEach { it.cancel() }
        tapJobs.clear()
        lastPoints.clear()
        runCatching { service?.releaseAll() }
    }

    override fun isAlive(): Boolean = service?.asBinder()?.isBinderAlive == true

    @Synchronized
    override fun stop() {
        releaseAll()
        val args = serviceArgs
        val conn = connection
        serviceArgs = null
        connection = null
        service = null
        if (args != null && conn != null) {
            runCatching { Shizuku.unbindUserService(args, conn, true) }
        }
    }

    private fun toScreenPixels(nx: Float, ny: Float): Pair<Float, Float> {
        val (w, h) = screenSizeProvider()
        return (nx.coerceIn(0f, 1f) * (w - 1).coerceAtLeast(1)) to (ny.coerceIn(0f, 1f) * (h - 1).coerceAtLeast(1))
    }
}
