package com.endfield.combatassist.model

import kotlinx.serialization.Serializable

@Serializable
data class InputConfig(
    val backend: InputBackendType = InputBackendType.SHIZUKU_INJECT,
    val jitterPx: Int = 5,
    val tapDurationMs: Int = 58,
    val tapJitterMs: Int = 10,
)

@Serializable
data class InferenceConfig(
    val backend: InferenceBackend = InferenceBackend.AUTO,
    val idleFps: Int = 15,
    val combatFps: Int = 45,
    val confThreshold: Float = 0.35f,
    val enableQnnContextCache: Boolean = true,
)

@Serializable
data class CombatStrategyConfig(
    val enableDodge: Boolean = true,
    val enableDodgeCompat: Boolean = false,
    val dodgeCooldownMs: Long = 260L,
    val enableCombo: Boolean = true,
    val comboCooldownMs: Long = 250L,
    val enableBreakPower: Boolean = true,
    val enableSkill: Boolean = true,
    val reserveSkillLevel: Int = 1,
    val skillMode1: SkillMode = SkillMode.CYCLE,
    val skillMode2: SkillMode = SkillMode.CYCLE,
    val skillMode3: SkillMode = SkillMode.CYCLE,
    val skillMode4: SkillMode = SkillMode.CYCLE,
    val enableEndSkill: Boolean = true,
    val ultimateHoldMs: Long = 1500L,
    val enableHealthSwitch: Boolean = false,
    val enableAttack: Boolean = false,
    val enableLockTarget: Boolean = false,
) {
    fun skillModes(): List<SkillMode> = listOf(skillMode1, skillMode2, skillMode3, skillMode4)
}

@Serializable
data class EndAxisPresetSlot(
    val id: String,
    val name: String,
    val shareCode: String,
    val skipComboCooldown: Boolean = false,
    val scenarioCount: Int = 0,
    val updatedAtMs: Long = 0L,
)

