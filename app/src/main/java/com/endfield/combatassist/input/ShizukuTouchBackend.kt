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
import kotlinx.coroutines.CoroutineStart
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
    private val stateLock = Any()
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
                .tag("input")
                .daemon(false)
                .processNameSuffix("input")
                .debuggable(BuildConfig.DEBUG)
                .version(BuildConfig.VERSION_CODE)

            val conn = object : ServiceConnection {
                override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                    val stub = IShizukuInputService.Stub.asInterface(binder)
                    synchronized(stateLock) {
                        if (connection !== this) return
                        if (stub == null) {
                            ready.completeExceptionally(IllegalStateException("Shizuku 触控服务返回空接口"))
                            return
                        }
                        service = stub
                        ready.complete(stub)
                    }
                }

                override fun onServiceDisconnected(name: ComponentName?) {
                    synchronized(stateLock) {
                        if (connection === this) {
                            service = null
                            if (!ready.isCompleted) {
                                ready.completeExceptionally(IllegalStateException("Shizuku 触控服务连接中断"))
                            }
                        }
                    }
                }
            }
            // Register handles under stateLock, then call Shizuku.bindUserService OUTSIDE lock (H-P4 AB-BA deadlock fix).
            synchronized(stateLock) {
                serviceArgs = args
                connection = conn
            }
            Shizuku.bindUserService(args, conn)
            checkNotNull(withTimeoutOrNull(5000L) { ready.await() }) { "等待 Shizuku 触控服务超时" }
            Unit
        }.onFailure {
            stop()
            if (it is CancellationException) throw it
        }
    }

    override fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int) {
        val (px, py) = toScreenPixels(nx, ny)
        val svc: IShizukuInputService = synchronized(stateLock) {
            tapJobs.remove(slot)?.cancel()
            lastPoints[slot] = px to py
            service ?: return
        }
        if (!safeInject(svc, slot, ShizukuInputService.ACTION_DOWN, px, py)) return
        val job = scope.launch(start = CoroutineStart.LAZY) {
            delay(durationMs.coerceIn(10, 5000).toLong())
            val shouldLift = synchronized(stateLock) {
                if (service === svc && tapJobs[slot] === coroutineContext[Job]) {
                    tapJobs.remove(slot)
                    lastPoints.remove(slot)
                    true
                } else {
                    false
                }
            }
            if (shouldLift) {
                safeInject(svc, slot, ShizukuInputService.ACTION_UP, px, py)
            }
        }
        val shouldStart = synchronized(stateLock) {
            if (service === svc) {
                tapJobs[slot] = job
                true
            } else {
                false
            }
        }
        if (shouldStart) {
            job.start()
        } else {
            job.cancel()
        }
    }

    override fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
        val (px, py) = toScreenPixels(nx, ny)
        val svc = synchronized(stateLock) {
            tapJobs.remove(slot)?.cancel()
            lastPoints[slot] = px to py
            service ?: return
        }
        safeInject(svc, slot, ShizukuInputService.ACTION_DOWN, px, py)
    }

    override fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
        val (px, py) = toScreenPixels(nx, ny)
        val svc = synchronized(stateLock) {
            lastPoints[slot] = px to py
            service ?: return
        }
        safeInject(svc, slot, ShizukuInputService.ACTION_MOVE, px, py)
    }

    override fun up(slot: Int) {
        val pair = synchronized(stateLock) {
            tapJobs.remove(slot)?.cancel()
            val pt = lastPoints.remove(slot) ?: (0f to 0f)
            val svc = service ?: return
            svc to pt
        }
        safeInject(pair.first, slot, ShizukuInputService.ACTION_UP, pair.second.first, pair.second.second)
    }

    override fun releaseAll() {
        val svc = synchronized(stateLock) {
            tapJobs.values.forEach { it.cancel() }
            tapJobs.clear()
            lastPoints.clear()
            service
        }
        try {
            svc?.releaseAll()
        } catch (_: RemoteException) {
            invalidateService(svc)
        } catch (_: Throwable) {
            invalidateService(svc)
        }
    }

    override fun isAlive(): Boolean = service?.asBinder()?.isBinderAlive == true

    override fun stop() {
        releaseAll()
        val pair = synchronized(stateLock) {
            val args = serviceArgs
            val conn = connection
            serviceArgs = null
            connection = null
            service = null
            args to conn
        }
        // Call unbindUserService outside stateLock to prevent AB-BA lock inversion.
        if (pair.first != null && pair.second != null) {
            runCatching { Shizuku.unbindUserService(pair.first!!, pair.second!!, true) }
        }
    }

    private fun safeInject(svc: IShizukuInputService, slot: Int, action: Int, px: Float, py: Float): Boolean {
        return try {
            svc.injectTouch(slot, action, px, py)
            true
        } catch (_: RemoteException) {
            invalidateService(svc)
            false
        } catch (_: Throwable) {
            invalidateService(svc)
            false
        }
    }

    private fun invalidateService(dead: IShizukuInputService?) {
        synchronized(stateLock) {
            if (service === dead) {
                service = null
                tapJobs.values.forEach { it.cancel() }
                tapJobs.clear()
                lastPoints.clear()
            }
        }
    }

    private fun toScreenPixels(nx: Float, ny: Float): Pair<Float, Float> {
        val (w, h) = screenSizeProvider()
        return (nx.coerceIn(0f, 1f) * (w - 1).coerceAtLeast(1)) to (ny.coerceIn(0f, 1f) * (h - 1).coerceAtLeast(1))
    }
}
