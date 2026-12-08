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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPOutputStream
import kotlin.random.Random

class CombatEngineTest {

    private class RecordingBackend(
        override val supportsConcurrentHold: Boolean = true,
    ) : TouchBackend {
        data class TapRecord(val slot: Int, val nx: Float, val ny: Float, val durationMs: Int, val rot: Int)
        val taps = mutableListOf<TapRecord>()
        val downs = mutableListOf<Int>()
        val ups = mutableListOf<Int>()
        var releaseAllCount = 0

        override val name = "Recording"
        override suspend fun start() = Result.success(Unit)
        override fun tap(slot: Int, nx: Float, ny: Float, durationMs: Int, rotationDeg: Int) {
            taps.add(TapRecord(slot, nx, ny, durationMs, rotationDeg))
        }
        override fun down(slot: Int, nx: Float, ny: Float, rotationDeg: Int) { downs.add(slot) }
        override fun move(slot: Int, nx: Float, ny: Float, rotationDeg: Int) {}
        override fun up(slot: Int) { ups.add(slot) }
        override fun releaseAll() { releaseAllCount++ }
        override fun isAlive() = true
        override fun stop() {}
    }

    private fun encodeShareCode(json: String): String {
        val bos = ByteArrayOutputStream()
        GZIPOutputStream(bos).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bos.toByteArray())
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

