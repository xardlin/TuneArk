// TuneArk Zero-Knowledge E2EE Sync Relay for Cloudflare Workers (Durable Objects, strongly consistent).
// Deploy: npx wrangler secret put TOKEN_SECRET && npx wrangler deploy

const SECURITY_HEADERS = {
  "X-Content-Type-Options": "nosniff",
  "X-Frame-Options": "DENY",
  "Referrer-Policy": "no-referrer",
  "Content-Security-Policy": "default-src 'none'",
  "Cache-Control": "no-store"
};

function jsonResp(status, obj, extra = {}) {
  return new Response(JSON.stringify(obj), {
    status,
    headers: { ...SECURITY_HEADERS, "Content-Type": "application/json; charset=utf-8", ...extra }
  });
}

function toHex(buf) {
  return Array.from(new Uint8Array(buf)).map((b) => b.toString(16).padStart(2, "0")).join("");
}

function b64uEncode(bytes) {
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function b64uDecode(str) {
  const pad = str.length % 4 === 0 ? "" : "=".repeat(4 - (str.length % 4));
  const bin = atob(str.replace(/-/g, "+").replace(/_/g, "/") + pad);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

function timingSafeEq(a, b) {
  if (a.length !== b.length) return false;
  let diff = 0;
  for (let i = 0; i < a.length; i++) diff |= a[i] ^ b[i];
  return diff === 0;
}

async function deriveVerifier(secretStr, saltHex) {
  const salt = saltHex ? Uint8Array.from(saltHex.match(/.{2}/g).map((h) => parseInt(h, 16))) : crypto.getRandomValues(new Uint8Array(16));
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(secretStr), "PBKDF2", false, ["deriveBits"]);
  const bits = await crypto.subtle.deriveBits({ name: "PBKDF2", hash: "SHA-256", salt, iterations: 100000 }, key, 256);
  return { saltHex: toHex(salt), hashHex: toHex(bits) };
}

async function hmacSign(secret, data) {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(secret), { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return new Uint8Array(await crypto.subtle.sign("HMAC", key, new TextEncoder().encode(data)));
}

async function signToken(secret, username, vaultId) {
  const payload = b64uEncode(new TextEncoder().encode(JSON.stringify({ u: username, v: vaultId, exp: Date.now() + 30 * 86400_000 })));
  const sig = b64uEncode(await hmacSign(secret, payload));
  return `${payload}.${sig}`;
}

async function verifyToken(secret, authHeader) {
  if (!authHeader?.startsWith("Bearer ")) return null;
  const parts = authHeader.slice(7).trim().split(".");
  if (parts.length !== 2) return null;
  const expected = await hmacSign(secret, parts[0]);
  const actual = b64uDecode(parts[1]);
  if (!timingSafeEq(expected, actual)) return null;
  try {
    const claims = JSON.parse(new TextDecoder().decode(b64uDecode(parts[0])));
    return claims.exp > Date.now() ? claims : null;
  } catch {
    return null;
  }
}

async function sha256Etag(raw) {
  const dig = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(raw));
  return `"${toHex(dig).slice(0, 24)}"`;
}

export class TuneArkSyncHub {
  constructor(state, env) {
    this.state = state;
    this.env = env;
  }

  async fetch(request) {
    const secret = (this.env.TOKEN_SECRET || "").trim();
    if (secret.length < 32) return jsonResp(500, { error: "Server missing TOKEN_SECRET (>=32 chars)" });

    const url = new URL(request.url);
    if (request.method === "GET" && url.pathname === "/health") return jsonResp(200, { ok: true, backend: "cloudflare-do" });

    if (request.method === "GET" && url.pathname === "/v1/auth/kdf") {
      const u = (url.searchParams.get("username") || "").trim().toLowerCase();
      const user = u ? await this.state.storage.get(`user:${u}`) : null;
      if (!user) return jsonResp(404, { error: "Пользователь не найден" });
      return jsonResp(200, { vaultId: user.vaultId, kdfSaltB64: user.keyBundle.kdfSaltB64, kdfIterations: user.keyBundle.kdfIterations });
    }

    if (request.method === "POST" && url.pathname === "/v1/auth/register") {
      const body = await request.json().catch(() => null);
      if (!body) return jsonResp(400, { error: "Invalid JSON" });
      const cleanUser = String(body.username || "").trim();
      const key = cleanUser.toLowerCase();
      const vid = String(body.keyBundle?.vaultId || "");
      if (cleanUser.length < 3 || cleanUser.length > 64 || !body.authSecretB64 || !/^[A-Za-z0-9_-]{8,64}$/.test(vid)) {
        return jsonResp(400, { error: "Некорректные данные регистрации" });
      }
      if (await this.state.storage.get(`user:${key}`) || await this.state.storage.get(`vid:${vid}`)) {
        return jsonResp(409, { error: "Логин или vaultId уже занят" });
      }
      const verifier = await deriveVerifier(String(body.authSecretB64));
      await this.state.storage.put(`user:${key}`, { username: cleanUser, vaultId: vid, verifier, keyBundle: body.keyBundle });
      await this.state.storage.put(`vid:${vid}`, key);
      return jsonResp(201, { token: await signToken(secret, cleanUser, vid), vaultId: vid });
    }

    if (request.method === "POST" && url.pathname === "/v1/auth/login") {
      const body = await request.json().catch(() => null);
      if (!body) return jsonResp(400, { error: "Invalid JSON" });
      const key = String(body.username || "").trim().toLowerCase();
      const user = key ? await this.state.storage.get(`user:${key}`) : null;
      if (!user) return jsonResp(401, { error: "Неверный логин или пароль" });
      const check = await deriveVerifier(String(body.authSecretB64 || ""), user.verifier.saltHex);
      if (!timingSafeEq(new TextEncoder().encode(check.hashHex), new TextEncoder().encode(user.verifier.hashHex))) {
        return jsonResp(401, { error: "Неверный логин или пароль" });
      }
      return jsonResp(200, { token: await signToken(secret, user.username, user.vaultId), vaultId: user.vaultId, keyBundle: user.keyBundle });
    }

    if (url.pathname === "/v1/vault") {
      const claims = await verifyToken(secret, request.headers.get("authorization"));
      if (!claims) return jsonResp(401, { error: "Требуется авторизация" });
      const safeId = String(claims.v);
      if (!/^[A-Za-z0-9_-]{8,64}$/.test(safeId)) return jsonResp(403, { error: "Некорректный vaultId" });

      if (request.method === "GET") {
        const entry = await this.state.storage.get(`vault:${safeId}`);
        if (!entry) return jsonResp(404, { error: "Хранилище пока пусто" });
        return new Response(entry.raw, {
          status: 200,
          headers: { ...SECURITY_HEADERS, "Content-Type": "application/json; charset=utf-8", ETag: entry.etag }
        });
      }
      if (request.method === "PUT") {
        const raw = await request.text();
        const snap = (() => { try { return JSON.parse(raw); } catch { return null; } })();
        if (!snap || snap.vaultId !== claims.v) return jsonResp(403, { error: "Чужой vaultId" });
        const cur = await this.state.storage.get(`vault:${safeId}`);
        const ifMatch = request.headers.get("if-match");
        const ifNoneMatch = request.headers.get("if-none-match");
        if (cur && ifNoneMatch === "*") return jsonResp(409, { error: "Conflict: snapshot already exists" });
        if (cur && ifMatch && ifMatch !== cur.etag) return jsonResp(409, { error: "Conflict: ETag mismatch" });
        const nextEtag = await sha256Etag(raw);
        await this.state.storage.put(`vault:${safeId}`, { raw, etag: nextEtag });
        return jsonResp(200, { ok: true, revision: snap.revision }, { ETag: nextEtag });
      }
    }
    return jsonResp(404, { error: "Not Found" });
  }
}

export default {
  async fetch(request, env) {
    const id = env.SYNC_HUB.idFromName("primary");
    return env.SYNC_HUB.get(id).fetch(request);
  }
};
