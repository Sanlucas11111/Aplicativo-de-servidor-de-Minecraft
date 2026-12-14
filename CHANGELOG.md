# Changelog

## [1.6.0] - 2026-12-14

### Adicionado
- **Edição Linux Desktop App + Servidor (`amd64` & `arm64`):** novos pacotes `dist/minehost-pc-linux-amd64.tar.gz` e `dist/minehost-pc-linux-arm64.tar.gz`, scripts [`Rodar-MineHost-No-Linux.sh`](Rodar-MineHost-No-Linux.sh), [`Instalar-App-Linux.sh`](Instalar-App-Linux.sh) (cria atalho `.desktop` + ícone SVG e abre em janela `--app` independente), [`Liberar-Portas-Firewall-Linux.sh`](Liberar-Portas-Firewall-Linux.sh) e botão de firewall Linux (`pkexec` + `ufw`/`firewalld`/`iptables`) no painel.
- **Acesso Externo Melhorado no Painel PC/Linux (`pcpanel/upnp.go` + `tunnel.go`):**
  - Download automático do agente oficial Playit.gg também no **Linux** (`amd64` e `arm64`), além do Windows.
  - Novo botão **"Abrir Porta no Roteador (UPnP + Teste CGNAT)"** que mapeia TCP/UDP via SSDP/IGD e compara o IP WAN do roteador com `api.ipify.org` para avisar automaticamente se a internet estiver em CGNAT.
  - Detecção automática de interfaces VPN (Tailscale, ZeroTier, Radmin VPN, Hamachi) exibida no painel.
- **Modo de Chunks em Mapas Importados (`auto`, `void`, `flat`, `natural`):** novo `FlatLayersGenerator` (lê `FlatWorldLayers` do `level.dat`) e `VoidGenerator` (sem gerar terreno novo em volta de skyblocks/cidades), configurável no painel.

### Corrigido
- **Mapas importados com chunks bugados / "chunks recortados" (`resilient_provider.go`, `worldgen/natural.go`, `mcserver/server.go`):**
  - `RepairImportedWorldChunks` corrige biomas 3D truncados (`key3DData`), substitui apenas blocos desconhecidos/custom de addons por equivalentes vanilla, remove stubs de borda não finalizados (`Finalisation < 2`) e limpa referências `digp`/`actorprefix` quebradas antes do Dragonfly abrir o LevelDB.
  - Preserva automaticamente a `RandomSeed` e `SpawnX/Y/Z` originais do `level.dat` em mapas importados, usa borda de terreno suave (sem cabanas aleatórias nem montanhas abruptas) e isola os dados de jogadores (`players/world_<nome>`) por mundo.
- **Transferência Lobby &rarr; Principal para amigos de fora da rede (`lobby.go`, `DualServerOrchestrator.kt`, `panel.go`):**
  - `ResolveTransferTarget` agora rejeita Network IDs numéricos da descoberta LAN (UDP `7551`) e usa `public_host`/`public_port` do túnel Playit/FRP quando o jogador veio via loopback do túnel.
  - `TunnelController.kt` no Android agora sempre passa `--secret_path` para persistir o claim do Playit.gg na 1ª execução.
- **App Android não iniciava em aparelhos modernos (`arm64-v8a` / Android 11–16):**
  - `arm64-v8a/libminehost_engine.so` agora é compilado com `-buildmode=pie` (Static PIE compatível com Android 5–16 e páginas de 16 KB).
  - Adicionado `android:extractNativeLibs="true"` no `AndroidManifest.xml`, tratamento de exceções no `ProcessSupervisor.kt` / `MineHostForegroundService.kt`, fallback de IPv4 via `ConnectivityManager` no Android 11–16 e timeout de standby elevado para `30s` (RAM standby `224 MB` em 64-bit / `160 MB` em 32-bit).

## [1.5.0] - 2026-12-14

### Adicionado (Integração Estilo Termux em Código Limpo MIT)
- **Modo `standby` Unificado (1 Processo = Proxy + Lobby):** novo subcomando `standby` em `bedrock-engine/internal/standby` executando Lobby + Smart Proxy no mesmo runtime Go para reduzir pela metade o número de processos filhos (mitigando o *Phantom Process Killer* do Android 12–16) e economizar ~35–45 MB de RAM.
- **Blindagem de Sinais POSIX estilo `termux.c`:** `ConfigurePosixSignals()` ignora `SIGHUP` e `SIGPIPE` em Unix/Android (`signals_unix.go`), evitando quedas quando sockets TCP ou sessões PTY são reiniciados.
- **Ambiente POSIX Completo no Runtime (`ProcessSupervisor` + `TermuxEnvironmentBridge`):** configura `HOME`, `TMPDIR`, `TEMP`, `TMP`, `PREFIX`, `PATH`, `LANG=C.UTF-8`, `TERM=xterm-256color` e `SSL_CERT_DIR` sem root e sem precisar instalar o app Termux, além de diagnosticar encerramentos por `SIGKILL` (`137`/`9`).
- **Aba `Terminal` Embutida no Console + Ponte `RUN_COMMAND`:** nova aba **Terminal** executando comandos de diagnóstico no shell local (`/system/bin/sh` com atalhos `uname -a`, `ip addr`, `ps`, `df -h`, `meminfo`, `portas`), além de permissão/queries `com.termux.RUN_COMMAND` e atalho direto para Opções do Desenvolvedor na tela **Desempenho**.
- **`MulticastLock` no `MineHostForegroundService`:** mantém a descoberta LAN (UDP `7551` / RakNet `19132`) ativa junto com `WakeLock` e `WifiLock` mesmo com a tela desligada.

