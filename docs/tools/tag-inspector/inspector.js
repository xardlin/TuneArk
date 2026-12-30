/* TuneArk browser-local, read-only Audio Tag, Cover Art & .lrc Inspector.
 * Pure isomorphic JS (Browser global TuneArkTagInspector + Node ESM/CJS exports).
 * Zero network calls, zero media playback, textContent-only output. */
(function (root, factory) {
  const api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  if (root) root.TuneArkTagInspector = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  'use strict';

  const LIMITS = Object.freeze({
    MAX_TAG_BYTES: 16 * 1024 * 1024,
    MAX_FLAC_BLOCKS: 256,
    MAX_OGG_PAGES: 4096,
    MAX_OGG_CHUNK: 256 * 1024,
    MAX_OGG_PACKET: 14 * 1024 * 1024,
    MAX_FRAMES: 500,
    MAX_COMMENTS: 500,
    MAX_TEXT_BYTES: 16 * 1024,
    MAX_LYRICS_TEXT_BYTES: 256 * 1024,
    MAX_PICTURES_META: 16,
    MAX_PICTURES_PREVIEW: 4,
    MAX_IMAGE_BYTES: 10 * 1024 * 1024,
    MAX_PREVIEW_IMAGE_BYTES: 5 * 1024 * 1024,
    MAX_TOTAL_IMAGE_BYTES: 20 * 1024 * 1024,
    MAX_B64_CHARS: 14 * 1024 * 1024,
    MAX_IMAGE_DIM: 8192,
    MAX_IMAGE_PIXELS: 16 * 1024 * 1024,
    MAX_TOTAL_PREVIEW_PIXELS: 24 * 1024 * 1024,
    MAX_LRC_BYTES: 2 * 1024 * 1024,
    MAX_LRC_LINES: 50000,
    MAX_LRC_TS_PER_LINE: 32,
    MAX_LRC_EVENTS: 20000,
    MAX_LRC_DISPLAY: 500,
    MAX_WARNINGS: 50,
    MPEG_SCAN_BYTES: 64 * 1024,
  });

  const PICTURE_TYPES = [
    'Other', '32x32 icon', 'Other icon', 'Front cover', 'Back cover',
    'Leaflet page', 'Media', 'Lead artist', 'Artist', 'Conductor',
    'Band', 'Composer', 'Lyricist', 'Recording location', 'During recording',
    'During performance', 'Video capture', 'Bright fish', 'Illustration',
    'Band logotype', 'Publisher logotype',
  ];

  const asciiDec = new TextDecoder('latin1');
  const utf8Fatal = new TextDecoder('utf-8', { fatal: true });
  const utf8Loose = new TextDecoder('utf-8', { fatal: false });
  const cp1251Dec = new TextDecoder('windows-1251');

  function pushWarn(list, msg, stats) {
    if (stats) stats.warningTotal = (stats.warningTotal || 0) + 1;
    if (list.length < LIMITS.MAX_WARNINGS) list.push(msg);
  }

  function ascii(bytes, start, len) {
    if (start < 0 || len < 0 || start + len > bytes.length) return '';
    return asciiDec.decode(bytes.subarray(start, start + len));
  }

  function readU24BE(b, o) { return (b[o] << 16) | (b[o + 1] << 8) | b[o + 2]; }
  function readU32BE(b, o) { return ((b[o] << 24) >>> 0) + (b[o + 1] << 16) + (b[o + 2] << 8) + b[o + 3]; }
  function readU32LE(b, o) { return b[o] + (b[o + 1] << 8) + (b[o + 2] << 16) + ((b[o + 3] << 24) >>> 0); }

  function readSynchsafe(b, o) {
    if (o < 0 || o + 4 > b.length) return -1;
    const a = b[o], c = b[o + 1], d = b[o + 2], e = b[o + 3];
    if ((a | c | d | e) & 0x80) return -1;
    return (a << 21) | (c << 14) | (d << 7) | e;
  }

  function deUnsync(bytes) {
    let need = false;
    for (let i = 0; i < bytes.length - 1; i++) {
      if (bytes[i] === 0xff && bytes[i + 1] === 0x00) { need = true; break; }
    }
    if (!need) return bytes;
    const out = new Uint8Array(bytes.length);
    let j = 0;
    for (let i = 0; i < bytes.length; i++) {
      out[j++] = bytes[i];
      if (bytes[i] === 0xff && i + 1 < bytes.length && bytes[i + 1] === 0x00) i++;
    }
    return out.subarray(0, j);
  }

  function trimNuls(s) {
    let end = s.length;
    while (end > 0 && s.charCodeAt(end - 1) === 0) end--;
    return end === s.length ? s : s.slice(0, end);
  }

  function safeDecodeUtf8(bytes, warnList, label, maxBytes) {
    const capLen = maxBytes || LIMITS.MAX_TEXT_BYTES;
    const sliced = bytes.length > capLen ? bytes.subarray(0, capLen) : bytes;
    if (bytes.length > capLen && warnList) {
      pushWarn(warnList, `Truncated oversized text field (${label || 'text'}).`);
    }
    try { return trimNuls(utf8Fatal.decode(sliced)); } catch (_) {
      try { return trimNuls(utf8Loose.decode(sliced)); } catch (__) { return ''; }
    }
  }

  function decodeTextBytes(bytes, mode, warnList, stats) {
    const maxLen = mode === 'auto-text' ? LIMITS.MAX_LRC_BYTES : LIMITS.MAX_TEXT_BYTES;
    if (bytes.length > maxLen) {
      return { text: '', encoding: 'invalid', error: 'FILE_TOO_LARGE' };
    }
    if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
      try { return { text: utf8Fatal.decode(bytes.subarray(3)), encoding: 'utf-8-bom', guess: false }; }
      catch (_) { return { text: utf8Loose.decode(bytes.subarray(3)), encoding: 'utf-8-bom', guess: true }; }
    }
    if (bytes.length >= 2 && ((bytes[0] === 0xff && bytes[1] === 0xfe) || (bytes[0] === 0xfe && bytes[1] === 0xff))) {
      const isLe = bytes[0] === 0xff;
      const body = bytes.subarray(2);
      if (body.length % 2 !== 0) return { text: '', encoding: isLe ? 'utf-16le' : 'utf-16be', error: 'INVALID_ENCODING' };
      try {
        return { text: new TextDecoder(isLe ? 'utf-16le' : 'utf-16be', { fatal: true }).decode(body), encoding: isLe ? 'utf-16le' : 'utf-16be', guess: false };
      } catch (_) { return { text: '', encoding: isLe ? 'utf-16le' : 'utf-16be', error: 'INVALID_ENCODING' }; }
    }
    if (mode === 'windows-1251') return { text: cp1251Dec.decode(bytes), encoding: 'windows-1251', guess: false };
    try { return { text: utf8Fatal.decode(bytes), encoding: 'utf-8', guess: false }; } catch (_) {
      if (mode === 'utf-8') return { text: '', encoding: 'utf-8', error: 'INVALID_ENCODING' };
      if (warnList) pushWarn(warnList, 'UTF-8 decode failed; fell back to Windows-1251 (heuristic guess).', stats);
      return { text: cp1251Dec.decode(bytes), encoding: 'windows-1251', guess: true };
    }
  }

  function encodeBase64Chunked(bytes) {
    // 24576 is a multiple of 3 so intermediate btoa() chunks never insert '=' padding.
    const CHUNK = 0x6000;
    const parts = [];
    for (let i = 0; i < bytes.length; i += CHUNK) {
      const end = Math.min(bytes.length, i + CHUNK);
      let s = '';
      for (let j = i; j < end; j++) s += String.fromCharCode(bytes[j]);
      parts.push(btoa(s));
    }
    return parts.join('');
  }

  function decodeBase64Strict(str) {
    if (str.length > LIMITS.MAX_B64_CHARS) return { error: 'IMAGE_TOO_LARGE' };
    const clean = str.replace(/[\r\n\t ]+/g, '');
    if (!clean || clean.length % 4 !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(clean)) return { error: 'INVALID_BASE64' };
    if (clean.indexOf('=') !== -1 && clean.indexOf('=') < clean.length - 2) return { error: 'INVALID_BASE64' };
    const pad = clean.endsWith('==') ? 2 : clean.endsWith('=') ? 1 : 0;
    const est = (clean.length / 4) * 3 - pad;
    if (est > LIMITS.MAX_IMAGE_BYTES + 256 * 1024) return { error: 'IMAGE_TOO_LARGE' };
    try {
      const bin = atob(clean);
      const out = new Uint8Array(bin.length);
      for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
      return { bytes: out };
    } catch (_) { return { error: 'INVALID_BASE64' }; }
  }

  function sniffImage(bytes) {
    if (!bytes || bytes.length < 12) return { mime: null, reason: 'too_short' };
    // PNG signature + IHDR + APNG acTL detection
    if (bytes.length >= 24 && bytes[0] === 0x89 && bytes[1] === 0x50 && bytes[2] === 0x4e && bytes[3] === 0x47 &&
        bytes[4] === 0x0d && bytes[5] === 0x0a && bytes[6] === 0x1a && bytes[7] === 0x0a) {
      if (ascii(bytes, 12, 4) !== 'IHDR') return { mime: 'image/png', width: 0, height: 0, reason: 'bad_ihdr' };
      const width = readU32BE(bytes, 16);
      const height = readU32BE(bytes, 20);
      let animated = false;
      let off = 8;
      for (let i = 0; i < 64 && off + 8 <= bytes.length; i++) {
        const len = readU32BE(bytes, off);
        const type = ascii(bytes, off + 4, 4);
        if (type === 'acTL') { animated = true; break; }
        if (type === 'IDAT' || type === 'IEND') break;
        const next = off + 12 + len;
        if (next <= off || next > bytes.length) break;
        off = next;
      }
      return { mime: 'image/png', width, height, animated };
    }
    // GIF87a / GIF89a with bounded block walk (avoid raw 0x2c bytes inside LZW/color tables).
    if (bytes.length >= 13 && (ascii(bytes, 0, 6) === 'GIF87a' || ascii(bytes, 0, 6) === 'GIF89a')) {
      const width = bytes[6] | (bytes[7] << 8);
      const height = bytes[8] | (bytes[9] << 8);
      let off = 13;
      if (bytes[10] & 0x80) off += 3 * (1 << ((bytes[10] & 0x07) + 1));
      let frames = 0;
      const skipSubBlocks = () => {
        for (let s = 0; s < 4096 && off < bytes.length; s++) {
          const n = bytes[off++];
          if (n === 0) return true;
          if (off + n > bytes.length) return false;
          off += n;
        }
        return false;
      };
      for (let blk = 0; blk < 256 && off < bytes.length && frames < 2; blk++) {
        const intro = bytes[off++];
        if (intro === 0x3b) break; // Trailer
        if (intro === 0x21) { // Extension block
          if (off >= bytes.length) break;
          off++; // Extension label
          if (!skipSubBlocks()) break;
        } else if (intro === 0x2c) { // Image descriptor
          frames++;
          if (off + 9 > bytes.length) break;
          const packed = bytes[off + 8];
          off += 9;
          if (packed & 0x80) off += 3 * (1 << ((packed & 0x07) + 1));
          if (off >= bytes.length) break;
          off++; // LZW min code size
          if (!skipSubBlocks()) break;
        } else {
          break;
        }
      }
      return { mime: 'image/gif', width, height, animated: frames > 1 };
    }
    // JPEG SOF0..SOF15 (excluding DHT=C4, JPG=C8, DAC=CC)
    if (bytes[0] === 0xff && bytes[1] === 0xd8 && bytes[2] === 0xff) {
      let off = 2;
      let width = 0, height = 0;
      while (off + 4 <= bytes.length) {
        if (bytes[off] !== 0xff) { off++; continue; }
        while (off < bytes.length && bytes[off] === 0xff) off++;
        if (off >= bytes.length) break;
        const marker = bytes[off++];
        if (marker === 0xd9 || marker === 0xda) break;
        if (marker === 0x01 || (marker >= 0xd0 && marker <= 0xd7)) continue;
        if (off + 2 > bytes.length) break;
        const segLen = (bytes[off] << 8) | bytes[off + 1];
        if (segLen < 2 || off + segLen > bytes.length) break;
        if (marker >= 0xc0 && marker <= 0xcf && marker !== 0xc4 && marker !== 0xc8 && marker !== 0xcc && segLen >= 7) {
          height = (bytes[off + 3] << 8) | bytes[off + 4];
          width = (bytes[off + 5] << 8) | bytes[off + 6];
          break;
        }
        off += segLen;
      }
      return { mime: 'image/jpeg', width, height, animated: false };
    }
    // WebP (RIFF....WEBP + VP8X / VP8L / VP8)
    if (bytes.length >= 21 && ascii(bytes, 0, 4) === 'RIFF' && ascii(bytes, 8, 4) === 'WEBP') {
      const chunk = ascii(bytes, 12, 4);
      let width = 0, height = 0, animated = false;
      if (chunk === 'VP8X' && bytes.length >= 30) {
        animated = (bytes[20] & 0x02) !== 0;
        width = 1 + (bytes[24] | (bytes[25] << 8) | (bytes[26] << 16));
        height = 1 + (bytes[27] | (bytes[28] << 8) | (bytes[29] << 16));
      } else if (chunk === 'VP8L' && bytes.length >= 25 && bytes[20] === 0x2f) {
        const b1 = bytes[21], b2 = bytes[22], b3 = bytes[23], b4 = bytes[24];
        width = 1 + (((b2 & 0x3f) << 8) | b1);
        height = 1 + (((b4 & 0x0f) << 10) | (b3 << 2) | ((b2 & 0xc0) >> 6));
      } else if (chunk === 'VP8 ' && bytes.length >= 30 && bytes[23] === 0x9d && bytes[24] === 0x01 && bytes[25] === 0x2a) {
        width = (bytes[26] | (bytes[27] << 8)) & 0x3fff;
        height = (bytes[28] | (bytes[29] << 8)) & 0x3fff;
      }
      return { mime: 'image/webp', width, height, animated };
    }
    // Explicitly reject SVG/HTML/XML or unknown headers regardless of declared MIME.
    return { mime: null, reason: 'unsupported_or_svg' };
  }

  function buildPictureRecord(rawBytes, declaredMime, typeCode, desc, ctx, declaredSize) {
    const typeName = PICTURE_TYPES[typeCode] || `Type ${typeCode}`;
    const size = typeof declaredSize === 'number' ? declaredSize : (rawBytes ? rawBytes.length : 0);
    const isLink = declaredMime === '-->';
    const rec = {
      typeCode: typeCode || 0,
      type: typeName,
      declaredMime: (declaredMime || '').slice(0, 64),
      mime: null,
      size,
      width: 0,
      height: 0,
      description: (desc || '').slice(0, 200),
      previewUrl: null,
      animated: false,
      blockedReason: null,
    };
    if (ctx.pictures.length >= LIMITS.MAX_PICTURES_META) {
      pushWarn(ctx.warnings, 'Too many embedded pictures; extra entries skipped.');
      return;
    }
    if (isLink) {
      rec.blockedReason = 'linked_picture_blocked';
      pushWarn(ctx.warnings, 'Linked cover URL (-->) was blocked for privacy.');
      ctx.pictures.push(rec);
      return;
    }
    if (size === 0 || size > LIMITS.MAX_IMAGE_BYTES) {
      rec.blockedReason = size === 0 ? 'empty_image' : 'image_too_large';
      pushWarn(ctx.warnings, `Cover art skipped (${rec.blockedReason}, ${size} B).`);
      ctx.pictures.push(rec);
      return;
    }
    if (ctx.totalImageBytes + size > LIMITS.MAX_TOTAL_IMAGE_BYTES) {
      rec.blockedReason = 'total_image_budget';
      pushWarn(ctx.warnings, 'Aggregate cover art budget exceeded; remaining image bytes skipped.');
      ctx.pictures.push(rec);
      return;
    }
    const info = sniffImage(rawBytes);
    if (!info.mime) {
      rec.blockedReason = info.reason || 'invalid_image_signature';
      pushWarn(ctx.warnings, `Cover art rejected by magic-byte check (declared: ${rec.declaredMime || 'none'}).`);
      ctx.pictures.push(rec);
      return;
    }
    ctx.totalImageBytes += size;
    rec.mime = info.mime;
    rec.width = info.width || 0;
    rec.height = info.height || 0;
    rec.animated = !!info.animated;
    const normDecl = rec.declaredMime.toLowerCase().replace('image/jpg', 'image/jpeg');
    if (normDecl && normDecl !== rec.mime) {
      pushWarn(ctx.warnings, `Cover MIME mismatch: declared ${rec.declaredMime}, detected ${rec.mime}.`);
    }
    if (rec.width <= 0 || rec.height <= 0) {
      rec.blockedReason = 'undecodable_dimensions';
      pushWarn(ctx.warnings, 'Cover art dimensions could not be verified from header; preview disabled.');
    } else if (rec.width > LIMITS.MAX_IMAGE_DIM || rec.height > LIMITS.MAX_IMAGE_DIM ||
               rec.width * rec.height > LIMITS.MAX_IMAGE_PIXELS) {
      rec.blockedReason = 'image_dimensions_too_large';
      pushWarn(ctx.warnings, `Cover art exceeds pixel safety cap (${rec.width}x${rec.height}); preview disabled.`);
    } else if (rec.animated) {
      rec.blockedReason = 'animated_image_disabled';
      pushWarn(ctx.warnings, 'Animated cover preview disabled for safety; metadata shown.');
    } else if (size > LIMITS.MAX_PREVIEW_IMAGE_BYTES) {
      rec.blockedReason = 'preview_size_cap';
      pushWarn(ctx.warnings, `Cover art exceeds 5 MiB preview cap (${Math.round(size / 1024)} KiB); metadata shown.`);
    } else if (ctx.previewCount >= LIMITS.MAX_PICTURES_PREVIEW ||
               ctx.previewPixels + rec.width * rec.height > LIMITS.MAX_TOTAL_PREVIEW_PIXELS) {
      rec.blockedReason = 'preview_budget';
    } else {
      ctx.previewCount++;
      ctx.previewPixels += rec.width * rec.height;
      // Constant verified MIME mapping only; never interpolate declared MIME.
      const safeMime = rec.mime === 'image/png' ? 'image/png'
        : rec.mime === 'image/jpeg' ? 'image/jpeg'
        : rec.mime === 'image/webp' ? 'image/webp' : 'image/gif';
      rec.previewUrl = `data:${safeMime};base64,${encodeBase64Chunked(rawBytes)}`;
    }
    ctx.pictures.push(rec);
  }

  function decodeId3String(bytes, enc, warnList, maxBytes) {
    if (!bytes || bytes.length === 0) return '';
    const capLen = maxBytes || LIMITS.MAX_TEXT_BYTES;
    const capped = bytes.length > capLen ? bytes.subarray(0, capLen) : bytes;
    if (bytes.length > capLen && warnList) pushWarn(warnList, `ID3 text field truncated at ${Math.round(capLen / 1024)} KiB.`);
    try {
      if (enc === 0) return trimNuls(asciiDec.decode(capped));
      if (enc === 1) {
        if (capped.length >= 2 && capped[0] === 0xff && capped[1] === 0xfe) {
          const body = capped.subarray(2);
          return trimNuls(new TextDecoder('utf-16le', { ignoreBOM: true }).decode(body.subarray(0, body.length - (body.length % 2))));
        }
        if (capped.length >= 2 && capped[0] === 0xfe && capped[1] === 0xff) {
          const body = capped.subarray(2);
          return trimNuls(new TextDecoder('utf-16be', { ignoreBOM: true }).decode(body.subarray(0, body.length - (body.length % 2))));
        }
        if (warnList) pushWarn(warnList, 'ID3 UTF-16 field missing BOM; decoded as UTF-16LE.');
        return trimNuls(new TextDecoder('utf-16le', { ignoreBOM: true }).decode(capped.subarray(0, capped.length - (capped.length % 2))));
      }
      if (enc === 2) {
        return trimNuls(new TextDecoder('utf-16be', { ignoreBOM: true }).decode(capped.subarray(0, capped.length - (capped.length % 2))));
      }
      if (enc === 3) return safeDecodeUtf8(capped, warnList, 'ID3', capLen);
      return safeDecodeUtf8(capped, warnList, 'ID3', capLen);
    } catch (_) {
      return '';
    }
  }

  function findId3Terminator(bytes, start, enc) {
    if (enc === 1 || enc === 2) {
      for (let i = start; i + 1 < bytes.length; i += 2) {
        if (bytes[i] === 0 && bytes[i + 1] === 0) return { end: i, next: i + 2 };
      }
      return { end: bytes.length, next: bytes.length };
    }
    for (let i = start; i < bytes.length; i++) {
      if (bytes[i] === 0) return { end: i, next: i + 1 };
    }
    return { end: bytes.length, next: bytes.length };
  }

  function pushTag(ctx, key, val) {
    if (ctx.tags.length >= LIMITS.MAX_COMMENTS) {
      if (!ctx.tagsCapped) { ctx.tagsCapped = true; pushWarn(ctx.warnings, 'Tag count cap (500) reached; extra tags omitted.'); }
      return;
    }
    ctx.tagTotal = (ctx.tagTotal || 0) + 1;
    ctx.tags.push({ key: String(key).slice(0, 64), value: String(val).slice(0, 4096) });
  }

  function parseId3v2(headerBytes, bodyBytes, fullFileSize, ctx) {
    if (headerBytes.length < 10 || ascii(headerBytes, 0, 3) !== 'ID3') return null;
    const major = headerBytes[3];
    const minor = headerBytes[4];
    const hFlags = headerBytes[5];
    const tagSize = readSynchsafe(headerBytes, 6);
    if (major < 2 || major > 4 || tagSize < 0) {
      pushWarn(ctx.warnings, `Unsupported or invalid ID3v2.${major} header.`);
      return null;
    }
    const hasFooter = major === 4 && (hFlags & 0x10) !== 0;
    const physicalEnd = 10 + tagSize + (hasFooter ? 10 : 0);
    const truncated = 10 + tagSize > bodyBytes.length;
    if (truncated) {
      if (10 + tagSize > LIMITS.MAX_TAG_BYTES) {
        pushWarn(ctx.warnings, `ID3v2.${major} tag exceeds 16 MiB cap; parsing complete frames only.`);
      } else {
        pushWarn(ctx.warnings, `ID3v2.${major} tag truncated before EOF; parsing complete frames only.`);
      }
    }
    let data = bodyBytes.subarray(10, Math.min(bodyBytes.length, 10 + tagSize));
    const globalUnsync = (hFlags & 0x80) !== 0;
    ctx.tagVersions.push(`ID3v2.${major}.${minor}`);

    if (major === 2 && (hFlags & 0x40)) {
      pushWarn(ctx.warnings, 'ID3v2.2 global compression is unsupported; skipped.');
      return { physicalEnd, major, truncated };
    }
    if ((major === 2 || major === 3) && globalUnsync) data = deUnsync(data);

    let off = 0;
    if (major === 3 && (hFlags & 0x40)) {
      if (data.length < 4) return { physicalEnd, major, truncated };
      const extSize = readU32BE(data, 0);
      if (extSize < 6 || 4 + extSize > data.length) {
        pushWarn(ctx.warnings, 'Invalid ID3v2.3 extended header.');
        return { physicalEnd, major, truncated };
      }
      off = 4 + extSize;
    } else if (major === 4 && (hFlags & 0x40)) {
      const extSize = readSynchsafe(data, 0);
      if (extSize < 6 || extSize > data.length) {
        pushWarn(ctx.warnings, 'Invalid ID3v2.4 extended header.');
        return { physicalEnd, major, truncated };
      }
      off = extSize;
    }

    let frames = 0;
    while (off < data.length) {
      if (data[off] === 0) break; // padding
      if (frames >= LIMITS.MAX_FRAMES) { pushWarn(ctx.warnings, 'ID3 frame cap (500) reached.'); break; }
      const hdrLen = major === 2 ? 6 : 10;
      if (off + hdrLen > data.length) break;
      const id = ascii(data, off, major === 2 ? 3 : 4);
      if (!/^[A-Z0-9]{3,4}$/.test(id)) break;
      const size = major === 2 ? readU24BE(data, off + 3)
        : major === 3 ? readU32BE(data, off + 4)
        : readSynchsafe(data, off + 4);
      if (size === 0 && off + hdrLen >= data.length) break;
      if (size < 0 || off + hdrLen + size > data.length) {
        if (!truncated) pushWarn(ctx.warnings, `Frame ${id} truncated or size invalid; stopped.`);
        break;
      }
      let payload = data.subarray(off + hdrLen, off + hdrLen + size);
      let skip = false;
      if (major === 3) {
        const f1 = data[off + 9];
        if (f1 & 0x80 || f1 & 0x40) { pushWarn(ctx.warnings, `Skipped compressed/encrypted frame ${id}.`); skip = true; }
        else if (f1 & 0x20) { if (payload.length < 1) skip = true; else payload = payload.subarray(1); }
      } else if (major === 4) {
        const f1 = data[off + 9];
        const frameUnsync = (f1 & 0x02) !== 0;
        if (globalUnsync || frameUnsync) payload = deUnsync(payload);
        let pOff = 0;
        if (f1 & 0x40) {
          if (pOff >= payload.length) skip = true;
          else pOff += 1;
        }
        if (f1 & 0x08 || f1 & 0x04) { pushWarn(ctx.warnings, `Skipped compressed/encrypted frame ${id}.`); skip = true; }
        if (!skip && (f1 & 0x01)) {
          if (pOff + 4 > payload.length) { pushWarn(ctx.warnings, `Truncated DLI in frame ${id}.`); skip = true; }
          else {
            const dli = readSynchsafe(payload, pOff);
            if (dli < 0) { pushWarn(ctx.warnings, `Invalid DLI in frame ${id}.`); skip = true; }
            else pOff += 4;
          }
        }
        if (!skip) payload = payload.subarray(pOff);
      }
      off += hdrLen + size;
      frames++;
      if (skip || payload.length === 0) continue;

      if (id === 'APIC' || id === 'PIC') {
        const enc = payload[0];
        let pos = 1, declMime = '';
        if (id === 'PIC') {
          if (payload.length < 6) continue;
          const fmt = ascii(payload, 1, 3).toUpperCase();
          declMime = fmt === 'JPG' ? 'image/jpeg' : fmt === 'PNG' ? 'image/png' : fmt === 'GIF' ? 'image/gif' : fmt;
          pos = 4;
        } else {
          const mTerm = findId3Terminator(payload, pos, 0);
          if (mTerm.end >= payload.length || mTerm.end - pos > 128) continue;
          declMime = ascii(payload, pos, mTerm.end - pos);
          pos = mTerm.next;
        }
        if (pos >= payload.length) continue;
        const picType = payload[pos++];
        const dTerm = findId3Terminator(payload, pos, enc);
        const desc = decodeId3String(payload.subarray(pos, dTerm.end), enc, ctx.warnings);
        const imgBytes = payload.subarray(dTerm.next);
        buildPictureRecord(imgBytes, declMime, picType, desc, ctx);
      } else if (id === 'USLT' || id === 'ULT') {
        if (payload.length < 5) continue;
        const enc = payload[0];
        const dTerm = findId3Terminator(payload, 4, enc);
        const rawLyrics = payload.subarray(dTerm.next);
        const limited = rawLyrics.length > LIMITS.MAX_LYRICS_TEXT_BYTES
          ? rawLyrics.subarray(0, LIMITS.MAX_LYRICS_TEXT_BYTES) : rawLyrics;
        if (rawLyrics.length > LIMITS.MAX_LYRICS_TEXT_BYTES) pushWarn(ctx.warnings, 'Embedded USLT lyrics truncated at 256 KiB.');
        const txt = decodeId3String(limited, enc, ctx.warnings, LIMITS.MAX_LYRICS_TEXT_BYTES);
        if (txt && !ctx.lyrics) ctx.lyrics = txt;
      } else if (id === 'TXXX' || id === 'TXX') {
        const enc = payload[0];
        const kTerm = findId3Terminator(payload, 1, enc);
        const k = decodeId3String(payload.subarray(1, kTerm.end), enc, ctx.warnings) || id;
        const v = decodeId3String(payload.subarray(kTerm.next), enc, ctx.warnings);
        pushTag(ctx, `TXXX:${k}`, v);
      } else if (id[0] === 'T') {
        const enc = payload[0];
        const v = decodeId3String(payload.subarray(1), enc, ctx.warnings);
        pushTag(ctx, id, v);
      } else if (id === 'COMM' || id === 'COM') {
        if (payload.length < 5) continue;
        const enc = payload[0];
        const dTerm = findId3Terminator(payload, 4, enc);
        const v = decodeId3String(payload.subarray(dTerm.next), enc, ctx.warnings);
        if (v) pushTag(ctx, 'COMMENT', v);
      }
    }
    return { physicalEnd: Math.min(physicalEnd, fullFileSize), rawEnd: physicalEnd, major, truncated };
  }

  function parseId3v1(tailBytes, ctx) {
    if (!tailBytes || tailBytes.length !== 128 || ascii(tailBytes, 0, 3) !== 'TAG') return false;
    ctx.tagVersions.push('ID3v1');
    const field = (s, e) => trimNuls(asciiDec.decode(tailBytes.subarray(s, e))).trim();
    const t = field(3, 33), a = field(33, 63), al = field(63, 93), y = field(93, 97);
    if (t) pushTag(ctx, 'ID3v1:Title', t);
    if (a) pushTag(ctx, 'ID3v1:Artist', a);
    if (al) pushTag(ctx, 'ID3v1:Album', al);
    if (y) pushTag(ctx, 'ID3v1:Year', y);
    if (tailBytes[125] === 0 && tailBytes[126] !== 0) pushTag(ctx, 'ID3v1:Track', String(tailBytes[126]));
    return true;
  }

  function parseMpegFrameHeader(b, o) {
    if (o + 4 > b.length) return null;
    if (b[o] !== 0xff || (b[o + 1] & 0xe0) !== 0xe0) return null;
    const verBits = (b[o + 1] >> 3) & 0x03;
    const layerBits = (b[o + 1] >> 1) & 0x03;
    const brIdx = (b[o + 2] >> 4) & 0x0f;
    const srIdx = (b[o + 2] >> 2) & 0x03;
    const pad = (b[o + 2] >> 1) & 0x01;
    const chMode = (b[o + 3] >> 6) & 0x03;
    if (verBits === 1 || layerBits === 0 || brIdx === 0 || brIdx === 15 || srIdx === 3) return null;
    const srTbl = verBits === 3 ? [44100, 48000, 32000] : verBits === 2 ? [22050, 24000, 16000] : [11025, 12000, 8000];
    const sr = srTbl[srIdx];
    const isL1 = layerBits === 3;
    const isL2 = layerBits === 2;
    let br = 0;
    if (verBits === 3) {
      const t = isL1 ? [0,32,64,96,128,160,192,224,256,288,320,352,384,416,448]
        : isL2 ? [0,32,48,56,64,80,96,112,128,160,192,224,256,320,384]
        : [0,32,40,48,56,64,80,96,112,128,160,192,224,256,320];
      br = t[brIdx];
    } else {
      const t = isL1 ? [0,32,48,56,64,80,96,112,128,144,160,176,192,224,256]
        : [0,8,16,24,32,40,48,56,64,80,96,112,128,144,160];
      br = t[brIdx];
    }
    const frameLen = isL1 ? (Math.floor(12 * br * 1000 / sr) + pad) * 4
      : Math.floor(((verBits === 3 || isL2) ? 144 : 72) * br * 1000 / sr + pad);
    if (frameLen < 24 || frameLen > 4096) return null;
    return {
      frameLen,
      sampleRate: sr,
      bitrateKbps: br,
      channels: chMode === 3 ? 1 : 2,
      layer: isL1 ? 'Layer I' : isL2 ? 'Layer II' : 'Layer III',
      version: verBits === 3 ? 'MPEG-1' : verBits === 2 ? 'MPEG-2' : 'MPEG-2.5',
    };
  }

  function findCorroboratedMpeg(bytes, startOff) {
    const end = Math.min(bytes.length - 4, startOff + LIMITS.MPEG_SCAN_BYTES);
    for (let i = Math.max(0, startOff); i < end; i++) {
      const h1 = parseMpegFrameHeader(bytes, i);
      if (!h1) continue;
      if (i + h1.frameLen + 4 <= bytes.length) {
        const h2 = parseMpegFrameHeader(bytes, i + h1.frameLen);
        if (h2 && h2.sampleRate === h1.sampleRate && h2.layer === h1.layer) return h1;
      }
    }
    return null;
  }

  function parseFlacPictureBlock(bytes, ctx) {
    if (bytes.length < 32) { pushWarn(ctx.warnings, 'Truncated FLAC PICTURE block.'); return; }
    let off = 0;
    const picType = readU32BE(bytes, off); off += 4;
    const mimeLen = readU32BE(bytes, off); off += 4;
    if (mimeLen > 1024 || off + mimeLen + 4 > bytes.length) { pushWarn(ctx.warnings, 'Invalid PICTURE MIME length.'); return; }
    const declMime = ascii(bytes, off, mimeLen); off += mimeLen;
    const descLen = readU32BE(bytes, off); off += 4;
    if (descLen > 16384 || off + descLen + 20 > bytes.length) { pushWarn(ctx.warnings, 'Invalid PICTURE description length.'); return; }
    const desc = safeDecodeUtf8(bytes.subarray(off, off + descLen), ctx.warnings, 'PICTURE desc'); off += descLen;
    off += 16; // width, height, depth, indexed colors (header sniff is authoritative)
    const dataLen = readU32BE(bytes, off); off += 4;
    if (off + dataLen > bytes.length) { pushWarn(ctx.warnings, 'Truncated PICTURE image payload.'); return; }
    if (dataLen > LIMITS.MAX_IMAGE_BYTES) {
      buildPictureRecord(new Uint8Array(0), declMime, picType, desc, ctx, dataLen);
      return;
    }
    buildPictureRecord(bytes.subarray(off, off + dataLen), declMime, picType, desc, ctx);
  }

  function parseVorbisComment(bytes, startOff, ctx) {
    let off = startOff;
    if (off + 4 > bytes.length) { pushWarn(ctx.warnings, 'Truncated Vorbis comment header.'); return; }
    const vendorLen = readU32LE(bytes, off); off += 4;
    if (vendorLen > LIMITS.MAX_TEXT_BYTES || off + vendorLen + 4 > bytes.length) {
      pushWarn(ctx.warnings, 'Invalid or oversized Vorbis vendor string.');
      return;
    }
    off += vendorLen;
    const count = readU32LE(bytes, off); off += 4;
    const limit = Math.min(count, LIMITS.MAX_COMMENTS + 32);
    if (count > limit) pushWarn(ctx.warnings, `Vorbis comment count (${count}) capped at ${limit}.`);
    for (let i = 0; i < limit; i++) {
      if (off + 4 > bytes.length) { pushWarn(ctx.warnings, 'Truncated Vorbis comment entry.'); break; }
      const entryLen = readU32LE(bytes, off); off += 4;
      if (off + entryLen > bytes.length) { pushWarn(ctx.warnings, 'Truncated Vorbis comment payload.'); break; }
      const eqPos = bytes.subarray(off, Math.min(bytes.length, off + Math.min(entryLen, 1024))).indexOf(0x3d);
      if (eqPos <= 0) { off += entryLen; continue; }
      const key = ascii(bytes, off, eqPos).toUpperCase();
      const valBytes = bytes.subarray(off + eqPos + 1, off + entryLen);
      off += entryLen;
      if (key === 'METADATA_BLOCK_PICTURE') {
        if (valBytes.length > LIMITS.MAX_B64_CHARS) { pushWarn(ctx.warnings, 'METADATA_BLOCK_PICTURE exceeded base64 limit.'); continue; }
        const dec = decodeBase64Strict(asciiDec.decode(valBytes));
        if (dec.error) pushWarn(ctx.warnings, `Invalid METADATA_BLOCK_PICTURE (${dec.error}).`);
        else parseFlacPictureBlock(dec.bytes, ctx);
      } else if (key === 'COVERART') {
        if (valBytes.length > LIMITS.MAX_B64_CHARS) { pushWarn(ctx.warnings, 'COVERART exceeded base64 limit.'); continue; }
        const dec = decodeBase64Strict(asciiDec.decode(valBytes));
        if (dec.error) pushWarn(ctx.warnings, `Invalid COVERART (${dec.error}).`);
        else buildPictureRecord(dec.bytes, 'image/*', 3, 'Legacy COVERART', ctx);
      } else if (key === 'LYRICS' || key === 'UNSYNCEDLYRICS') {
        const cap = valBytes.length > LIMITS.MAX_LYRICS_TEXT_BYTES ? valBytes.subarray(0, LIMITS.MAX_LYRICS_TEXT_BYTES) : valBytes;
        const txt = safeDecodeUtf8(cap, ctx.warnings, key, LIMITS.MAX_LYRICS_TEXT_BYTES);
        if (txt && !ctx.lyrics) ctx.lyrics = txt;
      } else {
        pushTag(ctx, key, safeDecodeUtf8(valBytes, ctx.warnings, key));
      }
    }
  }

  async function parseFlac(readSlice, fileSize, startOff, ctx, checkAlive) {
    let off = startOff + 4;
    let budget = LIMITS.MAX_TAG_BYTES;
    let blocks = 0;
    let last = false;
    while (!last && off + 4 <= fileSize && blocks < LIMITS.MAX_FLAC_BLOCKS) {
      if (checkAlive && !checkAlive()) return { aborted: true };
      const hdr = await readSlice(off, 4);
      if (checkAlive && !checkAlive()) return { aborted: true };
      if (hdr.length < 4) break;
      last = (hdr[0] & 0x80) !== 0;
      const bType = hdr[0] & 0x7f;
      const bLen = readU24BE(hdr, 1);
      off += 4;
      blocks++;
      if (bLen + 4 > budget || off + bLen > fileSize) {
        pushWarn(ctx.warnings, `FLAC metadata block ${bType} exceeds budget or file bounds; stopped.`);
        break;
      }
      budget -= 4;
      if (bType === 0) {
        if (blocks > 1 || ctx.codec === 'FLAC') {
          pushWarn(ctx.warnings, 'Ignored duplicate or out-of-order FLAC STREAMINFO block.');
        } else if (bLen !== 34) { pushWarn(ctx.warnings, `Invalid FLAC STREAMINFO length (${bLen}).`); }
        else {
          const si = await readSlice(off, 34);
          if (checkAlive && !checkAlive()) return { aborted: true };
          if (si.length === 34) {
            const sr = (si[10] << 12) | (si[11] << 4) | (si[12] >> 4);
            const ch = ((si[12] >> 1) & 0x07) + 1;
            const bps = (((si[12] & 0x01) << 4) | (si[13] >> 4)) + 1;
            // Extract 36-bit total samples safely without 32-bit bitwise truncation.
            const totalHi = si[13] & 0x0f;
            const totalLo = readU32BE(si, 14);
            const totalSamples = totalHi * 4294967296 + totalLo;
            ctx.codec = 'FLAC';
            ctx.sampleRate = sr || null;
            ctx.channels = ch || null;
            ctx.bitDepth = bps || null;
            ctx.durationSec = sr > 0 && totalSamples > 0 ? totalSamples / sr : null;
          }
        }
      } else if (bType === 4) {
        const vb = await readSlice(off, bLen);
        if (checkAlive && !checkAlive()) return { aborted: true };
        if (vb.length === bLen) parseVorbisComment(vb, 0, ctx);
      } else if (bType === 6) {
        if (bLen <= LIMITS.MAX_IMAGE_BYTES + 65536) {
          const pb = await readSlice(off, bLen);
          if (checkAlive && !checkAlive()) return { aborted: true };
          if (pb.length === bLen) parseFlacPictureBlock(pb, ctx);
        } else {
          pushWarn(ctx.warnings, `FLAC PICTURE block skipped (${bLen} B > limit).`);
        }
      }
      budget -= bLen;
      off += bLen;
    }
    if (blocks >= LIMITS.MAX_FLAC_BLOCKS && !last) pushWarn(ctx.warnings, 'FLAC block count cap (256) reached.');
    return { aborted: false };
  }

  async function parseOgg(readSlice, fileSize, ctx, checkAlive) {
    let off = 0, pages = 0, budget = LIMITS.MAX_TAG_BYTES;
    let buf = new Uint8Array(0), bufStart = 0;
    const streams = new Map();
    const ensure = async (pos, need) => {
      if (pos >= bufStart && pos + need <= bufStart + buf.length) return buf.subarray(pos - bufStart, pos - bufStart + need);
      if (pos >= fileSize || pos + need > fileSize) return null;
      const chunkLen = Math.min(Math.max(need, LIMITS.MAX_OGG_CHUNK), fileSize - pos);
      if (chunkLen < need) return null;
      const chunk = await readSlice(pos, chunkLen);
      if (checkAlive && !checkAlive()) return 'ABORT';
      buf = chunk; bufStart = pos;
      return chunk.length >= need ? chunk.subarray(0, need) : null;
    };
    while (off + 27 <= fileSize && pages < LIMITS.MAX_OGG_PAGES && budget >= 27) {
      if (checkAlive && !checkAlive()) return { aborted: true };
      const hdr = await ensure(off, 27);
      if (hdr === 'ABORT') return { aborted: true };
      if (!hdr || ascii(hdr, 0, 4) !== 'OggS' || hdr[4] !== 0) break;
      const hType = hdr[5];
      const serial = readU32LE(hdr, 14);
      const seqNo = readU32LE(hdr, 18);
      const segCount = hdr[26];
      if (27 + segCount > budget || off + 27 + segCount > fileSize) {
        pushWarn(ctx.warnings, 'Ogg page header exceeded bounded 16 MiB read budget.');
        break;
      }
      const lace = await ensure(off + 27, segCount);
      if (lace === 'ABORT') return { aborted: true };
      if (!lace) break;
      let dataLen = 0;
      for (let i = 0; i < segCount; i++) dataLen += lace[i];
      const pageBytes = 27 + segCount + dataLen;
      if (pageBytes > budget || off + pageBytes > fileSize) {
        pushWarn(ctx.warnings, 'Ogg page exceeded bounded 16 MiB read budget.');
        break;
      }
      const pData = await ensure(off + 27 + segCount, dataLen);
      if (pData === 'ABORT') return { aborted: true };
      if (!pData) break;
      off += pageBytes;
      budget -= pageBytes;
      pages++;

      let st = streams.get(serial);
      if (!st) {
        if (streams.size >= 8) continue;
        st = { seq: seqNo, parts: [], partBytes: 0, headerDone: false, commentsDone: false, kind: null, cont: false, discard: false };
        streams.set(serial, st);
      } else if (((st.seq + 1) >>> 0) !== seqNo) {
        pushWarn(ctx.warnings, 'Ogg page sequence gap detected; incomplete packet discarded.');
        st.parts = []; st.partBytes = 0; st.cont = false; st.discard = true;
      }
      st.seq = seqNo;
      const isCont = (hType & 0x01) !== 0;
      if (isCont && !st.cont) { st.parts = []; st.partBytes = 0; st.discard = true; }
      if (!isCont && (st.cont || st.discard)) { st.parts = []; st.partBytes = 0; st.cont = false; st.discard = false; }

      let dOff = 0;
      let packetEnded = false;
      for (let i = 0; i < segCount; i++) {
        const sLen = lace[i];
        const seg = pData.subarray(dOff, dOff + sLen);
        dOff += sLen;
        if (st.discard) {
          if (sLen < 255) { st.discard = false; packetEnded = true; }
          continue;
        }
        if (st.partBytes + sLen > LIMITS.MAX_OGG_PACKET) {
          pushWarn(ctx.warnings, 'Ogg packet exceeded limit; discarded.');
          st.parts = []; st.partBytes = 0; st.cont = false;
          if (sLen < 255) { st.discard = false; packetEnded = true; }
          else { st.discard = true; packetEnded = false; }
          continue;
        }
        if (sLen > 0) { st.parts.push(new Uint8Array(seg)); st.partBytes += sLen; }
        if (sLen < 255) {
          const pkt = new Uint8Array(st.partBytes);
          let w = 0;
          for (const part of st.parts) { pkt.set(part, w); w += part.length; }
          st.parts = []; st.partBytes = 0; st.cont = false;
          packetEnded = true;
          if (!st.headerDone) {
            st.headerDone = true;
            if (pkt.length >= 30 && pkt[0] === 0x01 && ascii(pkt, 1, 6) === 'vorbis') {
              st.kind = 'vorbis'; ctx.codec = 'Vorbis';
              ctx.channels = pkt[11] || null; ctx.sampleRate = readU32LE(pkt, 12) || null;
            } else if (pkt.length >= 19 && ascii(pkt, 0, 8) === 'OpusHead') {
              st.kind = 'opus'; ctx.codec = 'Opus';
              ctx.channels = pkt[9] || null; ctx.sampleRate = 48000;
            }
          } else if (!st.commentsDone) {
            st.commentsDone = true;
            if (st.kind === 'vorbis' && pkt.length >= 7 && pkt[0] === 0x03 && ascii(pkt, 1, 6) === 'vorbis') {
              parseVorbisComment(pkt, 7, ctx);
            } else if (st.kind === 'opus' && pkt.length >= 8 && ascii(pkt, 0, 8) === 'OpusTags') {
              parseVorbisComment(pkt, 8, ctx);
            }
          }
        } else {
          st.cont = true;
          packetEnded = false;
        }
      }
      if (!packetEnded && st.parts.length > 0) st.cont = true;
      let allDone = streams.size > 0;
      for (const s of streams.values()) { if (!s.commentsDone) allDone = false; }
      if (allDone) break;
    }
    if (pages >= LIMITS.MAX_OGG_PAGES) pushWarn(ctx.warnings, 'Ogg page cap (4096) reached.');
    return { aborted: false };
  }

  function parseLrc(bytes, encMode, ctx) {
    if (bytes.length > LIMITS.MAX_LRC_BYTES) {
      return { error: 'LRC_TOO_LARGE' };
    }
    const probeLen = Math.min(bytes.length, 2048);
    if (!(bytes.length >= 2 && ((bytes[0] === 0xff && bytes[1] === 0xfe) || (bytes[0] === 0xfe && bytes[1] === 0xff)))) {
      for (let i = 0; i < probeLen; i++) {
        if (bytes[i] === 0x00) return { error: 'BINARY_NOT_LRC' };
      }
    }
    const head4 = ascii(bytes, 0, Math.min(4, bytes.length));
    if (head4.startsWith('ID3') || head4 === 'fLaC' || head4 === 'OggS') {
      return { error: 'BINARY_NOT_LRC' };
    }
    const dec = decodeTextBytes(bytes, encMode === 'auto' ? 'auto-text' : encMode, ctx.warnings);
    if (dec.error) return { error: dec.error };

    const hasCrlf = dec.text.includes('\r\n');
    const hasLf = /(^|[^\r])\n/.test(dec.text);
    if (hasCrlf && hasLf) pushWarn(ctx.warnings, 'Mixed CRLF and LF line endings in .lrc.');

    const lines = dec.text.split(/\r\n|\r|\n/);
    if (lines.length > LIMITS.MAX_LRC_LINES) {
      pushWarn(ctx.warnings, `LRC line count capped at ${LIMITS.MAX_LRC_LINES} (total ${lines.length}).`);
    }
    const maxLine = Math.min(lines.length, LIMITS.MAX_LRC_LINES);
    const metaRe = /^\s*\[([a-z]{2,8}):([^\]]*)\]\s*$/i;
    const tagRe = /\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]/g;
    const rows = [];
    const rawEvents = [];
    let totalRows = 0, events = 0, invalidCount = 0, outOfOrderCount = 0, duplicateCount = 0;
    let emptyLines = 0, offsetMs = 0;
    let hasAr = false, hasTi = false;

    for (let i = 0; i < maxLine; i++) {
      const line = lines[i];
      if (!line.trim()) continue;
      const mm = metaRe.exec(line);
      if (mm) {
        const k = mm[1].toLowerCase();
        const v = mm[2].trim();
        if (!/^\d+$/.test(k)) {
          if (k === 'ar') hasAr = !!v;
          if (k === 'ti') hasTi = !!v;
          if (k === 'offset') {
            const n = /^[+-]?\d+$/.test(v) ? Number(v) : NaN;
            if (!Number.isSafeInteger(n) || Math.abs(n) > 3600000) {
              invalidCount++;
              pushWarn(ctx.warnings, `Line ${i + 1}: invalid [offset:${v}].`);
            } else {
              offsetMs = n;
            }
          }
          if (k === 'length' && !/^\d{1,3}:[0-5]\d$/.test(v)) {
            invalidCount++;
            pushWarn(ctx.warnings, `Line ${i + 1}: invalid [length:${v}].`);
          }
          pushTag(ctx, `LRC:${k}`, v);
          continue;
        }
      }
      tagRe.lastIndex = 0;
      const stamps = [];
      let m, capped = false;
      while ((m = tagRe.exec(line)) !== null) {
        if (stamps.length >= LIMITS.MAX_LRC_TS_PER_LINE) {
          capped = true;
          pushWarn(ctx.warnings, `Line ${i + 1}: too many timestamps on one line; capped.`);
          break;
        }
        stamps.push(m);
      }
      if (!stamps.length) {
        if (/^\s*\[[^\]]*\]/.test(line)) {
          invalidCount++;
          pushWarn(ctx.warnings, `Line ${i + 1}: malformed timestamp or tag.`);
        }
        continue;
      }
      let lyricText = line.slice(stamps[stamps.length - 1].index + stamps[stamps.length - 1][0].length);
      if (capped) lyricText = lyricText.replace(/^(?:\s*\[\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?\])+/, '');
      lyricText = lyricText.trim();
      if (/^\[[^\]]*\]/.test(lyricText)) {
        invalidCount++;
        pushWarn(ctx.warnings, `Line ${i + 1}: unexpected bracketed tag after timestamp.`);
      }
      if (!lyricText) emptyLines++;
      for (const sm of stamps) {
        if (events >= LIMITS.MAX_LRC_EVENTS) {
          pushWarn(ctx.warnings, `LRC event cap (${LIMITS.MAX_LRC_EVENTS}) reached.`);
          break;
        }
        events++;
        totalRows++;
        const mins = Number(sm[1]);
        const secs = Number(sm[2]);
        const fracRaw = sm[3] || '';
        const fracMs = fracRaw ? Number(fracRaw.padEnd(3, '0').slice(0, 3)) : 0;
        const rawMs = mins * 60000 + secs * 1000 + fracMs;
        const invalid = !Number.isSafeInteger(rawMs) || secs >= 60 || mins > 999;
        rawEvents.push({ rawTs: sm[0], rawMs, invalid, text: lyricText.slice(0, 512), empty: !lyricText });
      }
    }
    // Second pass: apply global [offset:] uniformly (positive offset = show lyrics earlier).
    const seenMs = new Set();
    let lastMs = -1;
    for (const ev of rawEvents) {
      const issues = [];
      let ms = ev.rawMs;
      if (ev.invalid) {
        issues.push('invalid_ts');
        invalidCount++;
      } else {
        if (offsetMs) ms = Math.max(0, ms - offsetMs);
        if (seenMs.has(ms)) { issues.push('duplicate_ts'); duplicateCount++; }
        else seenMs.add(ms);
        if (lastMs !== -1 && ms < lastMs) { issues.push('out_of_order'); outOfOrderCount++; }
        lastMs = ms;
      }
      if (ev.empty) issues.push('empty_line');
      if (rows.length < LIMITS.MAX_LRC_DISPLAY) {
        rows.push({ rawTs: ev.rawTs, ms: ev.invalid ? null : ms, text: ev.text, issues });
      }
    }
    if (!hasAr) pushWarn(ctx.warnings, 'Missing [ar:] artist metadata tag.');
    if (!hasTi) pushWarn(ctx.warnings, 'Missing [ti:] title metadata tag.');
    if (emptyLines > 0) pushWarn(ctx.warnings, `${emptyLines} empty lyric line(s) found.`);
    if (outOfOrderCount > 0) pushWarn(ctx.warnings, `${outOfOrderCount} out-of-order timestamp(s) detected.`);
    if (duplicateCount > 0) pushWarn(ctx.warnings, `${duplicateCount} duplicate timestamp(s) detected.`);
    return {
      encoding: dec.encoding,
      guess: !!dec.guess,
      offsetMs,
      events,
      invalidCount,
      outOfOrderCount,
      duplicateCount,
      emptyLines,
      totalRows,
      rows,
    };
  }

  function hasTextBom(bytes) {
    if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) return true;
    if (bytes.length >= 2 && ((bytes[0] === 0xff && bytes[1] === 0xfe) || (bytes[0] === 0xfe && bytes[1] === 0xff))) return true;
    return false;
  }

  async function inspectBlob(blob, opts) {
    const options = opts || {};
    const fileName = String(options.fileName || (blob && blob.name) || 'file');
    const isAlive = typeof options.isAlive === 'function' ? options.isAlive : () => true;
    const fileSize = blob && typeof blob.size === 'number' ? blob.size : 0;
    if (!blob || typeof blob.slice !== 'function' || fileSize <= 0) return { error: 'EMPTY_FILE' };

    const readSlice = async (start, len) => {
      const s = Math.max(0, start);
      const e = Math.min(fileSize, s + Math.max(0, len));
      if (e <= s) return new Uint8Array(0);
      const ab = await blob.slice(s, e).arrayBuffer();
      return new Uint8Array(ab);
    };

    const ctx = {
      format: 'UNKNOWN',
      fileSize,
      codec: null,
      sampleRate: null,
      channels: null,
      bitDepth: null,
      durationSec: null,
      tagVersions: [],
      tags: [],
      tagTotal: 0,
      tagsCapped: false,
      pictures: [],
      totalImageBytes: 0,
      previewCount: 0,
      previewPixels: 0,
      lyrics: '',
      lrc: null,
      warnings: [],
    };

    const head = await readSlice(0, Math.min(64, fileSize));
    if (!isAlive()) return { aborted: true };
    const sig4 = ascii(head, 0, Math.min(4, head.length));

    // Strong container magic wins over filename extension.
    if (sig4 === 'fLaC') {
      ctx.format = 'FLAC';
      const r = await parseFlac(readSlice, fileSize, 0, ctx, isAlive);
      if (r.aborted) return { aborted: true };
      return ctx;
    }
    if (sig4 === 'OggS') {
      ctx.format = 'OGG';
      const r = await parseOgg(readSlice, fileSize, ctx, isAlive);
      if (r.aborted) return { aborted: true };
      return ctx;
    }
    if (sig4.startsWith('ID3') && head.length >= 10) {
      const tagSize = readSynchsafe(head, 6);
      const hasFooter = head[3] === 4 && (head[5] & 0x10) !== 0;
      const want = tagSize >= 0 ? Math.min(fileSize, LIMITS.MAX_TAG_BYTES, 10 + tagSize + (hasFooter ? 10 : 0)) : Math.min(fileSize, 64);
      const body = await readSlice(0, want);
      if (!isAlive()) return { aborted: true };
      const id3 = parseId3v2(head, body, fileSize, ctx);
      if (id3 && id3.physicalEnd < fileSize) {
        const probe = await readSlice(id3.physicalEnd, Math.min(64, fileSize - id3.physicalEnd));
        if (!isAlive()) return { aborted: true };
        if (ascii(probe, 0, Math.min(4, probe.length)) === 'fLaC') {
          ctx.format = 'FLAC';
          const r = await parseFlac(readSlice, fileSize, id3.physicalEnd, ctx, isAlive);
          if (r.aborted) return { aborted: true };
          return ctx;
        }
      }
      let hasMpeg = false;
      if (id3 && !id3.truncated && id3.physicalEnd < fileSize) {
        const mpegBuf = await readSlice(id3.physicalEnd, Math.min(LIMITS.MPEG_SCAN_BYTES, fileSize - id3.physicalEnd));
        if (!isAlive()) return { aborted: true };
        const m = findCorroboratedMpeg(mpegBuf, 0);
        if (m) {
          hasMpeg = true;
          ctx.codec = `${m.version} ${m.layer} (${m.bitrateKbps} kbps)`;
          ctx.sampleRate = m.sampleRate;
          ctx.channels = m.channels;
        }
      }
      let hasV1 = false;
      if (fileSize >= 128) {
        const tail = await readSlice(fileSize - 128, 128);
        if (!isAlive()) return { aborted: true };
        hasV1 = parseId3v1(tail, ctx);
      }
      if (hasMpeg || hasV1) {
        ctx.format = 'MP3';
      } else {
        ctx.format = 'ID3';
        pushWarn(ctx.warnings, 'ID3 tag found without corroborated MPEG audio sync.');
      }
      return ctx;
    }

    // Check text BOM / .lrc before weak MPEG sync (UTF-16LE BOM 0xFF 0xFE matches 0xFFE0).
    if (/\.lrc$/i.test(fileName) || hasTextBom(head)) {
      if (fileSize > LIMITS.MAX_LRC_BYTES) return { error: 'LRC_TOO_LARGE' };
      const raw = await readSlice(0, fileSize);
      if (!isAlive()) return { aborted: true };
      const lrc = parseLrc(raw, options.lrcEncoding || 'auto', ctx);
      if (lrc.error) return { error: lrc.error };
      ctx.format = 'LRC';
      ctx.lrc = lrc;
      return ctx;
    }

    // Corroborated MPEG sync fallback or trailing ID3v1-only MP3.
    const mpegProbe = await readSlice(0, Math.min(LIMITS.MPEG_SCAN_BYTES, fileSize));
    if (!isAlive()) return { aborted: true };
    const m = findCorroboratedMpeg(mpegProbe, 0);
    const tail = fileSize >= 128 ? await readSlice(fileSize - 128, 128) : new Uint8Array(0);
    if (!isAlive()) return { aborted: true };
    const hasV1 = parseId3v1(tail, ctx);
    if (m || hasV1) {
      ctx.format = 'MP3';
      if (m) {
        ctx.codec = `${m.version} ${m.layer} (${m.bitrateKbps} kbps)`;
        ctx.sampleRate = m.sampleRate;
        ctx.channels = m.channels;
      } else {
        pushWarn(ctx.warnings, 'No corroborated MPEG audio sync in header; showing ID3v1 only.');
      }
      return ctx;
    }
    return { error: 'UNSUPPORTED_FORMAT' };
  }

  return {
    LIMITS,
    readSynchsafe,
    deUnsync,
    sniffImage,
    decodeBase64Strict,
    encodeBase64Chunked,
    parseLrc,
    inspectBlob,
  };
});
