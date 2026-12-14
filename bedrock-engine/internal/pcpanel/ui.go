package pcpanel

const panelHTML = `<!DOCTYPE html>
<html lang="pt-BR">
<head>
<meta charset="UTF-8">
<meta name="viewport" content="width=device-width, initial-scale=1.0">
<title>MineHost Bedrock — Painel Local no PC</title>
<style>
  :root {
    --bg: #0b1116; --card: #121b23; --border: #1e2d3b;
    --emerald: #10b981; --sky: #38bdf8; --amber: #f59e0b; --red: #ef4444;
    --text: #f1f5f9; --muted: #94a3b8;
  }
  * { box-sizing: border-box; font-family: system-ui, -apple-system, 'Segoe UI', Roboto, sans-serif; }
  body { margin: 0; background: var(--bg); color: var(--text); padding: 18px; }
  .wrap { max-width: 1120px; margin: 0 auto; display: flex; flex-direction: column; gap: 16px; }
  header { display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center; gap: 12px; background: var(--card); border: 1px solid var(--border); padding: 16px 20px; border-radius: 14px; }
  h1 { margin: 0; font-size: 20px; }
  .sub { font-size: 13px; color: var(--muted); margin-top: 4px; }
  .pills { display: flex; flex-wrap: wrap; gap: 8px; }
  .pill { padding: 6px 12px; border-radius: 999px; font-size: 12px; font-weight: 700; background: rgba(148,163,184,0.14); color: var(--muted); }
  .pill.ONLINE { background: rgba(16,185,129,0.18); color: var(--emerald); }
  .pill.STARTING { background: rgba(245,158,11,0.18); color: var(--amber); }
  .pill.ERROR { background: rgba(239,68,68,0.18); color: var(--red); }
  .tabs { display: flex; flex-wrap: wrap; gap: 8px; }
  .tab { background: var(--card); color: var(--muted); border: 1px solid var(--border); padding: 9px 16px; border-radius: 10px; cursor: pointer; font-weight: 600; }
  .tab.active { background: var(--emerald); color: #052e16; border-color: var(--emerald); }
  .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(310px, 1fr)); gap: 16px; }
  .card { background: var(--card); border: 1px solid var(--border); border-radius: 14px; padding: 16px; display: flex; flex-direction: column; gap: 10px; }
  .card h2 { margin: 0; font-size: 16px; }
  label { font-size: 12px; color: var(--muted); display: flex; flex-direction: column; gap: 4px; }
  input, select, textarea { background: #0d141a; color: var(--text); border: 1px solid var(--border); border-radius: 8px; padding: 9px 10px; font-size: 14px; width: 100%; }
  .row { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
  button { border: none; border-radius: 9px; padding: 10px 14px; font-weight: 700; cursor: pointer; font-size: 13px; background: var(--emerald); color: #052e16; }
  button.sec { background: #1e293b; color: var(--text); border: 1px solid var(--border); }
  button.red { background: var(--red); color: #fff; }
  button.sky { background: var(--sky); color: #082f49; }
  .mono { font-family: Consolas, 'Cascadia Mono', monospace; background: #070b0f; padding: 10px; border-radius: 10px; font-size: 12px; white-space: pre-wrap; max-height: 360px; overflow-y: auto; border: 1px solid var(--border); }
  .diag { background: rgba(245,158,11,0.12); border: 1px solid var(--amber); color: #fde68a; padding: 10px 12px; border-radius: 10px; font-size: 13px; }
  .errbox { background: rgba(239,68,68,0.14); border: 1px solid var(--red); color: #fecaca; padding: 10px 12px; border-radius: 10px; font-size: 13px; }
  .world-item { border: 1px solid var(--border); border-radius: 10px; padding: 12px; display: flex; flex-direction: column; gap: 8px; background: #0e161d; }
  .hide { display: none !important; }
  code { background: #070b0f; padding: 2px 6px; border-radius: 5px; font-family: Consolas, monospace; color: var(--sky); }
</style>
</head>
<body>
<div class="wrap">
  <header>
    <div>
      <h1 id="appTitle">MineHost Bedrock — App &amp; Painel no Computador</h1>
      <div class="sub">Crie mundos, jogue com amigos de fora da rede (Playit.gg / UPnP), teste conexões e exporte em <code>.mcworld</code>.</div>
    </div>
    <div class="pills">
      <span id="pMain" class="pill">Principal: STOPPED</span>
      <span id="pLobby" class="pill">Lobby: STOPPED</span>
      <span id="pProxy" class="pill">Proxy: STOPPED</span>
    </div>
  </header>

  <div id="errBanner" class="errbox hide"></div>

  <div class="tabs">
    <button class="tab active" onclick="showTab('home', this)">Visão Geral &amp; Porta Fixa</button>
    <button class="tab" onclick="showTab('worlds', this)">Mundos (.mcworld)</button>
    <button class="tab" onclick="showTab('settings', this)">Versão &amp; Opções (Aternos)</button>
    <button class="tab" onclick="showTab('console', this)">Console &amp; Diagnóstico</button>
    <button class="tab" onclick="showTab('tutorial', this)">Tutorial (PC &rarr; Celular)</button>
  </div>

  <!-- TAB HOME -->
  <section id="tab-home" class="grid">
    <div class="card">
      <h2>Controle de Hospedagem</h2>
      <div class="row">
        <button onclick="post('/api/hosting/start')">Ligar Hospedagem (Proxy + Lobby)</button>
        <button class="red" onclick="post('/api/hosting/stop')">Desligar Tudo</button>
      </div>
      <div class="row">
        <button class="sky" onclick="post('/api/main/start')">Ligar Servidor Principal Agora</button>
        <button class="sec" onclick="post('/api/main/stop')">Pausar Principal (Manter Lobby)</button>
      </div>
      <div id="pingBox" class="sub">Clique abaixo para testar RakNet UDP e NetherNet TCP 1.26 na porta fixa.</div>
      <div class="row">
        <button class="sec" onclick="testPing()">Testar Conexão Real (NetherNet 1.26 + RakNet)</button>
        <button id="fwBtn" class="sec" onclick="fixFirewall()">Liberar Portas no Firewall (1 Clique)</button>
        <button class="sec" onclick="testUpnp()">Abrir Porta no Roteador (UPnP + Teste CGNAT)</button>
      </div>
      <div id="fwBox" class="sub"></div>
      <div id="upnpBox" class="sub"></div>
    </div>

    <div class="card" style="border-color: rgba(16,185,129,0.45)">
      <h2>Amigos Fora da Rede — Modo Conexão Rápida (Estilo BoraGG)</h2>
      <div class="sub"><b>Passo 1:</b> Clique em <b>1-Clique Ativar Link Público</b>.<br><b>Passo 2:</b> Na 1ª vez, abra o link <code>playit.gg/claim/...</code> e clique em <b>Add Tunnel &rarr; Minecraft Bedrock (UDP+TCP) &rarr; porta 19132</b>.<br><b>Passo 3:</b> Copie o endereço <code>...ply.gg:porta</code> gerado e mande para seus amigos (funciona mesmo com CGNAT sem mexer no roteador!).</div>
      <div class="row">
        <button onclick="startTunnel()">1-Clique Ativar Link Público</button>
        <button class="sec" onclick="post('/api/tunnel/stop')">Desligar Túnel</button>
      </div>
      <label>Secret Key Playit (opcional — deixe em branco na 1ª vez)
        <input id="tSecret" placeholder="Opcional (gerado automaticamente ao vincular)">
      </label>
      <div id="tunnelStatus" class="sub">Estado: OFFLINE</div>
      <div id="tunnelClaimWrap" class="hide">
        <a id="tunnelClaimLink" href="#" target="_blank" style="text-decoration:none"><button type="button" class="sky">Vincular Conta Playit.gg (Autorizar Aparelho)</button></a>
      </div>
      <div id="tunnelAddrWrap" class="hide" style="background:#0d141a;border:1px solid var(--emerald);padding:10px;border-radius:10px">
        <div class="sub" style="color:var(--emerald);font-weight:700">Endereço Público Estilo BoraGG:</div>
        <div id="tunnelPubAddr" style="font-family:Consolas,monospace;font-size:17px;font-weight:700;color:var(--sky);margin:4px 0"></div>
        <div class="row">
          <button type="button" class="sec" onclick="copyInvite(true)">Copiar Convite p/ WhatsApp</button>
          <a id="mcDeepPublic" href="#" style="text-decoration:none"><button type="button">Abrir Direto no Minecraft</button></a>
        </div>
      </div>
    </div>

    <div class="card">
      <h2>Endereços Locais (Wi-Fi / LAN 7551) &amp; Porta Fixa</h2>
      <div id="connInfo" class="sub">Carregando...</div>
      <div class="row">
        <button type="button" class="sec" onclick="copyInvite(false)">Copiar Convite Wi-Fi p/ WhatsApp</button>
        <a id="mcDeepLan" href="#" style="text-decoration:none"><button type="button" class="sky">Abrir Direto no Minecraft (LAN)</button></a>
      </div>
      <div id="uwpWrap">
        <label>Se jogar no Minecraft do mesmo PC (Loopback), o botão Firewall acima já libera automaticamente ou use:
          <input id="uwpCmd" readonly value='CheckNetIsolation LoopbackExempt -a -n="Microsoft.MinecraftUWP_8wekyb3d8bbwe"'>
        </label>
        <button class="sec" onclick="copyText('uwpCmd')">Copiar Comando Loopback</button>
      </div>
    </div>
  </section>

  <!-- TAB WORLDS -->
  <section id="tab-worlds" class="grid hide">
    <div class="card">
      <h2>Criar Novo Mundo (Pré-gera LevelDB no Disco)</h2>
      <label>Nome do Mundo <input id="wName" placeholder="Ex.: Sobrevivência Amigos"></label>
      <label>Seed (número ou texto) <input id="wSeed" value="404040"></label>
      <div class="row">
        <button type="button" class="sec" onclick="setSeed('1029384756')">Ilha Survival</button>
        <button type="button" class="sec" onclick="setSeed('-88442211')">Vila Costeira</button>
        <button type="button" class="sec" onclick="setSeed('8675309')">Planície</button>
        <button type="button" class="sec" onclick="setSeed(String(Math.floor(Math.random()*9000000)+100000))">Aleatória</button>
      </div>
      <div class="row">
        <label style="flex:1">Tipo
          <select id="wType">
            <option value="natural">Normal (Natural)</option>
            <option value="island">Ilha Survival</option>
            <option value="flat">Superplano</option>
          </select>
        </label>
        <label style="flex:1">Modo
          <select id="wGm">
            <option value="survival">Sobrevivência</option>
            <option value="creative">Criativo</option>
            <option value="adventure">Aventura</option>
          </select>
        </label>
        <label style="flex:1">Dificuldade
          <select id="wDiff">
            <option value="normal">Normal</option>
            <option value="easy">Fácil</option>
            <option value="hard">Difícil</option>
            <option value="peaceful">Pacífico</option>
          </select>
        </label>
      </div>
      <label><input type="checkbox" id="wStruct" checked style="width:auto"> Gerar Estruturas</label>
      <button onclick="createWorld()">Criar Mundo e Ativar Agora</button>
      <hr style="border-color:var(--border);width:100%">
      <h2>Importar Mundo (.mcworld ou .zip)</h2>
      <input type="file" id="wFile" accept=".mcworld,.zip">
      <button class="sec" onclick="importWorld()">Enviar e Importar Mundo</button>
    </div>

    <div class="card">
      <h2>Mundos Salvos no PC (<span id="wCount">0</span>)</h2>
      <div class="sub">Use <b>Baixar .mcworld</b> para copiar qualquer mundo criado aqui direto para o aplicativo no celular!</div>
      <div id="worldList" style="display:flex;flex-direction:column;gap:10px"></div>
    </div>
  </section>

  <!-- TAB SETTINGS -->
  <section id="tab-settings" class="grid hide">
    <div class="card">
      <h2>Versão do Minecraft Bedrock &amp; Porta Fixa</h2>
      <label>Versão do Servidor (da mais nova até 1.21.40)
        <select id="sVer"></select>
      </label>
      <label>Modo de Chunks em Mapas Importados (.mcworld)
        <select id="sImportedMode">
          <option value="auto">Automático (Preservar seed/plano do mapa + reparar chunks)</option>
          <option value="void">Sem Gerar Terreno Novo (Borda Void — ideal p/ Skyblock/Cidades)</option>
          <option value="flat">Superplano ao redor do mapa</option>
          <option value="natural">Terreno Natural suave ao redor do mapa</option>
        </select>
      </label>
      <label>Porta Externa Fixa (padrão 19132 — não muda ao desligar)
        <input id="sPort" type="number" min="1024" max="65535" value="19132">
      </label>
      <label>Nome do Servidor <input id="sName"></label>
      <label>MOTD (descrição na lista) <input id="sMotd"></label>
      <div class="row">
        <label style="flex:1">Máx. Jogadores <input id="sMax" type="number" min="1" max="30"></label>
        <label style="flex:1">Chunks <input id="sChunks" type="number" min="4" max="16"></label>
        <label style="flex:1">RAM MB <input id="sRam" type="number" min="192" max="2048"></label>
      </div>
    </div>
    <div class="card">
      <h2>Segurança, Autenticação e Regras</h2>
      <label><input type="checkbox" id="sXbox" style="width:auto"> Exigir Conta Xbox Live (Offline/LAN se desmarcado)</label>
      <label><input type="checkbox" id="sWake" style="width:auto"> Auto-Wake (Lobby liga o Principal quando alguém entra)</label>
      <label><input type="checkbox" id="sTcp" style="width:auto"> Ativar NetherNet TCP junto com RakNet UDP (Modo Dual)</label>
      <label><input type="checkbox" id="sPvp" style="width:auto"> PvP entre Jogadores</label>
      <label><input type="checkbox" id="sKeepInv" style="width:auto"> Manter Inventário ao Morrer (KeepInventory)</label>
      <label><input type="checkbox" id="sCoords" style="width:auto"> Mostrar Coordenadas na Tela</label>
      <button onclick="saveSettings()">Salvar Configurações</button>
    </div>
  </section>

  <!-- TAB CONSOLE -->
  <section id="tab-console" class="card hide">
    <h2>Console ao Vivo &amp; Diagnóstico (Estilo Aternos)</h2>
    <div id="diagBox" class="diag hide"></div>
    <div class="row">
      <button class="sec" onclick="setLogTab('main')">Principal</button>
      <button class="sec" onclick="setLogTab('lobby')">Lobby</button>
      <button class="sec" onclick="setLogTab('proxy')">Proxy</button>
      <button class="sec" onclick="setLogTab('tunnel')">Túnel (BoraGG/Playit)</button>
      <button class="sec" onclick="copyLogs()">Copiar Logs</button>
    </div>
    <div id="logBox" class="mono"></div>
    <div class="row">
      <input id="cmdIn" placeholder="Comando (ex: list, op Nome, time set day, save-all, help)" style="flex:1" onkeydown="if(event.key==='Enter')sendCmd()">
      <button onclick="sendCmd()">Enviar Comando</button>
    </div>
    <div class="row">
      <button class="sec" onclick="quickCmd('list')">list</button>
      <button class="sec" onclick="quickCmd('save-all')">save-all</button>
      <button class="sec" onclick="quickCmd('time set day')">time set day</button>
      <button class="sec" onclick="quickCmd('weather clear')">weather clear</button>
      <button class="sec" onclick="quickCmd('help')">help</button>
    </div>
  </section>

  <!-- TAB TUTORIAL -->
  <section id="tab-tutorial" class="card hide">
    <h2>Tutorial Completo: Conexão 1.26.70, Modo BoraGG e Envio para o LG K40S</h2>
    <p><b>1. Como conectar seus amigos sem dor de cabeça (Modo Conexão Rápida estilo BoraGG):</b></p>
    <p>&bull; Clique em <b>Ligar Hospedagem (Proxy + Lobby)</b> e depois em <b>1-Clique Ativar Link Público</b>.</p>
    <p>&bull; Na 1ª vez, clique no link do Playit que aparecer para autorizar o PC e adicione um túnel <b>Minecraft Bedrock / UDP+TCP</b> apontando para a porta local <code>19132</code>.</p>
    <p>&bull; Copie o convite gerado (<code>...ply.gg:porta</code>) e mande no WhatsApp — funciona em qualquer internet, mesmo com CGNAT, Firewall Público ou Wi-Fi isolado!</p>
    <p><b>2. Como conectar no mesmo Wi-Fi sem digitar nada (Descoberta LAN UDP 7551):</b></p>
    <p>&bull; Na aba <b>Visão Geral</b>, clique 1 vez em <b>Liberar Portas no Firewall do Windows (1 Clique)</b> (aceite a janela do Windows).</p>
    <p>&bull; Com a hospedagem ligada, o servidor aparece automaticamente na aba <b>Mundos / Amigos (LAN)</b> do Minecraft do celular na mesma rede Wi-Fi, ou adicionando o IP LAN mostrado + porta <code>19132</code>.</p>
    <p><b>3. Como criar no PC e passar o mundo pronto para o celular (LG K40S):</b></p>
    <p>&bull; Crie ou importe o mundo na aba <b>Mundos (.mcworld)</b>, teste no PC e clique em <b>Baixar .mcworld</b>.</p>
    <p>&bull; Copie o arquivo <code>.mcworld</code> para o celular e importe dentro do app <b>MineHost Bedrock &rarr; Mundos &rarr; Importar</b>.</p>
  </section>
</div>

<script>
let lastState = null;
let curLogTab = 'main';
let formDirty = false;

function showTab(id, btn) {
  document.querySelectorAll('section').forEach(s => s.classList.add('hide'));
  document.getElementById('tab-' + id).classList.remove('hide');
  document.querySelectorAll('.tab').forEach(t => t.classList.remove('active'));
  if (btn) btn.classList.add('active');
}

function setSeed(v) { document.getElementById('wSeed').value = v; }
function setLogTab(t) { curLogTab = t; renderLogs(); }

async function post(url, body) {
  const res = await fetch(url, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: body ? JSON.stringify(body) : '{}'
  });
  const data = await res.json().catch(() => ({}));
  if (data.error) alert(data.error);
  refresh();
}

async function createWorld() {
  const name = document.getElementById('wName').value.trim();
  if (!name) return alert('Digite um nome para o mundo.');
  await post('/api/worlds/create', {
    name,
    seed: document.getElementById('wSeed').value,
    world_type: document.getElementById('wType').value,
    gamemode: document.getElementById('wGm').value,
    difficulty: document.getElementById('wDiff').value,
    generate_structures: document.getElementById('wStruct').checked
  });
  document.getElementById('wName').value = '';
  loadWorlds();
}

async function importWorld() {
  const inp = document.getElementById('wFile');
  if (!inp.files || !inp.files[0]) return alert('Selecione um arquivo .mcworld ou .zip.');
  const fd = new FormData();
  fd.append('file', inp.files[0]);
  const res = await fetch('/api/worlds/import', { method: 'POST', body: fd });
  if (!res.ok) return alert(await res.text());
  inp.value = '';
  loadWorlds();
  alert('Mundo importado com sucesso!');
}

async function loadWorlds() {
  const res = await fetch('/api/worlds');
  const data = await res.json();
  const list = data.worlds || [];
  document.getElementById('wCount').textContent = list.length;
  const el = document.getElementById('worldList');
  el.innerHTML = '';
  list.forEach(w => {
    const div = document.createElement('div');
    div.className = 'world-item';
    const kb = (w.size_bytes / 1024).toFixed(1);
    const badge = w.is_active ? '<span style="color:var(--emerald);font-weight:700">ATIVO</span>' : '';
    const lvl = w.has_level_dat ? 'level.dat OK' : 'será gerado ao ligar';
    div.innerHTML =
      '<div class="row" style="justify-content:space-between"><b>' + esc(w.display_name) + '</b>' + badge + '</div>' +
      '<div class="sub">Pasta: <code>' + esc(w.folder_name) + '</code> &bull; ' + kb + ' KB &bull; ' + lvl + '</div>' +
      '<div class="row">' +
        (!w.is_active ? '<button class="sec" onclick="activateWorld(\'' + escAttr(w.folder_name) + '\')">Usar</button>' : '') +
        '<a href="/api/worlds/export?folder=' + encodeURIComponent(w.folder_name) + '" style="text-decoration:none"><button type="button" class="sky">Baixar .mcworld</button></a>' +
        (!w.is_active && w.folder_name !== 'world' ? '<button class="red" onclick="deleteWorld(\'' + escAttr(w.folder_name) + '\')">Excluir</button>' : '') +
      '</div>';
    el.appendChild(div);
  });
}

async function activateWorld(folder) { await post('/api/worlds/activate', { folder }); loadWorlds(); }
async function deleteWorld(folder) { await post('/api/worlds/delete', { folder }); loadWorlds(); }

async function saveSettings() {
  const s = Object.assign({}, lastState.settings);
  s.minecraft_version = document.getElementById('sVer').value;
  s.imported_chunk_mode = document.getElementById('sImportedMode').value;
  s.external_port = parseInt(document.getElementById('sPort').value, 10) || 19132;
  s.server_name = document.getElementById('sName').value;
  s.motd = document.getElementById('sMotd').value;
  s.max_players = parseInt(document.getElementById('sMax').value, 10) || 8;
  s.chunk_radius = parseInt(document.getElementById('sChunks').value, 10) || 8;
  s.ram_limit_mb = parseInt(document.getElementById('sRam').value, 10) || 512;
  s.xbox_auth = document.getElementById('sXbox').checked;
  s.auto_wake = document.getElementById('sWake').checked;
  s.enable_tcp = document.getElementById('sTcp').checked;
  s.gamerules = Object.assign({}, s.gamerules, {
    pvp: document.getElementById('sPvp').checked,
    keep_inventory: document.getElementById('sKeepInv').checked,
    show_coordinates: document.getElementById('sCoords').checked
  });
  formDirty = false;
  await post('/api/settings', s);
  alert('Configurações salvas! Se o servidor estiver ligado, reinicie para aplicar.');
}

async function sendCmd() {
  const inp = document.getElementById('cmdIn');
  const cmd = inp.value.trim();
  if (!cmd) return;
  inp.value = '';
  await post('/api/console', { command: cmd });
}
function quickCmd(c) { post('/api/console', { command: c }); }

async function testPing() {
  const res = await fetch('/api/ping');
  const d = await res.json();
  const box = document.getElementById('pingBox');
  if (d.ok) {
    box.style.color = 'var(--emerald)';
    box.textContent = 'CONEXÃO OK! RakNet UDP (' + d.latency_ms + ' ms)' + (d.nethernet_needed ? ' + NetherNet 1.26 HTTP (' + d.nethernet_ms + ' ms)' : '') + ' respondendo na porta fixa.';
  } else {
    box.style.color = 'var(--red)';
    box.textContent = 'Falha parcial/offline: ' + (d.error || 'Ligue a hospedagem primeiro') + ' [RakNet=' + (d.raknet_ok ? 'OK' : 'FAIL') + ', NetherNet1.26=' + (d.nethernet_ok ? 'OK' : 'FAIL') + ']';
  }
}

async function fixFirewall() {
  const fw = document.getElementById('fwBox');
  fw.textContent = 'Configurando regras de firewall...';
  const res = await fetch('/api/system/fix-firewall', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
  const d = await res.json().catch(() => ({}));
  fw.style.color = d.ok ? 'var(--emerald)' : 'var(--red)';
  fw.textContent = d.ok ? d.message : (d.error || 'Falha ao configurar firewall');
}

async function testUpnp() {
  const box = document.getElementById('upnpBox');
  box.style.color = 'var(--muted)';
  box.textContent = 'Procurando roteador UPnP e testando CGNAT...';
  const res = await fetch('/api/network/upnp', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: '{}' });
  const d = await res.json().catch(() => ({}));
  box.style.color = (d.success && !d.is_cgnat) ? 'var(--emerald)' : 'var(--amber)';
  box.textContent = d.message || 'Falha ao testar UPnP.';
}

async function startTunnel() {
  await post('/api/tunnel/start', { secret_key: document.getElementById('tSecret').value.trim() });
}

function copyInvite(usePublic) {
  if (!lastState) return;
  const name = (lastState.settings && lastState.settings.server_name) || 'MineHost Bedrock';
  const port = (lastState.settings && lastState.settings.external_port) || 19132;
  let host = (lastState.lan_ips && lastState.lan_ips[0]) || '127.0.0.1';
  let p = port;
  if (usePublic && lastState.tunnel && lastState.tunnel.public_address) {
    const parts = lastState.tunnel.public_address.split(':');
    host = parts[0] || host;
    p = parts[1] || port;
  }
  const msg = 'Entre no meu servidor Minecraft Bedrock (' + name + ')!\nEndereço: ' + host + '\nPorta: ' + p;
  navigator.clipboard.writeText(msg);
  alert('Convite copiado!\n\n' + msg);
}

function copyText(id) { navigator.clipboard.writeText(document.getElementById(id).value); }
function copyLogs() { navigator.clipboard.writeText(document.getElementById('logBox').textContent); }

function renderLogs() {
  if (!lastState) return;
  const lines = (lastState.logs && lastState.logs[curLogTab]) || [];
  const box = document.getElementById('logBox');
  box.textContent = lines.join('\n');
  box.scrollTop = box.scrollHeight;

  const joined = lines.join('\n').toLowerCase();
  const diag = document.getElementById('diagBox');
  let tip = '';
  if (joined.includes('x509') || joined.includes('xbox live auth')) {
    tip = 'Diagnóstico: Falha ao validar Xbox Live Auth. Verifique a internet ou desmarque "Exigir Conta Xbox Live" na aba Versão & Opções.';
  } else if (joined.includes('address already in use') || joined.includes('only one usage')) {
    tip = 'Diagnóstico: A porta já está em uso por outro processo. Aguarde 2 segundos e clique novamente ou verifique se não há outro servidor aberto.';
  } else if (joined.includes('versão') || joined.includes('protocol')) {
    tip = 'Diagnóstico: Verifique na aba Versão & Opções se a versão do servidor bate com a versão do seu Minecraft.';
  }
  if (tip) { diag.textContent = tip; diag.classList.remove('hide'); } else { diag.classList.add('hide'); }
}

function esc(s) { return String(s||'').replace(/[&<>"']/g, m => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[m])); }
function escAttr(s) { return String(s||'').replace(/[^a-zA-Z0-9_-]/g, ''); }

async function refresh() {
  const res = await fetch('/api/status');
  const d = await res.json();
  lastState = d;

  const setPill = (id, label, st) => {
    const el = document.getElementById(id);
    el.className = 'pill ' + st;
    el.textContent = label + ': ' + st;
  };
  setPill('pMain', 'Principal', d.main_state);
  setPill('pLobby', 'Lobby', d.lobby_state);
  setPill('pProxy', 'Proxy', d.proxy_state);

  const errB = document.getElementById('errBanner');
  if (d.last_error) { errB.textContent = d.last_error; errB.classList.remove('hide'); } else { errB.classList.add('hide'); }

  const isLinux = d.os === 'linux';
  document.getElementById('appTitle').textContent = isLinux
    ? 'MineHost Bedrock — App Linux (Servidor Dedicado)'
    : 'MineHost Bedrock — Painel Local no PC (Windows)';
  document.getElementById('fwBtn').textContent = isLinux
    ? 'Liberar Portas no Firewall Linux (1 Clique)'
    : 'Liberar Portas no Firewall do Windows (1 Clique)';
  document.getElementById('uwpWrap').classList.toggle('hide', isLinux);

  const port = d.settings.external_port;
  const lan0 = (d.lan_ips && d.lan_ips[0]) || '127.0.0.1';
  const ips = (d.lan_ips && d.lan_ips.length) ? d.lan_ips.map(ip => '<code>' + esc(ip) + ':' + port + '</code>').join(' &bull; ') : '<code>127.0.0.1:' + port + '</code>';
  const vpnLine = (d.vpn_ips && d.vpn_ips.length)
    ? '<b>Rede VPN (Tailscale / ZeroTier / Radmin):</b> ' + d.vpn_ips.map(ip => '<code>' + esc(ip) + ':' + port + '</code>').join(' &bull; ') + '<br>'
    : '';
  document.getElementById('connInfo').innerHTML =
    '<b>Descoberta Automática (aba Amigos/LAN):</b> Ativa na porta <code>UDP 7551</code><br>' +
    '<b>Celular/Amigos no mesmo Wi-Fi:</b> ' + ips + '<br>' +
    vpnLine +
    '<b>Minecraft no mesmo PC:</b> <code>127.0.0.1:' + port + '</code><br>' +
    '<b>Versão ativa:</b> <code>' + esc(d.settings.minecraft_version) + '</code> &bull; <b>Porta Fixa:</b> ' + port + ' (Roteamento atual: <b>' + esc(d.proxy_target.toUpperCase()) + '</b>)';
  document.getElementById('mcDeepLan').href = 'minecraft://?addExternalServer=' + encodeURIComponent(d.settings.server_name || 'MineHost') + '|' + lan0 + ':' + port;

  const t = d.tunnel || { status: 'OFFLINE', detail: '' };
  document.getElementById('tunnelStatus').textContent = 'Estado: ' + t.status + (t.detail ? ' — ' + t.detail : '');
  const cw = document.getElementById('tunnelClaimWrap');
  if (t.claim_url) {
    document.getElementById('tunnelClaimLink').href = t.claim_url;
    cw.classList.remove('hide');
  } else {
    cw.classList.add('hide');
  }
  const aw = document.getElementById('tunnelAddrWrap');
  if (t.public_address) {
    document.getElementById('tunnelPubAddr').textContent = t.public_address;
    document.getElementById('mcDeepPublic').href = 'minecraft://?addExternalServer=' + encodeURIComponent(d.settings.server_name || 'MineHost') + '|' + t.public_address;
    aw.classList.remove('hide');
  } else {
    aw.classList.add('hide');
  }

  if (!formDirty) {
    const sel = document.getElementById('sVer');
    if (sel.options.length === 0 && d.versions) {
      d.versions.forEach(v => {
        const opt = document.createElement('option');
        opt.value = v.id; opt.textContent = v.label;
        sel.appendChild(opt);
      });
    }
    sel.value = d.settings.minecraft_version;
    document.getElementById('sImportedMode').value = d.settings.imported_chunk_mode || 'auto';
    document.getElementById('sPort').value = d.settings.external_port;
    document.getElementById('sName').value = d.settings.server_name;
    document.getElementById('sMotd').value = d.settings.motd;
    document.getElementById('sMax').value = d.settings.max_players;
    document.getElementById('sChunks').value = d.settings.chunk_radius;
    document.getElementById('sRam').value = d.settings.ram_limit_mb;
    document.getElementById('sXbox').checked = !!d.settings.xbox_auth;
    document.getElementById('sWake').checked = !!d.settings.auto_wake;
    document.getElementById('sTcp').checked = !!d.settings.enable_tcp;
    document.getElementById('sPvp').checked = !!(d.settings.gamerules && d.settings.gamerules.pvp);
    document.getElementById('sKeepInv').checked = !!(d.settings.gamerules && d.settings.gamerules.keep_inventory);
    document.getElementById('sCoords').checked = !!(d.settings.gamerules && d.settings.gamerules.show_coordinates);
  }
  renderLogs();
}

document.getElementById('tab-settings').addEventListener('input', () => { formDirty = true; });
refresh();
loadWorlds();
setInterval(refresh, 2500);
</script>
</body>
</html>`
