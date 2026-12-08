package com.endfield.combatassist.input

import com.endfield.combatassist.engine.CombatTimingDefaults

/**
 * Zero-Root / Zero-ADB fallback touch backend backed by Android [AccessibilityTouchService].
 */
class AccessibilityTouchBackend(
    private val screenSizeProvider: () -> Pair<Int, Int>,
) : TouchBackend {

    override val name: String = "AccessibilityGesture"

    override val supportsConcurrentHold: Boolean = false

    override suspend fun start(): Result<Unit> = runCatching {
        require(AccessibilityTouchService.isConnected()) {
            "无障碍触控服务未开启，请在系统无障碍设置中启用「速冻仔」"
        }
    }

    override fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int) {
        val svc = AccessibilityTouchService.instance ?: return
        if (!nx.isFinite() || !ny.isFinite()) return
        val (w, h) = screenSizeProvider()
        val px = nx.coerceIn(0f, 1f) * (w - 1).coerceAtLeast(1)
        val py = ny.coerceIn(0f, 1f) * (h - 1).coerceAtLeast(1)
        val preempt = slot == CombatTimingDefaults.SLOT_DODGE
        val lowPriority = slot == CombatTimingDefaults.SLOT_ATTACK
        svc.dispatchTapGesture(px, py, w, h, durationMs, preempt = preempt, lowPriority = lowPriority)
    }

    override fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {
        tap(
            slot = slot,
            nx = nx,
            ny = ny,
            durationMs = CombatTimingDefaults.ACCESSIBILITY_ATTACK_TAP_MS,
            rotationDeg = rotationDeg,
        )
    }

    override fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int) = Unit

    override fun up(slot: Int) {
        if (slot == CombatTimingDefaults.SLOT_ULTIMATE) {
            AccessibilityTouchService.instance?.cancelActiveState()
        }
    }

    override fun releaseAll() {
        AccessibilityTouchService.instance?.cancelActiveState()
    }

    override fun isAlive(): Boolean = AccessibilityTouchService.isConnected()

    override fun stop() = Unit
}
