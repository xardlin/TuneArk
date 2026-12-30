/* Browser UI glue for TuneArk local playlist converter.
 * Uses only textContent/createElement (no innerHTML), zero network calls.
 */
(function () {
  "use strict";

  var conv = globalThis.TuneArkPlaylistConverter;
  if (!conv) return;

  var isEn = (document.documentElement.lang || "").toLowerCase().indexOf("en") === 0;
  var I18N = isEn ? {
    empty: "Select a playlist file or paste playlist text first.",
    ready: "Converted {total} tracks ({removed} duplicates removed). Output: .{ext}. Originals were not modified.",
    guessEnc: "encoding: {enc} (guessed — check characters)",
    enc: "encoding: {enc}",
    src: "source: .{fmt}",
    kept: "kept: {n}",
    removed: "removed: {n}",
    previewCap: "Showing first {shown} of {total} tracks. Download includes all {total} tracks.",
    noDownload: "Convert a playlist before downloading.",
    fileReadErr: "Could not read file locally.",
    hlsErr: "Rejected: HLS streaming manifest (#EXT-X-*) detected. Only plain track playlists are accepted.",
    tooBig: "Rejected: file exceeds 5 MiB limit."
  } : {
    empty: "Сначала выберите файл плейлиста или вставьте текст.",
    ready: "Готово: {total} треков (удалено дубликатов: {removed}). Формат: .{ext}. Оригинал не изменён.",
    guessEnc: "кодировка: {enc} (предположение — проверьте кириллицу)",
    enc: "кодировка: {enc}",
    src: "вход: .{fmt}",
    kept: "осталось: {n}",
    removed: "удалено: {n}",
    previewCap: "Показаны первые {shown} из {total} треков. В скачиваемый файл попадут все {total}.",
    noDownload: "Сначала выполните конвертацию.",
    fileReadErr: "Не удалось прочитать файл локально.",
    hlsErr: "Отклонено: обнаружен потоковый HLS-манифест (#EXT-X-*). Принимаются только обычные списки треков.",
    tooBig: "Отклонено: файл больше лимита 5 МБ."
  };

  function fmt(tpl, map) {
    return tpl.replace(/\{(\w+)\}/g, function (_m, k) {
      return Object.prototype.hasOwnProperty.call(map, k) ? String(map[k]) : "";
    });
  }

  var dropZone = document.getElementById("drop-zone");
  var fileInput = document.getElementById("file-input");
  var textInput = document.getElementById("text-input");
  var encSelect = document.getElementById("enc-select");
  var dedupeSelect = document.getElementById("dedupe-select");
  var outFormat = document.getElementById("out-format");
  var btnConvert = document.getElementById("btn-convert");
  var btnDownload = document.getElementById("btn-download");
  var btnClear = document.getElementById("btn-clear");
  var statusBox = document.getElementById("status-box");
  var statsRow = document.getElementById("stats-row");
  var warnList = document.getElementById("warn-list");
  var previewWrap = document.getElementById("preview-wrap");
  var previewBody = document.getElementById("preview-body");
  var previewNote = document.getElementById("preview-note");

  var selectedBytes = null;
  var selectedName = "";
  var lastOutput = null;
  var readSeq = 0;

  function formatDur(sec) {
    if (!Number.isFinite(sec) || sec < 0) return "—";
    var m = Math.floor(sec / 60);
    var s = sec % 60;
    return m + ":" + (s < 10 ? "0" : "") + s;
  }

  function clearChildren(el) {
    while (el.firstChild) el.removeChild(el.firstChild);
  }

  function setStatus(text, kind) {
    statusBox.className = "tool-status" + (kind ? " " + kind : "");
    statusBox.textContent = text;
  }

  function addStat(labelText, strongText) {
    var span = document.createElement("span");
    span.className = "tool-stat";
    span.appendChild(document.createTextNode(labelText + " "));
    if (strongText) {
      var st = document.createElement("strong");
      st.textContent = strongText;
      span.appendChild(st);
    }
    statsRow.appendChild(span);
  }

  function resetPreview() {
    lastOutput = null;
    btnDownload.disabled = true;
    clearChildren(statsRow);
    statsRow.classList.add("tool-hidden");
    clearChildren(warnList);
    warnList.classList.add("tool-hidden");
    clearChildren(previewBody);
    previewWrap.classList.add("tool-hidden");
    previewNote.classList.add("tool-hidden");
    previewNote.textContent = "";
  }

  function loadFile(file) {
    if (!file) return;
    var seq = ++readSeq;
    resetPreview();
    if (file.size > conv.MAX_BYTES) {
      selectedBytes = null;
      selectedName = "";
      setStatus(I18N.tooBig, "err");
      return;
    }
    var fname = file.name || "playlist.txt";
    file.arrayBuffer().then(function (buf) {
      if (seq !== readSeq) return;
      selectedBytes = new Uint8Array(buf);
      selectedName = fname;
      runConvert();
    }).catch(function () {
      if (seq !== readSeq) return;
      selectedBytes = null;
      selectedName = "";
      setStatus(I18N.fileReadErr, "err");
    });
  }

  function runConvert() {
    resetPreview();
    var pasted = textInput.value || "";
    var input = null;
    if (selectedBytes) {
      input = { bytes: selectedBytes, filename: selectedName };
    } else if (pasted.trim()) {
      input = { text: pasted, filename: "pasted.txt" };
    } else {
      setStatus(I18N.empty, "err");
      return;
    }
    input.encodingMode = encSelect.value;
    input.dedupeMode = dedupeSelect.value;
    input.outputFormat = outFormat.value;

    var res = conv.convertPlaylist(input);
    if (!res.ok) {
      var msg = res.errorCode === "HLS_MANIFEST_REJECTED" ? I18N.hlsErr : res.error;
      setStatus(msg, "err");
      return;
    }

    lastOutput = {
      content: res.output,
      mime: res.mime,
      filename: safeOutName(selectedName || "playlist", res.ext)
    };
    btnDownload.disabled = false;
    setStatus(fmt(I18N.ready, {
      total: res.tracks.length,
      removed: res.removedCount,
      ext: res.ext
    }), "ok");

    statsRow.classList.remove("tool-hidden");
    addStat(fmt(I18N.src, { fmt: res.sourceFormat }), "");
    addStat(fmt(res.encodingIsGuess ? I18N.guessEnc : I18N.enc, { enc: res.encoding }), "");
    addStat(fmt(I18N.kept, { n: res.tracks.length }), "");
    addStat(fmt(I18N.removed, { n: res.removedCount }), "");

    if (res.warnings.length > 0) {
      warnList.classList.remove("tool-hidden");
      for (var w = 0; w < res.warnings.length; w++) {
        var li = document.createElement("li");
        li.textContent = res.warnings[w];
        warnList.appendChild(li);
      }
    }

    var shown = Math.min(res.tracks.length, 200);
    if (shown > 0) {
      previewWrap.classList.remove("tool-hidden");
      for (var i = 0; i < shown; i++) {
        var t = res.tracks[i];
        var tr = document.createElement("tr");
        var cells = [String(i + 1), t.artist || "—", t.title || "—", formatDur(t.duration), t.location || "—"];
        for (var c = 0; c < cells.length; c++) {
          var td = document.createElement("td");
          if (c === 4) td.className = "tool-mono";
          td.textContent = cells[c];
          tr.appendChild(td);
        }
        previewBody.appendChild(tr);
      }
      if (res.tracks.length > shown) {
        previewNote.classList.remove("tool-hidden");
        previewNote.textContent = fmt(I18N.previewCap, { shown: shown, total: res.tracks.length });
      }
    }
  }

  function safeOutName(rawName, ext) {
    var base = String(rawName || "playlist").replace(/\.[a-z0-9]+$/i, "");
    base = base.replace(/[^\w\-.\u0400-\u04FF]+/g, "_").replace(/^_+|_+$/g, "").slice(0, 80);
    if (!base) base = "playlist";
    return base + "_converted." + ext;
  }

  fileInput.addEventListener("change", function () {
    loadFile(fileInput.files && fileInput.files[0]);
  });
  textInput.addEventListener("input", function () {
    readSeq++;
    selectedBytes = null;
    selectedName = "";
    resetPreview();
  });
  btnConvert.addEventListener("click", runConvert);
  btnDownload.addEventListener("click", function () {
    if (!lastOutput) {
      setStatus(I18N.noDownload, "err");
      return;
    }
    var blob = new Blob([lastOutput.content], { type: lastOutput.mime });
    var url = URL.createObjectURL(blob);
    var a = document.createElement("a");
    a.href = url;
    a.download = lastOutput.filename;
    a.style.display = "none";
    document.body.appendChild(a);
    a.click();
    document.body.removeChild(a);
    setTimeout(function () { URL.revokeObjectURL(url); }, 1000);
  });
  btnClear.addEventListener("click", function () {
    readSeq++;
    selectedBytes = null;
    selectedName = "";
    fileInput.value = "";
    textInput.value = "";
    resetPreview();
    setStatus(I18N.empty, "");
  });
  [encSelect, dedupeSelect, outFormat].forEach(function (sel) {
    sel.addEventListener("change", function () {
      if (selectedBytes || (textInput.value || "").trim()) runConvert();
    });
  });
  dropZone.addEventListener("dragover", function (e) {
    e.preventDefault();
    dropZone.classList.add("drag-over");
  });
  dropZone.addEventListener("dragleave", function () {
    dropZone.classList.remove("drag-over");
  });
  dropZone.addEventListener("drop", function (e) {
    e.preventDefault();
    dropZone.classList.remove("drag-over");
    var file = e.dataTransfer && e.dataTransfer.files && e.dataTransfer.files[0];
    loadFile(file);
  });
})();
