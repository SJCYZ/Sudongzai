package com.endfield.combatassist.engine

import com.endfield.combatassist.input.TouchBackend
import com.endfield.combatassist.model.ButtonKey
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.CombatConfig
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.model.DetectionLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class CombatEngineTest {

    private class RecordingBackend : TouchBackend {
        data class TapRecord(val slot: Int, val nx: Float, val ny: Float, val durationMs: Int, val rot: Int)
        val taps = mutableListOf<TapRecord>()
        val ups = mutableListOf<Int>()
        var releaseAllCount = 0

        override val name = "Recording"
        override suspend fun start() = Result.success(Unit)
        override fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int) {
            taps.add(TapRecord(slot, nx, ny, durationMs, rotationDeg))
        }
        override fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {}
        override fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {}
        override fun up(slot: Int) { ups.add(slot) }
        override fun releaseAll() { releaseAllCount++ }
        override fun isAlive() = true
        override fun stop() {}
    }

    private fun box(label: DetectionLabel, cx: Float, cy: Float) =
        DetectionBox(label, 0.9f, cx - 0.02f, cy - 0.02f, cx + 0.02f, cy + 0.02f)

    @Test
    fun `concurrent dodge and accumulating power fires dodge first then break skill after recovery`() {
        var now = 5_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(
            reserveSkillLevel = 1,
            jitterPx = 0,
            tapJitterMs = 0,
        )

        val pSwitch1 = cal.resolvedPointOf(ButtonKey.SWITCH_1, 2400, 1080)
        val frame = listOf(
            box(DetectionLabel.CHARACTER_SELECT, pSwitch1.nx, pSwitch1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, pSwitch1.nx, pSwitch1.ny),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_DODGE, 0.2f, 0.3f),
            box(DetectionLabel.ENEMY_ACCUMULATING_POWER, 0.5f, 0.4f),
        )

        // Frame 1: only dodge fires, never simultaneous skill
        val out1 = engine.step(frame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(CombatState.COMBAT, out1.state)
        assertEquals(listOf("闪避"), out1.triggeredActions)
        assertEquals(1, backend.taps.size)
        assertEquals(CombatEngine.SLOT_DODGE, backend.taps[0].slot)
        assertNotNull(out1.lastTapPoint)

        // Within dodge recovery window (<260ms): wait without eating break signal
        now += 150L
        val outMid = engine.step(frame, 2400, 1080, 90, cfg, cal, backend)
        assertTrue(outMid.triggeredActions.isEmpty())
        assertEquals(1, backend.taps.size)

        // After dodge recovery (>=260ms): automatically fires break power skill
        now += 150L
        val noDodgeFrame = frame.filterNot { it.label == DetectionLabel.ENEMY_DODGE }
        val out2 = engine.step(noDodgeFrame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("打断蓄力(技1)"), out2.triggeredActions)
        assertEquals(2, backend.taps.size)
        assertEquals(CombatEngine.SLOT_SKILL, backend.taps[1].slot)
    }

    @Test
    fun `reserveSkillLevel keeps last energy bar available for immediate break power`() {
        var now = 10_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(
            reserveSkillLevel = 1,
            jitterPx = 0,
            tapJitterMs = 0,
        )

        val twoEnergyFrame = listOf(
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.49f, 0.88f),
            box(DetectionLabel.ENEMY_LOCKED, 0.5f, 0.4f),
        )

        // With 2 bars and reserve=1, casts 1 normal skill
        val out1 = engine.step(twoEnergyFrame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("战技1"), out1.triggeredActions)

        // 200ms later: HUD updated to 1 bar, enemy accumulates power -> reserved 1 bar still breaks power!
        now += 200L
        val oneEnergyAccumFrame = listOf(
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_ACCUMULATING_POWER, 0.5f, 0.4f),
        )
        val out2 = engine.step(oneEnergyAccumFrame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("打断蓄力(技2)"), out2.triggeredActions)
        assertEquals(2, backend.taps.size)
    }

    @Test
    fun `ultimate hold protects 1500ms press from same-button short skill taps`() {
        var now = 20_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(
            reserveSkillLevel = 0,
            ultimateHoldMs = 1500L,
            jitterPx = 0,
            tapJitterMs = 0,
        )

        val pSkill2 = cal.resolvedPointOf(ButtonKey.SKILL_2, 2400, 1080)
        val ultAndEnergyFrame = listOf(
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.49f, 0.88f),
            box(DetectionLabel.END_SKILL_FULL_ADB, pSkill2.nx, pSkill2.ny),
            box(DetectionLabel.ENEMY_LOCKED, 0.5f, 0.4f),
        )

        val out1 = engine.step(ultAndEnergyFrame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("终结技2"), out1.triggeredActions)
        assertEquals(1, backend.taps.size)
        assertEquals(CombatEngine.SLOT_ULTIMATE, backend.taps[0].slot)
        assertEquals(1500, backend.taps[0].durationMs)

        // 600ms into ultimate hold: no skill or other tap should interrupt the hold
        now += 600L
        val outHold = engine.step(ultAndEnergyFrame, 2400, 1080, 90, cfg, cal, backend)
        assertTrue(outHold.triggeredActions.isEmpty())
        assertEquals("释放终结技长按中", outHold.statusText)
        assertEquals(1, backend.taps.size)
    }

    @Test
    fun `characterCount grows monotonically and missing CharacterSelect does not stall combat`() {
        var now = 30_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(jitterPx = 0, tapJitterMs = 0)

        // Frame 1: only 1 operator detected initially
        val p1 = cal.resolvedPointOf(ButtonKey.SWITCH_1, 2400, 1080)
        val frame1 = listOf(
            box(DetectionLabel.CHARACTER_SELECT, p1.nx, p1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, p1.nx, p1.ny),
            box(DetectionLabel.ENERGY_LEVEL_EMPTY, 0.43f, 0.88f),
        )
        val out1 = engine.step(frame1, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(CombatState.COMBAT, out1.state)
        assertEquals(1, out1.characterCount)

        // Frame 2..3: 4 operators appear consistently across 2 frames -> characterCount updates to 4
        now += 60L
        val p2 = cal.resolvedPointOf(ButtonKey.SWITCH_2, 2400, 1080)
        val p3 = cal.resolvedPointOf(ButtonKey.SWITCH_3, 2400, 1080)
        val p4 = cal.resolvedPointOf(ButtonKey.SWITCH_4, 2400, 1080)
        val frame2 = listOf(
            box(DetectionLabel.CHARACTER_SELECT, p1.nx, p1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, p1.nx, p1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, p2.nx, p2.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, p3.nx, p3.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, p4.nx, p4.ny),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.49f, 0.88f),
        )
        engine.step(frame2, 2400, 1080, 90, cfg, cal, backend)
        now += 60L
        val out3 = engine.step(frame2, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(CombatState.COMBAT, out3.state)
        assertEquals(4, out3.characterCount)

        // Frames without CHARACTER_SELECT but with active combat signal remain in COMBAT (never PAUSED)
        repeat(4) {
            now += 60L
            val jittered = listOf(
                box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
                box(DetectionLabel.ENEMY_ACCUMULATING_POWER, 0.5f, 0.4f),
            )
            val out = engine.step(jittered, 2400, 1080, 90, cfg, cal, backend)
            assertFalse(out.state == CombatState.PAUSED)
            assertEquals(CombatState.COMBAT, out.state)
        }
    }

    @Test
    fun `accumulating power falls back to dodge when out of energy or unbroken after skill`() {
        var now = 40_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(reserveSkillLevel = 1, jitterPx = 0, tapJitterMs = 0)

        // Part A: no SP (ENERGY_LEVEL_EMPTY), enemy accumulates power >= 260ms -> fallback dodge fires
        val emptyEnergyAccum = listOf(
            box(DetectionLabel.ENERGY_LEVEL_EMPTY, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_ACCUMULATING_POWER, 0.50f, 0.42f),
        )
        engine.step(emptyEnergyAccum, 2400, 1080, 90, cfg, cal, backend)
        now += 280L
        val outNoSp = engine.step(emptyEnergyAccum, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("闪避(蓄力兜底)"), outNoSp.triggeredActions)

        // Gap > 400ms (2 clean frames to flush recentFrames(2) break window), then Part B:
        // has SP -> skill break fires first, super-armor boss keeps charging >= 380ms -> fallback dodge fires
        now += 450L
        val gapClearFrame = listOf(box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f))
        engine.step(gapClearFrame, 2400, 1080, 90, cfg, cal, backend)
        now += 450L
        engine.step(gapClearFrame, 2400, 1080, 90, cfg, cal, backend)

        now += 50L
        val fullEnergyAccum = listOf(
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_ACCUMULATING_POWER, 0.50f, 0.42f),
        )
        val outBreak = engine.step(fullEnergyAccum, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("打断蓄力(技1)"), outBreak.triggeredActions)

        now += 200L
        engine.step(fullEnergyAccum, 2400, 1080, 90, cfg, cal, backend)
        now += 200L
        val outSuperArmor = engine.step(fullEnergyAccum, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("闪避(蓄力兜底)"), outSuperArmor.triggeredActions)
    }

    @Test
    fun `dodge preempts active ultimate hold and releases ultimate slot`() {
        var now = 50_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(ultimateHoldMs = 1500L, jitterPx = 0, tapJitterMs = 0)

        val pSkill2 = cal.resolvedPointOf(ButtonKey.SKILL_2, 2400, 1080)
        val ultFrame = listOf(
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.END_SKILL_FULL_ADB, pSkill2.nx, pSkill2.ny),
            box(DetectionLabel.ENEMY_LOCKED, 0.5f, 0.4f),
        )
        val outUlt = engine.step(ultFrame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("终结技2"), outUlt.triggeredActions)

        now += 400L
        val threatFrame = ultFrame + box(DetectionLabel.ENEMY_DODGE, 0.25f, 0.45f)
        val outDodge = engine.step(threatFrame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("闪避"), outDodge.triggeredActions)
        assertTrue(CombatEngine.SLOT_ULTIMATE in backend.ups)
        assertEquals(CombatEngine.SLOT_DODGE, backend.taps.last().slot)
    }

    @Test
    fun `dodge retries once after 170ms only if EnemyDodge remains live`() {
        var now = 60_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(dodgeCooldownMs = 260L, jitterPx = 0, tapJitterMs = 0)

        val dodgeFrame = listOf(
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_DODGE, 0.22f, 0.50f),
        )
        val out1 = engine.step(dodgeFrame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("闪避"), out1.triggeredActions)

        // At +180ms with live ENEMY_DODGE -> insurance retry fires once
        now += 180L
        val outRetry = engine.step(dodgeFrame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("闪避(补发)"), outRetry.triggeredActions)

        // Second scenario: if ENEMY_DODGE disappeared by +180ms, no retry fires
        now += 1000L
        val out2 = engine.step(dodgeFrame, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("闪避"), out2.triggeredActions)
        now += 180L
        val cleanFrame = listOf(box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f))
        val outNoRetry = engine.step(cleanFrame, 2400, 1080, 90, cfg, cal, backend)
        assertTrue(outNoRetry.triggeredActions.isEmpty())
    }

    @Test
    fun `unlimited combatFps returns zero recommendedDelayMs`() {
        var now = 70_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val frame = listOf(
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_LOCKED, 0.5f, 0.4f),
        )

        val outUnlimited = engine.step(frame, 2400, 1080, 90, CombatConfig(combatFps = 0), cal, backend)
        assertEquals(CombatState.COMBAT, outUnlimited.state)
        assertEquals(0L, outUnlimited.recommendedDelayMs)

        now += 10L
        val out120 = engine.step(frame, 2400, 1080, 90, CombatConfig(combatFps = 120), cal, backend)
        assertEquals(CombatState.COMBAT, out120.state)
        assertEquals(8L, out120.recommendedDelayMs)
    }

    @Test
    fun `reset requires fresh combat evidence before dispatching again`() {
        var now = 4000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now })
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig()
        engine.step(listOf(box(DetectionLabel.ENEMY_DODGE, 0.1f, 0.3f)), 1920, 1080, 90, cfg, cal, backend)
        assertEquals(1, backend.taps.size)
        engine.reset(backend)
        now += 400L
        val step = engine.step(emptyList(), 1920, 1080, 90, cfg, cal, backend)
        assertEquals(CombatState.IDLE, step.state)
        assertTrue(step.triggeredActions.isEmpty())
        assertEquals(1, backend.taps.size)
    }
}
