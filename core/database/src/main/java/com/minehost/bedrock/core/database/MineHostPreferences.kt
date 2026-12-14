package com.minehost.bedrock.core.database

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.minehost.bedrock.core.model.AutomationPolicy
import com.minehost.bedrock.core.model.LobbyConfig
import com.minehost.bedrock.core.model.NativePluginsConfig
import com.minehost.bedrock.core.model.TunnelConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

private val Context.mineHostDataStore: DataStore<Preferences> by preferencesDataStore(name = "minehost_prefs")

class MineHostPreferences(private val context: Context) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val LOBBY = stringPreferencesKey("lobby_config_json")
        val AUTOMATION = stringPreferencesKey("automation_policy_json")
        val TUNNEL = stringPreferencesKey("tunnel_config_json")
        val PLUGINS = stringPreferencesKey("native_plugins_json")
        val CURSEFORGE_KEY = stringPreferencesKey("curseforge_api_key")
        val ACTIVE_SERVER_ID = stringPreferencesKey("active_server_id")
    }

    val lobbyConfig: Flow<LobbyConfig> = context.mineHostDataStore.data.map { prefs ->
        prefs[Keys.LOBBY]?.let { runCatching { json.decodeFromString<LobbyConfig>(it) }.getOrNull() }
            ?: LobbyConfig()
    }

    val automationPolicy: Flow<AutomationPolicy> = context.mineHostDataStore.data.map { prefs ->
        prefs[Keys.AUTOMATION]?.let { raw ->
            runCatching {
                val rawSchema = runCatching {
                    json.parseToJsonElement(raw).jsonObject["policySchemaVersion"]?.jsonPrimitive?.intOrNull ?: 0
                }.getOrDefault(0)
                val decoded = json.decodeFromString<AutomationPolicy>(raw)
                if (rawSchema < 2) {
                    val migratedThermal = if (decoded.thermalPauseCelsius <= 45.5f) 50.0f else decoded.thermalPauseCelsius
                    decoded.copy(policySchemaVersion = 2, thermalPauseCelsius = migratedThermal)
                } else {
                    decoded
                }
            }.getOrNull()
        } ?: AutomationPolicy()
    }

    val tunnelConfig: Flow<TunnelConfig> = context.mineHostDataStore.data.map { prefs ->
        prefs[Keys.TUNNEL]?.let { runCatching { json.decodeFromString<TunnelConfig>(it) }.getOrNull() }
            ?: TunnelConfig()
    }

    val nativePluginsConfig: Flow<NativePluginsConfig> = context.mineHostDataStore.data.map { prefs ->
        prefs[Keys.PLUGINS]?.let { runCatching { json.decodeFromString<NativePluginsConfig>(it) }.getOrNull() }
            ?: NativePluginsConfig()
    }

    val curseForgeApiKey: Flow<String> = context.mineHostDataStore.data.map { prefs ->
        prefs[Keys.CURSEFORGE_KEY].orEmpty()
    }

    val activeServerId: Flow<String> = context.mineHostDataStore.data.map { prefs ->
        prefs[Keys.ACTIVE_SERVER_ID] ?: "default-bedrock"
    }

    suspend fun saveLobbyConfig(cfg: LobbyConfig) {
        context.mineHostDataStore.edit { it[Keys.LOBBY] = json.encodeToString(cfg) }
    }

    suspend fun saveAutomationPolicy(policy: AutomationPolicy) {
        context.mineHostDataStore.edit { it[Keys.AUTOMATION] = json.encodeToString(policy) }
    }

    suspend fun saveTunnelConfig(cfg: TunnelConfig) {
        context.mineHostDataStore.edit { it[Keys.TUNNEL] = json.encodeToString(cfg) }
    }

    suspend fun saveNativePluginsConfig(cfg: NativePluginsConfig) {
        context.mineHostDataStore.edit { it[Keys.PLUGINS] = json.encodeToString(cfg) }
    }

    suspend fun saveCurseForgeApiKey(key: String) {
        context.mineHostDataStore.edit { it[Keys.CURSEFORGE_KEY] = key.trim() }
    }

    suspend fun saveActiveServerId(id: String) {
        context.mineHostDataStore.edit { it[Keys.ACTIVE_SERVER_ID] = id }
    }

    suspend fun currentLobby(): LobbyConfig = lobbyConfig.first()
    suspend fun currentAutomation(): AutomationPolicy = automationPolicy.first()
    suspend fun currentTunnel(): TunnelConfig = tunnelConfig.first()
    suspend fun currentPlugins(): NativePluginsConfig = nativePluginsConfig.first()
}
