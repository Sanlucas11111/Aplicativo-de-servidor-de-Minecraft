package com.minehost.bedrock.core.model

import kotlinx.serialization.Serializable

@Serializable
enum class ProcessState {
    STOPPED,
    STARTING,
    ONLINE,
    STOPPING,
    ERROR
}

@Serializable
enum class ProxyTarget {
    LOBBY,
    MAIN
}

@Serializable
enum class TransportMode {
    RAKNET,
    NETHERNET,
    DUAL
}

@Serializable
enum class WorldType(val wireValue: String, val displayName: String) {
    NATURAL("natural", "Normal (Natural)"),
    FLAT("flat", "Superplano"),
    ISLAND("island", "Ilha Survival")
}

@Serializable
enum class GameModeOption(val wireValue: String, val displayName: String) {
    SURVIVAL("survival", "Sobrevivência"),
    CREATIVE("creative", "Criativo"),
    ADVENTURE("adventure", "Aventura"),
    SPECTATOR("spectator", "Espectador")
}

@Serializable
enum class DifficultyOption(val wireValue: String, val displayName: String) {
    PEACEFUL("peaceful", "Pacífico"),
    EASY("easy", "Fácil"),
    NORMAL("normal", "Normal"),
    HARD("hard", "Difícil")
}

@Serializable
enum class BedrockVersionOption(
    val wireValue: String,
    val displayName: String,
    val protocolId: Int,
    val advertisedVersion: String
) {
    V1_26_70("1.26.70", "1.26.70 (Mais recente • Nativo)", 2259, "1.26.70"),
    AUTO_1_26("auto_1_26", "Multi-Versão 1.26.x (1.26.0 até 1.26.70)", 2259, "1.26.70"),
    AUTO_ALL("auto_all", "Multi-Versão Completo (1.21.40 até 1.26.70)", 2259, "1.26.70"),
    V1_26_60("1.26.60", "1.26.60", 2225, "1.26.60"),
    V1_26_50("1.26.50", "1.26.50 – 1.26.52", 2193, "1.26.50"),
    V1_26_45("1.26.45", "1.26.45", 2169, "1.26.45"),
    V1_26_40("1.26.40", "1.26.40 – 1.26.44", 2168, "1.26.40"),
    V1_26_30("1.26.30", "1.26.30 – 1.26.36", 1001, "1.26.30"),
    V1_26_20("1.26.20", "1.26.20 – 1.26.23", 975, "1.26.20"),
    V1_26_10("1.26.10", "1.26.10 – 1.26.14", 944, "1.26.10"),
    V1_26_0("1.26.0", "1.26.0 – 1.26.3", 924, "1.26.0"),
    V1_21_130("1.21.130", "1.21.130 – 1.21.132", 898, "1.21.130"),
    V1_21_110("1.21.110", "1.21.110 – 1.21.114", 844, "1.21.110"),
    V1_21_100("1.21.100", "1.21.100 – 1.21.102", 827, "1.21.100"),
    V1_21_50("1.21.50", "1.21.50 – 1.21.51", 766, "1.21.50"),
    V1_21_40("1.21.40", "1.21.40 – 1.21.44 (Mais antiga)", 748, "1.21.40")
}

@Serializable
data class GamerulesConfig(
    val pvp: Boolean = true,
    val keepInventory: Boolean = true,
    val doDaylightCycle: Boolean = true,
    val doWeatherCycle: Boolean = true,
    val mobGriefing: Boolean = true,
    val naturalRegeneration: Boolean = true,
    val showCoordinates: Boolean = true
)

@Serializable
data class ServerProfile(
    val id: String = "default-bedrock",
    val schemaVersion: Int = 2,
    val name: String = "Mundo dos Amigos",
    val motd: String = "MineHost Bedrock - Amigos",
    val externalPort: Int = 19132,
    val fixedPortLocked: Boolean = true,
    val lobbyPort: Int = 29133,
    val mainPort: Int = 29134,
    val minecraftVersion: BedrockVersionOption = BedrockVersionOption.V1_26_70,
    val transportMode: TransportMode = TransportMode.DUAL,
    val ramLimitMb: Int = 384,
    val maxPlayers: Int = 6,
    val chunkRadius: Int = 6,
    val gamemode: GameModeOption = GameModeOption.SURVIVAL,
    val difficulty: DifficultyOption = DifficultyOption.NORMAL,
    val worldType: WorldType = WorldType.NATURAL,
    val seed: String = "404040",
    val activeWorldFolder: String = "world",
    val generateStructures: Boolean = true,
    val xboxAuthRequired: Boolean = false,
    val whitelistEnabled: Boolean = false,
    val resourcesRequired: Boolean = false,
    val gamerules: GamerulesConfig = GamerulesConfig(),
    val updatedAtMs: Long = System.currentTimeMillis()
)

@Serializable
data class LobbyConfig(
    val enabled: Boolean = true,
    val serverName: String = "MineHost Lobby (Aguardando Mundo)",
    val welcomeTitle: String = "Bem-vindo ao servidor!",
    val welcomeSubtitle: String = "Preparando o mundo principal...",
    val initialBossBarText: String = "Aguardando inicialização do mundo...",
    val showBossBar: Boolean = true,
    val returnPlayersOnStop: Boolean = true,
    val waitingMessages: List<String> = listOf(
        "Bem-vindo ao servidor!",
        "Nosso servidor principal está desligado no momento.",
        "Estamos iniciando o mundo. Aguarde alguns instantes...",
        "Preparando o ambiente...",
        "Carregando o mundo...",
        "Quase tudo pronto! Aguarde."
    )
)

