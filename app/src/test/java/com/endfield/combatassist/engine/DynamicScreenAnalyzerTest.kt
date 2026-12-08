package com.endfield.combatassist.engine

import com.endfield.combatassist.model.ButtonKey
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.model.DetectionLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DynamicScreenAnalyzerTest {

    private fun box(label: DetectionLabel, cx: Float, cy: Float, w: Float = 0.03f, h: Float = 0.04f) =
        DetectionBox(label, 0.9f, cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)

    @Test
    fun `resolves end skill ready slots via nearest calibrated skill anchor on 20_9 layout`() {
        // Custom 20:9 calibration shifted relative to 16:9 defaults
        val cal = CalibrationProfile()
            .withPoint(ButtonKey.SKILL_1, 0.70f, 0.85f)
            .withPoint(ButtonKey.SKILL_2, 0.72f, 0.70f)
            .withPoint(ButtonKey.SKILL_3, 0.78f, 0.58f)
            .withPoint(ButtonKey.SKILL_4, 0.86f, 0.55f)

        var t = 1000L
        val analyzer = DynamicScreenAnalyzer { t }

        repeat(3) {
            t += 50L
            analyzer.pushFrame(
                listOf(
                    box(DetectionLabel.END_SKILL_FULL_ADB, 0.725f, 0.71f), // slot 2
                    box(DetectionLabel.END_SKILL_FULL_ADB, 0.855f, 0.54f), // slot 4
                )
            )
        }

        assertEquals(listOf(2, 4), analyzer.getEndSkillReadySlots(unusedOnly = false, calibration = cal))
        analyzer.markLabelUsed(DetectionLabel.END_SKILL_FULL_ADB)
        assertTrue(analyzer.getEndSkillReadySlots(unusedOnly = true, calibration = cal).isEmpty())
    }

    @Test
    fun `clusters energy bars horizontally regardless of aspect ratio`() {
        var t = 1000L
        val analyzer = DynamicScreenAnalyzer { t }
        repeat(3) {
            t += 40L
            analyzer.pushFrame(
                listOf(
                    box(DetectionLabel.ENERGY_LEVEL_FULL, 0.42f, 0.88f),
                    box(DetectionLabel.ENERGY_LEVEL_FULL, 0.425f, 0.88f), // duplicate detection in same bar
                    box(DetectionLabel.ENERGY_LEVEL_FULL, 0.48f, 0.88f),
                )
            )
        }
        assertEquals(2, analyzer.getEnergyLevel(unusedOnly = false))
    }

    @Test
    fun `dodge compat mode ignores center zone EnemyDodge but keeps ground dodge`() {
        val analyzer = DynamicScreenAnalyzer { 1000L }
        analyzer.pushFrame(listOf(box(DetectionLabel.ENEMY_DODGE, 0.50f, 0.55f)))
        assertTrue(analyzer.shouldDodge(compatMode = false))
        assertFalse(analyzer.shouldDodge(compatMode = true))

        analyzer.pushFrame(listOf(box(DetectionLabel.ENEMY_ATTACK_GROUND_DODGE, 0.50f, 0.55f)))
        assertTrue(analyzer.shouldDodge(compatMode = true))
    }

    @Test
    fun `right-edge adaptive calibration scales cleanly to 20_9 while preserving custom overrides`() {
        val cal = CalibrationProfile()
        // At 16:9, resolvedPointOf equals default 1280x720 normalized position
        val skill1_16_9 = cal.resolvedPointOf(ButtonKey.SKILL_1, 1920, 1080)
        assertEquals(926f / 1280f, skill1_16_9.nx, 1e-4f)
        assertEquals(629f / 720f, skill1_16_9.ny, 1e-4f)

        // At 20:9 (2400x1080), right-edge anchored SKILL_1 shifts right from 0.7234 to 0.77875
        val skill1_20_9 = cal.resolvedPointOf(ButtonKey.SKILL_1, 2400, 1080)
        assertEquals(0.77875f, skill1_20_9.nx, 1e-4f)
        assertEquals(629f / 720f, skill1_20_9.ny, 1e-4f)

        // Once user manually calibrates a key, resolvedPointOf returns user coordinates verbatim
        val custom = cal.withPoint(ButtonKey.SKILL_1, 0.74f, 0.85f)
        val kept = custom.resolvedPointOf(ButtonKey.SKILL_1, 2400, 1080)
        assertEquals(0.74f, kept.nx, 1e-5f)
        assertEquals(0.85f, kept.ny, 1e-5f)
    }

    @Test
    fun `accumulating power triggers swiftly and combat entry works on immediate signals`() {
        var t = 2000L
        val analyzer = DynamicScreenAnalyzer { t }

        // Frame 1: only ENEMY_ACCUMULATING_POWER appears immediately without waiting for 5-frame energy vote
        analyzer.pushFrame(listOf(box(DetectionLabel.ENEMY_ACCUMULATING_POWER, 0.50f, 0.42f)))
        assertTrue(analyzer.isInCombatEntry())
        assertTrue(analyzer.isEnemyAccumulatingPower(unusedOnly = false))
        assertTrue(analyzer.isInFightHud())

        // Frame 2: transient occlusion frame still keeps 2-frame accumulating power signal alive
        t += 50L
        analyzer.pushFrame(listOf(box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f)))
        assertTrue(analyzer.isEnemyAccumulatingPower(unusedOnly = false))
    }

    @Test
    fun `dodge compat mode stays true when off-center EnemyDodge coexists with center VFX`() {
        val analyzer = DynamicScreenAnalyzer { 1000L }
        analyzer.pushFrame(
            listOf(
                box(DetectionLabel.ENEMY_DODGE, 0.50f, 0.55f),
                box(DetectionLabel.ENEMY_DODGE, 0.22f, 0.45f),
            )
        )
        assertTrue(analyzer.hasUnconsumedImmediateDodge(compatMode = true))
        assertTrue(analyzer.shouldDodge(compatMode = true))
    }

    @Test
    fun `unconsumed immediate dodge survives transient occlusion within 180ms window`() {
        var t = 1000L
        val analyzer = DynamicScreenAnalyzer { t }
        analyzer.pushFrame(listOf(box(DetectionLabel.ENEMY_DODGE, 0.25f, 0.50f)))
        assertTrue(analyzer.hasUnconsumedImmediateDodge(compatMode = false))

        t += 120L
        analyzer.pushFrame(listOf(box(DetectionLabel.ENERGY_LEVEL_FULL, 0.43f, 0.88f)))
        assertTrue(analyzer.hasUnconsumedImmediateDodge(compatMode = false))

        t += 100L // total 220ms > 180ms
        assertFalse(analyzer.hasUnconsumedImmediateDodge(compatMode = false))

        analyzer.pushFrame(listOf(box(DetectionLabel.ENEMY_DODGE, 0.25f, 0.50f)))
        analyzer.consumeImmediateDodgeSignals()
        assertFalse(analyzer.hasUnconsumedImmediateDodge(compatMode = false))
    }

    @Test
    fun `ground charging triggers maturity dodge after 450ms across 3 frames`() {
        var t = 5000L
        val analyzer = DynamicScreenAnalyzer { t }
        repeat(3) { idx ->
            if (idx > 0) t += 240L
            analyzer.pushFrame(listOf(box(DetectionLabel.ENEMY_ATTACK_GROUND_CHARGING, 0.50f, 0.50f)))
        }
        assertTrue(analyzer.shouldDodgeGroundCharging())
        assertTrue(analyzer.shouldDodge(compatMode = true))
        analyzer.markGroundChargingDodged()
        assertFalse(analyzer.shouldDodgeGroundCharging())
    }

    @Test
    fun `long enemy and transient dodge windows survive eviction of detailed frames`() {
        var now = 1000L
        val analyzer = DynamicScreenAnalyzer { now }
        analyzer.pushFrame(listOf(
            box(DetectionLabel.ENEMY_TARGET, 0.1f, 0.1f),
            box(DetectionLabel.ENEMY_DODGE, 0.1f, 0.2f),
        ))
        repeat(16) {
            now += 10
            analyzer.pushFrame(emptyList())
        }
        assertEquals(5, analyzer.frameCount())
        assertTrue(analyzer.hasUnconsumedImmediateDodge(compatMode = true))
        analyzer.consumeImmediateDodgeSignals()
        assertFalse(analyzer.hasUnconsumedImmediateDodge(compatMode = true))
        now = 6000L
        assertTrue(analyzer.hasAnyEnemySignal())
        now++
        assertFalse(analyzer.hasAnyEnemySignal())
    }

    @Test
    fun `compatibility mode excludes a centered dodge after the frame is evicted`() {
        var now = 1000L
        val analyzer = DynamicScreenAnalyzer { now }
        analyzer.pushFrame(listOf(box(DetectionLabel.ENEMY_DODGE, 0.5f, 0.5f)))
        repeat(6) {
            now += 10L
            analyzer.pushFrame(emptyList())
        }
        assertTrue(analyzer.hasUnconsumedImmediateDodge(compatMode = false))
        assertFalse(analyzer.hasUnconsumedImmediateDodge(compatMode = true))
        analyzer.clear()
        assertFalse(analyzer.hasAnyEnemySignal())
        assertFalse(analyzer.hasUnconsumedImmediateDodge(compatMode = false))
    }

    @Test
    fun `always-on MENU_LIST and MENU_OPERATORS do not block combat and non-ROI CHARACTER_LEVEL is ignored`() {
        var now = 2000L
        val analyzer = DynamicScreenAnalyzer { now }
        repeat(3) {
            now += 50L
            analyzer.pushFrame(
                listOf(
                    box(DetectionLabel.MENU_LIST, 0.05f, 0.06f),
                    box(DetectionLabel.MENU_OPERATORS, 0.90f, 0.06f),
                    // Stray digits near top-left floating pill (outside operator card zones)
                    box(DetectionLabel.CHARACTER_LEVEL, 0.14f, 0.18f),
                    box(DetectionLabel.ENERGY_LEVEL_FULL, 0.44f, 0.88f),
                ),
            )
        }
        assertFalse("Stray CHARACTER_LEVEL outside operator strip must be ignored", analyzer.hasCharacterLevel())
        assertTrue("Combat entry must succeed even with MENU_LIST/MENU_OPERATORS visible", analyzer.isInCombatEntry())
        assertTrue("Fight HUD must remain active with MENU_LIST/MENU_OPERATORS visible", analyzer.isInFightHud())

        // Genuine out-of-combat CHARACTER_LEVEL inside mobile top-right operator strip IS recognized
        repeat(3) {
            now += 50L
            analyzer.pushFrame(
                listOf(box(DetectionLabel.CHARACTER_LEVEL, 0.82f, 0.16f)),
            )
        }
        assertTrue(analyzer.hasCharacterLevel())

        // Stray ENERGY_LEVEL_EMPTY outside bottom-center energy ROI (e.g. top-left overlay region) never fakes energy=0
        val cleanAnalyzer = DynamicScreenAnalyzer { now }
        repeat(3) {
            now += 50L
            cleanAnalyzer.pushFrame(
                listOf(box(DetectionLabel.ENERGY_LEVEL_EMPTY, 0.10f, 0.16f)),
            )
        }
        assertEquals(-1, cleanAnalyzer.getEnergyLevel(unusedOnly = false))
        assertFalse(cleanAnalyzer.isInCombatEntry())
    }

    @Test
    fun `tablet 4_3 width-scaling, ROTATION_270 right-cutout 4-operator clustering, and Slot 4 ADB ultimate offset work accurately`() {
        val cal = CalibrationProfile()
        // 4:3 tablet (2048x1536): width-scaled nx matches 1280x720 default nx, bottom-anchored ny shifts toward bottom
        val skill1Tablet = cal.resolvedPointOf(ButtonKey.SKILL_1, 2048, 1536)
        assertEquals(926f / 1280f, skill1Tablet.nx, 1e-4f)
        assertTrue("4:3 bottom-anchored SKILL_1 ny (${skill1Tablet.ny}) must sit lower than 16:9 (${629f / 720f})", skill1Tablet.ny > 629f / 720f)

        // ROTATION_270 20:9 phone (2400x1080) with 120px right camera cutout shifting all 4 operator cards left by 0.05 nx:
        var now = 3000L
        val analyzer = DynamicScreenAnalyzer { now }
        val cutoutShift = 0.05f
        val s1 = cal.resolvedPointOf(ButtonKey.SWITCH_1, 2400, 1080)
        val s2 = cal.resolvedPointOf(ButtonKey.SWITCH_2, 2400, 1080)
        val s3 = cal.resolvedPointOf(ButtonKey.SWITCH_3, 2400, 1080)
        val s4 = cal.resolvedPointOf(ButtonKey.SWITCH_4, 2400, 1080)
        // Also shift Slot 4's END_SKILL_FULL_ADB badge left by -40px (720p) + 45px safe inset = -85px in 720p (-0.118 * H)
        val k4 = cal.resolvedPointOf(ButtonKey.SKILL_4, 2400, 1080)
        val shiftedSlot4UltNx = k4.nx - (85f / 720f) * (1080f / 2400f)

        repeat(3) {
            now += 50L
            analyzer.pushFrame(
                listOf(
                    box(DetectionLabel.CHARACTER_HEALTH_NORMAL, s1.nx - cutoutShift, s1.ny),
                    box(DetectionLabel.CHARACTER_HEALTH_NORMAL, s2.nx - cutoutShift, s2.ny),
                    box(DetectionLabel.CHARACTER_DIED, s3.nx - cutoutShift, s3.ny),
                    box(DetectionLabel.CHARACTER_HEALTH_NORMAL, s4.nx - cutoutShift, s4.ny),
                    box(DetectionLabel.END_SKILL_FULL_ADB, shiftedSlot4UltNx, k4.ny),
                ),
            )
        }

        assertEquals("Right-cutout shifted 4-operator strip must still report all 4 operators", 4, analyzer.estimateCharacterCount(cal, 2400, 1080))
        assertEquals(listOf(3), analyzer.getDiedSlots(cal, 2400, 1080))
        assertEquals(listOf(1, 2, 4), analyzer.getHealthNormalSlots(cal, 2400, 1080))
        assertEquals("Left-shifted Slot 4 END_SKILL_FULL_ADB must bind to Slot 4, not Slot 3", listOf(4), analyzer.getEndSkillReadySlots(false, cal, 2400, 1080))
    }
}