## [1.4.0] - 2026-12-14

### Corrigido
- **`Proxy: Erro` em Xiaomi / Android 16 (`ARM64` / mesmo celular que o Minecraft):**
  - Adicionado watchdog automático de processo pai (`MINEHOST_WATCH_STDIN` / `MINEHOST_PARENT_PID`) nos binários `proxy`, `lobby` e `server` para encerrar processos órfãos caso o Android feche o app abruptamente, além de limpeza de processos nativos órfãos antes de iniciar uma nova hospedagem.
  - Substituídas as portas de controle fixas (`28990..28993`) por **portas loopback dinâmicas** por sessão e adicionado retry automático nos listeners HTTP de controle (`ipc.ListenTCPWithRetry`).
  - Adicionada detecção automática e **fallback inteligente de porta externa** (`19132` -> `19135+`) quando outro app no mesmo celular (como o próprio cliente Minecraft Bedrock em 2º plano) estiver segurando a porta `19132`, exibindo aviso claro com o endereço atualizado.
  - Elevado o limite padrão de RAM suave (`debug.SetMemoryLimit`) no Proxy (`28 MB -> 64 MB`) e no Lobby (`44 MB -> 96 MB`) para evitar throttling de GC em aparelhos `arm64-v8a`.
  - `resolveTransferTarget` agora remove prefixos `http://` / `https://` e caminhos `/...` em endereços NetherNet ao executar `packet.Transfer` via túneis Playit/FRP.
- **Telemetria travada em `RAM do Motor: 0 MB` e `Tempo Ativo: 00:00`:** `StartMetricsReporter` agora emite a primeira leitura no instante `t=0`, o `HardwareTelemetryMonitor` atualiza a UI imediatamente ao receber `[MINEHOST_METRICS]`, e o loop de governança passa a rodar a cada `1s` mesmo em falhas parciais.
- **Console vazio e comandos digitados sem resposta:**
  - Nova aba padrão **`Tudo`** combinando `[Proxy]`, `[Lobby]`, `[Principal]` e `[Túnel]`, com barra de status ao vivo e botão 1-toque **"Ligar Principal"**.
  - Barra de comandos com suporte a **Enter/Send do teclado Android** (`ImeAction.Send`), execução HTTP síncrona (`POST /command`) exibindo a resposta real no Console, e comandos integrados (`start`, `stop`, `status`, `players`, `help`) funcionais mesmo com o Servidor Principal em Standby.
- **Bloqueio/desligamento térmico aos `45.0°C` em carregadores rápidos:** limite térmico padrão elevado de `45.0°C` para **`50.0°C`** (e preset LG K40S para **`48.5°C`**, slider até `55°C`), com migração automática de preferências salvas em versões anteriores.

## [1.3.0] - 2026-12-13

### Corrigido
- **Erro `"Localizando servidor"` + `"Terracotta"` no Minecraft Bedrock 1.26.70:** o modo **Dual (`NetherNet + RakNet`)** agora vem ativo por padrão tanto no Painel PC (`pcpanel`, com migração automática de configurações anteriores) quanto no App Android (`TransportMode.DUAL`, `schemaVersion = 2`), respondendo na mesma porta fixa (`19132`) a `GET/POST /v1/join` (TCP), WebRTC STUN/DTLS (UDP via mux em `29233`/`29234` + candidato Proxy injetado no SDP) e RakNet UDP (`0x01`/`0x05`).
- **Ligação de sockets UDP no Windows & Painel PC:** uso explícito de `udp4`/`tcp4` em endereços IPv4 e migração do `NewNetherNetSettingEngine` para incluir `127.0.0.1` + IPs IPv4 ativos com fallback seguro em interfaces virtuais.
- **`Rodar-MineHost-No-PC.bat` desatualizado após upgrades:** agora extrai/atualiza `pc-bin/minehost-pc.exe` a partir de `dist/minehost-pc-windows-amd64.zip` sempre que o pacote `.zip` estiver presente.

