# MineHost Bedrock — Edição Android, Windows PC & App Desktop Linux

Aplicativo independente (Android APK nativo **sem root e sem Termux**, **Painel/App Windows PC** e **App Desktop + Servidor Linux**) para hospedar **Minecraft Bedrock Edition** com sistema integrado de **Dois Servidores + Smart Proxy (NetherNet 1.26 + RakNet + LAN 7551)**, seletor de versões (`1.26.70` até `1.21.40`), **Porta Fixa travada**, **Modo Conexão Rápida estilo BoraGG (Playit.gg + UPnP/CGNAT)**, reparo automático de mapas importados (`.mcworld`), gerenciador de mundos e plugins nativos.

## Destaques Técnicos (v1.6.0)

- **Compatibilidade Real com Minecraft Bedrock 1.26.70 (NetherNet + RakNet + LAN UDP `7551`):** o Smart Proxy agora responde em **uma única porta fixa (`19132` UDP+TCP)** a clientes modernos **NetherNet (`GET/POST /v1/join` + WebRTC ICE/DTLS multiplexado)** e clientes **RakNet UDP**, além de retransmitir descoberta LAN na porta **UDP `7551`** para aparecer automaticamente na aba **Amigos / Mundos** no mesmo Wi-Fi.
- **Modo Conexão Rápida (Estilo BoraGG — Sem Abrir Porta no Roteador):** ative com 1 clique no Painel PC (`playit-windows-x86_64-signed.exe` baixado sob demanda) ou no App Android (Playit 64-bit / FRP nativo 32-bit no LG K40S), com convite pronto para WhatsApp e botão **Abrir Direto no Minecraft** (`minecraft://?addExternalServer=...`).
- **Liberador de Firewall Windows em 1 Clique:** botão direto no painel PC e script [`Liberar-Portas-Firewall-Windows.bat`](Liberar-Portas-Firewall-Windows.bat) liberando as portas `19132`, `7551` e `29233-29234` até mesmo em redes Wi-Fi marcadas como `Pública` + Loopback UWP.
- **Multi-Versão Minecraft Bedrock (`1.26.70` até `1.21.40`):** escolha exatamente a versão em que você e seus amigos estão jogando (ou ative Multi-Versão `1.26.x` / `1.21.40–1.26.70`).
- **Zero JVM / Zero Box64 / Zero PRoot:** Motor nativo em Go (`libminehost_engine.so`) para **ARM32 (`armeabi-v7a`)** e **ARM64 (`arm64-v8a`)**, com certificados TLS/HTTPS embutidos e suporte a ICE WebRTC no Android 11+.
- **Porta Fixa Travada (`19132`) com Separação Interna:** O Proxy escuta na porta externa fixa (`19132`), enquanto o Lobby (`29133`) e o Servidor Principal (`29134`) ficam isolados com auto-rebind automático. Mesmo se você desligar ou reiniciar o servidor, **sua porta não muda**.
- **Arquitetura de 3 Processos Integrados:**
  1. **Smart Proxy Bedrock (`0.0.0.0:19132` + LAN `7551`)**: Roteamento Dual (NetherNet HTTP + WebRTC + RakNet UDP), reescrita de porta/versão e gatilho automático de inicialização ao entrar no Lobby.
  2. **Servidor 2 — Lobby de Espera (`127.0.0.1:29133`)**: Ilha 3D leve (~22–44 MB RAM) que recebe os jogadores enquanto o mundo principal liga e transfere automaticamente via `packet.Transfer`.
  3. **Servidor 1 — Servidor Principal (`127.0.0.1:29134`)**: Gerador determinístico por seed (`natural`, `flat`, `island`), criação instantânea em LevelDB (`level.dat` + chunks iniciais), inventários salvos (`playerdb`), `.mcworld`, `.mcpack`, OP/Whitelist/Bans e plugins leves para amigos.
