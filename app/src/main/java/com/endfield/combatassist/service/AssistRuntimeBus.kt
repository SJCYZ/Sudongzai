package com.endfield.combatassist.service

import com.endfield.combatassist.engine.CombatState
import com.endfield.combatassist.engine.EndAxisHudSnapshot
import com.endfield.combatassist.input.TouchBackend
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.observability.AppError
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class AssistRuntimeState(
    val serviceRunning: Boolean = false,
    val paused: Boolean = false,
    val combatState: CombatState = CombatState.IDLE,
    val fps: Float = 0f,
    val inferMs: Long = 0L,
    val frameP95Ms: Float = 0f,
    val energyLevel: Int = -1,
    val characterCount: Int = 0,
    val statusText: String = "未启动",
    val backendName: String = "-",
    val activeInferenceTag: String = "-",
    val lastError: String? = null,
    val lastAppError: AppError? = null,
    val latestDetections: List<DetectionBox> = emptyList(),
    val endAxisHud: EndAxisHudSnapshot? = null,
)

object AssistRuntimeBus {
    private val _state = MutableStateFlow(AssistRuntimeState())
    val state: StateFlow<AssistRuntimeState> = _state.asStateFlow()

    @Volatile
    var activeTouchBackend: TouchBackend? = null

    fun update(transform: (AssistRuntimeState) -> AssistRuntimeState) {
        _state.update(transform)
    }

    fun resetStopped(error: String? = null, appError: AppError? = null) {
        activeTouchBackend = null
        _state.value = AssistRuntimeState(
            serviceRunning = false,
            statusText = error ?: "未启动",
            lastError = error,
            lastAppError = appError,
        )
    }
}