@Serializable
data class EndAxisConfig(
    val enabled: Boolean = false,
    val shareCode: String = "",
    val skipComboCooldown: Boolean = false,
    val showFloatingHud: Boolean = true,
    val activeSlotId: String? = null,
    val savedSlots: List<EndAxisPresetSlot> = emptyList(),
) {
    val activeSlot: EndAxisPresetSlot?
        get() = activeSlotId?.let { id -> savedSlots.firstOrNull { it.id == id } }

    fun selectSlot(slotId: String): EndAxisConfig {
        val target = savedSlots.firstOrNull { it.id == slotId } ?: return this
        return copy(
            shareCode = target.shareCode,
            skipComboCooldown = target.skipComboCooldown,
            activeSlotId = target.id,
        )
    }

    fun saveAsNewSlot(
        id: String,
        rawName: String,
        rawShareCode: String,
        skipComboCooldown: Boolean = this.skipComboCooldown,
        scenarioCount: Int = 0,
        nowMs: Long = System.currentTimeMillis(),
    ): EndAxisConfig {
        if (savedSlots.size >= MAX_SAVED_SLOTS) return this
        val cleanCode = rawShareCode.trim()
        if (cleanCode.isEmpty()) return this
        val cleanName = sanitizeSlotName(rawName, fallbackIndex = savedSlots.size + 1)
        val slot = EndAxisPresetSlot(
            id = id,
            name = cleanName,
            shareCode = cleanCode,
            skipComboCooldown = skipComboCooldown,
            scenarioCount = scenarioCount.coerceAtLeast(0),
            updatedAtMs = nowMs,
        )
        return copy(
            shareCode = cleanCode,
            skipComboCooldown = skipComboCooldown,
            activeSlotId = slot.id,
            savedSlots = savedSlots + slot,
        )
    }

    fun updateSlot(
        slotId: String,
        rawName: String? = null,
        rawShareCode: String? = null,
        skipComboCooldown: Boolean? = null,
        scenarioCount: Int? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): EndAxisConfig {
        val idx = savedSlots.indexOfFirst { it.id == slotId }
        if (idx < 0) return this
        val existing = savedSlots[idx]
        val nextName = if (rawName != null) sanitizeSlotName(rawName, fallbackIndex = idx + 1) else existing.name
        val nextCode = rawShareCode?.trim()?.takeIf { it.isNotEmpty() } ?: existing.shareCode
        val nextSkip = skipComboCooldown ?: existing.skipComboCooldown
        val nextCount = scenarioCount?.coerceAtLeast(0) ?: existing.scenarioCount
        val updated = existing.copy(
            name = nextName,
            shareCode = nextCode,
            skipComboCooldown = nextSkip,
            scenarioCount = nextCount,
            updatedAtMs = nowMs,
        )
        val nextList = savedSlots.toMutableList().apply { set(idx, updated) }
        return if (activeSlotId == slotId) {
            copy(
                shareCode = updated.shareCode,
                skipComboCooldown = updated.skipComboCooldown,
                savedSlots = nextList,
            )
        } else {
            copy(savedSlots = nextList)
        }
    }

    fun renameSlot(
        slotId: String,
        rawName: String,
        nowMs: Long = System.currentTimeMillis(),
    ): EndAxisConfig = updateSlot(slotId = slotId, rawName = rawName, nowMs = nowMs)

    fun deleteSlot(slotId: String): EndAxisConfig {
        val nextList = savedSlots.filterNot { it.id == slotId }
        if (nextList.size == savedSlots.size) return this
        return if (activeSlotId == slotId) {
            copy(
                shareCode = "",
                activeSlotId = null,
                savedSlots = nextList,
            )
        } else {
            copy(savedSlots = nextList)
        }
    }

    fun withSkipComboCooldown(
        skip: Boolean,
        nowMs: Long = System.currentTimeMillis(),
    ): EndAxisConfig {
        val activeId = activeSlotId
        return if (activeId != null && savedSlots.any { it.id == activeId }) {
            updateSlot(slotId = activeId, skipComboCooldown = skip, nowMs = nowMs)
        } else {
            copy(skipComboCooldown = skip)
        }
    }

    fun clearActiveSelection(): EndAxisConfig = copy(
        shareCode = "",
        activeSlotId = null,
    )

    fun applyDirectShareCode(rawShareCode: String): EndAxisConfig {
        val clean = rawShareCode.trim()
        if (clean.isEmpty()) return this
        return copy(
            shareCode = clean,
            activeSlotId = savedSlots.firstOrNull { it.shareCode == clean }?.id,
        )
    }

    companion object {
        const val MAX_SAVED_SLOTS = 20
        const val MAX_SLOT_NAME_CHARS = 28

        fun sanitizeSlotName(raw: String, fallbackIndex: Int = 1): String {
            val trimmed = raw.replace('\n', ' ').replace('\r', ' ').trim()
            return if (trimmed.isEmpty()) "排轴槽位 $fallbackIndex" else trimmed.take(MAX_SLOT_NAME_CHARS)
        }
    }
}

@Serializable
data class DebugConfig(
    val showDebugBoxes: Boolean = false,
    val forceCombatActive: Boolean = false,
    val verboseLogging: Boolean = false,
)

@Serializable
data class OnboardingConfig(
    val completed: Boolean = false,
    val legalAccepted: Boolean = false,
    val autoSelectedInputBackend: Boolean = false,
)

/**
 * Domain-segmented application configuration (Schema v3).
 * Replaces the legacy 30-field flat CombatConfig with cohesive value objects.
 */