@Serializable
data class AutomationPolicy(
    val policySchemaVersion: Int = 2,
    val autoWakeOnJoin: Boolean = true,
    val wakeOnPing: Boolean = false,
    val autoStopEmptyEnabled: Boolean = true,
    val autoStopIdleMinutes: Int = 10,
    val requireChargerForAutoWake: Boolean = false,
    val scheduledRestartMinutes: Int = 0,
    val thermalPauseCelsius: Float = 50.0f,
    val autoRestartOnCrash: Boolean = true,
    val autoBackupOnStop: Boolean = true
)

@Serializable
enum class TunnelType {
    NONE,
    FRP,
    PLAYIT
}

@Serializable
enum class TunnelStatus {
    OFFLINE,
    STARTING,
    CLAIM_REQUIRED,
    CONNECTED,
    UNSUPPORTED_ABI,
    ERROR
}

@Serializable
data class TunnelConfig(
    val type: TunnelType = TunnelType.NONE,
    val frpServerAddr: String = "",
    val frpServerPort: Int = 7000,
    val frpAuthToken: String = "",
    val frpRemotePort: Int = 19132,
    val frpUseUdp: Boolean = true,
    val playitSecretKey: String = ""
)

@Serializable
data class TunnelRuntimeState(
    val type: TunnelType = TunnelType.NONE,
    val status: TunnelStatus = TunnelStatus.OFFLINE,
    val publicAddress: String? = null,
    val claimUrl: String? = null,
    val detail: String = "Túnel externo desligado"
)

@Serializable
data class NativePluginsConfig(
    val friendsEssentials: Boolean = true,
    val starterKit: Boolean = true,
    val spawnProtection: Boolean = false,
    val spawnProtectRadius: Int = 12,
    val autoBroadcaster: Boolean = false,
    val broadcastMessages: List<String> = listOf(
        "[MineHost] Use !sethome, !home, !spawn e !tpa <amigo> no chat!"
    ),
    val welcomeMotd: Boolean = true,
    val welcomeMessage: String = "Bem-vindo ao mundo! Digite !ajuda para comandos de amigos."
)

@Serializable
data class AddonPackInfo(
    val id: String,
    val name: String,
    val description: String,
    val version: String,
    val type: String, // "resources" | "data"
    val folderName: String,
    val enabled: Boolean,
    val dependencies: List<String> = emptyList(),
    val sizeBytes: Long = 0L
)

@Serializable
data class WorldSummary(
    val folderName: String,
    val displayName: String,
    val sizeBytes: Long,
    val isActive: Boolean,
    val lastModifiedMs: Long
)

@Serializable
data class BackupRecord(
    val id: String,
    val fileName: String,
    val worldName: String,
    val sha256: String,
    val sizeBytes: Long,
    val createdAtMs: Long,
    val isAutomatic: Boolean = false
)

@Serializable
data class ActivityEvent(
    val id: Long = 0,
    val timestampMs: Long = System.currentTimeMillis(),
    val category: String,
    val title: String,
    val detail: String,
    val isWarning: Boolean = false
)

@Serializable
data class DeviceTelemetry(
    val deviceModel: String = "",
    val androidVersion: String = "",
    val primaryAbi: String = "",
    val supportedAbis: List<String> = emptyList(),
    val is32BitOs: Boolean = false,
    val isLgK40sPresetRecommended: Boolean = false,
    val totalRamMb: Long = 0,
    val availableRamMb: Long = 0,
    val proxyRssMb: Float = 0f,
    val lobbyRssMb: Float = 0f,
    val mainRssMb: Float = 0f,
    val cpuLoadPercent: Float = 0f,
    val batteryTempCelsius: Float = 0f,
    val isCharging: Boolean = false,
    val chargerType: String = "Bateria",
    val freeStorageMb: Long = 0,
    val totalStorageMb: Long = 0
)

@Serializable
data class HostingSnapshot(
    val hostingActive: Boolean = false,
    val proxyState: ProcessState = ProcessState.STOPPED,
    val lobbyState: ProcessState = ProcessState.STOPPED,
    val mainState: ProcessState = ProcessState.STOPPED,
    val proxyTarget: ProxyTarget = ProxyTarget.LOBBY,
    val mainBootPhase: String = "Desligado",
    val mainBootPercent: Int = 0,
    val lobbyPlayers: List<String> = emptyList(),
    val mainPlayers: List<String> = emptyList(),
    val maxPlayers: Int = 6,
    val uptimeSeconds: Long = 0,
    val emptyIdleSeconds: Long = 0,
    val activeExternalPort: Int = 19132,
    val portFallbackNotice: String? = null,
    val lastError: String? = null
)

@Serializable
data class ConnectionProbeResult(
    val reachable: Boolean,
    val target: String,
    val latencyMs: Long,
    val motd: String? = null,
    val error: String? = null,
    val raknetOk: Boolean = reachable,
    val nethernetOk: Boolean = false
)
