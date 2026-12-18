package com.savewave.app.remote

internal object LanWebRemoteHtml {
    val PAGE: String = """
<!doctype html>
<html lang="ru">
<head>
<meta charset="utf-8" />
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover" />
<title>TuneArk Web Remote</title>
<style>
  :root { color-scheme: dark; --bg:#080c18; --card:rgba(18,26,46,.78); --border:rgba(148,163,184,.22); --acc:#38bdf8; --txt:#f1f5f9; --mut:#94a3b8; }
  * { box-sizing:border-box; }
  body { margin:0; font-family:-apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif; color:var(--txt);
    background: radial-gradient(circle at 20% 15%, rgba(124,58,237,.30), transparent 50%),
                radial-gradient(circle at 80% 80%, rgba(6,182,212,.28), transparent 52%), var(--bg);
    min-height:100vh; padding:16px; }
  .wrap { max-width:680px; margin:0 auto; display:flex; flex-direction:column; gap:14px; }
  .card { background:var(--card); border:1px solid var(--border); border-radius:18px; padding:16px; backdrop-filter:blur(16px); }
  h1,h2,h3 { margin:0 0 8px; }
  .row { display:flex; gap:8px; align-items:center; flex-wrap:wrap; }
  input, button { font:inherit; border-radius:12px; border:1px solid var(--border); padding:10px 12px; }
  input { background:rgba(15,23,42,.8); color:var(--txt); flex:1; min-width:140px; }
  button { background:rgba(56,189,248,.18); color:var(--txt); cursor:pointer; font-weight:600; }
  button.primary { background:var(--acc); color:#041524; border-color:transparent; }
  .track { padding:10px; border-radius:12px; border:1px solid transparent; display:flex; justify-content:space-between; align-items:center; gap:8px; }
  .track:hover { background:rgba(255,255,255,.05); border-color:var(--border); }
  .mut { color:var(--mut); font-size:13px; }
  .hidden { display:none !important; }
  audio { width:100%; margin-top:8px; }
</style>
</head>
<body>
<div class="wrap">
  <div id="loginCard" class="card">
    <h2>TuneArk Web Remote</h2>
    <p class="mut">Введите 6-значный PIN с экрана телефона или ПК для управления и прослушивания по Wi-Fi.</p>
    <div class="row">
      <input id="pinInput" type="password" inputmode="numeric" maxlength="6" placeholder="6-значный PIN" />
      <button class="primary" onclick="doLogin()">Войти</button>
    </div>
    <p id="loginErr" class="mut" style="color:#fb7185;"></p>
  </div>

  <div id="appArea" class="hidden">
    <div class="card">
      <div class="row" style="justify-content:space-between;">
        <div>
          <h3 id="npTitle">Выберите трек</h3>
          <div id="npArtist" class="mut">—</div>
        </div>
        <select id="modeSel" style="background:rgba(15,23,42,.8);color:var(--txt);border-radius:10px;padding:6px 10px;border:1px solid var(--border);">
          <option value="host">Пульт устройства</option>
          <option value="browser">Слушать здесь (браузер)</option>
        </select>
      </div>
      <div class="row" style="margin-top:12px;">
        <button onclick="ctrl('prev')">⏮</button>
        <button class="primary" id="playBtn" onclick="ctrl('toggle')">⏯ Играть / Пауза</button>
        <button onclick="ctrl('next')">⏭</button>
      </div>
      <audio id="audioEl" controls class="hidden"></audio>
    </div>

    <div class="card">
      <div class="row" style="margin-bottom:10px;">
        <input id="searchBox" placeholder="Поиск трека или исполнителя…" oninput="renderTracks()" />
        <button onclick="loadAll()">↻</button>
      </div>
      <div id="trackList"></div>
    </div>
  </div>
</div>
<script>
let allTracks = [];
const loginCard = document.getElementById('loginCard');
const appArea = document.getElementById('appArea');
const audioEl = document.getElementById('audioEl');
const modeSel = document.getElementById('modeSel');
modeSel.onchange = () => {
  if (modeSel.value === 'browser') audioEl.classList.remove('hidden');
  else { audioEl.pause(); audioEl.classList.add('hidden'); }
};

async function api(path, opts) {
  const r = await fetch(path, opts);
  if (r.status === 401) {
    appArea.classList.add('hidden');
    loginCard.classList.remove('hidden');
    throw new Error('auth');
  }
  return r;
}

async function doLogin() {
  const pin = document.getElementById('pinInput').value.trim();
  const r = await fetch('/api/login', {
    method: 'POST',
    headers: {'Content-Type': 'application/json'},
    body: JSON.stringify({ pin })
  });
  if (!r.ok) {
    document.getElementById('loginErr').textContent = await r.text();
    return;
  }
  document.getElementById('loginErr').textContent = '';
  loginCard.classList.add('hidden');
  appArea.classList.remove('hidden');
  await loadAll();
}

async function refreshState() {
  const r = await api('/api/state');
  const st = await r.json();
  if (modeSel.value === 'host') {
    document.getElementById('npTitle').textContent = st.title || 'Не играет';
    document.getElementById('npArtist').textContent = st.artist || 'TuneArk';
    document.getElementById('playBtn').textContent = st.isPlaying ? '⏸ Пауза' : '▶ Играть';
  }
}

async function loadAll() {
  await refreshState();
  const r = await api('/api/tracks');
  allTracks = await r.json();
  renderTracks();
}

function renderTracks() {
  const q = document.getElementById('searchBox').value.trim().toLowerCase();
  const list = q ? allTracks.filter(t => (t.title+' '+t.artist).toLowerCase().includes(q)) : allTracks;
  const root = document.getElementById('trackList');
  root.innerHTML = '';
  for (const t of list.slice(0, 150)) {
    const row = document.createElement('div');
    row.className = 'track';
    const info = document.createElement('div');
    info.innerHTML = '<div><strong>' + esc(t.title) + '</strong></div><div class="mut">' + esc(t.artist) + '</div>';
    const btn = document.createElement('button');
    btn.textContent = '▶';
    btn.onclick = () => playTrack(t);
    row.append(info, btn);
    root.appendChild(row);
  }
}

function playTrack(t) {
  if (modeSel.value === 'browser') {
    document.getElementById('npTitle').textContent = t.title;
    document.getElementById('npArtist').textContent = t.artist;
    audioEl.src = '/api/stream/' + encodeURIComponent(t.id);
    audioEl.play().catch(() => {});
  } else {
    ctrl('playTrack', t.id);
  }
}

async function ctrl(action, trackId) {
  await api('/api/control', {
    method: 'POST',
    headers: {'Content-Type': 'application/json'},
    body: JSON.stringify({ action, trackId: trackId || null })
  });
  setTimeout(refreshState, 250);
}

function esc(s) {
  return String(s).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
}

loadAll().then(() => {
  loginCard.classList.add('hidden');
  appArea.classList.remove('hidden');
}).catch(() => {});
setInterval(() => { if (!appArea.classList.contains('hidden')) refreshState().catch(() => {}); }, 2500);
</script>
</body>
</html>
""".trimIndent()
}
