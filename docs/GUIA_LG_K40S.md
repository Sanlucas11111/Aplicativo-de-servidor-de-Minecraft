# Guia de Instalação, Painel PC e Otimização — LG K40S (MineHost Bedrock v1.2.0)

## 1. Instalação do APK no LG K40S

1. Baixe no navegador do celular o arquivo `dist/MineHost-Bedrock-LG-K40S-release.apk` (versão **1.2.0**).
2. Abra o APK pelo Gerenciador de Arquivos e toque em **Instalar / Atualizar** (os mundos existentes em `Android/data/com.minehost.bedrock/files/MineHost/` são preservados).
3. Se solicitado, ative **Permitir desta fonte**.
4. Ao abrir o **MineHost Bedrock**, conceda a permissão de notificações.

## 2. Escolhendo a Versão do Minecraft (1.26.70 até 1.21.40)

1. Vá na aba **Servidor -> Versão do Minecraft Bedrock -> Trocar Versão**.
2. Escolha a mesma versão do Minecraft instalada no celular seu e dos seus amigos (ou selecione **Multi-Versão 1.26.x** / **1.21.40 até 1.26.70**).
3. Dica para **LG K40S**: escolher apenas a versão exata em que vocês jogam consome menos memória RAM do que o modo Multi-Versão completo.
4. Deixe **Transporte Bedrock** em **RakNet UDP (Padrão)** para compatibilidade máxima na LAN/Wi-Fi. Desative **"Exigir Conta Xbox Live"** se alguém for entrar em rede local/offline.

## 3. Como Criar ou Colocar seu Mundo e Usar Porta Fixa

- **Criar mundo no próprio celular:** Vá em **Painel -> Configuração de Mundos**, escolha um template de Seed (ou digite a sua), Modo, Dificuldade e Tipo de Terreno, digite o nome do mundo e toque em **Criar**. O app já cria o banco `level.dat` e os chunks iniciais na hora!
- **Colocar um mundo existente:** No Minecraft, exporte o mundo em `.mcworld` (ou compacte em `.zip` a pasta que contém `level.dat` e a pasta `db/`), toque em **Importar Mundo (.mcworld / .zip)** e depois em **Usar**.
- **Porta Fixa (`19132`):** Na aba **Rede**, mantenha **"Travar Porta Fixa"** ativado. O Lobby (`29133`) e o Principal (`29134`) ficam separados, então desligar/reiniciar o servidor nunca muda sua porta `19132`. Para evitar que o **IP Wi-Fi** do LG K40S mude quando o roteador reiniciar, configure **IP Estático** nas opções avançadas da sua rede Wi-Fi no Android.

## 4. Como Rodar e Criar Mundos no Windows PC Antes de Baixar no Celular

1. No computador Windows 10/11, abra a pasta do projeto e dê um duplo clique em **`Rodar-MineHost-No-PC.bat`**.
2. O script extrai `dist/minehost-pc-windows-amd64.zip` na primeira execução e abre o **Painel Local no navegador (`http://127.0.0.1:8088`)**.
3. Crie mundos, teste no Minecraft do PC (`127.0.0.1:19132`) ou no Minecraft do celular (pelo IP Wi-Fi exibido no painel).
4. Quando estiver tudo pronto, na aba **Mundos** do painel no PC clique em **Baixar .mcworld**, envie para o celular e importe na tela **Mundos** do app Android!

## 5. Blindagem contra Encerramento no LG K40S (Android 9 / 10)

1. Na Tela Inicial, toque em **Turbo** para calibrar o servidor para o LG K40S (`340 MB` RAM, `5` chunks, auto-sleep `8 min`, limite térmico `44°C`).
2. Em **Painel -> Desempenho e Energia**, toque em **"Desativar Otimização de Bateria para o MineHost"**.
3. Abra **Ajustes do LG -> Geral -> Bateria -> Exclusões de economia de energia** e marque **MineHost Bedrock**.
4. Mantenha o celular conectado ao carregador e sem capinha grossa durante as sessões.
