package com.minehost.bedrock.core.orchestrator

import kotlinx.serialization.Serializable

@Serializable
data class ProxyWireConfig(
    val listen_host: String = "0.0.0.0",
    val external_port: Int = 19132,
    val lobby_addr: String = "127.0.0.1:29133",
    val main_addr: String = "127.0.0.1:29134",
    val lobby_webrtc_addr: String = "",
    val main_webrtc_addr: String = "",
    val enable_lan_discovery: Boolean = true,
    val discovery_port: Int = 7551,
    val lobby_discovery_addr: String = "",
    val main_discovery_addr: String = "",
    val control_addr: String = "127.0.0.1:28990",
    val orchestrator_wake_url: String = "http://127.0.0.1:28991/api/v1/wake",
    val ipc_token: String,
    val initial_target: String = "lobby",
    val wake_on_ping: Boolean = false,
    val enable_tcp: Boolean = false,
    val advertised_protocol: Int = 2259,
    val advertised_version: String = "1.26.70",
    val max_ram_mb: Int = 28
)

@Serializable
data class LobbyWireConfig(
    val server_name: String,
    val listen_addr: String = "127.0.0.1:29133",
    val nethernet_addr: String = "",
    val nethernet_udp_port: Int = 0,
    val discovery_addr: String = "",
    val identity_key_path: String = "",
    val control_addr: String = "127.0.0.1:28992",
    val ipc_token: String,
    val xbox_auth: Boolean = false,
    val max_players: Int = 16,
    val fallback_transfer_host: String = "127.0.0.1",
    val fallback_transfer_port: Int = 19132,
    val welcome_title: String,
    val welcome_subtitle: String,
    val initial_bossbar_text: String,
    val show_bossbar: Boolean = true,
    val waiting_messages: List<String>,
    val max_ram_mb: Int = 44,
    val minecraft_version: String = "1.26.70"
)

@Serializable
data class GamerulesWire(
    val pvp: Boolean = true,
    val keep_inventory: Boolean = true,
    val do_daylight_cycle: Boolean = true,
    val do_weather_cycle: Boolean = true,
    val mob_griefing: Boolean = true,
    val natural_regeneration: Boolean = true,
    val show_coordinates: Boolean = true
)

@Serializable
data class ServerWireConfig(
    val server_name: String,
    val listen_addr: String = "127.0.0.1:29134",
    val nethernet_addr: String = "",
    val nethernet_udp_port: Int = 0,
    val discovery_addr: String = "",
    val identity_key_path: String = "",
    val control_addr: String = "127.0.0.1:28993",
    val ipc_token: String,
    val world_dir: String,
    val players_dir: String,
    val config_dir: String,
    val plugins_dir: String,
    val addons_dir: String,
    val max_players: Int = 6,
    val chunk_radius: Int = 6,
    val xbox_auth: Boolean = false,
    val whitelist_enabled: Boolean = false,
    val gamemode: String = "survival",
    val difficulty: String = "normal",
    val world_type: String = "natural",
    val seed: String = "404040",
    val generate_structures: Boolean = true,
    val resources_required: Boolean = false,
    val gamerules: GamerulesWire,
    val max_ram_mb: Int = 384,
    val minecraft_version: String = "1.26.70",
    val imported_chunk_mode: String = "auto"
)
