package com.endfield.combatassist.engine

import kotlinx.serialization.Serializable

@Serializable
internal data class TimelineActionRaw(
    val type: String = "",
    val startTime: Int = 0,
    val duration: Int = 0,
    val name: String = "",
    val id: String = "",
    val noEnergyCost: Boolean = false,
)

@Serializable
internal data class TimelineTrackRaw(
    val id: String = "",
    val actions: List<TimelineActionRaw> = emptyList(),
)

@Serializable
internal data class TimelineDataRaw(
    val tracks: List<TimelineTrackRaw> = emptyList(),
)

@Serializable
internal data class TimelineScenarioRaw(
    val id: String = "",
    val name: String = "",
    val data: TimelineDataRaw = TimelineDataRaw(),
    val endFrame: Int? = null,
    val skippedCasts: Int = 0,
)

@Serializable
internal data class TimelineRootRaw(
    val kind: String = "",
    val scenarioList: List<TimelineScenarioRaw> = emptyList(),
)

@Serializable
internal data class SimulationRangeRaw(
    val endFrame: Int? = null,
)

@Serializable
internal data class BattleRaw(
    val simulationRange: SimulationRangeRaw? = null,
)

@Serializable
internal data class SkillCastSourceRaw(
    val skillGroupKey: String = "",
    val skillKey: String = "",
    val action: String = "",
)

@Serializable
internal data class SkillCastPlacementRaw(
    val startFrame: Int? = null,
    val afterCastId: String = "",
)

@Serializable
internal data class EndAxisSkillCastRaw(
    val id: String = "",
    val source: SkillCastSourceRaw = SkillCastSourceRaw(),
    val placement: SkillCastPlacementRaw = SkillCastPlacementRaw(),
)

@Serializable
internal data class EndAxisProjectTrackRaw(
    val skillCasts: List<EndAxisSkillCastRaw> = emptyList(),
)

@Serializable
internal data class EndAxisProjectScenarioRaw(
    val id: String = "",
    val name: String = "",
    val battle: BattleRaw = BattleRaw(),
    val tracks: List<EndAxisProjectTrackRaw?> = emptyList(),
)

@Serializable
internal data class EndAxisProjectRaw(
    val kind: String = "",
    val fps: Int = 30,
    val scenarios: List<EndAxisProjectScenarioRaw> = emptyList(),
)
