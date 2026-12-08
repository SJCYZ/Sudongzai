package com.endfield.combatassist.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.endfield.combatassist.model.AppConfig
import com.endfield.combatassist.model.CalibrationProfile
import com.endfield.combatassist.model.CombatConfig
import com.endfield.combatassist.observability.AppLogger
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "combat_assist_prefs",
    corruptionHandler = ReplaceFileCorruptionHandler { err ->
        AppLogger.warn("ConfigRepository", "DataStore file corrupted; resetting defaults: ${err.message}")
        emptyPreferences()
    },
)

class ConfigRepository(private val context: Context) {

    private val json = ConfigMigration.json

    val appConfigFlow: Flow<AppConfig> = context.dataStore.data.map { prefs ->
        ConfigMigration.decodeAppConfig(
            v3Raw = prefs[KEY_APP_CONFIG_V3],
            v2Raw = prefs[KEY_CONFIG_LEGACY],
            schemaVersion = prefs[KEY_SCHEMA_VERSION] ?: 0,
            hasExistingModel = !prefs[KEY_MODEL_PATH].isNullOrBlank(),
        )
    }

    /** Legacy flat view retained for compatibility; reads from [appConfigFlow]. */
    val configFlow: Flow<CombatConfig> = appConfigFlow.map { it.toLegacyCombatConfig() }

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
            val v3Raw = prefs[KEY_APP_CONFIG_V3]
            val v3Valid = !v3Raw.isNullOrBlank() &&
                runCatching { json.decodeFromString<AppConfig>(v3Raw) }.isSuccess
            if (schemaVer >= ConfigMigration.CURRENT_SCHEMA_VERSION && v3Valid && prefs[KEY_CONFIG_LEGACY] == null) {
                return@edit
            }
            val migrated = ConfigMigration.decodeAppConfig(
                v3Raw = if (v3Valid) v3Raw else null,
                v2Raw = prefs[KEY_CONFIG_LEGACY],
                schemaVersion = schemaVer,
                hasExistingModel = !prefs[KEY_MODEL_PATH].isNullOrBlank(),
            )
            prefs[KEY_APP_CONFIG_V3] = json.encodeToString(migrated)
            prefs[KEY_SCHEMA_VERSION] = ConfigMigration.CURRENT_SCHEMA_VERSION
            prefs.remove(KEY_CONFIG_LEGACY)
        }
    }

    suspend fun saveAppConfig(config: AppConfig) {
        context.dataStore.edit { prefs ->
            prefs[KEY_APP_CONFIG_V3] = json.encodeToString(config)
            prefs[KEY_SCHEMA_VERSION] = ConfigMigration.CURRENT_SCHEMA_VERSION
            prefs.remove(KEY_CONFIG_LEGACY)
        }
    }

    suspend fun updateAppConfig(transform: (AppConfig) -> AppConfig) {
        context.dataStore.edit { prefs ->
            val current = ConfigMigration.decodeAppConfig(
                v3Raw = prefs[KEY_APP_CONFIG_V3],
                v2Raw = prefs[KEY_CONFIG_LEGACY],
                schemaVersion = prefs[KEY_SCHEMA_VERSION] ?: 0,
                hasExistingModel = !prefs[KEY_MODEL_PATH].isNullOrBlank(),
            )
            val next = transform(current)
            prefs[KEY_APP_CONFIG_V3] = json.encodeToString(next)
            prefs[KEY_SCHEMA_VERSION] = ConfigMigration.CURRENT_SCHEMA_VERSION
            prefs.remove(KEY_CONFIG_LEGACY)
        }
    }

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
        private val KEY_CONFIG_LEGACY = stringPreferencesKey("combat_config_json")
        private val KEY_APP_CONFIG_V3 = stringPreferencesKey("app_config_v3_json")
        private val KEY_CALIBRATION = stringPreferencesKey("calibration_profile_json")
        private val KEY_MODEL_PATH = stringPreferencesKey("onnx_model_path")
        private val KEY_PREVIOUS_MODEL_PATH = stringPreferencesKey("previous_onnx_model_path")
        private val KEY_SCHEMA_VERSION = intPreferencesKey("config_schema_version")
    }
}
