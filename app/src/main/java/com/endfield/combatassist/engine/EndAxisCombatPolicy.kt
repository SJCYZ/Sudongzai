package com.endfield.combatassist.engine

/**
 * EndAxis timeline-driven offensive combat strategy.
 * Handles share-code sync, external pause propagation, ultimate commit-on-completion
 * (preserving the action if preempted by dodge), and stall-timeout deadlock recovery.
 */
class EndAxisCombatPolicy(
    private val blockFramesMap: Map<String, Int> = emptyMap(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val ultimateStallTimeoutMs: Long = DEFAULT_ULTIMATE_STALL_TIMEOUT_MS,
    private val skillStallTimeoutMs: Long = DEFAULT_SKILL_STALL_TIMEOUT_MS,
) : CombatPolicy {

    companion object {
        const val DEFAULT_ULTIMATE_STALL_TIMEOUT_MS = 2_500L
        const val DEFAULT_SKILL_STALL_TIMEOUT_MS = 3_500L
        private const val PARTY_SETTLE_FRAMES = 6
        private const val PARTY_SETTLE_TIMEOUT_MS = 380L
    }

    private var lastRawShareCode: String? = null
    private var loadedShareCode: String = ""
    private var timeline: EndAxisTimeline? = null
    private var pendingUltimateCommit: Boolean = false
    private var partySettleCounter: Int = 0
    private var partySettleStartMs: Long = -1L

    var lastLoadError: String? = null
        private set

    private var lastStatusNote: String = ""

    fun syncShareCode(enabled: Boolean, rawShareCode: String): Boolean {
        if (!enabled) {
            if (loadedShareCode.isNotEmpty() || lastRawShareCode != null || lastLoadError != null) {
                lastRawShareCode = null
                loadedShareCode = ""
                timeline = null
                pendingUltimateCommit = false
                lastLoadError = null
            }
            return false
        }
        if (rawShareCode == lastRawShareCode) {
            return timeline != null
        }
        lastRawShareCode = rawShareCode
        val code = rawShareCode.trim()
        if (code != loadedShareCode) {
            loadedShareCode = code
            pendingUltimateCommit = false
            if (code.isEmpty()) {
                timeline = null
                lastLoadError = "排轴分享码为空"
            } else {
                val tl = EndAxisTimeline(blockFramesMap = blockFramesMap, clockMs = clockMs)
                val res = tl.setTimelineCode(code)
                if (res.ok) {
                    timeline = tl
                    lastLoadError = null
                } else {
                    timeline = null
                    lastLoadError = res.errorMessage ?: "排轴分享码无效"
                }
            }
        }
        return timeline != null
    }

    override fun setExternalPaused(paused: Boolean) {
        timeline?.setExternalPaused(paused)
    }

    override fun onUltimateCompleted() {
        if (pendingUltimateCommit) {
            pendingUltimateCommit = false
            timeline?.popFrontAction()
        }
    }

    override fun onUltimatePreempted() {
        // Keep the interrupted ultimate at the head of the queue so it retries after dodge recovery.
        if (pendingUltimateCommit) {
            pendingUltimateCommit = false
            timeline?.resetHeadWaitTimer()
        }
    }

    override fun reset() {
        pendingUltimateCommit = false
        partySettleCounter = 0
        partySettleStartMs = -1L
        lastStatusNote = ""
        timeline?.reset()
    }

    fun buildHudSnapshot(
        combatState: CombatState,
        ultimateInFlight: Boolean,
        activeSlotName: String?,
    ): EndAxisHudSnapshot {
        val tl = timeline
        return if (tl != null) {
            tl.snapshotHud(
                combatState = combatState,
                ultimateInFlight = ultimateInFlight,
                statusNote = lastStatusNote,
                activeSlotName = activeSlotName,
            )
        } else {
            EndAxisHudSnapshot(
                phase = EndAxisHudPhase.INVALID,
                title = activeSlotName?.takeIf { it.isNotBlank() } ?: "排轴未就绪",
                detailText = lastLoadError ?: "未填写排轴分享码",
            )
        }
    }

    override fun decide(ctx: CombatPolicyContext): PolicyDecision {
        SharedSupportRules.decideComboOrSwitch(ctx)?.let { return it }

        val activeTimeline = timeline ?: return SharedSupportRules.decideTargetLock(ctx) ?: PolicyDecision()
        val now = ctx.nowMs
        if (now < ctx.actionBusyUntilMs) return PolicyDecision()

        // If an ultimate hold finished cleanly without preemption, commit its pop before selecting next action.
        if (pendingUltimateCommit && now >= ctx.ultimateBusyUntilMs) {
            onUltimateCompleted()
        }

        val statusMsg = if (activeTimeline.isActionFinished()) {
            // Give 3-frame majority operator voting enough frames/time to settle before falling back to 4.
            if (ctx.detectedCharacterCount == 0) {
                if (partySettleStartMs < 0L) partySettleStartMs = now
                if (partySettleCounter < PARTY_SETTLE_FRAMES && now - partySettleStartMs < PARTY_SETTLE_TIMEOUT_MS) {
                    partySettleCounter++
                    lastStatusNote = "识别编队人数中..."
                    return PolicyDecision(statusMessage = lastStatusNote)
                }
            }
            val sel = activeTimeline.selectScenario(
                characterCount = ctx.activeCount,
                characterComboFull = ctx.comboFull,
                endSkillFull = ctx.endSkillReady,
                skipComboCooldown = ctx.config.endAxis.skipComboCooldown,
                characterDied = ctx.diedSlots,
            )
            sel.statusMessage
        } else {
            "排轴运行中"
        }

        // Loop past any out-of-range, dead-operator, disabled, or timed-out head actions without deadlocking.
        var skippedStatus: String? = null
        while (true) {
            val nextAct = activeTimeline.frontAction() ?: break
            val op = nextAct.trackIdx + 1
            if (op !in 1..ctx.activeCount || op in ctx.diedSlots) {
                activeTimeline.popFrontAction()
                continue
            }

            when (nextAct.type) {
                "ultimate" -> {
                    if (!ctx.config.combat.enableEndSkill) {
                        activeTimeline.popFrontAction()
                        continue
                    }
                    if (op in ctx.endSkillReady && now >= ctx.ultimateCooldownUntilMs) {
                        // Do NOT pop until hold finishes un-preempted (C3).
                        pendingUltimateCommit = true
                        lastStatusNote = statusMsg
                        return PolicyDecision(
                            action = CombatAction.Hold(
                                key = skillButtonForOperator(op),
                                slot = CombatTimingDefaults.SLOT_ULTIMATE,
                                operatorSlot = op,
                                holdMs = ctx.config.combat.ultimateHoldMs.toInt(),
                                label = "排轴终结技$op",
                            ),
                            statusMessage = statusMsg,
                        )
                    }
                    if (activeTimeline.headWaitDurationMs() >= ultimateStallTimeoutMs) {
                        activeTimeline.popFrontAction()
                        skippedStatus = "排轴跳过超时终结技$op"
                        continue
                    }
                    break
                }

                "skill" -> {
                    if (!ctx.config.combat.enableSkill) {
                        activeTimeline.popFrontAction()
                        continue
                    }
                    if ((ctx.energyLevel >= 1 || nextAct.noEnergyCost) &&
                        now - ctx.lastSkillAtMs >= CombatTimingDefaults.SKILL_COOLDOWN_MS
                    ) {
                        activeTimeline.popFrontAction()
                        lastStatusNote = statusMsg
                        return PolicyDecision(
                            action = CombatAction.Tap(
                                key = skillButtonForOperator(op),
                                slot = CombatTimingDefaults.SLOT_SKILL,
                                label = "排轴战技$op",
                                busyMs = CombatTimingDefaults.SKILL_BUSY_MS,
                                spendsEnergy = !nextAct.noEnergyCost,
                                isSkill = true,
                            ),
                            statusMessage = statusMsg,
                        )
                    }
                    if (activeTimeline.headWaitDurationMs() >= skillStallTimeoutMs) {
                        activeTimeline.popFrontAction()
                        skippedStatus = "排轴跳过超时战技$op"
                        continue
                    }
                    break
                }

                else -> {
                    activeTimeline.popFrontAction()
                    continue
                }
            }
        }

        val finalStatus = skippedStatus ?: statusMsg
        lastStatusNote = finalStatus
        SharedSupportRules.decideTargetLock(ctx)?.let { lock ->
            return lock.copy(statusMessage = finalStatus)
        }
        return PolicyDecision(statusMessage = finalStatus)
    }
}
