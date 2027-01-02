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
    seeking: false,
    detachingAudio: false
  };

  const hasDom = typeof document !== "undefined" && typeof document.getElementById === "function";
  const $ = (id) => (hasDom ? document.getElementById(id) : null);
  const audio = $("ta-audio");

  function storageGet(key) {
    try {
      return typeof localStorage !== "undefined" ? localStorage.getItem(key) : null;
    } catch {
      return null;
    }
  }

  function storageSet(key, value) {
    try {
      if (typeof localStorage !== "undefined") localStorage.setItem(key, value);
      return true;
    } catch {
      return false;
    }
  }

  function storageRemove(key) {
    try {
      if (typeof localStorage !== "undefined") localStorage.removeItem(key);
      return true;
    } catch {
      return false;
    }
  }

  function loadLikes() {
    try {
      const raw = JSON.parse(storageGet(LIKES_KEY) || "[]");
      if (Array.isArray(raw)) {
        return new Set(raw.filter((id) => typeof id === "string" && id.length > 0));
      }
    } catch {}
    return new Set();
  }

  function loadAuth() {
    try {
      const raw = JSON.parse(storageGet(AUTH_KEY) || "null");
      if (raw && raw.serverUrl && raw.username && raw.salt && raw.token) return raw;
    } catch {}
    return null;
  }

  function saveAuth(auth) {
    state.auth = auth;
    if (auth) storageSet(AUTH_KEY, JSON.stringify({
      serverUrl: auth.serverUrl,
      username: auth.username,
      salt: auth.salt,
      token: auth.token
    }));
    else storageRemove(AUTH_KEY);
  }

  function showToast(msg, ms = 2800) {
    const el = $("toast");
    if (!el) return;
    el.textContent = msg;
    el.classList.remove("hidden");
    clearTimeout(showToast._t);
    showToast._t = setTimeout(() => el.classList.add("hidden"), ms);
  }

  function isAllowedLanHttpHost(hostname) {
    const h = String(hostname || "").toLowerCase().replace(/^\[|\]$/g, "");
    if (!h) return false;
    if (h === "localhost" || h === "127.0.0.1" || h === "::1" || h.endsWith(".local")) return true;
    if (h.startsWith("fc") || h.startsWith("fd") || /^fe[89ab]/.test(h)) return true;
    const m = h.match(/^(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})$/);
    if (!m) return false;
    const [a, b] = [Number(m[1]), Number(m[2])];
    return a === 10 || a === 127 || (a === 192 && b === 168) ||
      (a === 172 && b >= 16 && b <= 31) || (a === 169 && b === 254) ||
      (a === 100 && b >= 64 && b <= 127); // Tailscale / CGNAT
  }

  function sanitizeBaseUrl(raw) {
    const cleaned = String(raw || "").trim().replace(/\/+$/, "");
    let u;
    try { u = new URL(cleaned); } catch { throw new Error("Некорректный URL сервера"); }
    if (u.username || u.password || u.hash) throw new Error("Логин/пароль в URL запрещены");
    if (u.protocol === "http:" && !isAllowedLanHttpHost(u.hostname)) {
      throw new Error("Требуется HTTPS (или LAN HTTP)");
    }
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
    const ac = typeof AbortController === "function" ? new AbortController() : null;
    const timer = ac ? setTimeout(() => ac.abort(), 15000) : null;
    try {
      const resp = await fetch(buildSubUrl(auth, endpoint, extra), {
        method: "GET",
        ...(ac ? { signal: ac.signal } : {})
      });
      if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
      const json = await resp.json();
      const sub = json && json["subsonic-response"];
      if (!sub || String(sub.status).toLowerCase() !== "ok") {
        const msg = (sub && sub.error && sub.error.message) || "Ошибка OpenSubsonic";
        throw new Error(msg);
      }
      return sub;
    } finally {
      if (timer) clearTimeout(timer);
    }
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
    if (state.syncing) return showToast("Синхронизация уже выполняется…");
    state.syncing = true;
    try {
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
            const curMerged = mergedTracks.get(id);
            const prev = curMerged || existingById.get(id) || null;
            const item = mergeSubSongRecord(curMerged ? curMerged : (prev ? { ...prev, playlistIds: [] } : null), s, pid, nowMs);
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
      if (failedPlaylists === 0 && (typeof TuneArkDb.deleteItemsBatch === "function" || typeof TuneArkDb.deleteItem === "function")) {
        const validPlIds = new Set(savedPlaylists.map((p) => p.id));
        const existingPls = await TuneArkDb.getAll("playlists");
        const stalePlIds = (existingPls || [])
          .filter((oldPl) => oldPl.source === "subsonic" && !validPlIds.has(oldPl.id))
          .map((oldPl) => oldPl.id);
        const staleTrIds = (existingTracks || [])
          .filter((oldTr) => oldTr.source === "subsonic" && !oldTr.offline && !mergedTracks.has(oldTr.id))
          .map((oldTr) => oldTr.id);
        if (typeof TuneArkDb.deleteItemsBatch === "function") {
          await TuneArkDb.deleteItemsBatch("playlists", stalePlIds);
          await TuneArkDb.deleteItemsBatch("tracks", staleTrIds);
        } else {
          for (const id of stalePlIds) await TuneArkDb.deleteItem("playlists", id);
          for (const id of staleTrIds) await TuneArkDb.deleteItem("tracks", id);
        }
      }
      try {
        const starred = await subCall(auth, "getStarred2");
        const stSongs = (starred.starred2 && starred.starred2.song) || [];
        const nextSubLikes = new Set(stSongs.map((s) => `sub_${s.id}`));
        for (const lid of Array.from(state.likedIds)) {
          if (lid.startsWith("sub_") && !nextSubLikes.has(lid)) state.likedIds.delete(lid);
        }
        for (const lid of nextSubLikes) state.likedIds.add(lid);
        storageSet(LIKES_KEY, JSON.stringify(Array.from(state.likedIds)));
      } catch {
        starredError = true;
      }
      await reloadLibrary();
      const notes = [];
      if (failedPlaylists > 0) notes.push(`ошибок плейлистов: ${failedPlaylists}`);
      if (starredError) notes.push("избранное не обновлено");
      const suffix = notes.length > 0 ? ` (${notes.join(", ")})` : "";
      showToast(`Готово: ${savedPlaylists.length} плейлистов, ${mergedTracks.size} треков${suffix}`);
    } finally {
      state.syncing = false;
    }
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
    if (typeof navigator === "undefined" || !("mediaSession" in navigator) || !tr) return;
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
    if (typeof navigator === "undefined" || !("mediaSession" in navigator) || !navigator.mediaSession.setPositionState) return;
    const dur = audio.duration;
    const pos = audio.currentTime;
    if (!Number.isFinite(dur) || dur <= 0 || !Number.isFinite(pos) || pos < 0 || pos > dur) return;
    try {
      navigator.mediaSession.setPositionState({ duration: dur, playbackRate: audio.playbackRate || 1, position: pos });
    } catch {}
  }

  function setPlayButtonsPaused() {
    const mp = $("mp-play");
    const fp = $("fp-play");
    if (mp) mp.textContent = "▶";
    if (fp) fp.textContent = "▶";
  }

  function handlePlaybackFailure(err) {
    if (err && err.name === "AbortError") return;
    state.seeking = false;
    setPlayButtonsPaused();
    showToast(`Ошибка воспроизведения: ${(err && err.message) || err || "сбой аудио"}`);
  }

  async function playQueueAt(queue, idx) {
    const tr = queue[idx];
    if (!tr) return;
    const gen = ++state.queueGen;
    state.queue = queue.slice();
    state.queueIdx = idx;
    state.seeking = false;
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
    if (audio) {
      audio.src = srcInfo.url;
      audio.play().catch(handlePlaybackFailure);
    }
    if (oldUrl && oldUrl !== state.activeObjectUrl && oldUrl !== state.nextObjectUrl) releaseUrl(oldUrl);
    renderPlayer(tr);
    updateMediaSession(tr);
    preloadNextTrack().catch(() => {});
  }

  function advanceFromEndedSync() {
    /* CRITICAL iOS Safari rule: NO await inside `ended` handler before audio.play()! */
    state.seeking = false;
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
    state.queueGen++;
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
    if (audio) {
      audio.src = url;
      audio.play().catch(handlePlaybackFailure);
    }
    if (oldUrl && oldUrl !== state.activeObjectUrl) releaseUrl(oldUrl);
    renderPlayer(nextTr);
    updateMediaSession(nextTr);
    preloadNextTrack().catch(() => {});
  }

  async function putBlobAndTrackAtomically(id, blob, trackRecord) {
    if (typeof TuneArkDb.txRunMulti === "function") {
      return TuneArkDb.txRunMulti(["blobs", "tracks"], "readwrite", (stores) => {
        stores.blobs.put(blob, id);
        stores.tracks.put(trackRecord);
      });
    }
    await TuneArkDb.putBlob(id, blob);
    await TuneArkDb.putItem("tracks", trackRecord);
  }

  async function importFiles(fileList) {
    const files = Array.from(fileList || []);
    if (!files.length) return;
    let added = 0, skippedOgg = 0, failed = 0, quotaHit = false, lastErrMsg = "";
    for (const f of files) {
      const ext = (f.name.split(".").pop() || "").toLowerCase();
      if (ext === "ogg" || ext === "opus") { skippedOgg++; continue; }
      const rawName = f.name.replace(/\.[^.]+$/, "").trim();
      const parts = rawName.split(/\s+[—–-]\s+/);
      const artist = parts.length > 1 ? parts[0].trim() : "С iPhone";
      const title = parts.length > 1 ? parts.slice(1).join(" - ").trim() : rawName;
      const id = `loc_${TuneArkMD5(`${f.name}|${f.size}|${f.lastModified}`).slice(0, 14)}`;
      const trackRecord = {
        id,
        playlistId: "local_iphone",
        title: title || rawName,
        artist,
        album: "",
        durationSec: 0,
        coverArtId: "",
        source: "local",
        offline: true,
        addedAt: Date.now()
      };
      try {
        await putBlobAndTrackAtomically(id, f, trackRecord);
        added++;
      } catch (e) {
        if (e && e.name === "QuotaExceededError") {
          quotaHit = true;
          showToast("Недостаточно места в хранилище браузера iPhone", 4500);
          break;
        }
        failed++;
        lastErrMsg = (e && e.message) || String(e || "ошибка записи");
      }
    }
    if (hasDom && $("offline-meter")) await reloadLibrary();
    if (quotaHit) return;
    if (failed > 0 && added === 0) {
      showToast(`Ошибка импорта: ${lastErrMsg}`, 4000);
      return;
    }
    const oggMsg = skippedOgg ? ` (.ogg пропущено: ${skippedOgg})` : "";
    const errMsg = failed ? ` (ошибок: ${failed})` : "";
    showToast(`Добавлено треков: ${added}${oggMsg}${errMsg}`);
  }

  async function saveTrackOffline(tr) {
    if (!tr || !state.auth || !tr.subId) return;
    showToast(`Сохраняем «${tr.title}»…`, 4000);
    try {
      const ac = typeof AbortController === "function" ? new AbortController() : null;
      const timer = ac ? setTimeout(() => ac.abort(), 60000) : null;
      let blob;
      try {
        const resp = await fetch(
          buildSubUrl(state.auth, "stream", { id: tr.subId }),
          ac ? { signal: ac.signal } : undefined
        );
        if (!resp.ok) throw new Error(`HTTP ${resp.status}`);
        blob = await resp.blob();
      } finally {
        if (timer) clearTimeout(timer);
      }
      const updated = Object.assign({}, tr, { offline: true });
      await putBlobAndTrackAtomically(tr.id, blob, updated);
      for (let i = 0; i < state.queue.length; i++) {
        if (state.queue[i] && state.queue[i].id === tr.id) {
          state.queue[i] = Object.assign({}, state.queue[i], { offline: true });
        }
      }
      const curTr = state.queue[state.queueIdx];
      if (curTr) renderPlayer(curTr);
      if (state.nextTrackId === tr.id && state.nextObjectUrl && !state.nextObjectUrl.startsWith("blob:")) {
        preloadNextTrack().catch(() => {});
      }
      if (hasDom && $("offline-meter")) await reloadLibrary();
      showToast(`Сохранено офлайн: ${tr.title}`);
    } catch (e) {
      if (e && e.name === "QuotaExceededError") {
        showToast("Недостаточно памяти в браузере iPhone");
      } else if (e && e.name === "AbortError") {
        showToast("Превышено время ожидания загрузки");
      } else {
        showToast(`Не удалось сохранить: ${(e && e.message) || e}`);
      }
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
    if (!tr || !hasDom) return;
    const art = resolveTrackCover(tr);
    if ($("mp-cover")) $("mp-cover").src = art;
    if ($("fp-cover")) $("fp-cover").src = art;
    if ($("mp-title")) $("mp-title").textContent = tr.title;
    if ($("fp-title")) $("fp-title").textContent = tr.title;
    if ($("mp-artist")) $("mp-artist").textContent = tr.artist;
    if ($("fp-artist")) $("fp-artist").textContent = tr.artist;
    if ($("fp-like")) $("fp-like").textContent = state.likedIds.has(tr.id) ? "♥" : "♡";
    if ($("fp-save-offline")) {
      $("fp-save-offline").classList.toggle("hidden", !(tr.source === "subsonic" && !tr.offline && state.auth));
    }
    if ($("mini-player")) $("mini-player").classList.remove("hidden");
  }

  function countTracksByPlaylist(tracks) {
    const counts = new Map();
    for (const tr of tracks || []) {
      const seen = new Set();
      if (Array.isArray(tr.playlistIds)) {
        for (const pid of tr.playlistIds) {
          if (pid && !seen.has(pid)) {
            seen.add(pid);
            counts.set(pid, (counts.get(pid) || 0) + 1);
          }
        }
      }
      if (tr.playlistId && !seen.has(tr.playlistId)) {
        counts.set(tr.playlistId, (counts.get(tr.playlistId) || 0) + 1);
      }
    }
    return counts;
  }

  function renderTrackRows(container, list) {
    container.innerHTML = "";
    const curId = state.queue[state.queueIdx] && state.queue[state.queueIdx].id;
    const target = hasDom && typeof document.createDocumentFragment === "function"
      ? document.createDocumentFragment()
      : container;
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
      target.appendChild(row);
    });
    if (target !== container) container.appendChild(target);
  }

  async function reloadLibrary() {
    state.tracks = await TuneArkDb.getAll("tracks");
    state.playlists = await TuneArkDb.getAll("playlists");
    const offCount = state.tracks.filter((t) => t.offline).length;
    const plCounts = countTracksByPlaylist(state.tracks);
    $("offline-meter").textContent = `${state.tracks.length} тр. · ${offCount} офлайн`;
    $("home-stats").textContent = state.tracks.length
      ? `${state.tracks.length} треков (${offCount} сохранено офлайн на iPhone).`
      : "Добавьте аудиофайлы с iPhone или подключите свой сервер Navidrome / OpenSubsonic.";
    const qg = $("home-quick");
    qg.innerHTML = "";
    const tiles = [{ id: null, name: "Все треки", sub: `${state.tracks.length} тр.` }]
      .concat(state.playlists.slice(0, 5).map((p) => ({
        id: p.id,
        name: p.name,
        sub: `${plCounts.get(p.id) || 0} тр.`
      })));
    const qgTarget = hasDom && typeof document.createDocumentFragment === "function"
      ? document.createDocumentFragment()
      : qg;
    tiles.forEach((pl) => {
      const btn = document.createElement("button");
      btn.className = "quick-tile";
      btn.type = "button";
      const d = document.createElement("div");
      d.innerHTML = `<div class="qt-title"></div><div class="qt-sub"></div>`;
      d.querySelector(".qt-title").textContent = pl.name;
      d.querySelector(".qt-sub").textContent = pl.sub;
      btn.appendChild(d);
      btn.onclick = () => { state.selectedPlaylistId = pl.id; renderLibrary(); switchTab("library"); };
      qgTarget.appendChild(btn);
    });
    if (qgTarget !== qg) qg.appendChild(qgTarget);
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
      storageSet(THEME_KEY, on ? "nothing" : "aurora");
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
      if (audio.paused) audio.play().catch(handlePlaybackFailure); else audio.pause();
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
      storageSet(LIKES_KEY, JSON.stringify(Array.from(state.likedIds)));
      $("fp-like").textContent = wasLiked ? "♡" : "♥";
      if (tr.subId && state.auth) {
        subCall(state.auth, wasLiked ? "unstar" : "star", { id: tr.subId }).catch(() => {});
      }
    };
    $("fp-save-offline").onclick = () => saveTrackOffline(state.queue[state.queueIdx]);
    const seekEl = $("fp-seek");
    const endSeek = () => { state.seeking = false; };
    seekEl.oninput = () => { state.seeking = true; };
    seekEl.onchange = (e) => {
      if (Number.isFinite(audio.duration) && audio.duration > 0) {
        audio.currentTime = (Number(e.target.value) / 1000) * audio.duration;
      }
      state.seeking = false;
    };
    if (typeof seekEl.addEventListener === "function") {
      seekEl.addEventListener("pointerup", endSeek);
      seekEl.addEventListener("pointercancel", endSeek);
      seekEl.addEventListener("touchend", endSeek);
      seekEl.addEventListener("touchcancel", endSeek);
      seekEl.addEventListener("blur", endSeek);
    }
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
    $("btn-sub-logout").onclick = logoutSubsonic;

    audio.addEventListener("play", () => { $("mp-play").textContent = "❚❚"; $("fp-play").textContent = "❚❚"; safeSetPositionState(); });
    audio.addEventListener("pause", () => { setPlayButtonsPaused(); safeSetPositionState(); });
    audio.addEventListener("ended", advanceFromEndedSync);
    audio.addEventListener("error", () => {
      const hasSrcAttr = typeof audio.getAttribute === "function"
        ? Boolean(audio.getAttribute("src"))
        : Boolean(audio.src);
      if (state.detachingAudio || !hasSrcAttr) return;
      state.seeking = false;
      setPlayButtonsPaused();
      const errMsg = (audio.error && audio.error.message) ? `: ${audio.error.message}` : "";
      showToast(`Ошибка загрузки или воспроизведения аудио${errMsg}`);
    });
    audio.addEventListener("timeupdate", () => {
      $("fp-pos").textContent = fmtTime(audio.currentTime);
      $("fp-dur").textContent = fmtTime(audio.duration);
      if (!state.seeking && Number.isFinite(audio.duration) && audio.duration > 0) {
        $("fp-seek").value = String(Math.round((audio.currentTime / audio.duration) * 1000));
      }
      safeSetPositionState();
    });

    if (typeof navigator !== "undefined" && "mediaSession" in navigator) {
      const safe = (name, fn) => { try { navigator.mediaSession.setActionHandler(name, fn); } catch {} };
      safe("play", () => audio.play().catch(handlePlaybackFailure));
      safe("pause", () => audio.pause());
      safe("previoustrack", () => $("fp-prev").onclick());
      safe("nexttrack", () => $("fp-next").onclick());
      safe("seekbackward", (d) => { audio.currentTime = Math.max(0, audio.currentTime - (d.seekOffset || 15)); });
      safe("seekforward", (d) => { if (Number.isFinite(audio.duration)) audio.currentTime = Math.min(audio.duration, audio.currentTime + (d.seekOffset || 15)); });
      safe("seekto", (d) => { if (typeof d.seekTime === "number" && Number.isFinite(audio.duration)) { audio.currentTime = Math.min(audio.duration, Math.max(0, d.seekTime)); safeSetPositionState(); } });
    }
  }

  function detachAudioForLogout() {
    state.detachingAudio = true;
    try {
      if (audio) {
        if (typeof audio.pause === "function") audio.pause();
        if (typeof audio.removeAttribute === "function") {
          audio.removeAttribute("src");
          if (typeof audio.load === "function") audio.load();
        } else {
          audio.src = "";
        }
      }
    } finally {
      state.detachingAudio = false;
    }
  }

  function logoutSubsonic() {
    saveAuth(null);
    state.queueGen++;
    state.preloadReqId++;
    state.seeking = false;
    clearPreload();
    const oldActiveUrl = state.activeObjectUrl;
    state.activeObjectUrl = null;
    detachAudioForLogout();
    releaseUrl(oldActiveUrl);
    setPlayButtonsPaused();
    if ($("sub-pass")) $("sub-pass").value = "";
    if ($("sub-url")) $("sub-url").value = "";
    if ($("sub-user")) $("sub-user").value = "";
    const isStaleSubsonic = (t) => Boolean(t && t.source === "subsonic" && !t.offline);
    const oldQueue = Array.isArray(state.queue) ? state.queue : [];
    const oldIdx = state.queueIdx;
    const nextQueue = [];
    let nextIdx = -1;
    for (let i = 0; i < oldQueue.length; i++) {
      const tr = oldQueue[i];
      if (!isStaleSubsonic(tr)) {
        if (i === oldIdx) nextIdx = nextQueue.length;
        nextQueue.push(tr);
      }
    }
    state.queue = nextQueue;
    state.queueIdx = nextQueue.length === 0 ? -1 : nextIdx;
    if (typeof TuneArkDb.deleteItemsBatch === "function" || typeof TuneArkDb.deleteItem === "function") {
      const staleTrackIds = state.tracks.filter(isStaleSubsonic).map((t) => t.id);
      const stalePlIds = state.playlists.filter((p) => p.source === "subsonic").map((p) => p.id);
      state.tracks = state.tracks.filter((t) => !isStaleSubsonic(t));
      state.playlists = state.playlists.filter((p) => p.source !== "subsonic");
      if (typeof TuneArkDb.deleteItemsBatch === "function") {
        Promise.allSettled([
          TuneArkDb.deleteItemsBatch("tracks", staleTrackIds),
          TuneArkDb.deleteItemsBatch("playlists", stalePlIds)
        ]).catch(() => {});
      } else {
        Promise.allSettled(
          staleTrackIds.map((id) => TuneArkDb.deleteItem("tracks", id))
            .concat(stalePlIds.map((id) => TuneArkDb.deleteItem("playlists", id)))
        ).catch(() => {});
      }
    }
    const curTr = state.queue[state.queueIdx];
    if (curTr) {
      renderPlayer(curTr);
      updateMediaSession(curTr);
    } else if (hasDom) {
      if ($("mp-cover")) $("mp-cover").src = DEFAULT_ART;
      if ($("fp-cover")) $("fp-cover").src = DEFAULT_ART;
      if ($("fp-save-offline")) $("fp-save-offline").classList.add("hidden");
    }
    if (hasDom && $("home-recent") && $("lib-tracks") && $("lib-playlists") && $("lib-search") && $("lib-title")) {
      renderTrackRows(
        $("home-recent"),
        state.tracks.slice().sort((a, b) => (b.addedAt || 0) - (a.addedAt || 0)).slice(0, 8)
      );
      renderLibrary();
    }
    showToast("Подключение сброшено");
  }

  async function init() {
    if (storageGet(THEME_KEY) === "nothing") document.body.classList.add("nothing-os");
    const h = new Date().getHours();
    $("home-greeting").textContent = h < 5 ? "Доброй ночи" : h < 12 ? "Доброе утро" : h < 18 ? "Добрый день" : "Добрый вечер";
    const ua = (typeof navigator !== "undefined" && navigator.userAgent) || "";
    const isIos = /iPad|iPhone|iPod/.test(ua);
    const isStandalone = (typeof window !== "undefined" && window.navigator && window.navigator.standalone === true) ||
      (typeof window !== "undefined" && typeof window.matchMedia === "function" && window.matchMedia("(display-mode: standalone)").matches);
    if (isIos && !isStandalone) $("install-hint").classList.remove("hidden");
    if (state.auth) {
      $("sub-url").value = state.auth.serverUrl;
      $("sub-user").value = state.auth.username;
    }
    bindEvents();
    await reloadLibrary();
    if (typeof navigator !== "undefined" && navigator.storage && navigator.storage.persist) {
      navigator.storage.persist().catch(() => {});
    }
    if (typeof navigator !== "undefined" && "serviceWorker" in navigator) {
      navigator.serviceWorker.register("./sw.js").catch(() => {});
    }
  }

  if (typeof globalThis !== "undefined") {
    globalThis.TuneArkPwa = {
      state,
      mergeSubSongRecord,
      trackInPlaylist,
      countTracksByPlaylist,
      syncSubsonic,
      resolveTrackSrc,
      playQueueAt,
      preloadNextTrack,
      advanceFromEndedSync,
      clearPreload,
      importFiles,
      saveTrackOffline,
      logoutSubsonic,
      saveAuth,
      bindEvents,
      init
    };
  }

  if (hasDom && audio) {
    init();
  }
})();
