# Arquitetura Técnica — MineHost Bedrock Android

## 1. Visão Geral Multi-Módulo

```text
MineHostAndroid/
├── bedrock-engine/             # Motor nativo Go (Dragonfly + Gophertunnel + RakNet + NetherNet)
│   ├── cmd/minehost-engine/    # Binário único multifunção: proxy | lobby | server
│   └── internal/
│       ├── netdns/             # Resolver DNS Android (MINEHOST_DNS + fallback 1.1.1.1/8.8.8.8)
│       ├── memtune/            # debug.SetMemoryLimit + GOGC=75 + métricas RSS JSON
│       ├── identity/           # Chave ECDSA P-384 compartilhada (Lobby <-> Main Server)
│       ├── proxy/              # Roteador UDP/TCP RakNet+NetherNet + reescrita de Pong + Wake trigger
│       ├── lobby/              # Servidor 2 (Ilha leve em memória + /progress + /transfer-all)
│       └── mcserver/           # Servidor 1 (Worldgen seed, LevelDB, Plugins, Admin, Console, IPC)
├── app/                        # UI Jetpack Compose (13 telas), MainViewModel, ForegroundService
└── core/
    ├── common/                 # FileLogger, SafeZipUtils (anti-ZipSlip), HashUtils (SHA-256)
    ├── model/                  # Modelos de domínio serializáveis
    ├── database/               # Room Database (perfis, backups, histórico) + DataStore
    ├── runtime/                # NativeBinaryLocator, ManagedProcess, HardwareTelemetryMonitor
    ├── server/                 # StorageLayout, ScopedFileExplorer, WorldManager, BackupManager, Addons
    ├── network/                # NetworkUtils, BedrockConnectionVerifier (RakNet Ping), UPnP, FRP/Playit
    └── orchestrator/           # DualServerOrchestrator + HTTP IPC local + Governança
```

## 2. Comunicação Entre Proxy, Lobby, Servidor Principal e App Android

Todos os canais de controle escutam exclusivamente em `127.0.0.1` e exigem o cabeçalho `X-MineHost-Token` gerado aleatoriamente a cada sessão de hospedagem:

| Componente | Porta de Jogo | Porta de Controle IPC | Função |
| :--- | :--- | :--- | :--- |
| **Smart Proxy** | `0.0.0.0:19132` (UDP/TCP) | `127.0.0.1:28990` | Recebe jogadores, reescreve porta do Pong `0x1c`, roteia sessões para `lobby` ou `main` e envia `POST /route`. |
| **Orquestrador Android** | — | `127.0.0.1:28991` | Recebe `POST /api/v1/wake` do Proxy, inicia/monitora o Servidor Principal e aplica políticas térmicas/ociosidade. |
| **Lobby (Servidor 2)** | `127.0.0.1:19133` (UDP) | `127.0.0.1:28992` | Recebe jogadores durante espera, exibe `POST /progress` e executa `POST /transfer-all` (`packet.Transfer`). |
| **Principal (Servidor 1)** | `127.0.0.1:19134` (UDP) | `127.0.0.1:28993` | Mundo Survival/Creative persistente em LevelDB; aceita `/status`, `/command` e `/graceful-stop`. |

## 3. Preservação de Dados em Atualizações

Todos os dados do usuário ficam fora do diretório temporário de código, em `context.getExternalFilesDir(null)/MineHost/`:
- `/world` e `/worlds/` — Mundos LevelDB
- `/addons/resource_packs` e `/addons/behavior_packs` — Pacotes `.mcpack` / `.mcaddon`
- `/plugins` — Configuração de plugins nativos (`plugins.json`, `homes.json`, `kits_given.json`)
- `/config` — `ops.json`, `whitelist.json`, `bans.json`
- `/logs` — Logs reais `latest.log`, `lobby.log`, `proxy.log`
- `/backups` — Arquivos `.zip` verificados por SHA-256
- `/server` — Configurações JSON geradas para o motor
- `/keys` — Chave de identidade P-384 persistente

## 4. Limitações Técnicas Documentadas

1. **Android 32-bit (`armeabi-v7a`) e Playit.gg:** O agente oficial `playit-cli-linux-armv7` requer loader `glibc` (`/lib/ld-linux-armhf.so`), ausente no Android Bionic 32-bit. Em aparelhos 32-bit (como variantes do LG K40S), o app sinaliza essa limitação de ABI e disponibiliza nativamente o **FRP (`libfrpc.so` estático)**, **UPnP** e **Hotspot Wi-Fi / LAN**.
2. **Cloudflare Tunnel:** Não permite conexão direta de jogadores Minecraft Bedrock sem software cliente (`cloudflared`/`WARP`) instalado nos amigos.
3. **CGNAT de Operadoras:** Redes móveis 4G/5G e diversas fibras residenciais bloqueiam conexões diretas mesmo com UPnP; nesses cenários utilize **FRP** (ou **Playit.gg** em Android 64-bit).