@Serializable
data class AppConfig(
    val input: InputConfig = InputConfig(),
    val inference: InferenceConfig = InferenceConfig(),
    val combat: CombatStrategyConfig = CombatStrategyConfig(),
    val endAxis: EndAxisConfig = EndAxisConfig(),
    val debug: DebugConfig = DebugConfig(),
    val onboarding: OnboardingConfig = OnboardingConfig(),
) {
    fun toLegacyCombatConfig(): CombatConfig = CombatConfig(
        inputBackend = input.backend,
        inferenceBackend = inference.backend,
        idleFps = inference.idleFps,
        combatFps = inference.combatFps,
        confThreshold = inference.confThreshold,
        enableDodge = combat.enableDodge,
        enableDodgeCompat = combat.enableDodgeCompat,
        dodgeCooldownMs = combat.dodgeCooldownMs,
        enableCombo = combat.enableCombo,
        comboCooldownMs = combat.comboCooldownMs,
        enableBreakPower = combat.enableBreakPower,
        enableSkill = combat.enableSkill,
        reserveSkillLevel = combat.reserveSkillLevel,
        skillMode1 = combat.skillMode1,
        skillMode2 = combat.skillMode2,
        skillMode3 = combat.skillMode3,
        skillMode4 = combat.skillMode4,
        enableEndSkill = combat.enableEndSkill,
        ultimateHoldMs = combat.ultimateHoldMs,
        enableHealthSwitch = combat.enableHealthSwitch,
        enableAttack = combat.enableAttack,
        enableLockTarget = combat.enableLockTarget,
        enableEndAxis = endAxis.enabled,
        endAxisShareCode = endAxis.shareCode,
        skipComboCooldown = endAxis.skipComboCooldown,
        jitterPx = input.jitterPx,
        tapDurationMs = input.tapDurationMs,
        tapJitterMs = input.tapJitterMs,
        showDebugBoxes = debug.showDebugBoxes,
        forceCombatActive = debug.forceCombatActive,
        showEndAxisHud = endAxis.showFloatingHud,
    )

    companion object {
        fun fromLegacy(
            legacy: CombatConfig,
            onboardingCompleted: Boolean = true,
            autoSelectedInput: Boolean = true,
        ): AppConfig = AppConfig(
            input = InputConfig(
                backend = legacy.inputBackend,
                jitterPx = legacy.jitterPx,
                tapDurationMs = legacy.tapDurationMs,
                tapJitterMs = legacy.tapJitterMs,
            ),
            inference = InferenceConfig(
                backend = legacy.inferenceBackend,
                idleFps = legacy.idleFps,
                combatFps = legacy.combatFps,
                confThreshold = legacy.confThreshold,
            ),
            combat = CombatStrategyConfig(
                enableDodge = legacy.enableDodge,
                enableDodgeCompat = legacy.enableDodgeCompat,
                dodgeCooldownMs = legacy.dodgeCooldownMs,
                enableCombo = legacy.enableCombo,
                comboCooldownMs = legacy.comboCooldownMs,
                enableBreakPower = legacy.enableBreakPower,
                enableSkill = legacy.enableSkill,
                reserveSkillLevel = legacy.reserveSkillLevel,
                skillMode1 = legacy.skillMode1,
                skillMode2 = legacy.skillMode2,
                skillMode3 = legacy.skillMode3,
                skillMode4 = legacy.skillMode4,
                enableEndSkill = legacy.enableEndSkill,
                ultimateHoldMs = legacy.ultimateHoldMs,
                enableHealthSwitch = legacy.enableHealthSwitch,
                enableAttack = legacy.enableAttack,
                enableLockTarget = legacy.enableLockTarget,
            ),
            endAxis = run {
                val trimmedCode = legacy.endAxisShareCode.trim()
                val seededSlots = if (trimmedCode.isNotEmpty()) {
                    listOf(
                        EndAxisPresetSlot(
                            id = "legacy_default",
                            name = "默认排轴",
                            shareCode = trimmedCode,
                            skipComboCooldown = legacy.skipComboCooldown,
                        ),
                    )
                } else {
                    emptyList()
                }
                EndAxisConfig(
                    enabled = legacy.enableEndAxis,
                    shareCode = legacy.endAxisShareCode,
                    skipComboCooldown = legacy.skipComboCooldown,
                    showFloatingHud = legacy.showEndAxisHud,
                    activeSlotId = seededSlots.firstOrNull()?.id,
                    savedSlots = seededSlots,
                )
            },
            debug = DebugConfig(
                showDebugBoxes = legacy.showDebugBoxes,
                forceCombatActive = legacy.forceCombatActive,
            ),
            onboarding = OnboardingConfig(
                completed = onboardingCompleted,
                legalAccepted = onboardingCompleted,
                autoSelectedInputBackend = autoSelectedInput,
            ),
        )
    }
}
