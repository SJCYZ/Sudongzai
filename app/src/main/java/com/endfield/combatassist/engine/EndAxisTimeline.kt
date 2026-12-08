package com.endfield.combatassist.engine

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.Locale
import java.util.zip.GZIPInputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * EndAxis timeline decoder and frame-accurate runtime scheduler.
 * Supports both legacy scenarioList JSON and EndaxisProject share codes (base64url(gzip(json))).
 */
class EndAxisTimeline(
    private val blockFramesMap: Map<String, Int> = emptyMap(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    data class EndAxisAction(
        val type: String, // "ultimate" | "skill"
        val trackIdx: Int, // 0..3
        val startTime: Int, // 60fps frame, combat t=0 is 300
        val duration: Int,
        val name: String,
        val id: String,
        val noEnergyCost: Boolean,
    )

    data class LoadResult(
        val ok: Boolean,
        val scenarioCount: Int = 0,
        val skippedCastCount: Int = 0,
        val hasUltimateFreeScenario: Boolean = false,
        val errorMessage: String? = null,
    )

    data class SelectResult(
        val selected: Boolean,
        val scenarioName: String? = null,
        val statusMessage: String,
    )

    data class PreviewAction(
        val type: String, // "ultimate" | "skill"
        val operatorSlot: Int, // 1..4
        val startSec: Float,
        val durationSec: Float,
        val skillName: String,
        val noEnergyCost: Boolean,
    )

    data class PreviewScenario(
        val id: String,
        val name: String,
        val durationSec: Float,
        val requiredPartySize: Int,
        val requiredUltimates: List<Int>,
        val skippedCasts: Int,
        val actions: List<PreviewAction>,
    )

    data class InspectionResult(
        val ok: Boolean,
        val sourceKind: String = "",
        val scenarios: List<PreviewScenario> = emptyList(),
        val totalSkippedCasts: Int = 0,
        val hasUltimateFreeScenario: Boolean = false,
        val errorMessage: String? = null,
    ) {
        val suggestedName: String?
            get() = scenarios.firstOrNull { it.name.isNotBlank() }?.name
    }

    private var root: TimelineRootRaw? = null
    private var executableScenarioCount: Int = 0
    private var defaultScenarioName: String = ""
    private var defaultScenarioActionCount: Int = 0
    private var selectedId: String = ""
    private var selectedName: String = ""
    private var selectedTotalActions: Int = 0
    private val queue = ArrayDeque<EndAxisAction>()
    private var started: Boolean = false
    private var waitingHeadPaused: Boolean = false
    private var externalPaused: Boolean = false
    private var startRealMs: Long = 0L
    private var pausedAtMs: Long = 0L
    private var pausedDurationMs: Long = 0L
    private var headWaitingSinceMs: Long = -1L
    private var headExternalPauseStartMs: Long = -1L
    private var endFrame: Int = 0

    private val isClockPaused: Boolean
        get() = waitingHeadPaused || externalPaused

    fun inspectTimelineCode(code: String): InspectionResult {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) {
            return InspectionResult(ok = false, errorMessage = "分享码为空")
        }

        val jsonText = runCatching { decodeShareCode(trimmed) }.getOrElse { e ->
            return InspectionResult(ok = false, errorMessage = "解码失败: ${e.message}")
        }

        val parsed = runCatching { parseTimelineJson(jsonText) }.getOrElse { e ->
            return InspectionResult(ok = false, errorMessage = "JSON 解析失败: ${e.message}")
        }

        val previewScenarios = parsed.scenarioList.mapIndexedNotNull { index, sc ->
            val actions = collectTimelineActions(sc)
            if (actions.isEmpty()) return@mapIndexedNotNull null
            val endFrameVal = computeTimelineEndFrame(sc)
            val durationSec = ((endFrameVal - TIMELINE_FRAME_BASE).coerceAtLeast(0) / TIMELINE_FPS).toFloat()
            val requiredPartySize = (actions.maxOfOrNull { it.trackIdx + 1 } ?: 1).coerceIn(1, 4)
            val requiredUltimates = actions
                .filter { it.type == "ultimate" }
                .map { (it.trackIdx + 1).coerceIn(1, 4) }
                .distinct()
                .sorted()
            PreviewScenario(
                id = sc.id.ifBlank { "scenario_${index + 1}" },
                name = sc.name.ifBlank { sc.id.ifBlank { "方案 ${index + 1}" } },
                durationSec = durationSec,
                requiredPartySize = requiredPartySize,
                requiredUltimates = requiredUltimates,
                skippedCasts = sc.skippedCasts,
                actions = actions.map { a ->
                    PreviewAction(
                        type = a.type,
                        operatorSlot = (a.trackIdx + 1).coerceIn(1, 4),
                        startSec = ((a.startTime - TIMELINE_FRAME_BASE).coerceAtLeast(0) / TIMELINE_FPS).toFloat(),
                        durationSec = (a.duration.coerceAtLeast(0) / TIMELINE_FPS).toFloat(),
                        skillName = a.name.ifBlank { if (a.type == "ultimate") "终结技" else "战技" },
                        noEnergyCost = a.noEnergyCost,
                    )
                },
            )
        }

        if (previewScenarios.isEmpty()) {
            return InspectionResult(ok = false, errorMessage = "排轴不包含可执行的战技/终结技动作")
        }

        return InspectionResult(
            ok = true,
            sourceKind = parsed.kind.ifBlank { "LegacyTimeline" },
            scenarios = previewScenarios,
            totalSkippedCasts = parsed.scenarioList.sumOf { it.skippedCasts },
            hasUltimateFreeScenario = previewScenarios.any { it.requiredUltimates.isEmpty() },
        )
    }

    fun setTimelineCode(code: String): LoadResult {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) {
            clearLoadedRoot()
            return LoadResult(ok = false, errorMessage = "分享码为空")
        }

        val jsonText = runCatching { decodeShareCode(trimmed) }.getOrElse { e ->
            clearLoadedRoot()
            return LoadResult(ok = false, errorMessage = "解码失败: ${e.message}")
        }

        val parsed = runCatching { parseTimelineJson(jsonText) }.getOrElse { e ->
            clearLoadedRoot()
            return LoadResult(ok = false, errorMessage = "JSON 解析失败: ${e.message}")
        }

        var execCount = 0
        var firstName = ""
        var firstActions = 0
        parsed.scenarioList.forEachIndexed { idx, sc ->
            val acts = collectTimelineActions(sc)
            if (acts.isNotEmpty()) {
                if (execCount == 0) {
                    firstName = sc.name.ifBlank { sc.id.ifBlank { "方案 ${idx + 1}" } }
                    firstActions = acts.size
                }
                execCount++
            }
        }
        if (execCount == 0) {
            clearLoadedRoot()
            return LoadResult(ok = false, errorMessage = "排轴不包含可执行的战技/终结技动作")
        }

        root = parsed
        executableScenarioCount = execCount
        defaultScenarioName = firstName
        defaultScenarioActionCount = firstActions
        reset()
        return LoadResult(
            ok = true,
            scenarioCount = execCount,
            skippedCastCount = parsed.scenarioList.sumOf { it.skippedCasts },
            hasUltimateFreeScenario = hasUltimateFreeScenario(),
        )
    }

    private fun clearLoadedRoot() {
        root = null
        executableScenarioCount = 0
        defaultScenarioName = ""
        defaultScenarioActionCount = 0
        reset()
    }

    fun selectScenario(
        characterCount: Int,
        characterComboFull: List<Int>,
        endSkillFull: List<Int>,
        skipComboCooldown: Boolean,
        characterDied: Set<Int> = emptySet(),
    ): SelectResult {
        reset()
        val r = root ?: return SelectResult(false, statusMessage = "未加载排轴")
        val clampedCount = characterCount.coerceIn(1, 4)

        if (!skipComboCooldown) {
            for (op in 1..clampedCount) {
                if (op in characterDied) continue
                if (op !in characterComboFull) {
                    return SelectResult(false, statusMessage = "等待全员连携冷却完成")
                }
            }
        }

        for (sc in r.scenarioList) {
            if (!scenarioFitsParty(sc, clampedCount)) {
                continue
            }
            if (!scenarioMatchesEndSkill(sc, endSkillFull, characterDied)) {
                continue
            }
            val actions = collectTimelineActions(sc)
            if (actions.isEmpty()) {
                continue
            }
            selectedId = sc.id
            selectedName = sc.name.ifBlank { sc.id }
            selectedTotalActions = actions.size
            queue.clear()
            queue.addAll(actions)
            started = true
            waitingHeadPaused = false
            externalPaused = false
            startRealMs = clockMs()
            pausedAtMs = 0L
            pausedDurationMs = 0L
            headWaitingSinceMs = -1L
            endFrame = computeTimelineEndFrame(sc)
            return SelectResult(
                selected = true,
                scenarioName = sc.name,
                statusMessage = "排轴执行: ${sc.name.ifBlank { sc.id }}",
            )
        }

        return SelectResult(false, statusMessage = "暂无终结技就绪的匹配排轴方案")
    }

    /**
     * Pauses/resumes the timeline clock for external combat interruptions
     * (e.g. CombatState.PAUSED cutscenes/menus or active 1.5s ultimate long-presses).
     */
    fun setExternalPaused(paused: Boolean) {
        if (!started || externalPaused == paused) return
        val now = clockMs()
        val wasPaused = isClockPaused
        externalPaused = paused
        if (paused) {
            if (waitingHeadPaused && headWaitingSinceMs >= 0L && headExternalPauseStartMs < 0L) {
                headExternalPauseStartMs = now
            }
        } else {
            if (waitingHeadPaused && headWaitingSinceMs >= 0L && headExternalPauseStartMs >= 0L) {
                headWaitingSinceMs += (now - headExternalPauseStartMs).coerceAtLeast(0L)
            }
            headExternalPauseStartMs = -1L
        }
        syncPauseTransition(wasPaused, isClockPaused)
    }

    fun frontAction(): EndAxisAction? {
        if (!started || queue.isEmpty()) return null
        val head = queue.first()
        if (head.startTime > currentFrame()) return null
        if (!waitingHeadPaused) {
            val wasPaused = isClockPaused
            waitingHeadPaused = true
            syncPauseTransition(wasPaused, isClockPaused)
            if (headWaitingSinceMs < 0L) {
                val now = clockMs()
                headWaitingSinceMs = now
                if (externalPaused) {
                    headExternalPauseStartMs = now
                }
            }
        }
        return head
    }

    fun headWaitDurationMs(): Long {
        if (!started || !waitingHeadPaused || headWaitingSinceMs < 0L) return 0L
        val effectiveNow = if (externalPaused && headExternalPauseStartMs >= 0L) {
            headExternalPauseStartMs
        } else {
            clockMs()
        }
        return (effectiveNow - headWaitingSinceMs).coerceAtLeast(0L)
    }

    fun resetHeadWaitTimer() {
        if (waitingHeadPaused) {
            val now = clockMs()
            headWaitingSinceMs = now
            headExternalPauseStartMs = if (externalPaused) now else -1L
        }
    }

    fun popFrontAction() {
        if (!started || queue.isEmpty()) return
        queue.removeFirst()
        headWaitingSinceMs = -1L
        headExternalPauseStartMs = -1L
        if (waitingHeadPaused) {
            val wasPaused = isClockPaused
            waitingHeadPaused = false
            syncPauseTransition(wasPaused, isClockPaused)
        }
    }

    fun isActionFinished(): Boolean {
        if (!started) return true
        if (queue.isNotEmpty()) return false
        return currentFrame() >= endFrame
    }

    fun hasUltimateFreeScenario(): Boolean {
        val r = root ?: return false
        return r.scenarioList.any { sc ->
            val hasUlt = sc.data.tracks.any { trackHasUltimate(it) }
            !hasUlt && collectTimelineActions(sc).isNotEmpty()
        }
    }

    fun reset() {
        selectedId = ""
        selectedName = ""
        selectedTotalActions = 0
        queue.clear()
        started = false
        waitingHeadPaused = false
        externalPaused = false
        startRealMs = 0L
        pausedAtMs = 0L
        pausedDurationMs = 0L
        headWaitingSinceMs = -1L
        headExternalPauseStartMs = -1L
        endFrame = 0
    }

    fun snapshotHud(
        combatState: CombatState,
        ultimateInFlight: Boolean,
        statusNote: String,
        activeSlotName: String?,
    ): EndAxisHudSnapshot {
        if (root == null) {
            return EndAxisHudSnapshot(
                phase = EndAxisHudPhase.INVALID,
                title = activeSlotName?.takeIf { it.isNotBlank() } ?: "排轴未就绪",
                detailText = statusNote.ifBlank { "未配置有效分享码" },
            )
        }

        val fallbackTitle = activeSlotName?.takeIf { it.isNotBlank() }
            ?: defaultScenarioName.ifBlank { "EndAxis" }

        if (combatState == CombatState.IDLE) {
            return EndAxisHudSnapshot(
                phase = EndAxisHudPhase.STANDBY,
                title = fallbackTitle,
                detailText = "待进战 · ${executableScenarioCount}套方案",
                totalSteps = defaultScenarioActionCount,
            )
        }

        if (!started) {
            val phase = if (combatState == CombatState.PAUSED) {
                EndAxisHudPhase.PAUSED
            } else {
                EndAxisHudPhase.WAITING_SELECT
            }
            return EndAxisHudSnapshot(
                phase = phase,
                title = fallbackTitle,
                detailText = if (combatState == CombatState.PAUSED) "动画/菜单暂停中" else statusNote.ifBlank { "等待排轴触发条件" },
                totalSteps = defaultScenarioActionCount,
            )
        }

        val curFrame = currentFrame()
        val elapsedSec = ((curFrame - TIMELINE_FRAME_BASE).coerceAtLeast(0) / TIMELINE_FPS).toFloat()
        val totalSec = ((endFrame - TIMELINE_FRAME_BASE).coerceAtLeast(0) / TIMELINE_FPS).toFloat()
        val completed = (selectedTotalActions - queue.size).coerceAtLeast(0)
        val head = queue.firstOrNull()
        val second = if (queue.size >= 2) queue[1] else null

        fun toHudItem(act: EndAxisAction): EndAxisHudActionItem = EndAxisHudActionItem(
            operatorSlot = (act.trackIdx + 1).coerceIn(1, 4),
            isUltimate = act.type == "ultimate",
            noEnergyCost = act.noEnergyCost,
            triggerSec = ((act.startTime - TIMELINE_FRAME_BASE).coerceAtLeast(0) / TIMELINE_FPS).toFloat(),
            etaSec = ((act.startTime - curFrame).coerceAtLeast(0) / TIMELINE_FPS).toFloat(),
        )

        val phase: EndAxisHudPhase
        val detail: String
        when {
            combatState == CombatState.PAUSED -> {
                phase = EndAxisHudPhase.PAUSED
                detail = "播片/菜单冻结"
            }
            ultimateInFlight -> {
                phase = EndAxisHudPhase.HOLDING_ULTIMATE
                detail = "终结技长按中"
            }
            waitingHeadPaused && head != null -> {
                phase = EndAxisHudPhase.WAITING_RESOURCE
                val waitSec = String.format(Locale.US, "%.1fs", headWaitDurationMs() / 1000f)
                detail = if (head.type == "ultimate") {
                    "待${(head.trackIdx + 1).coerceIn(1, 4)}号大招 ($waitSec)"
                } else {
                    "待技力 ($waitSec)"
                }
            }
            head == null -> {
                phase = EndAxisHudPhase.RUNNING
                detail = "本轮收尾中"
            }
            else -> {
                phase = EndAxisHudPhase.RUNNING
                detail = "${completed}/${selectedTotalActions}步"
            }
        }

        return EndAxisHudSnapshot(
            phase = phase,
            title = selectedName.ifBlank { fallbackTitle },
            detailText = detail,
            elapsedSec = elapsedSec,
            totalSec = totalSec,
            completedSteps = completed,
            totalSteps = selectedTotalActions,
            nextAction = head?.let(::toHudItem),
            upcomingAction = second?.let(::toHudItem),
        )
    }

    internal fun currentFrame(): Int {
        if (!started) return 0
        val effectiveNow = if (isClockPaused) pausedAtMs else clockMs()
        val elapsedMs = (effectiveNow - startRealMs - pausedDurationMs).coerceAtLeast(0L)
        return TIMELINE_FRAME_BASE + ((elapsedMs / 1000.0) * TIMELINE_FPS).toInt()
    }

    private fun syncPauseTransition(wasPaused: Boolean, nowPaused: Boolean) {
        if (!wasPaused && nowPaused) {
            pausedAtMs = clockMs()
        } else if (wasPaused && !nowPaused) {
            pausedDurationMs += (clockMs() - pausedAtMs).coerceAtLeast(0L)
        }
    }

    private fun decodeShareCode(code: String): String {
        require(code.length <= MAX_ENCODED_CHARS) { "分享码长度超出上限" }
        val normalized = code
            .filterNot { it.isWhitespace() }
            .replace('+', '-')
            .replace('/', '_')
            .trimEnd('=')
        require(normalized.isNotEmpty()) { "分享码为空" }
        val compressed = Base64.getUrlDecoder().decode(normalized)
        GZIPInputStream(ByteArrayInputStream(compressed)).use { gis ->
            val buf = ByteArray(8192)
            val out = ByteArrayOutputStream()
            var total = 0
            while (true) {
                val n = gis.read(buf)
                if (n < 0) break
                total += n
                require(total <= MAX_PLAIN_BYTES) { "解压体积超过 5MB" }
                out.write(buf, 0, n)
            }
            return out.toString(Charsets.UTF_8.name())
        }
    }

    private fun parseTimelineJson(jsonText: String): TimelineRootRaw {
        val element = json.parseToJsonElement(jsonText)
        val obj = element as? JsonObject ?: error("顶层必须为 JSON 对象")
        val kind = obj["kind"]?.jsonPrimitive?.content.orEmpty()
        return if (kind == ENDAXIS_PROJECT_KIND) {
            val project = json.decodeFromJsonElement<EndAxisProjectRaw>(element)
            convertEndAxisProject(project)
        } else {
            json.decodeFromJsonElement<TimelineRootRaw>(element)
        }
    }

    private fun convertEndAxisProject(project: EndAxisProjectRaw): TimelineRootRaw {
        require(project.fps > 0) { "无效的项目 FPS: ${project.fps}" }
        val srcFps = project.fps.toDouble()
        fun toTimelineFrames(projectFrames: Double): Int =
            (projectFrames * TIMELINE_FPS / srcFps).roundToInt()

        fun blockFramesInProjectFps(blockFramesAt30: Int): Double =
            blockFramesAt30.toDouble() * (srcFps / BLOCK_FRAMES_BASE_FPS)

        fun blockFramesAt60Fps(blockFramesAt30: Int): Int =
            (blockFramesAt30.toDouble() * (TIMELINE_FPS / BLOCK_FRAMES_BASE_FPS)).roundToInt()

        val scenarios = project.scenarios.map { ps ->
            var skipped = 0
            val convertedEndFrame = ps.battle.simulationRange?.endFrame?.let {
                TIMELINE_FRAME_BASE + toTimelineFrames(it.toDouble())
            }
            val tracks = ps.tracks.map { track ->
                if (track == null) {
                    TimelineTrackRaw()
                } else {
                    val starts = resolveSkillCastStartFrames(track.skillCasts, ::blockFramesInProjectFps)
                    val actions = ArrayList<TimelineActionRaw>(track.skillCasts.size)
                    track.skillCasts.forEachIndexed { idx, cast ->
                        val start = starts[idx]
                        if (start == null) {
                            skipped++
                            return@forEachIndexed
                        }
                        val (actionType, noEnergyCost) = endAxisCastType(cast)
                        val blockFrames = lookupBlockFrames(cast, actionType)
                        actions.add(
                            TimelineActionRaw(
                                type = actionType,
                                startTime = TIMELINE_FRAME_BASE + toTimelineFrames(start),
                                duration = blockFramesAt60Fps(blockFrames),
                                name = cast.source.skillKey,
                                id = cast.id,
                                noEnergyCost = noEnergyCost,
                            ),
                        )
                    }
                    TimelineTrackRaw(actions = actions)
                }
            }
            TimelineScenarioRaw(
                id = ps.id,
                name = ps.name,
                data = TimelineDataRaw(tracks = tracks),
                endFrame = convertedEndFrame,
                skippedCasts = skipped,
            )
        }
        return TimelineRootRaw(kind = project.kind, scenarioList = scenarios)
    }

    private fun lookupBlockFrames(cast: EndAxisSkillCastRaw, actionType: String): Int {
        val key = cast.source.skillKey
        if (key.isNotEmpty()) {
            blockFramesMap[key]?.let { return it }
        }
        return DEFAULT_BLOCK_FRAMES[actionType]
            ?: DEFAULT_BLOCK_FRAMES[cast.source.skillGroupKey]
            ?: 0
    }

    private fun resolveSkillCastStartFrames(
        casts: List<EndAxisSkillCastRaw>,
        toProjectWidth: (Int) -> Double,
    ): Map<Int, Double> {
        val idToIndex = HashMap<String, Int>(casts.size)
        casts.forEachIndexed { idx, c ->
            if (c.id.isNotBlank() && !idToIndex.containsKey(c.id)) {
                idToIndex[c.id] = idx
            }
        }
        val starts = HashMap<Int, Double>(casts.size)
        val failed = HashSet<Int>()
        val visiting = HashSet<Int>()

        fun resolve(idx: Int): Double? {
            starts[idx]?.let { return it }
            if (idx in failed || idx in visiting || idx !in casts.indices) return null

            visiting.add(idx)
            val cast = casts[idx]
            val resolved: Double? = when {
                cast.placement.startFrame != null -> cast.placement.startFrame.toDouble()
                cast.placement.afterCastId.isNotBlank() -> {
                    val prevIdx = idToIndex[cast.placement.afterCastId]
                    val prevStart = if (prevIdx != null) resolve(prevIdx) else null
                    if (prevStart != null && prevIdx != null) {
                        val prevCast = casts[prevIdx]
                        val (prevType, _) = endAxisCastType(prevCast)
                        val prevBlock30 = lookupBlockFrames(prevCast, prevType)
                        if (prevBlock30 > 0) prevStart + toProjectWidth(prevBlock30) else null
                    } else {
                        null
                    }
                }
                else -> null
            }
            visiting.remove(idx)

            if (resolved == null) {
                failed.add(idx)
                return null
            }
            starts[idx] = resolved
            return resolved
        }

        for (idx in casts.indices) {
            resolve(idx)
        }
        return starts
    }

    private fun endAxisCastType(cast: EndAxisSkillCastRaw): Pair<String, Boolean> {
        val noEnergyCost = cast.source.skillGroupKey == "stanceTermination" ||
            cast.source.action == "stanceTermination"
        val normalizedAction = when (cast.source.action) {
            "ultimate" -> "ultimate"
            "battleSkill", "enhancedBattleSkill", "stanceTermination", "skill" -> "skill"
            "" -> ""
            else -> cast.source.action
        }
        if (normalizedAction.isNotEmpty()) {
            return normalizedAction to noEnergyCost
        }
        val normalizedGroup = when (cast.source.skillGroupKey) {
            "ultimate" -> "ultimate"
            "battleSkill", "enhancedBattleSkill", "stanceTermination", "skill" -> "skill"
            else -> cast.source.skillGroupKey
        }
        return normalizedGroup to noEnergyCost
    }

    private fun scenarioFitsParty(sc: TimelineScenarioRaw, characterCount: Int): Boolean {
        for (i in characterCount until sc.data.tracks.size) {
            if (trackHasExecutableAction(sc.data.tracks[i])) return false
        }
        return true
    }

    private fun scenarioMatchesEndSkill(
        sc: TimelineScenarioRaw,
        endSkillFull: List<Int>,
        characterDied: Set<Int> = emptySet(),
    ): Boolean {
        for (i in sc.data.tracks.indices) {
            if (!trackHasUltimate(sc.data.tracks[i])) continue
            val op = i + 1
            if (op in characterDied || op !in endSkillFull) return false
        }
        return true
    }

    private fun trackHasUltimate(track: TimelineTrackRaw): Boolean =
        track.actions.any { it.type == "ultimate" }

    private fun trackHasExecutableAction(track: TimelineTrackRaw): Boolean =
        track.actions.any {
            it.type == "ultimate" ||
                it.type == "skill" ||
                it.type == "battleSkill" ||
                it.type == "enhancedBattleSkill" ||
                it.type == "stanceTermination"
        }

    private fun computeTimelineEndFrame(sc: TimelineScenarioRaw): Int {
        sc.endFrame?.let { return it }
        var maxFrame = TIMELINE_FRAME_BASE
        for (track in sc.data.tracks) {
            for (a in track.actions) {
                maxFrame = max(maxFrame, a.startTime + a.duration)
            }
        }
        return maxFrame
    }

    private fun collectTimelineActions(sc: TimelineScenarioRaw): List<EndAxisAction> {
        val out = ArrayList<EndAxisAction>()
        sc.data.tracks.forEachIndexed { trackIdx, track ->
            if (trackIdx !in 0..3) return@forEachIndexed
            for (a in track.actions) {
                val type = when (a.type) {
                    "battleSkill", "enhancedBattleSkill", "stanceTermination", "skill" -> "skill"
                    "ultimate" -> "ultimate"
                    else -> continue
                }
                out.add(
                    EndAxisAction(
                        type = type,
                        trackIdx = trackIdx,
                        startTime = a.startTime,
                        duration = a.duration,
                        name = a.name,
                        id = a.id,
                        noEnergyCost = a.noEnergyCost || a.type == "stanceTermination",
                    ),
                )
            }
        }
        out.sortWith(compareBy<EndAxisAction> { it.startTime }.thenBy { it.trackIdx })
        return out
    }

    companion object {
        private const val TIMELINE_FRAME_BASE = 300
        private const val TIMELINE_FPS = 60.0
        private const val BLOCK_FRAMES_BASE_FPS = 30.0
        private const val ENDAXIS_PROJECT_KIND = "EndaxisProject"
        private const val MAX_PLAIN_BYTES = 5 shl 20
        private const val MAX_ENCODED_CHARS = 8 shl 20

        private val DEFAULT_BLOCK_FRAMES = mapOf(
            "basicAttack" to 21,
            "skill" to 39,
            "comboSkill" to 43,
            "ultimate" to 86,
        )

        private val json = Json { ignoreUnknownKeys = true }

        fun loadBlockFramesFromAssets(context: Context): Map<String, Int> {
            return runCatching {
                val raw = context.assets.open("endaxis_block_frames.json").bufferedReader().use { it.readText() }
                json.decodeFromString<Map<String, Int>>(raw)
            }.getOrDefault(emptyMap())
        }

        fun inspect(
            code: String,
            blockFramesMap: Map<String, Int> = emptyMap(),
        ): InspectionResult = EndAxisTimeline(blockFramesMap = blockFramesMap).inspectTimelineCode(code)
    }
}
