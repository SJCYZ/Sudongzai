package com.endfield.combatassist.model

import kotlinx.serialization.Serializable

enum class InputBackendType(val label: String) {
    SHIZUKU_INJECT("Shizuku 注入 (免 Root 推荐)"),
    ACCESSIBILITY_GESTURE("无障碍服务 (免调试兜底)"),
    ROOT_TOUCH_MIXER("Root 零断触代理 (进阶增强)"),
    VISUAL_ONLY("纯视觉调试 (不点击)"),
}

enum class InferenceBackend(val label: String) {
    AUTO("自动择优 (NPU→GPU)"),
    QNN_HTP("Hexagon NPU (QNN)"),
    QNN_GPU("Adreno GPU (QNN)"),
    WEBGPU("WebGPU (Vulkan)"),
    NNAPI("NNAPI (FP16)"),
    CPU_XNNPACK("CPU (XNNPACK)"),
    MEDIATEK_NPU("天玑 NPU (LiteRT)"),
}

enum class SkillMode(val label: String) {
    CYCLE("循环"),
    ONCE("仅一次"),
    NEVER("禁用"),
}

@Serializable
data class CombatConfig(
    val inputBackend: InputBackendType = InputBackendType.ROOT_TOUCH_MIXER,
    val inferenceBackend: InferenceBackend = InferenceBackend.AUTO,
    val idleFps: Int = 15,
    val combatFps: Int = 45,
    val confThreshold: Float = 0.35f,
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
    val enableEndAxis: Boolean = false,
    val endAxisShareCode: String = "",
    val skipComboCooldown: Boolean = false,
    val jitterPx: Int = 5,
    val tapDurationMs: Int = 58,
    val tapJitterMs: Int = 10,
    val showDebugBoxes: Boolean = false,
    val forceCombatActive: Boolean = false,
    val showEndAxisHud: Boolean = true,
) {
    fun skillModes(): List<SkillMode> = listOf(skillMode1, skillMode2, skillMode3, skillMode4)
}