    @Test
    fun `top-bar MENU_LIST and MENU_OPERATORS never block or pause combat while HUD disappearance pauses and releases attack`() {
        var now = 80_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(enableAttack = true, reserveSkillLevel = 0, jitterPx = 0, tapJitterMs = 0)

        val p1 = cal.resolvedPointOf(ButtonKey.SWITCH_1, 2400, 1080)
        // MENU_LIST and MENU_OPERATORS are always-on top-bar HUD icons in live Endfield combat
        val liveHudWithMenuIcons = listOf(
            box(DetectionLabel.MENU_LIST, 0.05f, 0.05f),
            box(DetectionLabel.MENU_OPERATORS, 0.92f, 0.05f),
            box(DetectionLabel.CHARACTER_SELECT, p1.nx, p1.ny),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
        )
        // Enters COMBAT immediately (never stuck in IDLE!) and stays in COMBAT across consecutive frames
        val out1 = engine.step(liveHudWithMenuIcons, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(CombatState.COMBAT, out1.state)
        assertTrue(CombatEngine.SLOT_ATTACK in backend.downs)

        repeat(3) {
            now += 60L
            val outNext = engine.step(liveHudWithMenuIcons, 2400, 1080, 90, cfg, cal, backend)
            assertEquals("Always-on HUD menu shortcut icons must never force PAUSED", CombatState.COMBAT, outNext.state)
        }

        // Now an ultimate cutscene / real full-screen menu hides all combat HUD elements across the 5-frame voting window -> PAUSED + release SLOT_ATTACK
        var outPaused = out1
        repeat(5) {
            now += 60L
            outPaused = engine.step(emptyList(), 2400, 1080, 90, cfg, cal, backend)
        }
        assertEquals(CombatState.PAUSED, outPaused.state)
        assertTrue(CombatEngine.SLOT_ATTACK in backend.ups)
        assertTrue(outPaused.triggeredActions.isEmpty())
    }

    @Test
    fun `endaxis dodge preemption keeps ultimate queued and retries immediately after recovery`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                {
                  "id": "sc_ult_retry",
                  "name": "UltRetry",
                  "battle": { "simulationRange": { "endFrame": 120 } },
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "u1",
                          "source": { "skillGroupKey": "ultimate", "skillKey": "op1_ult", "action": "ultimate" },
                          "placement": { "startFrame": 0 }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        var now = 90_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(
            enableEndAxis = true,
            endAxisShareCode = encodeShareCode(projectJson),
            skipComboCooldown = true,
            ultimateHoldMs = 1500L,
            dodgeCooldownMs = 260L,
            jitterPx = 0,
            tapJitterMs = 0,
        )

        val pSwitch1 = cal.resolvedPointOf(ButtonKey.SWITCH_1, 2400, 1080)
        val pSkill1 = cal.resolvedPointOf(ButtonKey.SKILL_1, 2400, 1080)
        val ultReadyFrame = listOf(
            box(DetectionLabel.CHARACTER_SELECT, pSwitch1.nx, pSwitch1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, pSwitch1.nx, pSwitch1.ny),
            box(DetectionLabel.END_SKILL_FULL_ADB, pSkill1.nx, pSkill1.ny),
            box(DetectionLabel.ENEMY_LOCKED, 0.5f, 0.4f),
        )

        // Frame 1 detects party=1, selects scenario, and immediately begins EndAxis ultimate hold
        val outUlt1 = engine.step(ultReadyFrame, 2400, 1080, 90, cfg, cal, backend)
        assertTrue("Expected EndAxis ultimate on frame 1, got ${outUlt1.triggeredActions}", outUlt1.triggeredActions.any { it.contains("终结技1") })

        // 300ms into hold: dodge preempts ultimate -> SLOT_ULTIMATE released and ultimate NOT lost from timeline
        now += 300L
        val outDodge = engine.step(ultReadyFrame + box(DetectionLabel.ENEMY_DODGE, 0.2f, 0.4f), 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("闪避"), outDodge.triggeredActions)
        assertTrue(CombatEngine.SLOT_ULTIMATE in backend.ups)

        // 300ms after dodge (>260ms recovery): EndAxis retries the SAME ultimate cleanly instead of dropping it
        now += 300L
        val outUltRetry = engine.step(ultReadyFrame, 2400, 1080, 90, cfg, cal, backend)
        assertTrue("Expected preempted EndAxis ultimate to retry, got ${outUltRetry.triggeredActions}", outUltRetry.triggeredActions.any { it.contains("终结技1") })
    }

    @Test
    fun `endaxis stall timeout skips unready head action instead of deadlocking`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                {
                  "id": "sc_stall",
                  "name": "StallRecovery",
                  "battle": { "simulationRange": { "endFrame": 120 } },
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "s1",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "op1_skill", "action": "battleSkill" },
                          "placement": { "startFrame": 0 }
                        },
                        {
                          "id": "s2",
                          "source": { "skillGroupKey": "stanceTermination", "skillKey": "op1_free", "action": "stanceTermination" },
                          "placement": { "startFrame": 1 }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        var now = 100_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(
            enableEndAxis = true,
            endAxisShareCode = encodeShareCode(projectJson),
            skipComboCooldown = true,
            jitterPx = 0,
            tapJitterMs = 0,
        )

        val pSwitch1 = cal.resolvedPointOf(ButtonKey.SWITCH_1, 2400, 1080)
        // Energy stays empty so normal battleSkill s1 can never fire -> must stall-timeout after 3500ms and fire free s2
        val noEnergyFrame = listOf(
            box(DetectionLabel.CHARACTER_SELECT, pSwitch1.nx, pSwitch1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, pSwitch1.nx, pSwitch1.ny),
            box(DetectionLabel.ENERGY_LEVEL_EMPTY, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_LOCKED, 0.5f, 0.4f),
        )

        engine.step(noEnergyFrame, 2400, 1080, 90, cfg, cal, backend)
        now += 50L
        val wait1 = engine.step(noEnergyFrame, 2400, 1080, 90, cfg, cal, backend)
        assertTrue(wait1.triggeredActions.isEmpty())

        // Advance past DEFAULT_SKILL_STALL_TIMEOUT_MS (3500ms)
        now += 3_600L
        val recovered = engine.step(noEnergyFrame, 2400, 1080, 90, cfg, cal, backend)
        assertTrue("Expected stalled skill to be skipped", recovered.statusText.contains("跳过"))

        // Next frame executes the subsequent noEnergyCost action without deadlock
        now += 100L
        val outFree = engine.step(noEnergyFrame, 2400, 1080, 90, cfg, cal, backend)
        assertTrue("Expected second action to execute after stall recovery, got ${outFree.triggeredActions}", outFree.triggeredActions.any { it.contains("战技1") })
    }

    @Test
    fun `casting slot 1 ultimate leaves slot 2 ultimate ready and energy 1 to 0 clears immediately`() {
        var now = 110_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val cal = CalibrationProfile()
        val pSkill1 = cal.resolvedPointOf(ButtonKey.SKILL_1, 2400, 1080)
        val pSkill2 = cal.resolvedPointOf(ButtonKey.SKILL_2, 2400, 1080)

        analyzer.pushFrame(
            listOf(
                box(DetectionLabel.END_SKILL_FULL_ADB, pSkill1.nx, pSkill1.ny),
                box(DetectionLabel.END_SKILL_FULL_ADB, pSkill2.nx, pSkill2.ny),
                box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            ),
        )
        assertEquals(listOf(1, 2), analyzer.getEndSkillReadySlots(unusedOnly = true, cal, 2400, 1080))
        assertEquals(1, analyzer.getEnergyLevel())

        // Consume slot 1 only -> slot 2 must remain available
        analyzer.markEndSkillSlotUsed(1, cal, 2400, 1080)
        assertEquals(listOf(2), analyzer.getEndSkillReadySlots(unusedOnly = true, cal, 2400, 1080))

        // Next frame has 0 full bars + 1 empty bar -> must immediately report 0 (no ghost bar)
        now += 50L
        analyzer.pushFrame(
            listOf(box(DetectionLabel.ENERGY_LEVEL_EMPTY, 0.43f, 0.88f)),
        )
        assertEquals(0, analyzer.getEnergyLevel())
    }

