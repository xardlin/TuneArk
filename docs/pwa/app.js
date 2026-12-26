/* TuneArk iOS PWA Companion — zero-expiry iPhone offline & Subsonic player.
 * Security: plaintext Subsonic password is NEVER persisted; only {serverUrl, username, salt, token}.
 */
(function () {
  "use strict";
  const AUTH_KEY = "tuneark_pwa_subsonic_v1";
  const THEME_KEY = "tuneark_pwa_theme_v1";
  const LIKES_KEY = "tuneark_pwa_likes_v1";
  const DEFAULT_ART = "../assets/tuneark-avatar.png";

  const state = {
    tab: "home",
    tracks: [],
    playlists: [],
    likedIds: loadLikes(),
    selectedPlaylistId: null,
    queue: [],
    queueIdx: -1,
    shuffle: false,
    auth: loadAuth(),
    activeObjectUrl: null,
    nextObjectUrl: null,
    nextTrackId: null,
    nextQueueIdx: -1,
    queueGen: 0,
    preloadReqId: 0,
    seeking: false
  };

  const hasDom = typeof document !== "undefined" && typeof document.getElementById === "function";
  const $ = (id) => (hasDom ? document.getElementById(id) : null);
  const audio = $("ta-audio");

  function loadLikes() {
    try {
      const raw = JSON.parse(localStorage.getItem(LIKES_KEY) || "[]");
      if (Array.isArray(raw)) {
        return new Set(raw.filter((id) => typeof id === "string" && id.length > 0));
      }
    } catch {}
    return new Set();
  }

  function loadAuth() {
    try {
      const raw = JSON.parse(localStorage.getItem(AUTH_KEY) || "null");
      if (raw && raw.serverUrl && raw.username && raw.salt && raw.token) return raw;
    } catch {}
    return null;
  }

  function saveAuth(auth) {
    state.auth = auth;
    if (auth) localStorage.setItem(AUTH_KEY, JSON.stringify({
      serverUrl: auth.serverUrl,
      username: auth.username,
      salt: auth.salt,
      token: auth.token
    }));
    else localStorage.removeItem(AUTH_KEY);
  }

  function showToast(msg, ms = 2800) {
    const el = $("toast");
    el.textContent = msg;
    el.classList.remove("hidden");
    clearTimeout(showToast._t);
    showToast._t = setTimeout(() => el.classList.add("hidden"), ms);
  }

  function sanitizeBaseUrl(raw) {
    const cleaned = String(raw || "").trim().replace(/\/+$/, "");
    let u;
    try { u = new URL(cleaned); } catch { throw new Error("Некорректный URL сервера"); }
    if (u.username || u.password || u.hash) throw new Error("Логин/пароль в URL запрещены");
    if (u.protocol !== "https:" && u.protocol !== "http:") throw new Error("Требуется HTTPS (или LAN HTTP)");
    return u.origin + u.pathname.replace(/\/+$/, "");
  }

  function randomSaltHex() {
    const arr = new Uint8Array(6);
    if (crypto && crypto.getRandomValues) crypto.getRandomValues(arr);
    else for (let i = 0; i < arr.length; i++) arr[i] = Math.floor(Math.random() * 256);
    return Array.from(arr).map((b) => b.toString(16).padStart(2, "0")).join("");
  }

  function buildSubUrl(auth, endpoint, extra) {
    const u = new URL(`${auth.serverUrl}/rest/${endpoint}.view`);
    u.searchParams.set("u", auth.username);
    u.searchParams.set("t", auth.token);
    u.searchParams.set("s", auth.salt);
    u.searchParams.set("v", "1.16.1");
    u.searchParams.set("c", "TuneArkPWA");
    u.searchParams.set("f", "json");
    if (extra) Object.entries(extra).forEach(([k, v]) => u.searchParams.set(k, String(v)));
    return u.toString();
  }

  async function subCall(auth, endpoint, extra) {
    const resp = await fetch(buildSubUrl(auth, endpoint, extra), { method: "GET" });
    if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
    const json = await resp.json();
    const sub = json && json["subsonic-response"];
    if (!sub || String(sub.status).toLowerCase() !== "ok") {
      const msg = (sub && sub.error && sub.error.message) || "Ошибка OpenSubsonic";
      throw new Error(msg);
    }
    return sub;
  }

  function trackInPlaylist(tr, pid) {
    if (!pid) return true;
    if (Array.isArray(tr.playlistIds) && tr.playlistIds.includes(pid)) return true;
    return tr.playlistId === pid;
  }

  function mergeSubSongRecord(existing, s, playlistId, nowMs) {
    const prevIds = Array.isArray(existing && existing.playlistIds)
      ? existing.playlistIds.slice()
      : (existing && existing.playlistId ? [existing.playlistId] : []);
    if (!prevIds.includes(playlistId)) prevIds.push(playlistId);
    return {
      id: `sub_${s.id}`,
      subId: String(s.id),
      playlistId: existing && existing.playlistId ? existing.playlistId : playlistId,
      playlistIds: prevIds,
      title: (s.title || "Без названия").trim(),
      artist: (s.artist || "Неизвестный").trim(),
      album: (s.album || "").trim(),
      durationSec: Number(s.duration) || 0,
      coverArtId: s.coverArt ? String(s.coverArt) : "",
      source: "subsonic",
      offline: Boolean(existing && existing.offline),
      addedAt: (existing && existing.addedAt) || nowMs
    };
  }

  async function syncSubsonic(auth) {
    showToast("Синхронизация с сервером…", 4000);
    await subCall(auth, "ping");
    const existingTracks = await TuneArkDb.getAll("tracks");
    const existingById = new Map();
    for (const tr of existingTracks || []) existingById.set(tr.id, tr);

    const plResp = await subCall(auth, "getPlaylists");
    const allPls = (plResp.playlists && plResp.playlists.playlist) || [];
    const pls = allPls;
    const savedPlaylists = [];
    const mergedTracks = new Map();
    const nowMs = Date.now();
    let failedPlaylists = 0;
    let starredError = false;
    for (const p of pls) {
      const pid = `sub_pl_${p.id}`;
      savedPlaylists.push({ id: pid, name: p.name || "Плейлист", source: "subsonic" });
      try {
        const d = await subCall(auth, "getPlaylist", { id: p.id });
        const entries = (d.playlist && d.playlist.entry) || [];
        for (const s of entries) {
          const id = `sub_${s.id}`;
          const base = mergedTracks.get(id) || existingById.get(id) || null;
          const item = mergeSubSongRecord(base, s, pid, nowMs);
          mergedTracks.set(id, item);
        }
      } catch {
        failedPlaylists += 1;
      }
    }
    if (typeof TuneArkDb.putItemsBatch === "function") {
      await TuneArkDb.putItemsBatch("playlists", savedPlaylists);
      await TuneArkDb.putItemsBatch("tracks", Array.from(mergedTracks.values()));
    } else {
      for (const pl of savedPlaylists) await TuneArkDb.putItem("playlists", pl);
      for (const tr of mergedTracks.values()) await TuneArkDb.putItem("tracks", tr);
    }
    try {
      const starred = await subCall(auth, "getStarred2");
      const stSongs = (starred.starred2 && starred.starred2.song) || [];
      for (const s of stSongs) state.likedIds.add(`sub_${s.id}`);
      localStorage.setItem(LIKES_KEY, JSON.stringify(Array.from(state.likedIds)));
    } catch {
      starredError = true;
    }
    await reloadLibrary();
    const notes = [];
    if (failedPlaylists > 0) notes.push(`ошибок плейлистов: ${failedPlaylists}`);
    if (starredError) notes.push("избранное не обновлено");
    const suffix = notes.length > 0 ? ` (${notes.join(", ")})` : "";
    showToast(`Готово: ${savedPlaylists.length} плейлистов, ${mergedTracks.size} треков${suffix}`);
  }

  function resolveTrackCover(tr) {
    if (tr && tr.coverArtId && state.auth) {
      return buildSubUrl(state.auth, "getCoverArt", { id: tr.coverArtId, size: 300 });
    }
    return DEFAULT_ART;
  }

  async function resolveTrackSrc(tr) {
    if (!tr) return null;
    if (tr.offline || tr.source === "local") {
      const blob = await TuneArkDb.getBlob(tr.id);
      if (blob) return { url: URL.createObjectURL(blob), isBlob: true };
    }
    if (tr.source === "subsonic" && state.auth && tr.subId) {
      return { url: buildSubUrl(state.auth, "stream", { id: tr.subId }), isBlob: false };
    }
    return null;
  }

  function releaseUrl(url) {
    if (url && url.startsWith("blob:")) {
      try { URL.revokeObjectURL(url); } catch {}
    }
  }

  function clearPreload() {
    if (state.nextObjectUrl && state.nextObjectUrl !== state.activeObjectUrl) {
      releaseUrl(state.nextObjectUrl);
    }
    state.nextObjectUrl = null;
    state.nextTrackId = null;
    state.nextQueueIdx = -1;
  }

  async function preloadNextTrack() {
    const reqId = ++state.preloadReqId;
    const gen = state.queueGen;
    clearPreload();
    const nextIdx = pickNextIndex(false);
    const nextTr = nextIdx >= 0 ? state.queue[nextIdx] : null;
    if (!nextTr) return;
    const res = await resolveTrackSrc(nextTr);
    if (!res) return;
    if (reqId !== state.preloadReqId || gen !== state.queueGen || state.queue[nextIdx] !== nextTr) {
      if (res.isBlob && res.url !== state.activeObjectUrl) releaseUrl(res.url);
      return;
    }
    state.nextTrackId = nextTr.id;
    state.nextQueueIdx = nextIdx;
    state.nextObjectUrl = res.url;
  }

  function pickNextIndex(manual) {
    if (!state.queue.length) return -1;
    if (state.shuffle && state.queue.length > 1) {
      let n = state.queueIdx;
      for (let i = 0; i < 6 && n === state.queueIdx; i++) {
        n = Math.floor(Math.random() * state.queue.length);
      }
      return n;
    }
    const cand = state.queueIdx + 1;
    if (cand < state.queue.length) return cand;
    return manual || state.queue.length > 1 ? 0 : -1;
  }

  function updateMediaSession(tr) {
    if (!("mediaSession" in navigator) || !tr) return;
    try {
      navigator.mediaSession.metadata = new MediaMetadata({
        title: tr.title,
        artist: tr.artist,
        album: tr.album || "TuneArk",
        artwork: [{ src: resolveTrackCover(tr), sizes: "512x512", type: "image/png" }]
      });
    } catch {}
  }

  function safeSetPositionState() {
    if (!("mediaSession" in navigator) || !navigator.mediaSession.setPositionState) return;
    const dur = audio.duration;
    const pos = audio.currentTime;
    if (!Number.isFinite(dur) || dur <= 0 || !Number.isFinite(pos) || pos < 0 || pos > dur) return;
    try {
      navigator.mediaSession.setPositionState({ duration: dur, playbackRate: audio.playbackRate || 1, position: pos });
    } catch {}
  }

  async function playQueueAt(queue, idx) {
    const tr = queue[idx];
    if (!tr) return;
    const gen = ++state.queueGen;
    state.queue = queue.slice();
    state.queueIdx = idx;
    clearPreload();
    const srcInfo = await resolveTrackSrc(tr);
    if (gen !== state.queueGen) {
      if (srcInfo && srcInfo.isBlob && srcInfo.url !== state.activeObjectUrl) releaseUrl(srcInfo.url);
      return;
    }
    if (!srcInfo) {
      showToast("Нет локального файла или подключения к серверу");
      return;
    }
    const oldUrl = state.activeObjectUrl;
    state.activeObjectUrl = srcInfo.isBlob ? srcInfo.url : null;
    audio.src = srcInfo.url;
    audio.play().catch((err) => showToast(`Ошибка воспроизведения: ${err.message || err}`));
    if (oldUrl && oldUrl !== state.activeObjectUrl && oldUrl !== state.nextObjectUrl) releaseUrl(oldUrl);
    renderPlayer(tr);
    updateMediaSession(tr);
    preloadNextTrack().catch(() => {});
  }

  function advanceFromEndedSync() {
    /* CRITICAL iOS Safari rule: NO await inside `ended` handler before audio.play()! */
    const hasValidPreload = state.nextQueueIdx >= 0 &&
      state.nextQueueIdx < state.queue.length &&
      state.nextObjectUrl &&
      state.queue[state.nextQueueIdx] &&
      state.queue[state.nextQueueIdx].id === state.nextTrackId;
    const nextIdx = hasValidPreload ? state.nextQueueIdx : pickNextIndex(false);
    if (nextIdx < 0) return;
    const nextTr = state.queue[nextIdx];
    const readyUrl = hasValidPreload ? state.nextObjectUrl : null;
    const fallbackUrl = !readyUrl && nextTr.source === "subsonic" && state.auth && nextTr.subId
      ? buildSubUrl(state.auth, "stream", { id: nextTr.subId })
      : null;
    const url = readyUrl || fallbackUrl;
    if (!url) {
      playQueueAt(state.queue, nextIdx).catch(() => {});
      return;
    }
    const oldUrl = state.activeObjectUrl;
    state.queueIdx = nextIdx;
    state.activeObjectUrl = url.startsWith("blob:") ? url : null;
    state.nextObjectUrl = null;
    state.nextTrackId = null;
    state.nextQueueIdx = -1;
    state.preloadReqId++;
    audio.src = url;
    audio.play().catch(() => {});
    if (oldUrl && oldUrl !== state.activeObjectUrl) releaseUrl(oldUrl);
    renderPlayer(nextTr);
    updateMediaSession(nextTr);
    preloadNextTrack().catch(() => {});
  }

  async function importFiles(fileList) {
    const files = Array.from(fileList || []);
    if (!files.length) return;
    let added = 0, skippedOgg = 0;
    for (const f of files) {
      const ext = (f.name.split(".").pop() || "").toLowerCase();
      if (ext === "ogg" || ext === "opus") { skippedOgg++; continue; }
      const rawName = f.name.replace(/\.[^.]+$/, "").trim();
      const parts = rawName.split(/\s+[—–-]\s+/);
      const artist = parts.length > 1 ? parts[0].trim() : "С iPhone";
      const title = parts.length > 1 ? parts.slice(1).join(" - ").trim() : rawName;
      const id = `loc_${TuneArkMD5(`${f.name}|${f.size}|${f.lastModified}`).slice(0, 14)}`;
      try {
        await TuneArkDb.putBlob(id, f);
        await TuneArkDb.putItem("tracks", {
          id, playlistId: "local_iphone", title: title || rawName, artist, album: "",
          durationSec: 0, coverArtId: "", source: "local", offline: true, addedAt: Date.now()
        });
        added++;
      } catch (e) {
        if (e && e.name === "QuotaExceededError") {
          showToast("Недостаточно места в хранилище браузера iPhone", 4500);
          break;
        }
      }
    }
    await reloadLibrary();
    const oggMsg = skippedOgg ? ` (.ogg пропущено: ${skippedOgg})` : "";
    showToast(`Добавлено треков: ${added}${oggMsg}`);
  }

  async function saveTrackOffline(tr) {
    if (!tr || !state.auth || !tr.subId) return;
    showToast(`Сохраняем «${tr.title}»…`, 4000);
    try {
      const resp = await fetch(buildSubUrl(state.auth, "stream", { id: tr.subId }));
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const blob = await resp.blob();
      await TuneArkDb.putBlob(tr.id, blob);
      const updated = Object.assign({}, tr, { offline: true });
      await TuneArkDb.putItem("tracks", updated);
      await reloadLibrary();
      showToast(`Сохранено офлайн: ${tr.title}`);
    } catch (e) {
      showToast(e && e.name === "QuotaExceededError"
        ? "Недостаточно памяти в браузере iPhone"
        : `Не удалось сохранить: ${(e && e.message) || e}`);
    }
  }

  function fmtTime(sec) {
    if (!Number.isFinite(sec) || sec < 0) return "0:00";
    const s = Math.floor(sec);
    return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, "0")}`;
  }

  function switchTab(tab) {
    state.tab = tab;
    document.querySelectorAll(".tab-panel").forEach((el) => el.classList.toggle("active", el.id === `tab-${tab}`));
    document.querySelectorAll(".nav-btn").forEach((btn) => btn.classList.toggle("active", btn.dataset.tab === tab));
  }

  function renderPlayer(tr) {
    if (!tr) return;
    const art = resolveTrackCover(tr);
    $("mp-cover").src = art;
    $("fp-cover").src = art;
    $("mp-title").textContent = tr.title;
    $("fp-title").textContent = tr.title;
    $("mp-artist").textContent = tr.artist;
    $("fp-artist").textContent = tr.artist;
    $("fp-like").textContent = state.likedIds.has(tr.id) ? "♥" : "♡";
    $("fp-save-offline").classList.toggle("hidden", !(tr.source === "subsonic" && !tr.offline));
    $("mini-player").classList.remove("hidden");
  }

  function renderTrackRows(container, list) {
    container.innerHTML = "";
    const curId = state.queue[state.queueIdx] && state.queue[state.queueIdx].id;
    list.forEach((tr, idx) => {
      const row = document.createElement("div");
      row.className = "track-row" + (tr.id === curId ? " playing" : "");
      const img = document.createElement("img");
      img.className = "track-art";
      img.src = resolveTrackCover(tr);
      img.loading = "lazy";
      const meta = document.createElement("div");
      meta.className = "track-meta";
      const t = document.createElement("div");
      t.className = "track-title";
      t.textContent = tr.title;
      if (tr.offline) {
        const b = document.createElement("span");
        b.className = "badge-off";
        b.textContent = "●";
        t.appendChild(b);
      }
      const a = document.createElement("div");
      a.className = "track-artist";
      a.textContent = tr.artist;
      meta.append(t, a);
      meta.onclick = () => playQueueAt(list, idx);
      row.append(img, meta);
      if (tr.source === "subsonic" && !tr.offline) {
        const dl = document.createElement("button");
        dl.className = "icon-btn";
        dl.type = "button";
        dl.textContent = "↓";
        dl.onclick = () => saveTrackOffline(tr);
        row.appendChild(dl);
      }
      container.appendChild(row);
    });
  }

  async function reloadLibrary() {
    state.tracks = await TuneArkDb.getAll("tracks");
    state.playlists = await TuneArkDb.getAll("playlists");
    const offCount = state.tracks.filter((t) => t.offline).length;
    $("offline-meter").textContent = `${state.tracks.length} тр. · ${offCount} офлайн`;
    $("home-stats").textContent = state.tracks.length
      ? `${state.tracks.length} треков (${offCount} сохранено офлайн на iPhone).`
      : "Добавьте аудиофайлы с iPhone или подключите свой сервер Navidrome / OpenSubsonic.";
    const qg = $("home-quick");
    qg.innerHTML = "";
    const tiles = [{ id: null, name: "Все треки", sub: `${state.tracks.length} тр.` }]
      .concat(state.playlists.map((p) => ({
        id: p.id,
        name: p.name,
        sub: `${state.tracks.filter((t) => trackInPlaylist(t, p.id)).length} тр.`
      })));
    tiles.slice(0, 6).forEach((pl) => {
      const btn = document.createElement("button");
      btn.className = "quick-tile";
      btn.type = "button";
      const d = document.createElement("div");
      d.innerHTML = `<div class="qt-title"></div><div class="qt-sub"></div>`;
      d.querySelector(".qt-title").textContent = pl.name;
      d.querySelector(".qt-sub").textContent = pl.sub;
      btn.appendChild(d);
      btn.onclick = () => { state.selectedPlaylistId = pl.id; renderLibrary(); switchTab("library"); };
      qg.appendChild(btn);
    });
    renderTrackRows($("home-recent"), state.tracks.slice().sort((a, b) => (b.addedAt || 0) - (a.addedAt || 0)).slice(0, 8));
    renderLibrary();
    const est = await TuneArkDb.estimateUsage();
    const usedMb = ((est.usage || 0) / (1024 * 1024)).toFixed(1);
    $("storage-info").textContent = `Занято в кэше браузера: ~${usedMb} МБ (iOS может очищать кэш при нехватке места).`;
  }

  function renderLibrary() {
    const chips = $("lib-playlists");
    chips.innerHTML = "";
    [{ id: null, name: "Все" }, { id: "local_iphone", name: "С iPhone" }].concat(state.playlists).forEach((p) => {
      const c = document.createElement("button");
      c.type = "button";
      c.className = "chip" + (state.selectedPlaylistId === p.id ? " active" : "");
      c.textContent = p.name;
      c.onclick = () => { state.selectedPlaylistId = p.id; renderLibrary(); };
      chips.appendChild(c);
    });
    const q = ($("lib-search").value || "").trim().toLowerCase();
    const list = state.tracks.filter((t) =>
      trackInPlaylist(t, state.selectedPlaylistId) &&
      (!q || t.title.toLowerCase().includes(q) || t.artist.toLowerCase().includes(q))
    );
    $("lib-title").textContent = state.selectedPlaylistId
      ? ((state.playlists.find((p) => p.id === state.selectedPlaylistId) || {}).name || "С iPhone")
      : "Медиатека";
    renderTrackRows($("lib-tracks"), list);
  }

  function bindEvents() {
    document.querySelectorAll(".nav-btn").forEach((b) => { b.onclick = () => switchTab(b.dataset.tab); });
    $("btn-go-server").onclick = () => switchTab("server");
    $("btn-shuffle-all").onclick = () => {
      if (!state.tracks.length) return showToast("Сначала добавьте треки");
      state.shuffle = true;
      $("fp-shuffle").classList.add("active-toggle");
      playQueueAt(state.tracks, Math.floor(Math.random() * state.tracks.length));
    };
    $("btn-theme").onclick = () => {
      const on = document.body.classList.toggle("nothing-os");
      localStorage.setItem(THEME_KEY, on ? "nothing" : "aurora");
    };
    $("file-import").onchange = (e) => importFiles(e.target.files);
    $("file-import-hero").onchange = (e) => importFiles(e.target.files);
    $("lib-search").oninput = renderLibrary;
    $("btn-lib-play").onclick = () => {
      const list = state.tracks.filter((t) => trackInPlaylist(t, state.selectedPlaylistId));
      if (list.length) playQueueAt(list, 0);
    };
    const togglePlay = () => {
      if (!audio.src && state.tracks.length) return playQueueAt(state.tracks, 0);
      if (audio.paused) audio.play().catch(() => {}); else audio.pause();
    };
    $("mp-play").onclick = togglePlay;
    $("fp-play").onclick = togglePlay;
    $("mp-cover").onclick = () => switchTab("player");
    document.querySelector(".mp-meta").onclick = () => switchTab("player");
    $("fp-prev").onclick = () => {
      if (audio.currentTime > 3 || state.queueIdx <= 0) { audio.currentTime = 0; return; }
      playQueueAt(state.queue, state.queueIdx - 1);
    };
    $("fp-next").onclick = () => { const n = pickNextIndex(true); if (n >= 0) playQueueAt(state.queue, n); };
    $("mp-next").onclick = () => { const n = pickNextIndex(true); if (n >= 0) playQueueAt(state.queue, n); };
    $("fp-shuffle").onclick = () => {
      state.shuffle = !state.shuffle;
      state.queueGen++;
      $("fp-shuffle").classList.toggle("active-toggle", state.shuffle);
      preloadNextTrack().catch(() => {});
    };
    $("fp-like").onclick = async () => {
      const tr = state.queue[state.queueIdx];
      if (!tr) return;
      const wasLiked = state.likedIds.has(tr.id);
      if (wasLiked) state.likedIds.delete(tr.id); else state.likedIds.add(tr.id);
      localStorage.setItem(LIKES_KEY, JSON.stringify(Array.from(state.likedIds)));
      $("fp-like").textContent = wasLiked ? "♡" : "♥";
      if (tr.subId && state.auth) {
        subCall(state.auth, wasLiked ? "unstar" : "star", { id: tr.subId }).catch(() => {});
      }
    };
    $("fp-save-offline").onclick = () => saveTrackOffline(state.queue[state.queueIdx]);
    $("fp-seek").oninput = () => { state.seeking = true; };
    $("fp-seek").onchange = (e) => {
      if (Number.isFinite(audio.duration) && audio.duration > 0) {
        audio.currentTime = (Number(e.target.value) / 1000) * audio.duration;
      }
      state.seeking = false;
    };
    $("btn-sub-connect").onclick = async () => {
      try {
        const serverUrl = sanitizeBaseUrl($("sub-url").value);
        const username = $("sub-user").value.trim();
        const password = $("sub-pass").value;
        if (!username || !password) throw new Error("Укажите логин и пароль");
        const salt = randomSaltHex();
        const token = TuneArkMD5(password + salt);
        const auth = { serverUrl, username, salt, token };
        $("sub-pass").value = "";
        await subCall(auth, "ping");
        saveAuth(auth);
        await syncSubsonic(auth);
      } catch (e) { showToast(e.message || "Ошибка подключения"); }
    };
    $("btn-sub-sync").onclick = () => {
      if (!state.auth) return showToast("Сначала подключите сервер");
      syncSubsonic(state.auth).catch((e) => showToast(e.message || "Ошибка синхронизации"));
    };
    $("btn-sub-logout").onclick = () => { saveAuth(null); showToast("Подключение сброшено"); };

    audio.addEventListener("play", () => { $("mp-play").textContent = "❚❚"; $("fp-play").textContent = "❚❚"; safeSetPositionState(); });
    audio.addEventListener("pause", () => { $("mp-play").textContent = "▶"; $("fp-play").textContent = "▶"; safeSetPositionState(); });
    audio.addEventListener("ended", advanceFromEndedSync);
    audio.addEventListener("timeupdate", () => {
      $("fp-pos").textContent = fmtTime(audio.currentTime);
      $("fp-dur").textContent = fmtTime(audio.duration);
      if (!state.seeking && Number.isFinite(audio.duration) && audio.duration > 0) {
        $("fp-seek").value = String(Math.round((audio.currentTime / audio.duration) * 1000));
      }
      safeSetPositionState();
    });

    if ("mediaSession" in navigator) {
      const safe = (name, fn) => { try { navigator.mediaSession.setActionHandler(name, fn); } catch {} };
      safe("play", () => audio.play().catch(() => {}));
      safe("pause", () => audio.pause());
      safe("previoustrack", () => $("fp-prev").onclick());
      safe("nexttrack", () => $("fp-next").onclick());
      safe("seekbackward", (d) => { audio.currentTime = Math.max(0, audio.currentTime - (d.seekOffset || 15)); });
      safe("seekforward", (d) => { if (Number.isFinite(audio.duration)) audio.currentTime = Math.min(audio.duration, audio.currentTime + (d.seekOffset || 15)); });
      safe("seekto", (d) => { if (typeof d.seekTime === "number" && Number.isFinite(audio.duration)) { audio.currentTime = Math.min(audio.duration, Math.max(0, d.seekTime)); safeSetPositionState(); } });
    }
  }

  async function init() {
    if (localStorage.getItem(THEME_KEY) === "nothing") document.body.classList.add("nothing-os");
    const h = new Date().getHours();
    $("home-greeting").textContent = h < 5 ? "Доброй ночи" : h < 12 ? "Доброе утро" : h < 18 ? "Добрый день" : "Добрый вечер";
    const isIos = /iPad|iPhone|iPod/.test(navigator.userAgent);
    const isStandalone = window.navigator.standalone === true || window.matchMedia("(display-mode: standalone)").matches;
    if (isIos && !isStandalone) $("install-hint").classList.remove("hidden");
    if (state.auth) {
      $("sub-url").value = state.auth.serverUrl;
      $("sub-user").value = state.auth.username;
    }
    bindEvents();
    await reloadLibrary();
    if (navigator.storage && navigator.storage.persist) navigator.storage.persist().catch(() => {});
    if ("serviceWorker" in navigator) navigator.serviceWorker.register("./sw.js").catch(() => {});
  }

  if (typeof globalThis !== "undefined") {
    globalThis.TuneArkPwa = {
      state,
      mergeSubSongRecord,
      trackInPlaylist,
      syncSubsonic,
      preloadNextTrack,
      advanceFromEndedSync,
      clearPreload
    };
  }

  if (hasDom && audio) {
    init();
  }
})();