- **Funções Estilo Aternos + Tutoriais no App:** Diagnóstico automático de erros no Console, botão **Copiar Log**, **Backup automático ao desligar o mundo**, ações rápidas por jogador online (`OP`, `Criativo`, `Survival`, `Spawn`, `Expulsar`), templates de Seeds com 1 toque e tutoriais passo a passo para Mundos e Porta Fixa.
- **Painel Local no Windows PC (`Rodar-MineHost-No-PC.bat`):** Crie mundos, teste conexões reais (NetherNet + RakNet) no PC (`http://127.0.0.1:8088`), gere link público estilo BoraGG ou jogue no mesmo Wi-Fi e exporte diretamente em `.mcworld` para o LG K40S.

- **Edição Linux Desktop App + Servidor (`Rodar-MineHost-No-Linux.sh` + `Instalar-App-Linux.sh`):** Instale como aplicativo nativo no menu do sistema (`.desktop` + ícone SVG + janela `--app` sem abas) em Linux `x86_64` (`amd64`) e `arm64`, com Playit.gg automático e liberador de firewall `ufw`/`firewalld`/`iptables` (`Liberar-Portas-Firewall-Linux.sh`).
- **Reparo Automático de Mapas Importados (`.mcworld`):** `RepairImportedWorldChunks` corrige biomas 3D truncados, blocos desconhecidos/addons, bordas vazias não finalizadas e entidades órfãs antes de abrir o LevelDB, preserva a `RandomSeed`, `FlatWorldLayers` e `SpawnX/Y/Z` originais do `level.dat`, isola inventários por mundo e evita "chunks recortados" (com seletor `Auto`, `Void`, `Superplano` e `Natural`).
- **Acesso Externo Fora da Rede (Playit.gg + UPnP + CGNAT + Transfer):** Download automático do Playit.gg no Windows e Linux, verificador UPnP + detector de CGNAT no painel, detecção de IPs VPN (Tailscale/ZeroTier/Radmin) e transferência Lobby &rarr; Principal corrigida para endereços públicos e descoberta LAN.
- **Correções Críticas no Android (`arm64-v8a` PIE + Android 11–16):** Binário `arm64-v8a` compilado em modo Static PIE (`-buildmode=pie`), timeouts/memória de `standby` ampliados, `ConnectivityManager` para descoberta de IPv4 no Android 11–16 e `android:extractNativeLibs="true"`.

## Downloads e Como Usar

**1. APK Android (LG K40S 32-bit e celulares Android 64-bit):**
- **APK Android (v1.6.0):** [**Baixar MineHost-Bedrock-LG-K40S-release.apk (v1.6.0)**](https://github.com/Sanlucas11111/Aplicativo-de-servidor-de-Minecraft/raw/main/dist/MineHost-Bedrock-LG-K40S-release.apk)

**2. Rodar no Windows PC (`Rodar-MineHost-No-PC.bat`):**
- Clique duas vezes em [`Rodar-MineHost-No-PC.bat`](Rodar-MineHost-No-PC.bat) (extrai [`dist/minehost-pc-windows-amd64.zip`](dist/minehost-pc-windows-amd64.zip)) e o painel abre em `http://127.0.0.1:8088`.

**3. Rodar no Linux como App Desktop + Servidor:**
- Dê permissão e execute [`Instalar-App-Linux.sh`](Instalar-App-Linux.sh) para adicionar o **MineHost Bedrock** no menu de aplicativos do Linux, ou rode [`Rodar-MineHost-No-Linux.sh`](Rodar-MineHost-No-Linux.sh) (extrai [`dist/minehost-pc-linux-amd64.tar.gz`](dist/minehost-pc-linux-amd64.tar.gz) ou `arm64`). Para liberar portas no firewall Linux, use o botão no painel ou [`Liberar-Portas-Firewall-Linux.sh`](Liberar-Portas-Firewall-Linux.sh).

Veja [docs/GUIA_LG_K40S.md](docs/GUIA_LG_K40S.md) para o guia completo (Celular + PC) e [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) para a arquitetura técnica detalhada.
