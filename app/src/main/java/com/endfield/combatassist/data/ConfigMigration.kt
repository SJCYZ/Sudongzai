package com.endfield.combatassist.data

import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.CombatConfig
import kotlinx.serialization.json.Json

/**
 * Pure JVM-testable configuration schema migrator (v0/v1/v2 flat CombatConfig -> v3 nested AppConfig).
 */
object ConfigMigration {

    const val CURRENT_SCHEMA_VERSION = 3

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun decodeAppConfig(
        v3Raw: String?,
        v2Raw: String?,
        schemaVersion: Int,
        hasExistingModel: Boolean = false,
    ): AppConfig {
        if (!v3Raw.isNullOrBlank() && schemaVersion >= CURRENT_SCHEMA_VERSION) {
            runCatching { json.decodeFromString<AppConfig>(v3Raw) }.getOrNull()?.let { return it }
        }
        if (!v2Raw.isNullOrBlank()) {
            val decoded = runCatching { json.decodeFromString<CombatConfig>(v2Raw) }.getOrNull()
            if (decoded != null) {
                val upgradedV2 = if (schemaVersion < 2) upgradeV1ToV2(decoded) else decoded
                return AppConfig.fromLegacy(
                    legacy = upgradedV2,
                    onboardingCompleted = true,
                    autoSelectedInput = true,
                )
            }
        }
        if (!v3Raw.isNullOrBlank()) {
            runCatching { json.decodeFromString<AppConfig>(v3Raw) }.getOrNull()?.let { return it }
        }
        return if (hasExistingModel) {
            AppConfig().copy(onboarding = AppConfig().onboarding.copy(completed = true, legalAccepted = true))
        } else {
            AppConfig()
        }
    }

    internal fun upgradeV1ToV2(cfg: CombatConfig): CombatConfig = cfg.copy(
        combatFps = if (cfg.combatFps in 1..20) 45 else cfg.combatFps,
        idleFps = if (cfg.idleFps <= 6) 15 else cfg.idleFps,
        dodgeCooldownMs = if (cfg.dodgeCooldownMs == 350L) 260L else cfg.dodgeCooldownMs,
        tapDurationMs = if (cfg.tapDurationMs <= 45) 58 else cfg.tapDurationMs,
        tapJitterMs = if (cfg.tapJitterMs == 15) 10 else cfg.tapJitterMs,
    )
}
