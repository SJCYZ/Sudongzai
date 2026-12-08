package com.endfield.combatassist.engine

import com.endfield.combatassist.model.ButtonKey
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.model.DetectionLabel
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/**
 * Resolution-independent frame analyzer over a five-frame voting window and timestamped enemy signals.
 * Resolves skill/operator slots and energy bars via clustering and aspect-ratio-aware
 * nearest-anchor binding against CalibrationProfile.resolvedPointOf.
 */
class DynamicScreenAnalyzer(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private data class TrackedDetection(
        val box: DetectionBox,
        var used: Boolean = false,
    )

    private data class Frame(
        val timestampMs: Long,
        val detections: List<TrackedDetection>,
    )

    private val frames = ArrayDeque<Frame>()
    private val lastSeenMs = LongArray(DetectionLabel.entries.size) { Long.MIN_VALUE }
    private var unusedGroundDodgeMs = Long.MIN_VALUE
    private var unusedEnemyDodgeMs = Long.MIN_VALUE
    private var unusedCompatDodgeMs = Long.MIN_VALUE
    private var immediateDodgeWaveStartMs = 0L
    private var immediateDodgeLastSeenMs = 0L
    private var lastImmediateWaveDodgedStartMs = -1L
    private var lastImmediateWaveDodgedAtMs = NO_TS
    private var compatImmediateDodgeWaveStartMs = 0L
    private var compatImmediateDodgeLastSeenMs = 0L
    private var lastCompatWaveDodgedStartMs = -1L
    private var lastCompatWaveDodgedAtMs = NO_TS
    private var groundChargeStartMs = 0L
    private var groundChargeLastSeenMs = 0L
    private var groundChargeHitFrames = 0
    private var groundChargeLastDodgedMs = NO_TS
    private var accumPowerStartMs = 0L
    private var accumPowerLastSeenMs = 0L
    private var accumPowerHitFrames = 0
    private var accumPowerLastDodgedMs = NO_TS
    private var lastLiveFightHudSeenMs = NO_TS

    companion object {
        private const val NO_TS = -60_000L
        private const val MAX_VOTE_FRAMES = 5
        private const val WINDOW_TTL_MS = 30_000L
        private const val ENERGY_CLUSTER_DX = 0.035f
        private const val ANCHOR_RADIUS_NORM_H = 0.24
        private const val IMMEDIATE_DODGE_WINDOW_MS = 180L
        private const val IMMEDIATE_DODGE_GAP_RESET_MS = 220L
        private const val GROUND_CHARGE_GAP_RESET_MS = 360L
        private const val GROUND_CHARGE_MATURITY_MS = 450L
        private const val GROUND_CHARGE_REPEAT_MS = 850L
        private const val ACCUM_POWER_GAP_RESET_MS = 400L
        private const val ACCUM_POWER_DODGE_REPEAT_MS = 750L
        // Mobile EndSkillFullADB badge sits ~40.4px left of SKILL_1..4 in 720p (-0.056 height-norm units).
        private const val ADB_ULT_BADGE_LEFT_OFFSET_H = 0.056f
        private val SWITCH_BUTTON_KEYS = setOf(
            ButtonKey.SWITCH_1,
            ButtonKey.SWITCH_2,
            ButtonKey.SWITCH_3,
            ButtonKey.SWITCH_4,
        )
        // Normalized center zone ignored in dodge-compat mode (matches 500..780 / 1280, 265..590 / 720).
        private const val DODGE_COMPAT_MIN_X = 0.39f
        private const val DODGE_COMPAT_MAX_X = 0.61f
        private const val DODGE_COMPAT_MIN_Y = 0.37f
        private const val DODGE_COMPAT_MAX_Y = 0.82f
    }

    fun pushFrame(detections: List<DetectionBox>) {
        val now = clockMs()
        if (frames.size == MAX_VOTE_FRAMES) frames.removeFirst()
        frames.addLast(Frame(now, detections.map { box ->
            lastSeenMs[box.label.ordinal] = now
            when (box.label) {
                DetectionLabel.ENEMY_ATTACK_GROUND_DODGE -> unusedGroundDodgeMs = now
                DetectionLabel.ENEMY_DODGE -> {
                    unusedEnemyDodgeMs = now
                    if (isAllowedEnemyDodgeBox(box, compatMode = true)) unusedCompatDodgeMs = now
                }
                else -> Unit
            }
            TrackedDetection(box)
        }))
        if (detections.any { isLiveFightHudLabel(it.label) }) {
            lastLiveFightHudSeenMs = now
        }
        updateChargingEpisodes(detections, now)
        prune(now)
    }

    fun clear() {
        frames.clear()
        lastSeenMs.fill(Long.MIN_VALUE)
        unusedGroundDodgeMs = Long.MIN_VALUE
        unusedEnemyDodgeMs = Long.MIN_VALUE
        unusedCompatDodgeMs = Long.MIN_VALUE
        immediateDodgeWaveStartMs = 0L
        immediateDodgeLastSeenMs = 0L
        lastImmediateWaveDodgedStartMs = -1L
        lastImmediateWaveDodgedAtMs = NO_TS
        compatImmediateDodgeWaveStartMs = 0L
        compatImmediateDodgeLastSeenMs = 0L
        lastCompatWaveDodgedStartMs = -1L
        lastCompatWaveDodgedAtMs = NO_TS
        groundChargeStartMs = 0L
        groundChargeLastSeenMs = 0L
        groundChargeHitFrames = 0
        groundChargeLastDodgedMs = NO_TS
        accumPowerStartMs = 0L
        accumPowerLastSeenMs = 0L
        accumPowerHitFrames = 0
        accumPowerLastDodgedMs = NO_TS
        lastLiveFightHudSeenMs = NO_TS
    }

    private fun updateChargingEpisodes(detections: List<DetectionBox>, now: Long) {
        if (detections.any {
                it.label == DetectionLabel.ENEMY_DODGE ||
                    it.label == DetectionLabel.ENEMY_ATTACK_GROUND_DODGE
            }
        ) {
            if (immediateDodgeWaveStartMs == 0L || now - immediateDodgeLastSeenMs > IMMEDIATE_DODGE_GAP_RESET_MS) {
                immediateDodgeWaveStartMs = now
            }
            immediateDodgeLastSeenMs = now
        } else if (immediateDodgeWaveStartMs != 0L && now - immediateDodgeLastSeenMs > IMMEDIATE_DODGE_GAP_RESET_MS) {
            immediateDodgeWaveStartMs = 0L
        }

        if (detections.any {
                it.label == DetectionLabel.ENEMY_ATTACK_GROUND_DODGE ||
                    (it.label == DetectionLabel.ENEMY_DODGE && isAllowedEnemyDodgeBox(it, compatMode = true))
            }
        ) {
            if (compatImmediateDodgeWaveStartMs == 0L || now - compatImmediateDodgeLastSeenMs > IMMEDIATE_DODGE_GAP_RESET_MS) {
                compatImmediateDodgeWaveStartMs = now
            }
            compatImmediateDodgeLastSeenMs = now
        } else if (compatImmediateDodgeWaveStartMs != 0L && now - compatImmediateDodgeLastSeenMs > IMMEDIATE_DODGE_GAP_RESET_MS) {
            compatImmediateDodgeWaveStartMs = 0L
        }

        if (detections.any { it.label == DetectionLabel.ENEMY_ATTACK_GROUND_CHARGING }) {
            if (groundChargeStartMs == 0L || now - groundChargeLastSeenMs > GROUND_CHARGE_GAP_RESET_MS) {
                groundChargeStartMs = now
                groundChargeHitFrames = 1
            } else {
                groundChargeHitFrames++
            }
            groundChargeLastSeenMs = now
        } else if (groundChargeStartMs != 0L && now - groundChargeLastSeenMs > GROUND_CHARGE_GAP_RESET_MS) {
            groundChargeStartMs = 0L
            groundChargeHitFrames = 0
        }

        if (detections.any { it.label == DetectionLabel.ENEMY_ACCUMULATING_POWER }) {
            if (accumPowerStartMs == 0L || now - accumPowerLastSeenMs > ACCUM_POWER_GAP_RESET_MS) {
                accumPowerStartMs = now
                accumPowerHitFrames = 1
            } else {
                accumPowerHitFrames++
            }
            accumPowerLastSeenMs = now
        } else if (accumPowerStartMs != 0L && now - accumPowerLastSeenMs > ACCUM_POWER_GAP_RESET_MS) {
            accumPowerStartMs = 0L
            accumPowerHitFrames = 0
        }
    }

    fun frameCount(): Int {
        prune(clockMs())
        return frames.size
    }

    fun markLabelUsed(label: DetectionLabel) {
        when (label) {
            DetectionLabel.ENEMY_ATTACK_GROUND_DODGE -> unusedGroundDodgeMs = Long.MIN_VALUE
            DetectionLabel.ENEMY_DODGE -> {
                unusedEnemyDodgeMs = Long.MIN_VALUE
                unusedCompatDodgeMs = Long.MIN_VALUE
            }
            else -> Unit
        }
        for (frame in frames) {
            for (det in frame.detections) {
                if (det.box.label == label) {
                    det.used = true
                }
            }
        }
    }

    /**
     * Marks ultimate readiness boxes as consumed ONLY for the specific operator slot (1..4),
     * preserving ready ultimate signals on all other party members (H-E4).
     */
    fun markEndSkillSlotUsed(
        slot: Int,
        calibration: CalibrationProfile,
        screenW: Int,
        screenH: Int,
    ) {
        if (slot !in 1..4) return
        val aspect = aspectRatio(screenW, screenH)
        val adbLeftShiftNx = adbUltLeftShiftNx(screenW, screenH)
        val skillAnchors = listOf(
            1 to calibration.resolvedPointOf(ButtonKey.SKILL_1, screenW, screenH),
            2 to calibration.resolvedPointOf(ButtonKey.SKILL_2, screenW, screenH),
            3 to calibration.resolvedPointOf(ButtonKey.SKILL_3, screenW, screenH),
            4 to calibration.resolvedPointOf(ButtonKey.SKILL_4, screenW, screenH),
        )
        for (frame in frames) {
            for (det in frame.detections) {
                val lbl = det.box.label
                if (lbl != DetectionLabel.END_SKILL_FULL_ADB && lbl != DetectionLabel.END_SKILL_FULL) continue
                val shiftNx = if (lbl == DetectionLabel.END_SKILL_FULL_ADB) adbLeftShiftNx else 0f
                val best = skillAnchors.minByOrNull { (_, pt) ->
                    heightNormDistance(det.box.cx, det.box.cy, (pt.nx - shiftNx).coerceAtLeast(0.01f), pt.ny, aspect)
                }
                if (best != null &&
                    heightNormDistance(
                        det.box.cx,
                        det.box.cy,
                        (best.second.nx - shiftNx).coerceAtLeast(0.01f),
                        best.second.ny,
                        aspect,
                    ) <= ANCHOR_RADIUS_NORM_H
                ) {
                    if (best.first == slot) det.used = true
                }
            }
        }
    }

    fun hasImmediateCombatTrigger(): Boolean {
        val recent = recentFrames(2)
        if (recent.isEmpty()) return false
        for (frame in recent) {
            for (det in frame.detections) {
                when (det.box.label) {
                    DetectionLabel.ENEMY_DODGE,
                    DetectionLabel.ENEMY_ATTACK_GROUND_DODGE,
                    DetectionLabel.ENEMY_ATTACK_GROUND_CHARGING,
                    DetectionLabel.ENEMY_ACCUMULATING_POWER,
                    DetectionLabel.CHARACTER_COMBO_ACTIVE,
                    DetectionLabel.ENEMY_LOCKED,
                    DetectionLabel.ENEMY_BOSS_HEALTH,
                    DetectionLabel.ENEMY_TARGET -> return true
                    else -> {}
                }
            }
        }
        return false
    }

    fun isInCombatEntry(): Boolean {
        return hasImmediateCombatTrigger() ||
            hasLabelInFrames(DetectionLabel.ENEMY_FACING, 2, unusedOnly = false) ||
            (getEnergyLevel(unusedOnly = false) >= 0 && !hasCharacterLevel())
    }

    fun isInFightHud(): Boolean {
        if (hasImmediateCombatTrigger()) return true
        return hasFightHudElementInFrames(5)
    }

    fun latestLiveFightHudSeenMs(): Long = lastLiveFightHudSeenMs

    private fun isLiveFightHudLabel(label: DetectionLabel): Boolean = when (label) {
        DetectionLabel.CHARACTER_SELECT,
        DetectionLabel.CHARACTER_HEALTH_NORMAL,
        DetectionLabel.CHARACTER_HEALTH_DANGEROUS,
        DetectionLabel.CHARACTER_DIED,
        DetectionLabel.ENERGY_LEVEL_FULL,
        DetectionLabel.ENERGY_LEVEL_EMPTY,
        DetectionLabel.CHARACTER_COMBO_FULL,
        DetectionLabel.CHARACTER_COMBO_EMPTY,
        DetectionLabel.CHARACTER_COMBO_ACTIVE,
        DetectionLabel.END_SKILL_FULL_ADB,
        DetectionLabel.END_SKILL_FULL,
        DetectionLabel.ENEMY_DODGE,
        DetectionLabel.ENEMY_ATTACK_GROUND_DODGE,
        DetectionLabel.ENEMY_ATTACK_GROUND_CHARGING,
        DetectionLabel.ENEMY_ACCUMULATING_POWER,
        DetectionLabel.ENEMY_LOCKED,
        DetectionLabel.ENEMY_BOSS_HEALTH,
        DetectionLabel.ENEMY_TARGET -> true
        else -> false
    }

    private fun hasFightHudElementInFrames(maxFrames: Int): Boolean {
        val recent = recentFrames(maxFrames)
        if (recent.isEmpty()) return false
        var matched = 0
        for (frame in recent) {
            val hasHud = frame.detections.any { det ->
                when (det.box.label) {
                    DetectionLabel.CHARACTER_SELECT,
                    DetectionLabel.CHARACTER_HEALTH_NORMAL,
                    DetectionLabel.CHARACTER_HEALTH_DANGEROUS,
                    DetectionLabel.CHARACTER_DIED,
                    DetectionLabel.ENERGY_LEVEL_FULL,
                    DetectionLabel.ENERGY_LEVEL_EMPTY,
                    DetectionLabel.CHARACTER_COMBO_FULL,
                    DetectionLabel.CHARACTER_COMBO_EMPTY,
                    DetectionLabel.CHARACTER_COMBO_ACTIVE,
                    DetectionLabel.END_SKILL_FULL_ADB,
                    DetectionLabel.END_SKILL_FULL -> true
                    else -> false
                }
            }
            if (hasHud) matched++
        }
        return matched >= 2 || (recent.size == 1 && matched == 1)
    }

    /**
     * Out-of-combat operator level indicator (`Lv.xx`), constrained strictly to the mobile
     * top-right operator strip or desktop/tablet bottom-left operator strip so stray digits
     * elsewhere on screen cannot block combat entry or trigger false combat exit.
     */
    fun hasCharacterLevel(): Boolean {
        val recent = recentFrames(5)
        if (recent.isEmpty()) return false
        var matched = 0
        for (frame in recent) {
            val hit = frame.detections.any { det ->
                det.box.label == DetectionLabel.CHARACTER_LEVEL && isInOperatorCardZone(det.box)
            }
            if (hit) matched++
        }
        return if (recent.size > 1) matched * 2 > recent.size else matched == 1
    }

    private fun isInOperatorCardZone(box: DetectionBox): Boolean {
        // Android Endfield exclusively renders the operator strip in the top-right HUD (widened to 0.48
        // to cover 4:3 tablets and unfolded foldables; excludes bottom-left joystick/debug HUD zone).
        return box.cx in 0.48f..0.99f && box.cy in 0.03f..0.30f
    }

    private fun isAllowedEnemyDodgeBox(box: DetectionBox, compatMode: Boolean): Boolean {
        if (!compatMode) return true
        val inCenterZone = box.cx in DODGE_COMPAT_MIN_X..DODGE_COMPAT_MAX_X &&
            box.cy in DODGE_COMPAT_MIN_Y..DODGE_COMPAT_MAX_Y
        return !inCenterZone
    }

    fun hasUnconsumedImmediateDodge(
        compatMode: Boolean,
        windowMs: Long = IMMEDIATE_DODGE_WINDOW_MS,
    ): Boolean {
        if (frames.isEmpty()) return false
        val now = clockMs()
        val waveStart = if (compatMode) compatImmediateDodgeWaveStartMs else immediateDodgeWaveStartMs
        val lastDodgedWave = if (compatMode) lastCompatWaveDodgedStartMs else lastImmediateWaveDodgedStartMs
        val lastDodgedAt = if (compatMode) lastCompatWaveDodgedAtMs else lastImmediateWaveDodgedAtMs
        val sameWaveRecentlyDodged = waveStart > 0L &&
            lastDodgedWave == waveStart &&
            now - lastDodgedAt < CombatTimingDefaults.DODGE_WAVE_REPEAT_MS

        if (sameWaveRecentlyDodged) {
            return false
        }

        val latest = frames.last()
        val latestHit = latest.detections.any { det ->
            !det.used && (
                det.box.label == DetectionLabel.ENEMY_ATTACK_GROUND_DODGE ||
                    (det.box.label == DetectionLabel.ENEMY_DODGE && isAllowedEnemyDodgeBox(det.box, compatMode))
                )
        }
        if (latestHit) return true

        if (waveStart > 0L && lastDodgedWave == waveStart) {
            return false
        }
        val cutoff = now - windowMs.coerceIn(0L, WINDOW_TTL_MS)
        return unusedGroundDodgeMs >= cutoff ||
            (if (compatMode) unusedCompatDodgeMs else unusedEnemyDodgeMs) >= cutoff
    }

    fun hasLiveImmediateDodgeOnLatestFrame(compatMode: Boolean): Boolean {
        val latest = frames.lastOrNull() ?: return false
        return latest.detections.any { det ->
            det.box.label == DetectionLabel.ENEMY_ATTACK_GROUND_DODGE ||
                (det.box.label == DetectionLabel.ENEMY_DODGE && isAllowedEnemyDodgeBox(det.box, compatMode))
        }
    }

    /**
     * Used exclusively by the 170ms insurance follow-up retry: only fast ENEMY_DODGE flashes
     * qualify, preventing multi-dodging persistent ground AOE circles.
     */
    fun hasLiveFlashEnemyDodgeOnLatestFrame(compatMode: Boolean): Boolean {
        val latest = frames.lastOrNull() ?: return false
        return latest.detections.any { det ->
            det.box.label == DetectionLabel.ENEMY_DODGE && isAllowedEnemyDodgeBox(det.box, compatMode)
        }
    }

    fun consumeImmediateDodgeSignals() {
        val now = clockMs()
        if (immediateDodgeWaveStartMs > 0L) {
            lastImmediateWaveDodgedStartMs = immediateDodgeWaveStartMs
            lastImmediateWaveDodgedAtMs = now
        }
        if (compatImmediateDodgeWaveStartMs > 0L) {
            lastCompatWaveDodgedStartMs = compatImmediateDodgeWaveStartMs
            lastCompatWaveDodgedAtMs = now
        }
        markLabelUsed(DetectionLabel.ENEMY_DODGE)
        markLabelUsed(DetectionLabel.ENEMY_ATTACK_GROUND_DODGE)
    }

    fun shouldDodgeGroundCharging(
        maturityMs: Long = GROUND_CHARGE_MATURITY_MS,
        repeatMs: Long = GROUND_CHARGE_REPEAT_MS,
    ): Boolean {
        val now = clockMs()
        return groundChargeStartMs > 0L &&
            now - groundChargeLastSeenMs <= 160L &&
            groundChargeHitFrames >= 3 &&
            now - groundChargeStartMs >= maturityMs &&
            now - groundChargeLastDodgedMs >= repeatMs
    }

    fun markGroundChargingDodged() {
        groundChargeLastDodgedMs = clockMs()
    }

    fun accumPowerActiveDurationMs(): Long {
        val now = clockMs()
        return if (accumPowerStartMs > 0L &&
            now - accumPowerLastSeenMs <= 160L &&
            accumPowerHitFrames >= 2
        ) {
            now - accumPowerStartMs
        } else {
            -1L
        }
    }

    fun accumPowerCurrentWaveStartMs(): Long = accumPowerStartMs

    fun canDodgeAccumPowerFallback(repeatMs: Long = ACCUM_POWER_DODGE_REPEAT_MS): Boolean =
        clockMs() - accumPowerLastDodgedMs >= repeatMs

    fun markAccumPowerDodged() {
        accumPowerLastDodgedMs = clockMs()
    }

    fun shouldDodge(compatMode: Boolean): Boolean =
        hasUnconsumedImmediateDodge(compatMode) || shouldDodgeGroundCharging()

    fun isComboActive(): Boolean = hasLabelInFrames(DetectionLabel.CHARACTER_COMBO_ACTIVE, 1, unusedOnly = false)

    /**
     * Triggers on any detection in the latest 2 frames so brief effect occlusions or dodge pans
     * do not starve skill interrupts.
     */
    fun isEnemyAccumulatingPower(unusedOnly: Boolean = false): Boolean {
        val recent = recentFrames(2)
        if (recent.isEmpty()) return false
        val now = clockMs()
        for (i in recent.indices.reversed()) {
            val frame = recent[i]
            if (i < recent.lastIndex && now - frame.timestampMs > 180L) continue
            if (frame.detections.any {
                    it.box.label == DetectionLabel.ENEMY_ACCUMULATING_POWER && (!unusedOnly || !it.used)
                }
            ) {
                return true
            }
        }
        return false
    }

    fun isEnemyGroundCharging(): Boolean {
        val recent = recentFrames(2)
        if (recent.isEmpty()) return false
        return recent.any { f ->
            f.detections.any { it.box.label == DetectionLabel.ENEMY_ATTACK_GROUND_CHARGING }
        }
    }

    fun isEnemyLocked(): Boolean = hasLabelInFrames(DetectionLabel.ENEMY_LOCKED, 1, unusedOnly = false)

    fun isEnemyLockedOrRecentlySeen(graceMs: Long = CombatTimingDefaults.LOCK_LOST_CONFIRM_MS): Boolean =
        isEnemyLocked() || hasLabelInDuration(DetectionLabel.ENEMY_LOCKED, graceMs)

    fun hasAnyEnemySignal(): Boolean =
        hasLabelInDuration(DetectionLabel.ENEMY_TARGET, 5_000L) ||
            hasLabelInDuration(DetectionLabel.ENEMY_BOSS_HEALTH, 1_200L) ||
            hasLabelInDuration(DetectionLabel.ENEMY_DODGE, 3_000L) ||
            hasLabelInDuration(DetectionLabel.ENEMY_ATTACK_GROUND_DODGE, 3_000L) ||
            hasLabelInFrames(DetectionLabel.ENEMY_FACING, 3, unusedOnly = false) ||
            hasLabelInFrames(DetectionLabel.ENEMY_LOCKED, 3, unusedOnly = false) ||
            isEnemyAccumulatingPower(unusedOnly = false) ||
            isEnemyGroundCharging()

    /**
     * Estimates current skill energy bars (0..3), or -1 if no energy bar is visible.
     * Clusters EnergyLevelFull detections within the bottom-center bar ROI on recent 3 frames.
     */
    fun getEnergyLevel(unusedOnly: Boolean = false): Int {
        val recent = recentFrames(3)
        if (recent.isEmpty()) return -1

        fun isInEnergyBarRoi(box: DetectionBox): Boolean =
            box.cx in 0.20f..0.80f && box.cy in 0.65f..0.99f

        val counts = ArrayList<Int>(recent.size)
        var hasEmpty = false
        for (frame in recent) {
            val fullBoxes = frame.detections
                .filter {
                    it.box.label == DetectionLabel.ENERGY_LEVEL_FULL &&
                        (!unusedOnly || !it.used) &&
                        isInEnergyBarRoi(it.box)
                }
                .map { it.box }
            if (fullBoxes.isNotEmpty()) {
                counts.add(clusterHorizontalCount(fullBoxes).coerceIn(1, 3))
            } else {
                counts.add(0)
            }
            if (frame.detections.any {
                    it.box.label == DetectionLabel.ENERGY_LEVEL_EMPTY && isInEnergyBarRoi(it.box)
                }
            ) {
                hasEmpty = true
            }
        }

        val latestCount = counts.lastOrNull() ?: 0
        if (latestCount > 0) {
            return latestCount
        }
        val latestHasEmpty = recent.last().detections.any {
            it.box.label == DetectionLabel.ENERGY_LEVEL_EMPTY && isInEnergyBarRoi(it.box)
        }
        val zeroFrames = counts.count { it == 0 }
        if (latestHasEmpty || (counts.size >= 2 && zeroFrames >= 2)) {
            return if (hasEmpty) 0 else -1
        }
        val nonZero = counts.filter { it > 0 }
        if (nonZero.isNotEmpty()) {
            return nonZero.groupingBy { it }.eachCount().entries
                .sortedWith(compareByDescending<Map.Entry<Int, Int>> { it.value }.thenByDescending { it.key })
                .first().key
        }
        return if (hasEmpty) 0 else -1
    }

    /**
     * Finds which operator slot (1..4) is currently selected on screen, or 0 if not detected.
     */
    fun getSelectedOperator(
        calibration: CalibrationProfile,
        screenW: Int = 1280,
        screenH: Int = 720,
    ): Int {
        val slots = findOperatorSlotsForLabel(DetectionLabel.CHARACTER_SELECT, 5, unusedOnly = false, calibration, screenW, screenH)
        return slots.firstOrNull() ?: 0
    }

    fun getHealthNormalSlots(
        calibration: CalibrationProfile,
        screenW: Int = 1280,
        screenH: Int = 720,
    ): List<Int> =
        findOperatorSlotsForLabel(DetectionLabel.CHARACTER_HEALTH_NORMAL, 3, unusedOnly = false, calibration, screenW, screenH)

    fun getHealthDangerousSlots(
        calibration: CalibrationProfile,
        screenW: Int = 1280,
        screenH: Int = 720,
    ): List<Int> =
        findOperatorSlotsForLabel(DetectionLabel.CHARACTER_HEALTH_DANGEROUS, 3, unusedOnly = false, calibration, screenW, screenH)

    fun getDiedSlots(
        calibration: CalibrationProfile,
        screenW: Int = 1280,
        screenH: Int = 720,
    ): List<Int> =
        findOperatorSlotsForLabel(DetectionLabel.CHARACTER_DIED, 5, unusedOnly = false, calibration, screenW, screenH)

    fun getComboFullSlots(
        calibration: CalibrationProfile,
        screenW: Int = 1280,
        screenH: Int = 720,
    ): List<Int> =
        findOperatorSlotsForLabel(DetectionLabel.CHARACTER_COMBO_FULL, 3, unusedOnly = false, calibration, screenW, screenH)

    fun estimateCharacterCount(
        calibration: CalibrationProfile,
        screenW: Int = 1280,
        screenH: Int = 720,
    ): Int {
        val healthy = getHealthNormalSlots(calibration, screenW, screenH)
        val dangerous = getHealthDangerousSlots(calibration, screenW, screenH)
        val died = getDiedSlots(calibration, screenW, screenH)
        val comboFull = getComboFullSlots(calibration, screenW, screenH)
        val maxIdx = (healthy + dangerous + died + comboFull).maxOrNull() ?: 0
        val countBySet = (healthy + dangerous + died).distinct().size
        return max(max(countBySet, comboFull.size), maxIdx).coerceIn(0, 4)
    }

    /**
     * Resolves ready ultimates (1..4) by mapping EndSkillFullADB (or EndSkillFull) boxes
     * to the nearest calibrated SKILL_1..4 anchor (compensating EndSkillFullADB's leftward badge offset).
     */
    fun getEndSkillReadySlots(
        unusedOnly: Boolean,
        calibration: CalibrationProfile,
        screenW: Int = 1280,
        screenH: Int = 720,
    ): List<Int> {
        val recent = recentFrames(3)
        if (recent.isEmpty()) return emptyList()

        val aspect = aspectRatio(screenW, screenH)
        val adbLeftShiftNx = adbUltLeftShiftNx(screenW, screenH)
        val skillAnchors = listOf(
            1 to calibration.resolvedPointOf(ButtonKey.SKILL_1, screenW, screenH),
            2 to calibration.resolvedPointOf(ButtonKey.SKILL_2, screenW, screenH),
            3 to calibration.resolvedPointOf(ButtonKey.SKILL_3, screenW, screenH),
            4 to calibration.resolvedPointOf(ButtonKey.SKILL_4, screenW, screenH),
        )

        val hitCounts = IntArray(5)
        for (frame in recent) {
            val matchedInFrame = BooleanArray(5)
            for (det in frame.detections) {
                if (unusedOnly && det.used) continue
                val lbl = det.box.label
                if (lbl != DetectionLabel.END_SKILL_FULL_ADB &&
                    lbl != DetectionLabel.END_SKILL_FULL
                ) {
                    continue
                }
                val shiftNx = if (lbl == DetectionLabel.END_SKILL_FULL_ADB) adbLeftShiftNx else 0f
                val best = skillAnchors.minByOrNull { (_, pt) ->
                    heightNormDistance(det.box.cx, det.box.cy, (pt.nx - shiftNx).coerceAtLeast(0.01f), pt.ny, aspect)
                } ?: continue
                val dist = heightNormDistance(
                    det.box.cx,
                    det.box.cy,
                    (best.second.nx - shiftNx).coerceAtLeast(0.01f),
                    best.second.ny,
                    aspect,
                )
                if (dist <= ANCHOR_RADIUS_NORM_H) {
                    matchedInFrame[best.first] = true
                }
            }
            for (slot in 1..4) {
                if (matchedInFrame[slot]) hitCounts[slot]++
            }
        }

        val required = if (recent.size > 1) recent.size / 2 + 1 else 1
        return (1..4).filter { hitCounts[it] >= required }
    }

    private fun adbUltLeftShiftNx(screenW: Int, screenH: Int): Float {
        val hOverW = if (screenW > 0 && screenH > 0) {
            minOf(screenH.toFloat() / screenW.toFloat(), 9f / 16f)
        } else {
            9f / 16f
        }
        return ADB_ULT_BADGE_LEFT_OFFSET_H * hOverW
    }

    private fun findOperatorSlotsForLabel(
        label: DetectionLabel,
        maxFrames: Int,
        unusedOnly: Boolean,
        calibration: CalibrationProfile,
        screenW: Int,
        screenH: Int,
    ): List<Int> {
        val recent = recentFrames(maxFrames)
        if (recent.isEmpty()) return emptyList()

        val aspect = aspectRatio(screenW, screenH)
        val hasCustomSwitch = calibration.customizedKeys.any { it in SWITCH_BUTTON_KEYS }
        val switchAnchors = listOf(
            1 to calibration.resolvedPointOf(ButtonKey.SWITCH_1, screenW, screenH),
            2 to calibration.resolvedPointOf(ButtonKey.SWITCH_2, screenW, screenH),
            3 to calibration.resolvedPointOf(ButtonKey.SWITCH_3, screenW, screenH),
            4 to calibration.resolvedPointOf(ButtonKey.SWITCH_4, screenW, screenH),
        )

        val hitCounts = IntArray(5)
        for (frame in recent) {
            val matchedInFrame = BooleanArray(5)
            val boxes = frame.detections
                .filter { it.box.label == label && (!unusedOnly || !it.used) }
                .map { it.box }
            if (boxes.isEmpty()) continue

            val frameClusters = resolveOperatorClusterCenters(frame)
            if (!hasCustomSwitch && frameClusters.size == 4) {
                // All 4 operator cards are visible: left-to-right order is invariant under any right-cutout inset.
                for (b in boxes) {
                    val idx = frameClusters.indices.minByOrNull { abs(frameClusters[it] - b.cx) } ?: -1
                    if (idx in 0..3 && abs(frameClusters[idx] - b.cx) <= 0.045f) {
                        matchedInFrame[idx + 1] = true
                    }
                }
            } else {
                // Cluster candidate boxes horizontally and assign 1-to-1 to nearest unclaimed SWITCH_1..4 anchor
                // so a right camera-cutout shift never collapses two distinct operators onto Slot 1.
                val boxClusters = ArrayList<DetectionBox>(4)
                for (b in boxes.sortedBy { it.cx }) {
                    if (boxClusters.isEmpty() || b.cx - boxClusters.last().cx >= ENERGY_CLUSTER_DX) {
                        boxClusters.add(b)
                    }
                }
                data class CandidatePair(val dist: Double, val clusterIdx: Int, val slot: Int)
                val pairs = ArrayList<CandidatePair>(boxClusters.size * 4)
                for (ci in boxClusters.indices) {
                    val b = boxClusters[ci]
                    for ((slot, pt) in switchAnchors) {
                        val d = heightNormDistance(b.cx, b.cy, pt.nx, pt.ny, aspect)
                        if (d <= ANCHOR_RADIUS_NORM_H) {
                            pairs.add(CandidatePair(d, ci, slot))
                        }
                    }
                }
                pairs.sortBy { it.dist }
                val claimedClusters = BooleanArray(boxClusters.size)
                for (p in pairs) {
                    if (claimedClusters[p.clusterIdx] || matchedInFrame[p.slot]) continue
                    claimedClusters[p.clusterIdx] = true
                    matchedInFrame[p.slot] = true
                }
                for (ci in boxClusters.indices) {
                    if (!claimedClusters[ci]) {
                        val fallbackSlot = resolveFallbackSlotIndex(frameClusters, boxClusters[ci].cx)
                        if (fallbackSlot in 1..4) {
                            matchedInFrame[fallbackSlot] = true
                        }
                    }
                }
            }

            for (slot in 1..4) {
                if (matchedInFrame[slot]) hitCounts[slot]++
            }
        }

        val required = if (recent.size > 1) recent.size / 2 + 1 else 1
        return (1..4).filter { hitCounts[it] >= required }
    }

    private fun resolveOperatorClusterCenters(frame: Frame): List<Float> {
        val rawBoxes = frame.detections
            .filter {
                it.box.label == DetectionLabel.CHARACTER_SELECT ||
                    it.box.label == DetectionLabel.CHARACTER_HEALTH_NORMAL ||
                    it.box.label == DetectionLabel.CHARACTER_HEALTH_DANGEROUS ||
                    it.box.label == DetectionLabel.CHARACTER_DIED ||
                    it.box.label == DetectionLabel.CHARACTER_COMBO_FULL ||
                    it.box.label == DetectionLabel.CHARACTER_COMBO_EMPTY
            }
            .map { it.box }
            .sortedBy { it.cx }
        if (rawBoxes.isEmpty()) return emptyList()
        val clusterCenters = ArrayList<Float>(4)
        for (box in rawBoxes) {
            if (clusterCenters.isEmpty() || box.cx - clusterCenters.last() >= ENERGY_CLUSTER_DX) {
                clusterCenters.add(box.cx)
            }
        }
        return clusterCenters
    }

    private fun resolveFallbackSlotIndex(clusterCenters: List<Float>, targetCx: Float): Int {
        if (clusterCenters.isEmpty()) return 0
        val idx = clusterCenters.indexOfFirst { abs(it - targetCx) < 0.045f }
        return if (idx in 0..3) idx + 1 else 0
    }

    private fun aspectRatio(screenW: Int, screenH: Int): Double =
        if (screenW > 0 && screenH > 0) screenW.toDouble() / screenH.toDouble() else 16.0 / 9.0

    private fun heightNormDistance(x1: Float, y1: Float, x2: Float, y2: Float, aspect: Double): Double =
        hypot((x1 - x2) * aspect, (y1 - y2).toDouble())

    private fun clusterHorizontalCount(boxes: List<DetectionBox>): Int {
        if (boxes.isEmpty()) return 0
        val sorted = boxes.sortedBy { it.cx }
        var count = 1
        var lastX = sorted.first().cx
        for (i in 1 until sorted.size) {
            if (sorted[i].cx - lastX >= ENERGY_CLUSTER_DX) {
                count++
                lastX = sorted[i].cx
            }
        }
        return count
    }

    private fun hasLabelInFrames(label: DetectionLabel, maxFrames: Int, unusedOnly: Boolean): Boolean {
        val recent = recentFrames(maxFrames)
        if (recent.isEmpty()) return false
        var matched = 0
        for (frame in recent) {
            if (frame.detections.any { it.box.label == label && (!unusedOnly || !it.used) }) {
                matched++
            }
        }
        if (matched == 0) return false
        return if (recent.size > 1) matched * 2 > recent.size else true
    }

    private fun hasLabelInDuration(label: DetectionLabel, durationMs: Long): Boolean =
        lastSeenMs[label.ordinal] >= clockMs() - durationMs

    private fun recentFrames(maxFrames: Int): List<Frame> {
        val start = (frames.size - maxFrames).coerceAtLeast(0)
        return frames.subList(start, frames.size)
    }

    private fun prune(nowMs: Long) {
        val cutoff = nowMs - WINDOW_TTL_MS
        while (frames.isNotEmpty() && frames.first().timestampMs < cutoff) {
            frames.removeFirst()
        }
    }
}
