/* TuneArk browser-local playlist converter & deduplicator.
 * Pure, dependency-free, zero network I/O. Safe in Browser and Node.js.
 */
(function (root) {
  "use strict";

  var MAX_BYTES = 5 * 1024 * 1024;
  var MAX_TRACKS = 50000;
  var MAX_LINE_CHARS = 65536;
  var MAX_XML_DEPTH = 16;
  var MAX_XML_NODES = 250000;
  var MAX_FIELD_CHARS = 4096;

  function makeError(code, message) {
    var err = new Error(message);
    err.code = code;
    return err;
  }

  function sanitizeLineField(value) {
    var s = value == null ? "" : String(value);
    s = s.replace(/[\r\n\u2028\u2029\x00-\x08\x0B\x0C\x0E-\x1F\x7F]+/g, " ");
    s = s.replace(/\t+/g, " ").trim();
    return s.length > MAX_FIELD_CHARS ? s.slice(0, MAX_FIELD_CHARS) : s;
  }

  function escapeXml(value) {
    var s = value == null ? "" : String(value);
    s = s.replace(/[\x00-\x08\x0B\x0C\x0E-\x1F\uFFFE\uFFFF]/g, "");
    if (s.length > MAX_FIELD_CHARS) s = s.slice(0, MAX_FIELD_CHARS);
    return s
      .replace(/&/g, "&amp;")
      .replace(/</g, "&lt;")
      .replace(/>/g, "&gt;")
      .replace(/"/g, "&quot;")
      .replace(/'/g, "&apos;");
  }

  function decodeBytes(input, mode) {
    var bytes = input instanceof Uint8Array ? input : new Uint8Array(input);
    if (bytes.byteLength > MAX_BYTES) {
      throw makeError("FILE_TOO_LARGE", "File exceeds 5 MiB limit (" + bytes.byteLength + " bytes).");
    }
    var encMode = (mode || "auto").toLowerCase();
    if (encMode === "utf-8") {
      var u8 = bytes;
      if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
        u8 = bytes.subarray(3);
      }
      try {
        return { text: new TextDecoder("utf-8", { fatal: true }).decode(u8), encoding: "utf-8", isGuess: false };
      } catch (_e) {
        throw makeError("INVALID_ENCODING", "File is not valid UTF-8. Try Windows-1251 or Auto.");
      }
    }
    if (encMode === "windows-1251") {
      try {
        return { text: new TextDecoder("windows-1251", { fatal: true }).decode(bytes), encoding: "windows-1251", isGuess: false };
      } catch (_e) {
        throw makeError("INVALID_ENCODING", "File could not be decoded as Windows-1251.");
      }
    }
    if (bytes.length >= 3 && bytes[0] === 0xef && bytes[1] === 0xbb && bytes[2] === 0xbf) {
      try {
        return { text: new TextDecoder("utf-8", { fatal: true }).decode(bytes.subarray(3)), encoding: "utf-8-bom", isGuess: false };
      } catch (_e) {
        throw makeError("INVALID_ENCODING", "UTF-8 BOM present but bytes are invalid UTF-8.");
      }
    }
    if (bytes.length >= 2 && bytes[0] === 0xff && bytes[1] === 0xfe) {
      try {
        return { text: new TextDecoder("utf-16le", { fatal: true }).decode(bytes.subarray(2)), encoding: "utf-16le", isGuess: false };
      } catch (_e) {
        throw makeError("INVALID_ENCODING", "Invalid UTF-16LE byte sequence.");
      }
    }
    if (bytes.length >= 2 && bytes[0] === 0xfe && bytes[1] === 0xff) {
      try {
        return { text: new TextDecoder("utf-16be", { fatal: true }).decode(bytes.subarray(2)), encoding: "utf-16be", isGuess: false };
      } catch (_e) {
        throw makeError("INVALID_ENCODING", "Invalid UTF-16BE byte sequence.");
      }
    }
    try {
      return { text: new TextDecoder("utf-8", { fatal: true }).decode(bytes), encoding: "utf-8", isGuess: false };
    } catch (_e) {
      try {
        return { text: new TextDecoder("windows-1251", { fatal: true }).decode(bytes), encoding: "windows-1251", isGuess: true };
      } catch (_e2) {
        throw makeError("INVALID_ENCODING", "Unsupported text encoding. Choose UTF-8 or Windows-1251 manually.");
      }
    }
  }

  function splitLinesSafe(text) {
    var src = String(text || "");
    if (src.charCodeAt(0) === 0xfeff) src = src.slice(1);
    var lines = src.split(/\r\n|\r|\n/);
    for (var i = 0; i < lines.length; i++) {
      if (lines[i].length > MAX_LINE_CHARS) {
        throw makeError("LINE_TOO_LONG", "Line " + (i + 1) + " exceeds " + MAX_LINE_CHARS + " characters.");
      }
    }
    return lines;
  }

  function isHlsManifest(lines) {
    for (var i = 0; i < lines.length; i++) {
      var trimmed = lines[i].trimStart();
      if (/^#EXT-X-/i.test(trimmed)) return true;
    }
    return false;
  }

  function splitArtistTitle(raw) {
    var s = sanitizeLineField(raw);
    if (!s) return { artist: "", title: "" };
    var match = s.match(/^(.+?)\s+(?:[-–—])\s+(.+)$/);
    if (match) return { artist: match[1].trim(), title: match[2].trim() };
    return { artist: "", title: s };
  }

  function isPathLike(line) {
    return /^[a-z][a-z0-9+.-]*:\/\//i.test(line) ||
      /[\\/]/.test(line) ||
      /^[a-z]:/i.test(line) ||
      /\.(mp3|m4a|flac|wav|ogg|opus|aac|alac|wma|ape|wv)$/i.test(line);
  }

  function detectFormat(text, filename, lines) {
    var ext = String(filename || "").toLowerCase().match(/\.([a-z0-9]+)$/);
    var e = ext ? ext[1] : "";
    if (e === "xspf") return "xspf";
    if (e === "pls") return "pls";
    if (e === "m3u8" || e === "m3u") return e;
    var first = "";
    for (var i = 0; i < lines.length; i++) {
      var t = lines[i].trim();
      if (t) { first = t; break; }
    }
    if (/^<\?xml/i.test(first) || /^<(?:\w+:)?playlist\b/i.test(first)) return "xspf";
    if (/^\[playlist\]$/i.test(first)) return "pls";
    if (/^#EXTM3U\b/i.test(first) || /^#EXTINF:/i.test(first)) return "m3u8";
    if (e === "txt") return "txt";
    return "txt";
  }

  function pushTrack(out, track) {
    if (out.length >= MAX_TRACKS) {
      throw makeError("TOO_MANY_TRACKS", "Playlist exceeds maximum of " + MAX_TRACKS + " tracks.");
    }
    out.push({
      location: sanitizeLineField(track.location),
      artist: sanitizeLineField(track.artist),
      title: sanitizeLineField(track.title),
      album: sanitizeLineField(track.album),
      duration: Number.isFinite(track.duration) && track.duration >= 0 ? Math.round(track.duration) : -1
    });
  }

  function parseM3u(lines) {
    var tracks = [];
    var warnings = [];
    var pending = null;
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].trim();
      if (!line) continue;
      if (/^#EXTINF:/i.test(line)) {
        if (pending) {
          warnings.push("Consecutive #EXTINF directive without track path ignored.");
        }
        var rest = line.slice(8);
        var commaIdx = rest.indexOf(",");
        var durRaw = commaIdx >= 0 ? rest.slice(0, commaIdx).trim() : rest.trim();
        var durToken = durRaw.split(/\s+/)[0];
        var durNum = Number(durToken);
        var display = commaIdx >= 0 ? rest.slice(commaIdx + 1).trim() : "";
        var split = splitArtistTitle(display);
        pending = {
          duration: Number.isFinite(durNum) && durNum >= 0 ? durNum : -1,
          artist: split.artist,
          title: split.title
        };
        continue;
      }
      if (line.charAt(0) === "#") {
        continue;
      }
      pushTrack(tracks, {
        location: line,
        artist: pending ? pending.artist : "",
        title: pending ? pending.title : "",
        album: "",
        duration: pending ? pending.duration : -1
      });
      pending = null;
    }
    if (pending) {
      warnings.push("Trailing #EXTINF directive without track path was ignored.");
    }
    return { tracks: tracks, warnings: warnings };
  }

  function parsePls(lines) {
    var entries = Object.create(null);
    var warnings = [];
    var declared = null;
    var version = null;
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].trim();
      if (!line || line.charAt(0) === ";" || line.charAt(0) === "#") continue;
      if (/^\[playlist\]$/i.test(line)) continue;
      var eq = line.indexOf("=");
      if (eq <= 0) continue;
      var key = line.slice(0, eq).trim().toLowerCase();
      var val = line.slice(eq + 1).trim();
      if (key === "numberofentries") {
        declared = parseInt(val, 10);
        continue;
      }
      if (key === "version") {
        version = val;
        continue;
      }
      var m = key.match(/^(file|title|length)(\d+)$/);
      if (!m) continue;
      var field = m[1];
      var idx = m[2];
      if (!entries[idx]) {
        entries[idx] = { index: Number(idx), file: null, title: null, length: -1 };
      }
      if (field === "file") {
        if (!val) {
          warnings.push("Empty File" + idx + " entry ignored.");
        } else if (entries[idx].file !== null) {
          warnings.push("Duplicate File" + idx + " entry ignored; kept first value.");
        } else {
          entries[idx].file = val;
        }
      } else if (field === "title") {
        if (entries[idx].title === null) entries[idx].title = val;
      } else if (field === "length") {
        var len = Number(val);
        if (entries[idx].length < 0 && Number.isFinite(len) && len >= 0) {
          entries[idx].length = len;
        }
      }
    }
    if (version !== null && version !== "2") {
      warnings.push("PLS Version=" + sanitizeLineField(version) + " (expected 2).");
    }
    var keys = Object.keys(entries).sort(function (a, b) {
      return Number(a) - Number(b);
    });
    var tracks = [];
    for (var k = 0; k < keys.length; k++) {
      var e = entries[keys[k]];
      if (!e.file) continue;
      var split = splitArtistTitle(e.title || "");
      pushTrack(tracks, {
        location: e.file,
        artist: split.artist,
        title: split.title,
        album: "",
        duration: e.length
      });
    }
    if (declared !== null && Number.isFinite(declared) && declared !== tracks.length) {
      warnings.push("PLS NumberOfEntries=" + declared + " differs from parsed tracks (" + tracks.length + ").");
    }
    return { tracks: tracks, warnings: warnings };
  }

  function decodeXmlEntities(raw) {
    return raw.replace(/&(#x[0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos);/g, function (_m, ent) {
      if (ent === "amp") return "&";
      if (ent === "lt") return "<";
      if (ent === "gt") return ">";
      if (ent === "quot") return "\"";
      if (ent === "apos") return "'";
      var cp = ent.charAt(1) === "x" ? parseInt(ent.slice(2), 16) : parseInt(ent.slice(1), 10);
      if (!Number.isFinite(cp) || cp < 0 || cp > 0x10ffff || (cp >= 0xd800 && cp <= 0xdfff)) {
        throw makeError("INVALID_XML", "Invalid numeric XML character reference.");
      }
      if ((cp < 0x20 && cp !== 0x09 && cp !== 0x0a && cp !== 0x0d) || cp === 0xfffe || cp === 0xffff) {
        throw makeError("INVALID_XML", "Forbidden control character in XML entity.");
      }
      return String.fromCodePoint(cp);
    });
  }

  function localXmlName(tag) {
    var colon = tag.indexOf(":");
    return colon >= 0 ? tag.slice(colon + 1).toLowerCase() : tag.toLowerCase();
  }

  function findTagEnd(src, startIdx) {
    var quote = "";
    for (var i = startIdx; i < src.length; i++) {
      var ch = src.charAt(i);
      if (quote) {
        if (ch === quote) quote = "";
      } else if (ch === "\"" || ch === "'") {
        quote = ch;
      } else if (ch === ">") {
        return i;
      }
    }
    return -1;
  }

  function parseXspf(text) {
    var src = String(text || "");
    if (src.charCodeAt(0) === 0xfeff) src = src.slice(1);
    if (/<!\s*DOCTYPE\b/i.test(src) || /<!\s*ENTITY\b/i.test(src) || /<\?\s*xml-stylesheet\b/i.test(src)) {
      throw makeError("FORBIDDEN_XML_CONSTRUCT", "XML DTD, ENTITY, or xml-stylesheet declarations are rejected.");
    }
    var tracks = [];
    var warnings = [];
    var stack = [];
    var currentTrack = null;
    var activeField = "";
    var activeText = "";
    var sawPlaylist = false;
    var nodeCount = 0;
    var pos = 0;
    var len = src.length;

    while (pos < len) {
      var lt = src.indexOf("<", pos);
      if (lt < 0) {
        if (currentTrack && activeField) {
          activeText += decodeXmlEntities(src.slice(pos));
        }
        break;
      }
      if (lt > pos && currentTrack && activeField) {
        activeText += decodeXmlEntities(src.slice(pos, lt));
        if (activeText.length > MAX_FIELD_CHARS * 4) {
          throw makeError("FIELD_TOO_LONG", "XSPF field exceeds maximum allowed length.");
        }
      }
      if (src.startsWith("<!--", lt)) {
        var endC = src.indexOf("-->", lt + 4);
        if (endC < 0) throw makeError("INVALID_XML", "Unclosed XML comment.");
        pos = endC + 3;
        continue;
      }
      if (src.startsWith("<![CDATA[", lt)) {
        var endCd = src.indexOf("]]>", lt + 9);
        if (endCd < 0) throw makeError("INVALID_XML", "Unclosed CDATA section.");
        if (currentTrack && activeField) {
          activeText += src.slice(lt + 9, endCd);
          if (activeText.length > MAX_FIELD_CHARS * 4) {
            throw makeError("FIELD_TOO_LONG", "XSPF field exceeds maximum allowed length.");
          }
        }
        pos = endCd + 3;
        continue;
      }
      if (src.startsWith("<?", lt)) {
        var endPi = src.indexOf("?>", lt + 2);
        if (endPi < 0) throw makeError("INVALID_XML", "Unclosed XML processing instruction.");
        pos = endPi + 2;
        continue;
      }
      if (src.startsWith("<!", lt)) {
        throw makeError("FORBIDDEN_XML_CONSTRUCT", "Unsupported XML declaration rejected.");
      }
      var gt = findTagEnd(src, lt + 1);
      if (gt < 0) throw makeError("INVALID_XML", "Unclosed XML tag.");
      var rawTag = src.slice(lt + 1, gt).trim();
      pos = gt + 1;
      if (!rawTag) throw makeError("INVALID_XML", "Empty XML tag.");
      nodeCount++;
      if (nodeCount > MAX_XML_NODES) {
        throw makeError("XML_TOO_COMPLEX", "XSPF exceeds maximum allowed node count.");
      }

      if (rawTag.charAt(0) === "/") {
        var closeRaw = rawTag.slice(1).trim();
        var closeName = localXmlName(closeRaw);
        var expected = stack.pop();
        if (!expected || expected.raw !== closeRaw) {
          throw makeError("INVALID_XML", "Mismatched closing XML tag </" + sanitizeLineField(closeRaw) + ">.");
        }
        if (currentTrack && activeField === closeName && stack.length === 3 && stack[2].local === "track") {
          var decoded = activeText;
          if (closeName === "location") currentTrack.location = decoded;
          else if (closeName === "title") currentTrack.title = decoded;
          else if (closeName === "creator") currentTrack.artist = decoded;
          else if (closeName === "album") currentTrack.album = decoded;
          else if (closeName === "duration") {
            var ms = Number(decoded.trim());
            currentTrack.duration = Number.isFinite(ms) && ms >= 0 ? Math.round(ms / 1000) : -1;
          }
          activeField = "";
          activeText = "";
        } else if (closeName === "track" && currentTrack && stack.length === 2 && stack[1].local === "tracklist") {
          if (currentTrack.location || currentTrack.title || currentTrack.artist) {
            pushTrack(tracks, currentTrack);
          }
          currentTrack = null;
          activeField = "";
          activeText = "";
        }
        continue;
      }

      var selfClosing = rawTag.charAt(rawTag.length - 1) === "/";
      var body = selfClosing ? rawTag.slice(0, -1).trim() : rawTag;
      var nameMatch = body.match(/^([a-zA-Z_][\w:.-]*)/);
      if (!nameMatch) throw makeError("INVALID_XML", "Malformed XML tag name.");
      var openRaw = nameMatch[1];
      var openName = localXmlName(openRaw);
      var attrs = body.slice(openRaw.length);

      if (stack.length === 0) {
        if (sawPlaylist) {
          throw makeError("INVALID_XML", "Multiple root elements are not allowed.");
        }
        if (openName !== "playlist") {
          throw makeError("INVALID_XML", "XSPF root element must be <playlist>.");
        }
        sawPlaylist = true;
        var verMatch = attrs.match(/\bversion\s*=\s*(?:"([^"]*)"|'([^']*)')/i);
        if (verMatch) {
          var verVal = verMatch[1] !== undefined ? verMatch[1] : verMatch[2];
          if (verVal !== "1") {
            throw makeError("INVALID_XML", "Unsupported XSPF version: " + sanitizeLineField(verVal) + " (expected 1).");
          }
        }
      }

      if (!selfClosing) {
        if (stack.length + 1 > MAX_XML_DEPTH) {
          throw makeError("XML_TOO_COMPLEX", "XSPF exceeds maximum nesting depth.");
        }
        stack.push({ raw: openRaw, local: openName });
        if (openName === "track" && stack.length === 3 && stack[1].local === "tracklist") {
          currentTrack = { location: "", artist: "", title: "", album: "", duration: -1 };
        } else if (
          currentTrack &&
          stack.length === 4 &&
          stack[2].local === "track" &&
          (openName === "location" || openName === "title" || openName === "creator" || openName === "album" || openName === "duration")
        ) {
          activeField = openName;
          activeText = "";
        }
      }
    }

    if (!sawPlaylist) throw makeError("INVALID_XML", "Missing <playlist> root element.");
    if (stack.length !== 0) throw makeError("INVALID_XML", "Unclosed XML element <" + stack[stack.length - 1].raw + ">.");
    return { tracks: tracks, warnings: warnings };
  }

  function parseTxt(lines) {
    var tracks = [];
    for (var i = 0; i < lines.length; i++) {
      var line = lines[i].trim();
      if (!line) continue;
      if (isPathLike(line)) {
        pushTrack(tracks, { location: line, artist: "", title: "", album: "", duration: -1 });
      } else {
        var split = splitArtistTitle(line);
        pushTrack(tracks, { location: "", artist: split.artist, title: split.title, album: "", duration: -1 });
      }
    }
    return { tracks: tracks, warnings: [] };
  }

  function dedupeTracks(tracks, mode) {
    var m = (mode || "none").toLowerCase();
    if (m === "none") return { tracks: tracks.slice(), removedCount: 0 };
    var seen = Object.create(null);
    var out = [];
    var removed = 0;
    for (var i = 0; i < tracks.length; i++) {
      var t = tracks[i];
      var key = "";
      if (m === "location") {
        var normLoc = t.location.replace(/\\/g, "/").trim();
        key = normLoc ? "loc:" + normLoc : "row:" + i;
      } else if (m === "artist_title") {
        var a = t.artist.replace(/\s+/g, " ").trim().toLowerCase();
        var ti = t.title.replace(/\s+/g, " ").trim().toLowerCase();
        if (a || ti) {
          key = "at:" + a + "\0" + ti;
        } else {
          var fallbackLoc = t.location.replace(/\\/g, "/").trim();
          key = fallbackLoc ? "loc:" + fallbackLoc : "row:" + i;
        }
      } else {
        key = "row:" + i;
      }
      if (seen[key]) {
        removed++;
        continue;
      }
      seen[key] = true;
      out.push(t);
    }
    return { tracks: out, removedCount: removed };
  }

  function safeM3uLocation(rawLoc) {
    var loc = sanitizeLineField(rawLoc);
    if (!loc) return { loc: "", warned: false, skipped: true };
    if (loc.charAt(0) === "#") {
      if (!/^[a-z][a-z0-9+.-]*:/i.test(loc)) {
        return { loc: "./" + loc, warned: true, skipped: false };
      }
      return { loc: "", warned: true, skipped: true };
    }
    return { loc: loc, warned: false, skipped: false };
  }

  function exportPlaylist(tracks, format) {
    var fmt = (format || "m3u8").toLowerCase();
    var warnings = [];
    var lines = [];
    var skippedHash = 0;
    var prefixedHash = 0;
    var missingLoc = 0;

    if (fmt === "m3u8" || fmt === "m3u") {
      lines.push("#EXTM3U");
      for (var i = 0; i < tracks.length; i++) {
        var t = tracks[i];
        var safe = safeM3uLocation(t.location);
        if (safe.skipped) {
          if (t.location) skippedHash++;
          else missingLoc++;
          continue;
        }
        if (safe.warned) prefixedHash++;
        var disp = "";
        if (t.artist && t.title) disp = t.artist + " - " + t.title;
        else disp = t.title || t.artist || "";
        if (disp || t.duration >= 0) {
          lines.push("#EXTINF:" + (t.duration >= 0 ? t.duration : -1) + "," + sanitizeLineField(disp));
        }
        lines.push(safe.loc);
      }
      if (prefixedHash > 0) warnings.push(prefixedHash + " relative path(s) starting with '#' were prefixed with './'.");
      if (skippedHash > 0) warnings.push(skippedHash + " unsafe '#'-prefixed location(s) skipped.");
      if (missingLoc > 0) warnings.push(missingLoc + " track(s) had no file path/URI and were omitted from M3U export.");
      return {
        content: lines.join("\n") + "\n",
        mime: fmt === "m3u8" ? "application/vnd.apple.mpegurl;charset=utf-8" : "audio/x-mpegurl;charset=utf-8",
        ext: fmt,
        warnings: warnings
      };
    }

    if (fmt === "pls") {
      lines.push("[playlist]");
      var idx = 0;
      for (var p = 0; p < tracks.length; p++) {
        var tp = tracks[p];
        var locP = sanitizeLineField(tp.location);
        if (!locP) { missingLoc++; continue; }
        idx++;
        lines.push("File" + idx + "=" + locP);
        var titleP = (tp.artist && tp.title) ? (tp.artist + " - " + tp.title) : (tp.title || tp.artist || "");
        if (titleP) lines.push("Title" + idx + "=" + sanitizeLineField(titleP));
        lines.push("Length" + idx + "=" + (tp.duration >= 0 ? tp.duration : -1));
      }
      lines.push("NumberOfEntries=" + idx);
      lines.push("Version=2");
      if (missingLoc > 0) warnings.push(missingLoc + " track(s) had no file path/URI and were omitted from PLS export.");
      return { content: lines.join("\n") + "\n", mime: "audio/x-scpls;charset=utf-8", ext: "pls", warnings: warnings };
    }

    if (fmt === "xspf") {
      lines.push('<?xml version="1.0" encoding="UTF-8"?>');
      lines.push('<playlist version="1" xmlns="http://xspf.org/ns/0/">');
      lines.push("  <trackList>");
      for (var x = 0; x < tracks.length; x++) {
        var tx = tracks[x];
        lines.push("    <track>");
        if (tx.location) lines.push("      <location>" + escapeXml(tx.location) + "</location>");
        if (tx.artist) lines.push("      <creator>" + escapeXml(tx.artist) + "</creator>");
        if (tx.title) lines.push("      <title>" + escapeXml(tx.title) + "</title>");
        if (tx.album) lines.push("      <album>" + escapeXml(tx.album) + "</album>");
        if (tx.duration >= 0) lines.push("      <duration>" + (tx.duration * 1000) + "</duration>");
        lines.push("    </track>");
      }
      lines.push("  </trackList>");
      lines.push("</playlist>");
      return { content: lines.join("\n") + "\n", mime: "application/xspf+xml;charset=utf-8", ext: "xspf", warnings: warnings };
    }

    if (fmt === "txt") {
      for (var r = 0; r < tracks.length; r++) {
        var tr = tracks[r];
        if (tr.artist && tr.title) lines.push(sanitizeLineField(tr.artist + " - " + tr.title));
        else if (tr.title || tr.artist) lines.push(sanitizeLineField(tr.title || tr.artist));
        else if (tr.location) lines.push(sanitizeLineField(tr.location));
      }
      return { content: lines.join("\n") + "\n", mime: "text/plain;charset=utf-8", ext: "txt", warnings: warnings };
    }

    throw makeError("UNSUPPORTED_FORMAT", "Unsupported output format: " + sanitizeLineField(fmt));
  }

  function convertPlaylist(opts) {
    try {
      var o = opts || {};
      var decoded;
      if (o.bytes !== undefined && o.bytes !== null) {
        decoded = decodeBytes(o.bytes, o.encodingMode || "auto");
      } else {
        var rawText = String(o.text || "");
        var rawBytes = new TextEncoder().encode(rawText);
        if (rawBytes.byteLength > MAX_BYTES) {
          throw makeError("FILE_TOO_LARGE", "Input exceeds 5 MiB limit (" + rawBytes.byteLength + " bytes).");
        }
        decoded = { text: rawText, encoding: "utf-8", isGuess: false };
      }
      var lines = splitLinesSafe(decoded.text);
      if (isHlsManifest(lines)) {
        throw makeError("HLS_MANIFEST_REJECTED", "HLS streaming manifests (#EXT-X-*) are rejected.");
      }
      var sourceFormat = detectFormat(decoded.text, o.filename || "", lines);
      var parsed;
      if (sourceFormat === "xspf") parsed = parseXspf(decoded.text);
      else if (sourceFormat === "pls") parsed = parsePls(lines);
      else if (sourceFormat === "m3u8" || sourceFormat === "m3u") parsed = parseM3u(lines);
      else parsed = parseTxt(lines);

      var deduped = dedupeTracks(parsed.tracks, o.dedupeMode || "none");
      var exported = exportPlaylist(deduped.tracks, o.outputFormat || "m3u8");
      var warnings = parsed.warnings.concat(exported.warnings);
      if (warnings.length > 25) {
        var extra = warnings.length - 25;
        warnings = warnings.slice(0, 25);
        warnings.push("...and " + extra + " more warning(s).");
      }
      return {
        ok: true,
        errorCode: "",
        error: "",
        sourceFormat: sourceFormat,
        encoding: decoded.encoding,
        encodingIsGuess: decoded.isGuess,
        totalParsed: parsed.tracks.length,
        removedCount: deduped.removedCount,
        tracks: deduped.tracks,
        warnings: warnings,
        output: exported.content,
        mime: exported.mime,
        ext: exported.ext
      };
    } catch (err) {
      return {
        ok: false,
        errorCode: err && err.code ? err.code : "PARSE_ERROR",
        error: err && err.message ? err.message : "Failed to parse playlist."
      };
    }
  }

  var api = {
    MAX_BYTES: MAX_BYTES,
    MAX_TRACKS: MAX_TRACKS,
    MAX_LINE_CHARS: MAX_LINE_CHARS,
    decodeBytes: decodeBytes,
    isHlsManifest: isHlsManifest,
    dedupeTracks: dedupeTracks,
    exportPlaylist: exportPlaylist,
    convertPlaylist: convertPlaylist,
    sanitizeLineField: sanitizeLineField,
    escapeXml: escapeXml
  };

  if (typeof module !== "undefined" && module.exports) {
    module.exports = api;
  }
  root.TuneArkPlaylistConverter = api;
})(typeof globalThis !== "undefined" ? globalThis : window);
