package com.endfield.combatassist.service

import android.content.Context
import com.endfield.combatassist.engine.CombatState
import com.endfield.combatassist.engine.EndAxisHudPhase
import com.endfield.combatassist.engine.EndAxisHudSnapshot
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.DetectionBox
import com.endfield.combatassist.observability.AppLogger
import com.endfield.combatassist.observability.ErrorCode
import com.endfield.combatassist.ui.overlay.CalibrationOverlay
import com.endfield.combatassist.ui.overlay.DebugBoxOverlay
import com.endfield.combatassist.ui.overlay.EndAxisFloatingOverlay
import com.endfield.combatassist.ui.overlay.FloatingControlOverlay

/**
 * Coordinates the three system overlays (FloatingControl, DebugBox, Calibration)
 * with dismissal guards, atomic config patches, and thread-safe visibility.
 */
class OverlayCoordinator(
    private val context: Context,
    private val onTogglePause: () -> Unit,
    private val onRequestPauseForCalibration: () -> Unit,
    private val onToggleDebugBoxes: () -> Unit,
    private val onPatchConfig: ((AppConfig) -> AppConfig) -> Unit,
    private val onSaveCalibration: (CalibrationProfile) -> Unit,
    private val onStopService: () -> Unit,
) {
    @Volatile
    private var floatingOverlay: FloatingControlOverlay? = null

    @Volatile
    private var debugOverlay: DebugBoxOverlay? = null

    @Volatile
    private var endAxisOverlay: EndAxisFloatingOverlay? = null

    @Volatile
    private var calibrationOverlay: CalibrationOverlay? = null

    @Volatile
    private var dismissed: Boolean = false

    @Volatile
    private var currentConfig: AppConfig = AppConfig()

    @Volatile
    private var currentCalibration: CalibrationProfile = CalibrationProfile()

    fun setup(config: AppConfig, calibration: CalibrationProfile) {
        if (dismissed) return
        currentConfig = config
        currentCalibration = calibration

        debugOverlay = DebugBoxOverlay(context).apply {
            updateCalibration(calibration)
            setVisible(config.debug.showDebugBoxes)
        }

        endAxisOverlay = EndAxisFloatingOverlay(
            context = context,
            onHideRequested = {
                onPatchConfig { it.copy(endAxis = it.endAxis.copy(showFloatingHud = false)) }
            },
        ).apply {
            val shouldShow = config.endAxis.enabled && config.endAxis.showFloatingHud
            if (shouldShow) {
                updateSnapshot(initialStandbyEndAxisSnapshot(config))
            }
            setVisible(shouldShow)
        }

        val needsCalibration = calibration.customizedKeys.isEmpty()
        floatingOverlay = FloatingControlOverlay(
            context = context,
            initialConfig = config.toLegacyCombatConfig(),
            onTogglePause = onTogglePause,
            onToggleDebugBoxes = onToggleDebugBoxes,
            onOpenCalibration = { openCalibration() },
            onPatchConfig = onPatchConfig,
            onStopService = onStopService,
        ).apply {
            show()
            if (needsCalibration) {
                setCalibrationHintVisible(true)
                AppLogger.warn("Overlay", "Calibration profile has no customized keys", ErrorCode.CALIBRATION_NOT_DONE)
            }
        }
    }

    fun onConfigUpdated(updated: AppConfig) {
        if (dismissed) return
        val prev = currentConfig
        currentConfig = updated
        if (prev.debug.showDebugBoxes != updated.debug.showDebugBoxes) {
            debugOverlay?.setVisible(updated.debug.showDebugBoxes)
        }
        val showAxisHud = updated.endAxis.enabled && updated.endAxis.showFloatingHud && calibrationOverlay == null
        if (showAxisHud) {
            val slotOrCodeChanged = !prev.endAxis.enabled ||
                prev.endAxis.shareCode != updated.endAxis.shareCode ||
                prev.endAxis.activeSlotId != updated.endAxis.activeSlotId ||
                prev.endAxis.activeSlot?.name != updated.endAxis.activeSlot?.name
            if (slotOrCodeChanged) {
                endAxisOverlay?.updateSnapshot(initialStandbyEndAxisSnapshot(updated))
            }
            endAxisOverlay?.setVisible(true)
        } else {
            endAxisOverlay?.setVisible(false)
        }
        floatingOverlay?.updateQuickToggles(updated.toLegacyCombatConfig())
    }

    fun onCalibrationUpdated(updated: CalibrationProfile) {
        if (dismissed) return
        currentCalibration = updated
        debugOverlay?.updateCalibration(updated)
        floatingOverlay?.setCalibrationHintVisible(updated.customizedKeys.isEmpty())
    }

    fun setPausedUi(paused: Boolean) {
        if (dismissed) return
        floatingOverlay?.setPausedUi(paused)
        endAxisOverlay?.setServicePaused(paused)
    }

    fun updateDebugWaiting(capW: Int, capH: Int, rotationDeg: Int) {
        if (dismissed) return
        debugOverlay?.updateWaiting(capW, capH, rotationDeg)
    }

    fun getInferenceMaskRects(screenW: Int, screenH: Int, rotationDeg: Int = 0): FloatArray? {
        if (dismissed) return null
        val floatRect = floatingOverlay?.getNormalizedMaskRect(screenW, screenH, rotationDeg)
        val axisRect = endAxisOverlay?.getNormalizedMaskRect(screenW, screenH, rotationDeg)
        val debugHudRect = if (currentConfig.debug.showDebugBoxes) {
            debugOverlay?.getHudNormalizedMaskRect(screenW, screenH)
        } else {
            null
        }
        val count = (if (floatRect != null) 4 else 0) +
            (if (axisRect != null) 4 else 0) +
            (if (debugHudRect != null) 4 else 0)
        if (count == 0) return null
        val out = FloatArray(count)
        var pos = 0
        if (floatRect != null) {
            floatRect.copyInto(out, pos)
            pos += 4
        }
        if (axisRect != null) {
            axisRect.copyInto(out, pos)
            pos += 4
        }
        if (debugHudRect != null) {
            debugHudRect.copyInto(out, pos)
        }
        return out
    }

    fun updateFrameOverlays(
        state: CombatState,
        fps: Float,
        inferMs: Long,
        statusText: String,
        showDebugBoxes: Boolean,
        boxes: List<DetectionBox>,
        capW: Int,
        capH: Int,
        rotationDeg: Int,
        maxRawScore: Float,
        backendTag: String,
        lastTapPoint: Pair<Float, Float>?,
        lastTapLabel: String?,
        endAxisHud: EndAxisHudSnapshot? = null,
    ) {
        if (dismissed) return
        if (showDebugBoxes) {
            debugOverlay?.updateDetections(
                boxes = boxes,
                fps = fps,
                inferMs = inferMs,
                stateLabel = statusText,
                capW = capW,
                capH = capH,
                rotationDeg = rotationDeg,
                maxRawScore = maxRawScore,
                errorCode = 0,
                backendTag = backendTag,
                tapPoint = lastTapPoint,
                tapLabel = lastTapLabel,
            )
        }
        floatingOverlay?.updateStatus(state, fps, inferMs, statusText)
        if (currentConfig.endAxis.enabled && currentConfig.endAxis.showFloatingHud && calibrationOverlay == null) {
            endAxisOverlay?.updateSnapshot(endAxisHud)
        }
    }

    fun openCalibration() {
        if (dismissed || calibrationOverlay != null) return
        onRequestPauseForCalibration()
        floatingOverlay?.setPausedUi(true)
        endAxisOverlay?.setServicePaused(true)
        endAxisOverlay?.setVisible(false)

        calibrationOverlay = CalibrationOverlay(
            context = context,
            initialProfile = currentCalibration,
            onSave = { saved ->
                val ov = calibrationOverlay
                calibrationOverlay = null
                ov?.dismiss()
                currentCalibration = saved
                onSaveCalibration(saved)
                debugOverlay?.updateCalibration(saved)
                floatingOverlay?.setCalibrationHintVisible(saved.customizedKeys.isEmpty())
                endAxisOverlay?.setVisible(currentConfig.endAxis.enabled && currentConfig.endAxis.showFloatingHud)
            },
            onCancel = {
                val ov = calibrationOverlay
                calibrationOverlay = null
                ov?.dismiss()
                endAxisOverlay?.setVisible(currentConfig.endAxis.enabled && currentConfig.endAxis.showFloatingHud)
            },
        ).apply { show() }
    }

    fun dismissAll() {
        dismissed = true
        val cal = calibrationOverlay
        val dbg = debugOverlay
        val axs = endAxisOverlay
        val flt = floatingOverlay
        calibrationOverlay = null
        debugOverlay = null
        endAxisOverlay = null
        floatingOverlay = null
        runCatching { cal?.dismiss() }
        runCatching { dbg?.dismiss() }
        runCatching { axs?.dismiss() }
        runCatching { flt?.dismiss() }
    }

    private fun initialStandbyEndAxisSnapshot(cfg: AppConfig): EndAxisHudSnapshot {
        val slotName = cfg.endAxis.activeSlot?.name
        return if (cfg.endAxis.shareCode.isBlank()) {
            EndAxisHudSnapshot(
                phase = EndAxisHudPhase.INVALID,
                title = slotName ?: "排轴未就绪",
                detailText = "未填写排轴分享码",
            )
        } else {
            EndAxisHudSnapshot(
                phase = EndAxisHudPhase.STANDBY,
                title = slotName ?: "EndAxis",
                detailText = "待进战自动启动时间轴",
            )
        }
    }
}
