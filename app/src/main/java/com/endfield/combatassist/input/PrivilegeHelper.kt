package com.endfield.combatassist.input

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.net.Uri
import android.os.IBinder
import android.provider.Settings
import com.endfield.combatassist.BuildConfig
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

data class PrivilegeStatus(
    val hasRoot: Boolean = false,
    val shizukuInstalled: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuGranted: Boolean = false,
    val accessibilityEnabled: Boolean = false,
)

object PrivilegeHelper {

    private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    private const val SHIZUKU_HOME_URL = "https://shizuku.rikka.app/"

    fun probeStatus(context: Context? = null): PrivilegeStatus {
        val hasRoot = runCatching { Shell.getShell().isRoot }.getOrDefault(false)
        val shizukuInstalled = if (context != null) {
            runCatching {
                context.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0)
                true
            }.getOrDefault(false)
        } else {
            false
        }
        val shizukuRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val shizukuGranted = if (shizukuRunning) {
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        } else {
            false
        }
        val accessibilityEnabled = AccessibilityTouchService.isConnected() ||
            (context != null && isAccessibilityEnabledInSettings(context))

        return PrivilegeStatus(
            hasRoot = hasRoot,
            shizukuInstalled = shizukuInstalled || shizukuRunning,
            shizukuRunning = shizukuRunning,
            shizukuGranted = shizukuGranted,
            accessibilityEnabled = accessibilityEnabled,
        )
    }

    /**
     * Picks the best non-root-first input backend based on live device privileges.
     */
    fun recommendDefaultBackend(status: PrivilegeStatus): InputBackendType = when {
        status.shizukuGranted -> InputBackendType.SHIZUKU_INJECT
        status.accessibilityEnabled && AccessibilityTouchService.isConnected() -> InputBackendType.ACCESSIBILITY_GESTURE
        status.hasRoot -> InputBackendType.ROOT_TOUCH_MIXER
        else -> InputBackendType.SHIZUKU_INJECT
    }

    fun grantProjectMediaAndOverlayViaRoot(context: Context): Boolean {
        val pkg = context.packageName
        val res = runCatching {
            Shell.cmd(
                "appops set $pkg PROJECT_MEDIA allow",
                "appops set $pkg SYSTEM_ALERT_WINDOW allow",
            ).exec()
        }.getOrNull() ?: return false
        return res.isSuccess
    }

    /**
     * Grants PROJECT_MEDIA and SYSTEM_ALERT_WINDOW via Shizuku UserService (shell uid=2000),
     * giving non-root users the same popup-free start experience as Root users.
     */
    suspend fun grantProjectMediaAndOverlayViaShizuku(context: Context): Boolean = withContext(Dispatchers.IO) {
        val running = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val granted = running && runCatching {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
        if (!granted) return@withContext false

        val ready = CompletableDeferred<IShizukuInputService>()
        val args = Shizuku.UserServiceArgs(ComponentName(context, ShizukuInputService::class.java))
            .tag("appops")
            .daemon(false)
            .processNameSuffix("appops")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)

        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                val stub = IShizukuInputService.Stub.asInterface(binder) ?: return
                ready.complete(stub)
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }

        try {
            Shizuku.bindUserService(args, conn)
            val svc = withTimeoutOrNull(5_000L) { ready.await() } ?: return@withContext false
            val ok = runCatching { svc.grantAppOps(context.packageName) }.getOrDefault(false)
            if (!ok) {
                AppLogger.warn("Privilege", "Shizuku grantAppOps returned false", ErrorCode.SHIZUKU_APPOPS_FAILED)
            } else {
                AppLogger.info("Privilege", "Granted PROJECT_MEDIA and SYSTEM_ALERT_WINDOW via Shizuku")
            }
            ok
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            AppLogger.warn("Privilege", "Shizuku grantAppOps error: ${t.message}", ErrorCode.SHIZUKU_APPOPS_FAILED)
            false
        } finally {
            runCatching { Shizuku.unbindUserService(args, conn, true) }
        }
    }

    fun openShizukuOrGuide(context: Context) {
        val launch = context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(launch) }
        } else {
            val web = Intent(Intent.ACTION_VIEW, Uri.parse(SHIZUKU_HOME_URL)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(web) }
        }
    }

    fun openAccessibilitySettings(context: Context) {
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
    }

    private fun isAccessibilityEnabledInSettings(context: Context): Boolean = runCatching {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false
        val target = ComponentName(context, AccessibilityTouchService::class.java).flattenToString()
        val shortTarget = ComponentName(context, AccessibilityTouchService::class.java).flattenToShortString()
        enabled.split(':').any { it.equals(target, ignoreCase = true) || it.equals(shortTarget, ignoreCase = true) }
    }.getOrDefault(false)
}
