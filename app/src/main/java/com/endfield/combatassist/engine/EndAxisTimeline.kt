package com.endfield.combatassist.engine

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Faithful Kotlin port of MaaEnd's EndAxisTimeline (endaxistimeline.go).
 * Supports both legacy scenarioList JSON and new EndaxisProject share codes (base64url(gzip(json))).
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

    @Serializable
    private data class TimelineActionRaw(
        val type: String = "",
        val startTime: Int = 0,
        val duration: Int = 0,
        val name: String = "",
        val id: String = "",
        val noEnergyCost: Boolean = false,
    )

    @Serializable
    private data class TimelineTrackRaw(
        val id: String = "",
        val actions: List<TimelineActionRaw> = emptyList(),
    )

    @Serializable
    private data class TimelineDataRaw(
        val tracks: List<TimelineTrackRaw> = emptyList(),
    )

    @Serializable
    private data class TimelineScenarioRaw(
        val id: String = "",
        val name: String = "",
        val data: TimelineDataRaw = TimelineDataRaw(),
        val endFrame: Int? = null,
        val skippedCasts: Int = 0,
    )

    @Serializable
    private data class TimelineRootRaw(
        val kind: String = "",
        val scenarioList: List<TimelineScenarioRaw> = emptyList(),
    )

    @Serializable
    private data class SimulationRangeRaw(
        val endFrame: Int? = null,
    )

    @Serializable
    private data class BattleRaw(
        val simulationRange: SimulationRangeRaw? = null,
    )

    @Serializable
    private data class SkillCastSourceRaw(
        val skillGroupKey: String = "",
        val skillKey: String = "",
        val action: String = "",
    )

    @Serializable
    private data class SkillCastPlacementRaw(
        val startFrame: Int? = null,
        val afterCastId: String = "",
    )

    @Serializable
    private data class EndAxisSkillCastRaw(
        val id: String = "",
        val source: SkillCastSourceRaw = SkillCastSourceRaw(),
        val placement: SkillCastPlacementRaw = SkillCastPlacementRaw(),
    )

    @Serializable
    private data class EndAxisProjectTrackRaw(
        val skillCasts: List<EndAxisSkillCastRaw> = emptyList(),
    )

    @Serializable
    private data class EndAxisProjectScenarioRaw(
        val id: String = "",
        val name: String = "",
        val battle: BattleRaw = BattleRaw(),
        val tracks: List<EndAxisProjectTrackRaw?> = emptyList(),
    )

    @Serializable
    private data class EndAxisProjectRaw(
        val kind: String = "",
        val fps: Int = 30,
        val scenarios: List<EndAxisProjectScenarioRaw> = emptyList(),
    )

    private var root: TimelineRootRaw? = null
    private var selectedId: String = ""
    private val queue = ArrayDeque<EndAxisAction>()
    private var started: Boolean = false
    private var paused: Boolean = false
    private var startRealMs: Long = 0L
    private var pausedAtMs: Long = 0L
    private var pausedDurationMs: Long = 0L
    private var endFrame: Int = 0

    fun setTimelineCode(code: String): LoadResult {
        val trimmed = code.trim()
        if (trimmed.isEmpty()) {
            root = null
            reset()
            return LoadResult(ok = false, errorMessage = "分享码为空")
        }

        val jsonText = runCatching { decodeShareCode(trimmed) }.getOrElse { e ->
            root = null
            reset()
            return LoadResult(ok = false, errorMessage = "解码失败: ${e.message}")
        }

        val parsed = runCatching { parseTimelineJson(jsonText) }.getOrElse { e ->
            root = null
            reset()
            return LoadResult(ok = false, errorMessage = "JSON 解析失败: ${e.message}")
        }

        root = parsed
        reset()
        return LoadResult(
            ok = true,
            scenarioCount = parsed.scenarioList.size,
            skippedCastCount = parsed.scenarioList.sumOf { it.skippedCasts },
            hasUltimateFreeScenario = hasUltimateFreeScenario(),
        )
    }

    fun selectScenario(
        characterCount: Int,
        characterComboFull: List<Int>,
        endSkillFull: List<Int>,
        skipComboCooldown: Boolean,
    ): SelectResult {
        reset()
        val r = root ?: return SelectResult(false, statusMessage = "未加载排轴")

        if (!skipComboCooldown) {
            for (op in 1..characterCount) {
                if (op !in characterComboFull) {
                    return SelectResult(false, statusMessage = "等待全员连携冷却完成")
                }
            }
        }

        for (sc in r.scenarioList) {
            if (!scenarioMatchesEndSkill(sc, endSkillFull, characterCount)) {
                continue
            }
            val actions = collectTimelineActions(sc)
            if (actions.isEmpty()) {
                continue
            }
            selectedId = sc.id
            queue.clear()
            queue.addAll(actions)
            started = true
            paused = false
            startRealMs = clockMs()
            pausedDurationMs = 0L
            endFrame = computeTimelineEndFrame(sc)
            return SelectResult(
                selected = true,
                scenarioName = sc.name,
                statusMessage = "排轴执行: ${sc.name.ifBlank { sc.id }}",
            )
        }

        return SelectResult(false, statusMessage = "暂无终结技就绪的匹配排轴方案")
    }

    fun frontAction(): EndAxisAction? {
        if (!started || queue.isEmpty()) return null
        val head = queue.first()
        if (head.startTime > currentFrame()) return null
        pause()
        return head
    }

    fun popFrontAction() {
        if (!started || queue.isEmpty()) return
        queue.removeFirst()
        resume()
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
        queue.clear()
        started = false
        paused = false
        startRealMs = 0L
        pausedAtMs = 0L
        pausedDurationMs = 0L
        endFrame = 0
    }

    private fun currentFrame(): Int {
        if (!started) return 0
        var elapsedMs = clockMs() - startRealMs - pausedDurationMs
        if (paused) {
            elapsedMs -= (clockMs() - pausedAtMs)
        }
        return TIMELINE_FRAME_BASE + ((elapsedMs / 1000.0) * TIMELINE_FPS).toInt()
    }

    private fun pause() {
        if (paused) return
        pausedAtMs = clockMs()
        paused = true
    }

    private fun resume() {
        if (!paused) return
        pausedDurationMs += (clockMs() - pausedAtMs).coerceAtLeast(0L)
        paused = false
    }

    private fun decodeShareCode(code: String): String {
        val trimmed = code.trim().trimEnd('=')
        require(trimmed.isNotEmpty()) { "分享码为空" }
        val compressed = Base64.getUrlDecoder().decode(trimmed)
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
        val head = json.decodeFromString<TimelineRootRaw>(jsonText)
        if (head.kind != ENDAXIS_PROJECT_KIND) {
            return head
        }
        val project = json.decodeFromString<EndAxisProjectRaw>(jsonText)
        return convertEndAxisProject(project)
    }

    private fun convertEndAxisProject(project: EndAxisProjectRaw): TimelineRootRaw {
        require(project.fps > 0) { "无效的项目 FPS: ${project.fps}" }
        fun toFrames(projectFrames: Int): Int =
            (projectFrames.toDouble() * TIMELINE_FPS / project.fps.toDouble()).roundToInt()

        val scenarios = project.scenarios.map { ps ->
            var skipped = 0
            val convertedEndFrame = ps.battle.simulationRange?.endFrame?.let { TIMELINE_FRAME_BASE + toFrames(it) }
            val tracks = ps.tracks.map { track ->
                if (track == null) {
                    TimelineTrackRaw()
                } else {
                    val starts = resolveSkillCastStartFrames(track.skillCasts)
                    val actions = ArrayList<TimelineActionRaw>(track.skillCasts.size)
                    for (cast in track.skillCasts) {
                        val start = starts[cast.id]
                        if (start == null) {
                            skipped++
                            continue
                        }
                        val (actionType, noEnergyCost) = endAxisCastType(cast)
                        val blockFrames = blockFramesMap[cast.source.skillKey]
                            ?: DEFAULT_BLOCK_FRAMES[actionType]
                            ?: 0
                        actions.add(
                            TimelineActionRaw(
                                type = actionType,
                                startTime = TIMELINE_FRAME_BASE + toFrames(start),
                                duration = toFrames(blockFrames),
                                name = cast.source.skillKey,
                                id = cast.id,
                                noEnergyCost = noEnergyCost,
                            )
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

    private fun resolveSkillCastStartFrames(casts: List<EndAxisSkillCastRaw>): Map<String, Int> {
        val byId = casts.associateBy { it.id }
        val starts = HashMap<String, Int>(casts.size)
        val failed = HashSet<String>()

        fun resolve(id: String, depth: Int): Int? {
            starts[id]?.let { return it }
            val cast = byId[id] ?: return null
            if (id in failed || depth > casts.size) return null

            val resolved: Int? = when {
                cast.placement.startFrame != null -> cast.placement.startFrame
                cast.placement.afterCastId.isNotEmpty() -> {
                    val prevId = cast.placement.afterCastId
                    val prevStart = resolve(prevId, depth + 1)
                    val prevKey = byId[prevId]?.source?.skillKey
                    val prevWidth = if (prevKey != null) blockFramesMap[prevKey] else null
                    if (prevStart != null && prevWidth != null) prevStart + prevWidth else null
                }
                else -> null
            }

            if (resolved == null) {
                failed.add(id)
                return null
            }
            starts[id] = resolved
            return resolved
        }

        for (c in casts) {
            resolve(c.id, 0)
        }
        return starts
    }

    private fun endAxisCastType(cast: EndAxisSkillCastRaw): Pair<String, Boolean> {
        val noEnergyCost = cast.source.skillGroupKey == "stanceTermination"
        when (cast.source.action) {
            "ultimate" -> return "ultimate" to noEnergyCost
            "battleSkill" -> return "skill" to noEnergyCost
            "" -> {}
            else -> return cast.source.action to noEnergyCost
        }
        return when (cast.source.skillGroupKey) {
            "ultimate" -> "ultimate" to noEnergyCost
            "battleSkill", "enhancedBattleSkill", "stanceTermination" -> "skill" to noEnergyCost
            else -> cast.source.skillGroupKey to noEnergyCost
        }
    }

    private fun scenarioMatchesEndSkill(
        sc: TimelineScenarioRaw,
        endSkillFull: List<Int>,
        characterCount: Int,
    ): Boolean {
        for (i in 0 until characterCount) {
            if (i >= sc.data.tracks.size) continue
            if (!trackHasUltimate(sc.data.tracks[i])) continue
            if ((i + 1) !in endSkillFull) return false
        }
        return true
    }

    private fun trackHasUltimate(track: TimelineTrackRaw): Boolean =
        track.actions.any { it.type == "ultimate" }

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
            for (a in track.actions) {
                val type = when (a.type) {
                    "battleSkill" -> "skill"
                    "ultimate", "skill" -> a.type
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
                        noEnergyCost = a.noEnergyCost,
                    )
                )
            }
        }
        out.sortWith(compareBy<EndAxisAction> { it.startTime }.thenBy { it.trackIdx })
        return out
    }

    companion object {
        private const val TIMELINE_FRAME_BASE = 300
        private const val TIMELINE_FPS = 60.0
        private const val ENDAXIS_PROJECT_KIND = "EndaxisProject"
        private const val MAX_PLAIN_BYTES = 5 shl 20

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
    }
}
