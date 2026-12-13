# MineHost Android — Edição Minecraft Bedrock (Otimizada para LG K40S + Painel Windows PC)

Aplicativo Android independente (APK nativo, **sem root e sem Termux**) que transforma o seu celular em uma hospedagem para **Minecraft Bedrock Edition**, com sistema integrado de **Dois Servidores + Smart Proxy**, seletor de versões (`1.26.70` até `1.21.40`), **Porta Fixa travada**, recursos inspirados no **Aternos**, gerenciador de mundos, tutoriais dentro do app e **Painel Local para Windows PC** (`Rodar-MineHost-No-PC.bat`).

## Destaques Técnicos (v1.2.0)

- **Multi-Versão Minecraft Bedrock (`1.26.70` até `1.21.40`):** escolha exatamente a versão em que você e seus amigos estão jogando (ou ative Multi-Versão `1.26.x` / `1.21.40–1.26.70`).
- **Zero JVM / Zero Box64 / Zero PRoot:** Motor nativo em Go (`libminehost_engine.so`) para **ARM32 (`armeabi-v7a`)** e **ARM64 (`arm64-v8a`)**, com certificados TLS/HTTPS embutidos e suporte a ICE WebRTC no Android 11+.
- **Porta Fixa Travada (`19132`) com Separação Interna:** O Proxy escuta na porta externa fixa (`19132`), enquanto o Lobby (`29133`) e o Servidor Principal (`29134`) ficam isolados com auto-rebind automático. Mesmo se você desligar ou reiniciar o servidor, **sua porta não muda**.
- **Arquitetura de 3 Processos Integrados:**
  1. **Smart Proxy Bedrock (`0.0.0.0:19132`)**: Roteamento UDP RakNet (+ TCP NetherNet opcional no Modo Dual), reescrita de porta/versão no Pong e gatilho automático de inicialização ao entrar no Lobby.
  2. **Servidor 2 — Lobby de Espera (`127.0.0.1:29133`)**: Ilha 3D leve (~22–44 MB RAM) que recebe os jogadores enquanto o mundo principal liga e transfere automaticamente via `packet.Transfer`.
  3. **Servidor 1 — Servidor Principal (`127.0.0.1:29134`)**: Gerador determinístico por seed (`natural`, `flat`, `island`), criação instantânea em LevelDB (`level.dat` + chunks iniciais), inventários salvos (`playerdb`), `.mcworld`, `.mcpack`, OP/Whitelist/Bans e plugins leves para amigos.
- **Funções Estilo Aternos + Tutoriais no App:** Diagnóstico automático de erros no Console, botão **Copiar Log**, **Backup automático ao desligar o mundo**, ações rápidas por jogador online (`OP`, `Criativo`, `Survival`, `Spawn`, `Expulsar`), templates de Seeds com 1 toque e tutoriais passo a passo para Mundos e Porta Fixa.
- **Painel Local no Windows PC (`Rodar-MineHost-No-PC.bat`):** Crie mundos, teste conexões no PC (`http://127.0.0.1:8088`) ou jogue no mesmo Wi-Fi e exporte diretamente em `.mcworld` para o LG K40S.

## Downloads Prontos

**1. APK Android (LG K40S e outros celulares Android):**
- [**Baixar MineHost-Bedrock-LG-K40S-release.apk (v1.2.0)**](https://github.com/Sanlucas11111/Aplicativo-de-servidor-de-Minecraft/raw/main/dist/MineHost-Bedrock-LG-K40S-release.apk)

**2. Rodar no Windows PC primeiro (para criar/testar mundos e passar pro celular):**
- Baixe ou clone o repositório, clique duas vezes em [`Rodar-MineHost-No-PC.bat`](Rodar-MineHost-No-PC.bat) (ele extrai automaticamente [`dist/minehost-pc-windows-amd64.zip`](dist/minehost-pc-windows-amd64.zip)) e o painel abre em `http://127.0.0.1:8088`.

Veja [docs/GUIA_LG_K40S.md](docs/GUIA_LG_K40S.md) para o guia completo (Celular + PC) e [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) para a arquitetura técnica detalhada.
