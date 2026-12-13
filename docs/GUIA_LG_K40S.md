# Guia de Instalação e Otimização — LG K40S (MineHost Bedrock)

## 1. Instalação do APK no LG K40S

1. Copie o arquivo `dist/MineHost-Bedrock-LG-K40S-release.apk` para o celular.
2. Abra o arquivo pelo Gerenciador de Arquivos do LG K40S.
3. Se solicitado, ative **Permitir desta fonte** para instalar aplicativos fora da Play Store.
4. Ao abrir o **MineHost Bedrock**, conceda a permissão de notificações (se exibida).

## 2. Configurações Essenciais no LG K40S (Android 9 / 10)

Para evitar que o sistema da LG encerre o servidor quando a tela apagar:

1. No app, acesse **Painel -> Desempenho e Energia** e toque em **"Desativar Otimização de Bateria para o MineHost"**.
2. Abra **Ajustes do LG -> Geral -> Bateria -> Uso da bateria / Exclusões de economia de energia** e marque **MineHost Bedrock** como excluído da economia.
3. Mantenha o celular conectado ao carregador, **remova capinhas grossas** durante sessões longas e deixe o app fixado na tela de aplicativos recentes (botão quadrado -> ícone de cadeado, se disponível na sua versão da LG UX).
4. Use o botão **"Ajuste Turbo"** na tela inicial para aplicar os parâmetros recomendados:
   - Limite de RAM do motor principal: `340–384 MB`
   - Distância de renderização (`chunkRadius`): `5` ou `6` chunks
   - Máximo de jogadores: `5` a `6` amigos
   - Desligamento automático por ociosidade: `8–10 minutos` (mantém o Lobby ligado gastando ~22–40 MB e hiberna o mundo principal quando ninguém está jogando!)
   - Proteção térmica: `44–45°C`

## 3. Como Seus Amigos Entram

### Opção A — Na mesma casa / Wi-Fi ou usando o Roteador Wi-Fi (Hotspot) do LG K40S (Zero Lag)
1. Ligue o **Proxy + Lobby** na Tela Inicial (**"Ligar Hospedagem"**).
2. Copie o **IP Wi-Fi (LAN)** ou **IP Hotspot Roteador** exibido na tela (ex.: `192.168.43.1:19132`).
3. No Minecraft Bedrock do amigo: **Jogar -> Servidores -> Adicionar Servidor** (ou aparecendo na aba **Amigos** via LAN).
4. Se o Servidor Principal estiver desligado, o amigo entra no **Lobby de Espera**, vê a barra de carregamento e é **transferido automaticamente** para o mundo principal em poucos segundos!

### Opção B — Amigos de Outra Cidade / Outra Internet
- Como operadoras no Brasil usam CGNAT, configure um túnel na aba **Rede -> Acesso Externo**:
  - **FRP (`libfrpc.so`):** 100% compatível com o LG K40S 32-bit (`armeabi-v7a`) e 64-bit (`arm64-v8a`), suportando UDP e TCP.
  - **UPnP:** Funciona se o seu Wi-Fi residencial possuir IP público válido (o app avisa automaticamente se detectar CGNAT).
