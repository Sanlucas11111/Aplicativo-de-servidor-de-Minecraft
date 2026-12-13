# Changelog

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
