# Changelog

## [1.0.0] - 2026-12-13

### Adicionado
- **Motor Nativo Bedrock em Go (`bedrock-engine/`):** compilado nativamente para `armeabi-v7a` (LG K40S 32-bit) e `arm64-v8a`, sem dependência de JVM, PRoot ou Termux.
- **Sistema de Dois Servidores + Smart Proxy:**
  - `proxy`: roteamento inteligente UDP RakNet e TCP NetherNet, reescrita de porta no Unconnected Pong `0x1c`, gatilho automático de wake na conexão e chaveamento dinâmico via IPC.
  - `lobby` (Servidor 2): ilha de espera 3D em memória, mensagens progressivas em Chat/Title/BossBar e transferência automática via `packet.Transfer`.
  - `server` (Servidor 1): gerador de mundo natural por seed (`natural`, `flat`, `island`), LevelDB persistente, gamerules, console administrativo, OP/Whitelist/Bans, addons `.mcpack` e 5 plugins nativos leves para amigos (`!sethome`, `!home`, `!spawn`, `!tpa`, `!tpaccept`, Kit Inicial, Proteção de Spawn, Broadcaster, Welcome MOTD).
- **Aplicativo Android Jetpack Compose (13 Telas Completas):**
  - Tela Inicial, Painel Principal, Servidor Principal, Lobby, Mundos, Addons & Plugins (Modrinth + CurseForge API opcional + importação manual), Gerenciador de Arquivos + Editor de Texto, Console Multi-Aba, Jogadores, Rede/Portas/Túneis (`FRP`, `Playit.gg`, `UPnP`, verificador real de ping UDP RakNet), Desempenho/Energia/Proteção Térmica, Backups (SHA-256 + backup de segurança pré-restauração) e Histórico de Atividades (Room).
- **Foreground Service (`MineHostForegroundService`):** `PARTIAL_WAKE_LOCK`, `WifiLock` e notificação persistente com telemetria real e ações rápidas.
- **Testes Automatizados e APKs:** suíte Go E2E (`go test ./...`), testes unitários JVM (`testDebugUnitTest`) e APKs `debug` e `release` assinados em `dist/`.