### Adicionado
- **Descoberta Automática LAN (UDP `7551`):** proxy e servidores (`lobby` / `server`) anunciam automaticamente na rede local via `go-nethernet/discovery`, aparecendo direto na aba **Mundos / Amigos (LAN)** no mesmo Wi-Fi sem precisar digitar IP ou porta.
- **Modo Conexão Rápida (Estilo BoraGG / Sem Abrir Porta):** integração nativa no Painel PC (`pcpanel/tunnel.go` com download automático do agente oficial assinado Playit.gg) e melhoria no App Android (`TunnelController`), com link de vinculação em 1 clique, convite pronto p/ WhatsApp e deep-link `minecraft://?addExternalServer=...`.
- **Liberador de Firewall Windows em 1 Clique (`Liberar-Portas-Firewall-Windows.bat` + `/api/windows/fix-firewall`):** abre TCP/UDP `19132`, UDP `7551` (LAN) e UDP `29233-29234` em todos os perfis (`Domain, Private, Public`) + `CheckNetIsolation LoopbackExempt`.
- **Verificador Real Dual-Protocolo:** teste de conexão no Painel PC e no App (`BedrockConnectionVerifier`) agora valida simultaneamente RakNet UDP e NetherNet HTTP `GET /v1/join`.
- **Teste Ponta a Ponta Real em NetherNet:** `TestEndToEndNetherNetProxyLobbyWakeAndTransferToMainServer` validando conexão cliente `1.26.70` sobre WebRTC pelo Proxy single-port, Auto-Wake e `packet.Transfer` para o Servidor Principal.

## [1.2.0] - 2026-12-13

### Corrigido
- **Erro TLS `x509: certificate signed by unknown authority` no Android:** embutido pacote Mozilla CA atualizado (`golang.org/x/crypto/x509roots/fallback`) + leitor automático dos certificados `/apex/com.android.conscrypt/cacerts` e `/system/etc/security/cacerts`, além de substituir `http.DefaultTransport` global usado por OIDC/Xbox Auth.
- **Erro `"Falha na conexão multijogador / Pesquise NetherNet"` na `1.26.70`:** no modo padrão `RAKNET`, o Proxy não aceita mais conexões TCP na porta `19132` (permitindo fallback instantâneo via RakNet UDP), e no modo `DUAL`/`NETHERNET` rejeita ClientHello TLS na porta HTTP de sinalização e injeta interfaces locais via `MINEHOST_LOCAL_IPS` para o ICE WebRTC funcionar no Android 11+.
- **Falso positivo `[MINEHOST_READY]` com código 0 quando listener falha:** os listeners RakNet/NetherNet agora são criados antes de `conf.New()`, exibindo erro real no Console e no card de status caso a porta ou a autenticação Xbox falhem.
- **Criação e ativação de mundos:** `createWorld` agora gera imediatamente o mundo LevelDB no disco (`init-world` com `level.dat` e chunks iniciais do spawn), preserva todas as regras selecionadas (Seed, Modo, Dificuldade, Tipo, Gamerules), deduplica nomes de pastas e reinicia o Servidor Principal se estiver online; inventários/posições agora são persistidos via `playerdb`.
- **"Letras bugadas" e quebra vertical de texto:** reformulados os cards de Mundos, Addons e Arquivos para layout multi-linha espaçoso, padronizados botões compactos sem quebra de palavras (`CompactButton`/`CompactOutlinedButton`), grid 2x2 de telemetria na Tela Inicial, limpeza de códigos `§` em campos editáveis/MOTD e `Charsets.UTF_8` explícito em todos os streams/processos.

### Adicionado
- **Seletor de Versões Bedrock (`1.26.70` até `1.21.40`):** integração com adaptadores multi-versão (`go-multiversion` + tradução de chunks `chunkconv`), oferecendo escolha exata da versão ou modos Multi-Versão (`1.26.x` e `1.21.40–1.26.70`).
- **Porta Fixa Travada + Auto-Rebind:** Lobby (`29133`) e Principal (`29134`) isolados da porta externa fixa (`19132`) com retry automático de bind, garantindo que desligar/reiniciar o servidor não altera a porta.
- **Painel Local para Windows PC (`Rodar-MineHost-No-PC.bat`):** subcomando `panel` com interface web UTF-8 completa em `http://127.0.0.1:8088` e pacote `dist/minehost-pc-windows-amd64.zip` para criar, testar e exportar mundos `.mcworld` direto para o celular.
- **Recursos Estilo Aternos & Tutoriais no App:** diagnóstico automático de erros no Console, botão Copiar Log, Backup automático ao desligar (mantendo até 5 últimos automáticos), ações rápidas para jogadores online, templates de Seed e tutoriais passo a passo expansíveis nas telas de Mundos e Rede.

## [1.0.0] - 2026-12-13

### Adicionado
- **Motor Nativo Bedrock em Go (`bedrock-engine/`):** compilado nativamente para `armeabi-v7a` (LG K40S 32-bit) e `arm64-v8a`, sem dependência de JVM, PRoot ou Termux.
- **Sistema de Dois Servidores + Smart Proxy:** `proxy`, `lobby` (Servidor 2) e `server` (Servidor 1).
- **Aplicativo Android Jetpack Compose (13 Telas Completas)** e **Foreground Service (`MineHostForegroundService`)**.
