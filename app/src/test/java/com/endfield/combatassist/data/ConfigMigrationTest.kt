package com.endfield.combatassist.data

import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.CombatConfig
import com.endfield.combatassist.model.EndAxisConfig
import com.endfield.combatassist.model.InferenceBackend
import com.endfield.combatassist.model.InputBackendType
import com.endfield.combatassist.model.SkillMode
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigMigrationTest {

    @Test
    fun `migrates legacy v2 flat CombatConfig to v3 nested AppConfig without losing any setting`() {
        val legacy = CombatConfig(
            inputBackend = InputBackendType.ROOT_TOUCH_MIXER,
            inferenceBackend = InferenceBackend.QNN_HTP,
            idleFps = 12,
            combatFps = 0,
            confThreshold = 0.42f,
            enableDodge = true,
            enableDodgeCompat = true,
            dodgeCooldownMs = 220L,
            enableCombo = false,
            comboCooldownMs = 300L,
            enableBreakPower = true,
            enableSkill = true,
            reserveSkillLevel = 2,
            skillMode1 = SkillMode.ONCE,
            skillMode2 = SkillMode.NEVER,
            skillMode3 = SkillMode.CYCLE,
            skillMode4 = SkillMode.ONCE,
            enableEndSkill = false,
            ultimateHoldMs = 1750L,
            enableHealthSwitch = true,
            enableAttack = true,
            enableLockTarget = true,
            enableEndAxis = true,
            endAxisShareCode = "END_AXIS_SAMPLE_CODE",
            skipComboCooldown = true,
            jitterPx = 8,
            tapDurationMs = 64,
            tapJitterMs = 12,
            showDebugBoxes = true,
            forceCombatActive = true,
        )
        val rawV2 = ConfigMigration.json.encodeToString(legacy)

        val migrated = ConfigMigration.decodeAppConfig(
            v3Raw = null,
            v2Raw = rawV2,
            schemaVersion = 2,
            hasExistingModel = true,
        )

        assertEquals(InputBackendType.ROOT_TOUCH_MIXER, migrated.input.backend)
        assertEquals(InferenceBackend.QNN_HTP, migrated.inference.backend)
        assertEquals(0, migrated.inference.combatFps)
        assertEquals(0.42f, migrated.inference.confThreshold, 0.0001f)
        assertEquals(SkillMode.ONCE, migrated.combat.skillMode1)
        assertEquals(SkillMode.NEVER, migrated.combat.skillMode2)
        assertEquals(1750L, migrated.combat.ultimateHoldMs)
        assertTrue(migrated.endAxis.enabled)
        assertEquals("END_AXIS_SAMPLE_CODE", migrated.endAxis.shareCode)
        assertEquals("legacy_default", migrated.endAxis.activeSlotId)
        assertEquals(1, migrated.endAxis.savedSlots.size)
        assertEquals("默认排轴", migrated.endAxis.activeSlot?.name)
        assertTrue(migrated.endAxis.skipComboCooldown)
        assertTrue(migrated.debug.showDebugBoxes)
        assertTrue(migrated.onboarding.completed)
        assertEquals(legacy, migrated.toLegacyCombatConfig())
    }

    @Test
    fun `fresh install defaults to non-root Shizuku and incomplete onboarding`() {
        val fresh = ConfigMigration.decodeAppConfig(
            v3Raw = null,
            v2Raw = null,
            schemaVersion = 0,
            hasExistingModel = false,
        )
        assertEquals(InputBackendType.SHIZUKU_INJECT, fresh.input.backend)
        assertFalse(fresh.onboarding.completed)
        assertFalse(fresh.onboarding.autoSelectedInputBackend)
    }

    @Test
    fun `endaxis preset slots support save, switch, update, rename, delete, cap and v3 round-trip`() {
        var cfg = EndAxisConfig(enabled = true)
        cfg = cfg.saveAsNewSlot(
            id = "slot_ice",
            rawName = "  冰队标准轴\n",
            rawShareCode = " CODE_ICE ",
            skipComboCooldown = false,
            scenarioCount = 2,
            nowMs = 1_000L,
        )
        assertEquals("slot_ice", cfg.activeSlotId)
        assertEquals("CODE_ICE", cfg.shareCode)
        assertEquals("冰队标准轴", cfg.activeSlot?.name)
        assertEquals(2, cfg.activeSlot?.scenarioCount)

        cfg = cfg.saveAsNewSlot(
            id = "slot_fire",
            rawName = "",
            rawShareCode = "CODE_FIRE",
            skipComboCooldown = true,
            scenarioCount = 3,
            nowMs = 2_000L,
        )
        assertEquals("slot_fire", cfg.activeSlotId)
        assertEquals("CODE_FIRE", cfg.shareCode)
        assertTrue(cfg.skipComboCooldown)
        assertEquals("排轴槽位 2", cfg.activeSlot?.name)

        // Switching back restores slot_ice's code and skipComboCooldown
        cfg = cfg.selectSlot("slot_ice")
        assertEquals("slot_ice", cfg.activeSlotId)
        assertEquals("CODE_ICE", cfg.shareCode)
        assertFalse(cfg.skipComboCooldown)

        // Toggling skipComboCooldown syncs into active slot too
        cfg = cfg.withSkipComboCooldown(true, nowMs = 3_000L)
        assertTrue(cfg.skipComboCooldown)
        assertTrue(cfg.activeSlot?.skipComboCooldown == true)

        // Rename & JSON round-trip (backward-compatible v3)
        cfg = cfg.renameSlot("slot_fire", "火队爆发轴", nowMs = 4_000L)
        val encoded = ConfigMigration.json.encodeToString(AppConfig(endAxis = cfg))
        val decoded = ConfigMigration.decodeAppConfig(v3Raw = encoded, v2Raw = null, schemaVersion = 3)
        assertEquals(2, decoded.endAxis.savedSlots.size)
        assertEquals("火队爆发轴", decoded.endAxis.savedSlots[1].name)
        assertEquals("slot_ice", decoded.endAxis.activeSlotId)

        // Deleting active slot clears activeSlotId and shareCode while keeping other slots
        val afterDelete = decoded.endAxis.deleteSlot("slot_ice")
        assertNull(afterDelete.activeSlotId)
        assertEquals("", afterDelete.shareCode)
        assertEquals(1, afterDelete.savedSlots.size)

        // Enforce MAX_SAVED_SLOTS cap
        var capped = EndAxisConfig()
        repeat(EndAxisConfig.MAX_SAVED_SLOTS + 5) { idx ->
            capped = capped.saveAsNewSlot(id = "s$idx", rawName = "槽$idx", rawShareCode = "C$idx")
        }
        assertEquals(EndAxisConfig.MAX_SAVED_SLOTS, capped.savedSlots.size)
    }

    @Test
    fun `decodes older v3 AppConfig JSON lacking savedSlots and activeSlotId cleanly`() {
        val olderV3Json = """
            {
              "endAxis": {
                "enabled": true,
                "shareCode": "LEGACY_V3_CODE",
                "skipComboCooldown": true
              }
            }
        """.trimIndent()
        val decoded = ConfigMigration.decodeAppConfig(v3Raw = olderV3Json, v2Raw = null, schemaVersion = 3)
        assertTrue(decoded.endAxis.enabled)
        assertEquals("LEGACY_V3_CODE", decoded.endAxis.shareCode)
        assertTrue(decoded.endAxis.skipComboCooldown)
        assertNull(decoded.endAxis.activeSlotId)
        assertTrue(decoded.endAxis.savedSlots.isEmpty())
    }
}
