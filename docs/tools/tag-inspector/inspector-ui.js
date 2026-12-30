/* DOM controller for TuneArk Tag, Cover & .lrc Inspector (textContent-only DOM). */
(function () {
  'use strict';

  const api = globalThis.TuneArkTagInspector;
  if (!api) return;

  const isRu = (document.documentElement.lang || '').toLowerCase().startsWith('ru');
  const T = isRu ? {
    idle: 'Выберите или перетащите аудиофайл (.flac, .mp3, .ogg, .opus) либо файл текста .lrc. Изменения в файлы не вносятся.',
    loading: 'Читаем заголовки файла локально…',
    done: (f, name) => `Готово: ${name} (${f}). Все операции выполнены локально.`,
    err: (code, name) => `Не удалось прочитать ${name}: ${code}.`,
    format: 'Формат', size: 'Размер файла', tags: 'Теги', codec: 'Кодек',
    sr: 'Частота', ch: 'Каналы', bits: 'Разрядность', dur: 'Длительность',
    enc: 'Кодировка', unknown: 'Неизвестно', noTags: 'Теги не найдены.',
    coverDim: (w, h) => `${w}×${h} px`, coverSize: (b) => b >= 1048576 ? `${(b / 1048576).toFixed(2)} МБ` : `${Math.round(b / 1024)} КБ`,
    coverWarnLg: 'Обложка > 1 МБ (может замедлять список).',
    coverBlocked: (r) => `Превью отключено: ${r}`,
    tagsShown: (shown, total) => `Показаны первые ${shown} из ${total} тегов.`,
    lrcShown: (shown, total) => `Показаны первые ${shown} из ${total} событий .lrc.`,
    lrcOk: 'OK',
    lrcIssues: (o) => `Событий: ${o.events} · Ошибки: ${o.invalidCount} · Не по порядку: ${o.outOfOrderCount} · Дубли: ${o.duplicateCount}`,
    statFmt: 'Формат', statTags: 'Теги', statCovers: 'Обложки', statWarns: 'Замечания',
    imgBad: 'Изображение не декодировалось браузером.',
  } : {
    idle: 'Select or drop an audio file (.flac, .mp3, .ogg, .opus) or a .lrc lyrics file. No file is ever modified.',
    loading: 'Reading file headers locally…',
    done: (f, name) => `Done: ${name} (${f}). Processed 100% locally.`,
    err: (code, name) => `Failed to read ${name}: ${code}.`,
    format: 'Format', size: 'File size', tags: 'Tags', codec: 'Codec',
    sr: 'Sample rate', ch: 'Channels', bits: 'Bit depth', dur: 'Duration',
    enc: 'Encoding', unknown: 'Unknown', noTags: 'No tags found.',
    coverDim: (w, h) => `${w}×${h} px`, coverSize: (b) => b >= 1048576 ? `${(b / 1048576).toFixed(2)} MiB` : `${Math.round(b / 1024)} KiB`,
    coverWarnLg: 'Artwork > 1 MiB (may slow list loading).',
    coverBlocked: (r) => `Preview disabled: ${r}`,
    tagsShown: (shown, total) => `Showing first ${shown} of ${total} tags.`,
    lrcShown: (shown, total) => `Showing first ${shown} of ${total} .lrc events.`,
    lrcOk: 'OK',
    lrcIssues: (o) => `Events: ${o.events} · Invalid: ${o.invalidCount} · Out of order: ${o.outOfOrderCount} · Duplicates: ${o.duplicateCount}`,
    statFmt: 'Format', statTags: 'Tags', statCovers: 'Covers', statWarns: 'Warnings',
    imgBad: 'Image failed to decode in the browser.',
  };

  const el = (id) => document.getElementById(id);
  const fileInput = el('file-input');
  const lrcEnc = el('lrc-enc');
  const dropZone = el('drop-zone');
  const btnClear = el('btn-clear');
  const statusBox = el('status-box');
  const statsRow = el('stats-row');
  const warnList = el('warn-list');
  const resultsWrap = el('results-wrap');
  const summaryGrid = el('summary-grid');
  const coversSection = el('covers-section');
  const coverGrid = el('cover-grid');
  const tagsSection = el('tags-section');
  const tagsBody = el('tags-body');
  const tagsNote = el('tags-note');
  const lyricsSection = el('lyrics-section');
  const lyricsBox = el('lyrics-box');
  const lrcSection = el('lrc-section');
  const lrcBody = el('lrc-body');
  const lrcNote = el('lrc-note');

  let readSeq = 0;
  let lastFile = null;

  function setStatus(text, kind) {
    statusBox.className = 'tool-status' + (kind ? ` ${kind}` : '');
    statusBox.textContent = text;
  }

  function clearChildren(node) {
    while (node.firstChild) node.removeChild(node.firstChild);
  }

  function resetPreview() {
    clearChildren(statsRow);
    statsRow.classList.add('tool-hidden');
    clearChildren(warnList);
    warnList.classList.add('tool-hidden');
    clearChildren(summaryGrid);
    clearChildren(coverGrid);
    coversSection.classList.add('tool-hidden');
    clearChildren(tagsBody);
    tagsSection.classList.add('tool-hidden');
    tagsNote.classList.add('tool-hidden');
    lyricsBox.textContent = '';
    lyricsSection.classList.add('tool-hidden');
    clearChildren(lrcBody);
    lrcSection.classList.add('tool-hidden');
    lrcNote.classList.add('tool-hidden');
    resultsWrap.classList.add('tool-hidden');
  }

  function fmtSize(n) {
    if (n >= 1048576) return `${(n / 1048576).toFixed(2)} MiB`;
    if (n >= 1024) return `${(n / 1024).toFixed(1)} KiB`;
    return `${n} B`;
  }

  function fmtDur(sec) {
    if (!Number.isFinite(sec) || sec <= 0) return T.unknown;
    const total = Math.round(sec);
    const m = Math.floor(total / 60);
    const s = total % 60;
    return `${m}:${String(s).padStart(2, '0')}`;
  }

  function addStat(label, val) {
    const span = document.createElement('span');
    span.className = 'tool-stat';
    span.appendChild(document.createTextNode(`${label}: `));
    const b = document.createElement('strong');
    b.textContent = String(val);
    span.appendChild(b);
    statsRow.appendChild(span);
  }

  function addKv(label, val) {
    const box = document.createElement('div');
    box.className = 'ti-kv';
    const l = document.createElement('div');
    l.className = 'ti-kv-label';
    l.textContent = label;
    const v = document.createElement('div');
    v.className = 'ti-kv-val';
    v.textContent = val;
    box.appendChild(l);
    box.appendChild(v);
    summaryGrid.appendChild(box);
  }

  function renderCover(pic, seq) {
    const card = document.createElement('div');
    card.className = 'ti-cover-card';
    if (pic.previewUrl) {
      const img = document.createElement('img');
      img.className = 'ti-cover-img';
      img.alt = '';
      img.decoding = 'async';
      img.loading = 'lazy';
      img.addEventListener('error', () => {
        if (seq !== readSeq) return;
        const msg = document.createElement('div');
        msg.className = 'ti-badge-warn';
        msg.textContent = T.imgBad;
        card.appendChild(msg);
      });
      img.addEventListener('load', () => {
        if (seq !== readSeq) return;
        if (!img.naturalWidth || !img.naturalHeight) {
          const msg = document.createElement('div');
          msg.className = 'ti-badge-warn';
          msg.textContent = T.imgBad;
          card.appendChild(msg);
        }
      });
      img.src = pic.previewUrl;
      card.appendChild(img);
    }
    const meta = document.createElement('div');
    meta.className = 'ti-cover-meta';
    const title = document.createElement('strong');
    title.textContent = pic.type;
    meta.appendChild(title);
    const dims = pic.width && pic.height ? ` · ${T.coverDim(pic.width, pic.height)}` : '';
    meta.appendChild(document.createTextNode(`\n${pic.mime || pic.declaredMime || T.unknown}${dims} · ${T.coverSize(pic.size)}`));
    card.appendChild(meta);
    if (pic.size > 1024 * 1024 && !pic.blockedReason) {
      const w = document.createElement('div');
      w.className = 'ti-badge-warn';
      w.textContent = T.coverWarnLg;
      card.appendChild(w);
    }
    if (pic.blockedReason) {
      const w = document.createElement('div');
      w.className = 'ti-badge-warn';
      w.textContent = T.coverBlocked(pic.blockedReason);
      card.appendChild(w);
    }
    return card;
  }

  function renderResult(res, fileName, seq) {
    if (seq !== readSeq) return;
    resetPreview();
    if (!res || res.error) {
      setStatus(T.err(res ? res.error : 'UNKNOWN', fileName), 'err');
      return;
    }
    setStatus(T.done(res.format, fileName), 'ok');
    addStat(T.statFmt, res.format);
    addStat(T.statTags, res.tags.length);
    addStat(T.statCovers, res.pictures.length);
    addStat(T.statWarns, res.warnings.length);
    statsRow.classList.remove('tool-hidden');

    if (res.warnings.length) {
      for (const w of res.warnings) {
        const li = document.createElement('li');
        li.textContent = w;
        warnList.appendChild(li);
      }
      warnList.classList.remove('tool-hidden');
    }

    addKv(T.format, res.tagVersions.length ? `${res.format} (${res.tagVersions.join(', ')})` : res.format);
    addKv(T.size, fmtSize(res.fileSize));
    if (res.codec) addKv(T.codec, res.codec);
    if (res.sampleRate) addKv(T.sr, `${res.sampleRate} Hz`);
    if (res.channels) addKv(T.ch, String(res.channels));
    if (res.bitDepth) addKv(T.bits, `${res.bitDepth}-bit`);
    if (res.durationSec) addKv(T.dur, fmtDur(res.durationSec));
    if (res.lrc) addKv(T.enc, res.lrc.encoding + (res.lrc.guess ? ' (guess)' : ''));

    if (res.pictures.length) {
      for (const p of res.pictures) coverGrid.appendChild(renderCover(p, seq));
      coversSection.classList.remove('tool-hidden');
    }

    if (res.tags.length) {
      for (const row of res.tags) {
        const tr = document.createElement('tr');
        const tdK = document.createElement('td');
        tdK.className = 'tool-mono';
        tdK.textContent = row.key;
        const tdV = document.createElement('td');
        tdV.textContent = row.value;
        tr.appendChild(tdK);
        tr.appendChild(tdV);
        tagsBody.appendChild(tr);
      }
      tagsSection.classList.remove('tool-hidden');
      if (res.tagTotal > res.tags.length) {
        tagsNote.textContent = T.tagsShown(res.tags.length, res.tagTotal);
        tagsNote.classList.remove('tool-hidden');
      }
    }

    if (res.lyrics) {
      lyricsBox.textContent = res.lyrics;
      lyricsSection.classList.remove('tool-hidden');
    }

    if (res.lrc) {
      for (const ev of res.lrc.rows) {
        const tr = document.createElement('tr');
        if (ev.issues.length) tr.className = 'ti-row-warn';
        const tdTs = document.createElement('td');
        tdTs.className = 'tool-mono';
        tdTs.textContent = ev.rawTs;
        const tdText = document.createElement('td');
        tdText.textContent = ev.text;
        const tdSt = document.createElement('td');
        tdSt.textContent = ev.issues.length ? ev.issues.join(', ') : T.lrcOk;
        tr.appendChild(tdTs);
        tr.appendChild(tdText);
        tr.appendChild(tdSt);
        lrcBody.appendChild(tr);
      }
      lrcNote.textContent = `${T.lrcIssues(res.lrc)} ${res.lrc.totalRows > res.lrc.rows.length ? T.lrcShown(res.lrc.rows.length, res.lrc.totalRows) : ''}`.trim();
      lrcNote.classList.remove('tool-hidden');
      lrcSection.classList.remove('tool-hidden');
    }

    resultsWrap.classList.remove('tool-hidden');
  }

  async function inspectSelected(file) {
    if (!file) return;
    const seq = ++readSeq;
    lastFile = file;
    resetPreview();
    setStatus(T.loading, '');
    try {
      const res = await api.inspectBlob(file, {
        fileName: file.name || 'file',
        lrcEncoding: lrcEnc.value || 'auto',
        isAlive: () => seq === readSeq,
      });
      if (seq !== readSeq || (res && res.aborted)) return;
      renderResult(res, file.name || 'file', seq);
    } catch (e) {
      if (seq !== readSeq) return;
      setStatus(T.err(e && e.message ? e.message : 'READ_ERROR', file.name || 'file'), 'err');
    } finally {
      if (seq === readSeq) fileInput.value = '';
    }
  }

  fileInput.addEventListener('change', () => {
    const f = fileInput.files && fileInput.files[0];
    if (f) inspectSelected(f);
  });

  lrcEnc.addEventListener('change', () => {
    if (lastFile && /\.lrc$/i.test(lastFile.name || '')) inspectSelected(lastFile);
  });

  btnClear.addEventListener('click', () => {
    readSeq++;
    lastFile = null;
    fileInput.value = '';
    resetPreview();
    setStatus(T.idle, '');
  });

  dropZone.addEventListener('dragover', (ev) => {
    ev.preventDefault();
    dropZone.classList.add('drag-over');
  });
  dropZone.addEventListener('dragleave', () => dropZone.classList.remove('drag-over'));
  dropZone.addEventListener('drop', (ev) => {
    ev.preventDefault();
    dropZone.classList.remove('drag-over');
    const f = ev.dataTransfer && ev.dataTransfer.files && ev.dataTransfer.files[0];
    if (f) inspectSelected(f);
  });
})();
