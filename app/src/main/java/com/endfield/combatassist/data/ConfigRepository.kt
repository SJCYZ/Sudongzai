package com.endfield.combatassist.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.CombatConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "combat_assist_prefs")

class ConfigRepository(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    val configFlow: Flow<CombatConfig> = context.dataStore.data.map { prefs ->
        val raw = prefs[KEY_CONFIG] ?: return@map CombatConfig()
        val decoded = runCatching { json.decodeFromString<CombatConfig>(raw) }.getOrDefault(CombatConfig())
        val schemaVer = prefs[KEY_SCHEMA_VERSION] ?: 0
        if (schemaVer < CURRENT_SCHEMA_VERSION) upgradeLegacyConfig(decoded) else decoded
    }

    val calibrationFlow: Flow<CalibrationProfile> = context.dataStore.data.map { prefs ->
        val raw = prefs[KEY_CALIBRATION] ?: return@map CalibrationProfile()
        runCatching { json.decodeFromString<CalibrationProfile>(raw) }.getOrDefault(CalibrationProfile())
    }

    val modelPathFlow: Flow<String?> = context.dataStore.data.map { prefs ->
        prefs[KEY_MODEL_PATH]
    }

    suspend fun ensureMigrated() {
        context.dataStore.edit { prefs ->
            val schemaVer = prefs[KEY_SCHEMA_VERSION] ?: 0
            if (schemaVer >= CURRENT_SCHEMA_VERSION) return@edit
            val raw = prefs[KEY_CONFIG]
            if (raw != null) {
                val decoded = runCatching { json.decodeFromString<CombatConfig>(raw) }.getOrNull()
                if (decoded != null) {
                    prefs[KEY_CONFIG] = json.encodeToString(upgradeLegacyConfig(decoded))
                }
            }
            prefs[KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }
    }

    suspend fun saveConfig(config: CombatConfig) {
        context.dataStore.edit { prefs ->
            prefs[KEY_CONFIG] = json.encodeToString(config)
            prefs[KEY_SCHEMA_VERSION] = CURRENT_SCHEMA_VERSION
        }
    }

    private fun upgradeLegacyConfig(cfg: CombatConfig): CombatConfig = cfg.copy(
        combatFps = if (cfg.combatFps in 1..20) 45 else cfg.combatFps,
        idleFps = if (cfg.idleFps <= 6) 15 else cfg.idleFps,
        dodgeCooldownMs = if (cfg.dodgeCooldownMs == 350L) 260L else cfg.dodgeCooldownMs,
        tapDurationMs = if (cfg.tapDurationMs <= 45) 58 else cfg.tapDurationMs,
        tapJitterMs = if (cfg.tapJitterMs == 15) 10 else cfg.tapJitterMs,
    )

    suspend fun saveCalibration(profile: CalibrationProfile) {
        context.dataStore.edit { prefs ->
            prefs[KEY_CALIBRATION] = json.encodeToString(profile)
        }
    }

    /** Commit the new selection and its rollback path in one DataStore update. */
    internal suspend fun activateModelPath(path: String): String? {
        val saved = context.dataStore.edit { prefs ->
            val active = prefs[KEY_MODEL_PATH]
            if (active != path) {
                if (active == null) prefs.remove(KEY_PREVIOUS_MODEL_PATH) else prefs[KEY_PREVIOUS_MODEL_PATH] = active
                prefs[KEY_MODEL_PATH] = path
            }
        }
        return saved[KEY_PREVIOUS_MODEL_PATH]
    }

    companion object {
        private val KEY_CONFIG = stringPreferencesKey("combat_config_json")
        private val KEY_CALIBRATION = stringPreferencesKey("calibration_profile_json")
        private val KEY_MODEL_PATH = stringPreferencesKey("onnx_model_path")
        private val KEY_PREVIOUS_MODEL_PATH = stringPreferencesKey("previous_onnx_model_path")
        private val KEY_SCHEMA_VERSION = intPreferencesKey("config_schema_version")
        private const val CURRENT_SCHEMA_VERSION = 2
    }
}