    @Test
    fun `dead operator is skipped by break-power and EndAxis without deadlocking combo cooldown check`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                {
                  "id": "sc_dead_safe",
                  "name": "SurvivingSquad",
                  "battle": { "simulationRange": { "endFrame": 120 } },
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "s1",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "op1_s", "action": "battleSkill" },
                          "placement": { "startFrame": 0 }
                        }
                      ]
                    },
                    {
                      "skillCasts": [
                        {
                          "id": "s2",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "op2_s", "action": "battleSkill" },
                          "placement": { "startFrame": 30 }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        var now = 120_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val s1 = cal.resolvedPointOf(ButtonKey.SWITCH_1, 2400, 1080)
        val s2 = cal.resolvedPointOf(ButtonKey.SWITCH_2, 2400, 1080)

        // Op 1 is dead (CHARACTER_DIED), Op 2 is alive with combo full and 1 SP bar
        val frameWithDeadOp1 = listOf(
            box(DetectionLabel.CHARACTER_DIED, s1.nx, s1.ny),
            box(DetectionLabel.CHARACTER_SELECT, s2.nx, s2.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, s2.nx, s2.ny),
            box(DetectionLabel.CHARACTER_COMBO_FULL, s2.nx, s2.ny),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_LOCKED, 0.50f, 0.42f),
        )
        val cfg = CombatConfig(
            enableEndAxis = true,
            endAxisShareCode = encodeShareCode(projectJson),
            skipComboCooldown = false,
            jitterPx = 0,
            tapJitterMs = 0,
        )

        // Prime 3 frames so died=[1], comboFull=[2], party=2 settle cleanly
        repeat(3) {
            now += 50L
            engine.step(frameWithDeadOp1, 2400, 1080, 90, cfg, cal, backend)
        }
        // Advance 1.05s to reach Op 2's startFrame=30 (1.0s): Op 1's dead action at frame 0 was auto-skipped and Op 2's skill fires!
        now += 1_050L
        val out = engine.step(frameWithDeadOp1, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(listOf("排轴战技2"), out.triggeredActions)

        // Break-power also skips dead Op 1 and picks surviving Op 2
        now += 700L
        val breakFrame = frameWithDeadOp1 + box(DetectionLabel.ENEMY_ACCUMULATING_POWER, 0.50f, 0.42f)
        val outBreak = engine.step(breakFrame, 2400, 1080, 90, cfg.copy(enableEndAxis = false), cal, backend)
        assertEquals(listOf("打断蓄力(技2)"), outBreak.triggeredActions)
    }

    @Test
    fun `brief VFX HUD dropout stays in COMBAT without releasing attack and target lock respects 1100ms grace`() {
        var now = 130_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()
        val cfg = CombatConfig(enableAttack = true, enableLockTarget = true, jitterPx = 0, tapJitterMs = 0)

        val lockedHud = listOf(
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_BOSS_HEALTH, 0.30f, 0.08f),
            box(DetectionLabel.ENEMY_LOCKED, 0.50f, 0.42f),
        )
        val out1 = engine.step(lockedHud, 2400, 1080, 90, cfg, cal, backend)
        assertEquals(CombatState.COMBAT, out1.state)
        assertTrue(CombatEngine.SLOT_ATTACK in backend.downs)

        // 5 blank frames spanning 120ms (< 280ms PAUSE_CONFIRM_MS) at high FPS: must stay COMBAT and keep attack held!
        repeat(5) {
            now += 24L
            val vfxOut = engine.step(emptyList(), 2400, 1080, 90, cfg, cal, backend)
            assertEquals(CombatState.COMBAT, vfxOut.state)
        }
        assertTrue("Short VFX flash must not release basic attack hold", backend.ups.none { it == CombatEngine.SLOT_ATTACK })

        // Return to HUD with temporary 600ms ENEMY_LOCKED occlusion (< 1100ms grace): must NOT toggle lock OFF!
        now += 500L
        val occludedLockHud = listOf(
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_BOSS_HEALTH, 0.30f, 0.08f),
        )
        val outGrace = engine.step(occludedLockHud, 2400, 1080, 90, cfg, cal, backend)
        assertFalse("Must not re-tap Lock within 1100ms lock-loss confirmation window", "锁定" in outGrace.triggeredActions)
    }

    @Test
    fun `emits EndAxisHudSnapshot only when EndAxis is enabled and tracks live countdown and lookahead`() {
        val projectJson = """
            {
              "kind": "EndaxisProject",
              "fps": 30,
              "scenarios": [
                {
                  "id": "sc_hud",
                  "name": "冰队速切轴",
                  "battle": { "simulationRange": { "endFrame": 180 } },
                  "tracks": [
                    {
                      "skillCasts": [
                        {
                          "id": "s1",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "op1_s", "action": "battleSkill" },
                          "placement": { "startFrame": 0 }
                        }
                      ]
                    },
                    {
                      "skillCasts": [
                        {
                          "id": "s2",
                          "source": { "skillGroupKey": "battleSkill", "skillKey": "op2_s", "action": "battleSkill" },
                          "placement": { "startFrame": 60 }
                        }
                      ]
                    },
                    {
                      "skillCasts": [
                        {
                          "id": "u3",
                          "source": { "skillGroupKey": "ultimate", "skillKey": "op3_u", "action": "ultimate" },
                          "placement": { "startFrame": 120 }
                        }
                      ]
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        var now = 150_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val backend = RecordingBackend()
        val cal = CalibrationProfile()

        // 1. When EndAxis is disabled, endAxisHud must be strictly null
        val freeOut = engine.step(emptyList(), 2400, 1080, 90, CombatConfig(enableEndAxis = false), cal, backend)
        assertNull(freeOut.endAxisHud)

        // 2. Out of combat with EndAxis enabled -> STANDBY snapshot
        val axisCfg = CombatConfig(
            enableEndAxis = true,
            endAxisShareCode = encodeShareCode(projectJson),
            skipComboCooldown = true,
            jitterPx = 0,
            tapJitterMs = 0,
        )
        val idleOut = engine.step(emptyList(), 2400, 1080, 90, axisCfg, cal, backend)
        assertEquals(EndAxisHudPhase.STANDBY, idleOut.endAxisHud?.phase)
        assertEquals(3, idleOut.endAxisHud?.totalSteps)

        // 3. Enter combat with 3 operators (track 3 has no ultimate requirement check failure if Op 3 ult is ready)
        val s1 = cal.resolvedPointOf(ButtonKey.SWITCH_1, 2400, 1080)
        val s2 = cal.resolvedPointOf(ButtonKey.SWITCH_2, 2400, 1080)
        val s3 = cal.resolvedPointOf(ButtonKey.SWITCH_3, 2400, 1080)
        val k3 = cal.resolvedPointOf(ButtonKey.SKILL_3, 2400, 1080)
        val fightFrame = listOf(
            box(DetectionLabel.CHARACTER_SELECT, s1.nx, s1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, s1.nx, s1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, s2.nx, s2.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, s3.nx, s3.ny),
            box(DetectionLabel.END_SKILL_FULL_ADB, k3.nx - 0.025f, k3.ny),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_BOSS_HEALTH, 0.30f, 0.08f),
        )
        repeat(2) {
            now += 40L
            engine.step(fightFrame, 2400, 1080, 90, axisCfg, cal, backend)
        }
        // Advance 500ms after s1 fired at 0.0s: nextAction is Op 2 skill at 2.0s (~1.5s ETA), lookahead is Op 3 ultimate at 4.0s
        now += 500L
        val runningOut = engine.step(fightFrame, 2400, 1080, 90, axisCfg, cal, backend)
        val hud = runningOut.endAxisHud
        assertNotNull(hud)
        assertEquals(EndAxisHudPhase.RUNNING, hud!!.phase)
        assertEquals("冰队速切轴", hud.title)
        assertEquals(1, hud.completedSteps)
        assertEquals(3, hud.totalSteps)
        assertEquals(2, hud.nextAction?.operatorSlot)
        assertFalse(hud.nextAction?.isUltimate == true)
        assertTrue("Expected ~1.5s countdown, got ${hud.nextAction?.etaSec}", hud.nextAction!!.etaSec in 1.2f..1.8f)
        assertEquals(3, hud.upcomingAction?.operatorSlot)
        assertTrue(hud.upcomingAction?.isUltimate == true)
    }

    @Test
    fun `single-gesture accessibility backend pulses periodic basic attacks without blocking skills or ultimate`() {
        var now = 200_000L
        val analyzer = DynamicScreenAnalyzer { now }
        val engine = CombatEngine(analyzer, clockMs = { now }, random = Random(0))
        val a11yBackend = RecordingBackend(supportsConcurrentHold = false)
        val cal = CalibrationProfile()
        val s1 = cal.resolvedPointOf(ButtonKey.SWITCH_1, 2400, 1080)
        val k1 = cal.resolvedPointOf(ButtonKey.SKILL_1, 2400, 1080)
        val pAttack = cal.resolvedPointOf(ButtonKey.ATTACK, 2400, 1080)

        val cfg = CombatConfig(
            enableAttack = true,
            enableSkill = true,
            enableDodge = true,
            enableEndSkill = true,
            reserveSkillLevel = 1,
            ultimateHoldMs = 1500L,
            jitterPx = 0,
            tapJitterMs = 0,
        )

        val idleFightFrame = listOf(
            box(DetectionLabel.CHARACTER_SELECT, s1.nx, s1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, s1.nx, s1.ny),
            box(DetectionLabel.ENERGY_LEVEL_EMPTY, 0.43f, 0.88f),
            box(DetectionLabel.ENEMY_LOCKED, 0.50f, 0.42f),
        )

        // 1. Enter combat on idle tick -> immediately pulses SLOT_ATTACK tap (never persistent down)
        val out1 = engine.step(idleFightFrame, 2400, 1080, 90, cfg, cal, a11yBackend)
        assertTrue("Accessibility mode must not issue persistent down(), got ${a11yBackend.downs}", a11yBackend.downs.isEmpty())
        assertEquals(1, a11yBackend.taps.size)
        assertEquals(CombatEngine.SLOT_ATTACK, a11yBackend.taps[0].slot)
        assertEquals(CombatTimingDefaults.ACCESSIBILITY_ATTACK_TAP_MS, a11yBackend.taps[0].durationMs)
        assertEquals(pAttack.nx, a11yBackend.taps[0].nx, 1e-3f)
        assertTrue(out1.triggeredActions.contains("连点普攻"))

        // 2. Before ACCESSIBILITY_ATTACK_INTERVAL_MS (210ms), does not spam extra taps
        now += 100L
        engine.step(idleFightFrame, 2400, 1080, 90, cfg, cal, a11yBackend)
        assertEquals(1, a11yBackend.taps.size)

        // 3. After 220ms elapsed, pulses next basic attack tap
        now += 120L
        engine.step(idleFightFrame, 2400, 1080, 90, cfg, cal, a11yBackend)
        assertEquals(2, a11yBackend.taps.size)
        assertEquals(CombatEngine.SLOT_ATTACK, a11yBackend.taps[1].slot)

        // 4. When SP exceeds reserve, skill fires FIRST and suppresses basic-attack pulse during SKILL_BUSY_MS
        now += 250L
        val skillReadyFrame = listOf(
            box(DetectionLabel.CHARACTER_SELECT, s1.nx, s1.ny),
            box(DetectionLabel.CHARACTER_HEALTH_NORMAL, s1.nx, s1.ny),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f),
            box(DetectionLabel.ENERGY_LEVEL_FULL, 0.50f, 0.88f),
            box(DetectionLabel.ENEMY_LOCKED, 0.50f, 0.42f),
        )
        engine.step(skillReadyFrame, 2400, 1080, 90, cfg, cal, a11yBackend)
        assertEquals(3, a11yBackend.taps.size)
        assertEquals(CombatEngine.SLOT_SKILL, a11yBackend.taps[2].slot)

        // 5. During ultimate 1.5s hold, basic-attack pulses never interrupt the ultimate
        now += 300L
        val ultReadyFrame = idleFightFrame + box(DetectionLabel.END_SKILL_FULL_ADB, k1.nx - 0.025f, k1.ny)
        repeat(2) {
            now += 30L
            engine.step(ultReadyFrame, 2400, 1080, 90, cfg, cal, a11yBackend)
        }
        val tapsAfterUltStart = a11yBackend.taps.size
        assertEquals(CombatEngine.SLOT_ULTIMATE, a11yBackend.taps.last().slot)
        now += 400L
        engine.step(idleFightFrame, 2400, 1080, 90, cfg, cal, a11yBackend)
        assertEquals("Basic attack pulse must not fire while ultimate hold is active", tapsAfterUltStart, a11yBackend.taps.size)

        // 6. After ultimate hold finishes, periodic basic attack resumes cleanly
        now += 1_300L
        engine.step(idleFightFrame, 2400, 1080, 90, cfg, cal, a11yBackend)
        assertEquals(tapsAfterUltStart + 1, a11yBackend.taps.size)
        assertEquals(CombatEngine.SLOT_ATTACK, a11yBackend.taps.last().slot)
    }
}
