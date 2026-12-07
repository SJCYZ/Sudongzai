package com.endfield.combatassist.input

import android.content.Context
import android.content.pm.PackageManager
import com.topjohnwu.superuser.Shell
import rikka.shizuku.Shizuku

data class PrivilegeStatus(
    val hasRoot: Boolean = false,
    val shizukuRunning: Boolean = false,
    val shizukuGranted: Boolean = false,
)

object PrivilegeHelper {

    fun probeStatus(): PrivilegeStatus {
        val hasRoot = runCatching { Shell.getShell().isRoot }.getOrDefault(false)
        val shizukuRunning = runCatching { Shizuku.pingBinder() }.getOrDefault(false)
        val shizukuGranted = if (shizukuRunning) {
            runCatching { Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)
        } else {
            false
        }
        return PrivilegeStatus(
            hasRoot = hasRoot,
            shizukuRunning = shizukuRunning,
            shizukuGranted = shizukuGranted,
        )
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
}
