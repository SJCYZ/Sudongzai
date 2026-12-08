package com.endfield.combatassist.input

/**
 * Abstract touch injection backend supporting multi-slot concurrent touch operations.
 * Slot convention:
 *   0: Dodge (high priority)
 *   1: Combo (high priority)
 *   2: Skill / Switch / Lock
 *   3: Ultimate long-press (dedicated so it never blocks P0/P1!)
 *   4: Basic Attack hold (optional)
 *   5: Touch Test Pad / misc
 */
interface TouchBackend {
    val name: String

    /**
     * True when the backend can maintain a continuous [down] hold on one slot (e.g. basic attack)
     * while concurrently injecting [tap] gestures on other slots (Root uinput & Shizuku multi-pointer).
     * Single-gesture backends (Android AccessibilityService) override this to false so [CombatEngine]
     * drives basic attack via non-blocking periodic tap pulses between higher-priority actions.
     */
    val supportsConcurrentHold: Boolean
        get() = true

    suspend fun start(): Result<Unit>
    fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int)
    fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int)
    fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int)
    fun up(slot: Int)
    fun releaseAll()
    fun isAlive(): Boolean
    fun stop()
}

class NoOpTouchBackend : TouchBackend {
    override val name: String = "VisualOnly"
    override suspend fun start(): Result<Unit> = Result.success(Unit)
    override fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int) {}
    override fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {}
    override fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {}
    override fun up(slot: Int) {}
    override fun releaseAll() {}
    override fun isAlive(): Boolean = true
    override fun stop() {}
}
