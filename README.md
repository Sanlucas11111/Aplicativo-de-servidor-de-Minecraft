# MineHost Android — Edição Minecraft Bedrock (Otimizada para LG K40S)

Aplicativo Android independente (APK nativo, **sem root e sem Termux**) que transforma o seu celular em uma hospedagem para **Minecraft Bedrock Edition**, com sistema integrado de **Dois Servidores + Smart Proxy**, gerenciador de mundos, addons/plugins, arquivos, console ao vivo, backups e túneis para amigos.

## Destaques Técnicos

- **Zero JVM / Zero Box64 / Zero PRoot:** Motor nativo compilado em Go (`libminehost_engine.so`) para **ARM32 (`armeabi-v7a`)** e **ARM64 (`arm64-v8a`)**, consumindo uma fração mínima da RAM em comparação a servidores Java/emulados — ideal para os **2–3 GB de RAM do LG K40S (MediaTek Helio P22)**.
- **Arquitetura de 3 Processos Integrados:**
  1. **Smart Proxy Bedrock (`0.0.0.0:19132`)**: Roteia conexões UDP (RakNet) e TCP (NetherNet) dinamicamente entre o Lobby e o Servidor Principal, reescreve a porta de resposta do pong para manter os jogadores no Proxy e aciona o Auto-Wake ao detectar entrada de jogadores.
  2. **Servidor 2 — Lobby de Espera (`127.0.0.1:19133`)**: Mundo 3D leve sempre pronto (~22–44 MB RAM). Recebe amigos imediatamente enquanto o servidor principal está desligado, exibe mensagens progressivas no Chat/Title/BossBar e executa `packet.Transfer` automático assim que o servidor principal confirma prontidão real.
  3. **Servidor 1 — Servidor Principal (`127.0.0.1:19134`)**: Gerador determinístico por seed (`natural`, `flat`, `island`), LevelDB oficial compatível com `.mcworld`, gamerules, OP/Whitelist/Bans, addons `.mcpack`/`.mcaddon` e 5 plugins nativos leves para amigos (`!sethome`, `!home`, `!spawn`, `!tpa`, `!tpaccept`, Kit Inicial, Proteção de Spawn).
- **Automação de Energia e Proteção Térmica:** Auto-start na entrada, auto-stop por ociosidade (hibernando apenas o Servidor Principal enquanto o Lobby permanece ativo), proteção térmica configurável e Foreground Service com `WakeLock` e `WifiLock`.
- **Acesso Local e Externo:** IP Wi-Fi/Hotspot local com link 1-clique `minecraft://`, verificador real de conexão UDP RakNet, UPnP com detector de CGNAT, túnel nativo **FRP (`libfrpc.so` ARM32/ARM64)** e **Playit.gg (`libplayit.so` ARM64)**.

## APKs Prontos

**Download direto no navegador do LG K40S:**
- [**Baixar MineHost-Bedrock-LG-K40S-release.apk (v1.0.0)**](https://github.com/Sanlucas11111/Aplicativo-de-servidor-de-Minecraft/raw/main/dist/MineHost-Bedrock-LG-K40S-release.apk)

No repositório local, os builds ficam em:
- `dist/MineHost-Bedrock-LG-K40S-release.apk` (recomendado para instalar no LG K40S)
- `dist/MineHost-Bedrock-LG-K40S-debug.apk`

Veja [docs/GUIA_LG_K40S.md](docs/GUIA_LG_K40S.md) para a configuração passo a passo no LG K40S e [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) para a arquitetura técnica detalhada.
