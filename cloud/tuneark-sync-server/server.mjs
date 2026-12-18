import { createHash, createHmac, randomBytes, scryptSync, timingSafeEqual } from "node:crypto";
import { closeSync, fsyncSync, mkdirSync, openSync, readFileSync, renameSync, writeSync } from "node:fs";
import http from "node:http";
import { dirname, join } from "node:path";

const PORT = process.env.PORT !== undefined ? Number(process.env.PORT) : 8787;
const HOST = process.env.HOST || "0.0.0.0";
const DATA_DIR = process.env.DATA_DIR || "./data";
const TRUST_PROXY = process.env.TRUST_PROXY === "1" || process.env.TRUST_PROXY === "true";
const MAX_AUTH_BYTES = 64 * 1024;
const MAX_VAULT_BYTES = 24 * 1024 * 1024;
const USERS_FILE = join(DATA_DIR, "users.json");
const VAULTS_DIR = join(DATA_DIR, "vaults");
const SECRET_FILE = join(DATA_DIR, ".token_secret");
const FORBIDDEN_KEYS = new Set(["__proto__", "constructor", "prototype"]);

mkdirSync(VAULTS_DIR, { recursive: true });

function loadOrInitTokenSecret() {
  const fromEnv = (process.env.TOKEN_SECRET || "").trim();
  if (fromEnv.length >= 32) return fromEnv;
  if (process.env.NODE_ENV === "production") {
    console.error("FATAL: TOKEN_SECRET (>=32 chars) must be set when NODE_ENV=production");
    process.exit(1);
  }
  try {
    const existing = readFileSync(SECRET_FILE, "utf8").trim();
    if (existing.length >= 32) return existing;
  } catch {}
  const generated = randomBytes(32).toString("hex");
  writeAtomic(SECRET_FILE, generated, 0o600);
  return generated;
}

function writeAtomic(filePath, content, mode = 0o640) {
  mkdirSync(dirname(filePath), { recursive: true });
  const tmp = `${filePath}.${randomBytes(6).toString("hex")}.tmp`;
  const fd = openSync(tmp, "w", mode);
  try {
    writeSync(fd, content, 0, "utf8");
    fsyncSync(fd);
  } finally {
    closeSync(fd);
  }
  renameSync(tmp, filePath);
}

const TOKEN_SECRET = loadOrInitTokenSecret();

// Single-process async mutex chains (keyed by "users" or vaultId) to eliminate RMW races
const locks = new Map();
function withLock(key, fn) {
  const prev = locks.get(key) || Promise.resolve();
  const next = prev.then(fn, fn);
  const cleanup = next.finally(() => {
    if (locks.get(key) === cleanup) locks.delete(key);
  });
  locks.set(key, cleanup);
  return next;
}

// Memory-bounded per-IP sliding-window rate limiter (LRU cap 10k entries)
const RATE_LIMIT_MAX_ENTRIES = 10_000;
const RATE_WINDOW_MS = 10 * 60_000;
const RATE_MAX_AUTH_HITS = 40;
const rateBuckets = new Map();

function clientIp(req) {
  if (TRUST_PROXY) {
    const cf = req.headers["cf-connecting-ip"];
    if (typeof cf === "string" && cf.trim()) return cf.trim();
    const xff = req.headers["x-forwarded-for"];
    if (typeof xff === "string" && xff.trim()) return xff.split(",")[0].trim();
  }
  return req.socket.remoteAddress || "unknown";
}

function checkRateLimit(req) {
  const ip = clientIp(req);
  const now = Date.now();
  let bucket = rateBuckets.get(ip);
  if (!bucket || now - bucket.start > RATE_WINDOW_MS) {
    bucket = { start: now, count: 0 };
  }
  bucket.count += 1;
  rateBuckets.delete(ip);
  rateBuckets.set(ip, bucket);
  if (rateBuckets.size > RATE_LIMIT_MAX_ENTRIES) {
    const oldest = rateBuckets.keys().next().value;
    if (oldest !== undefined) rateBuckets.delete(oldest);
  }
  if (bucket.count > RATE_MAX_AUTH_HITS) {
    return Math.max(1, Math.ceil((RATE_WINDOW_MS - (now - bucket.start)) / 1000));
  }
  return 0;
}

function loadUsers() {
  const table = Object.create(null);
  try {
    const parsed = JSON.parse(readFileSync(USERS_FILE, "utf8"));
    if (parsed && typeof parsed === "object") {
      for (const [k, v] of Object.entries(parsed)) {
        if (!FORBIDDEN_KEYS.has(k)) table[k] = v;
      }
    }
  } catch {}
  return table;
}

function hashVerifier(secretStr, saltHex) {
  const s = saltHex || randomBytes(16).toString("hex");
  const dk = scryptSync(secretStr, s, 32).toString("hex");
  return { saltHex: s, hashHex: dk };
}

function verifySecret(secretStr, saltHex, expectedHex) {
  const actual = Buffer.from(hashVerifier(secretStr, saltHex).hashHex, "hex");
  const expected = Buffer.from(expectedHex, "hex");
  return actual.length === expected.length && timingSafeEqual(actual, expected);
}

function signToken(username, vaultId) {
  const payload = Buffer.from(JSON.stringify({ u: username, v: vaultId, exp: Date.now() + 30 * 86400_000 })).toString("base64url");
  const sig = createHmac("sha256", TOKEN_SECRET).update(payload).digest("base64url");
  return `${payload}.${sig}`;
}

function verifyToken(authHeader) {
  if (!authHeader?.startsWith("Bearer ")) return null;
  const parts = authHeader.slice(7).trim().split(".");
  if (parts.length !== 2) return null;
  const expected = createHmac("sha256", TOKEN_SECRET).update(parts[0]).digest();
  const actual = Buffer.from(parts[1], "base64url");
  if (expected.length !== actual.length || !timingSafeEqual(expected, actual)) return null;
  try {
    const claims = JSON.parse(Buffer.from(parts[0], "base64url").toString("utf8"));
    return claims.exp > Date.now() ? claims : null;
  } catch {
    return null;
  }
}

const SECURITY_HEADERS = {
  "X-Content-Type-Options": "nosniff",
  "X-Frame-Options": "DENY",
  "Referrer-Policy": "no-referrer",
  "Content-Security-Policy": "default-src 'none'",
  "Cache-Control": "no-store"
};

function sendJson(res, status, obj, extraHeaders = {}) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    ...SECURITY_HEADERS,
    "Content-Type": "application/json; charset=utf-8",
    "Content-Length": Buffer.byteLength(body),
    ...extraHeaders
  });
  res.end(body);
}

async function readBody(req, maxBytes) {
  const ct = String(req.headers["content-type"] || "").toLowerCase();
  if (!ct.includes("application/json")) {
    throw Object.assign(new Error("Content-Type must be application/json"), { status: 415 });
  }
  const cl = Number(req.headers["content-length"] || 0);
  if (Number.isFinite(cl) && cl > maxBytes) {
    throw Object.assign(new Error("Payload too large"), { status: 413 });
  }
  const chunks = [];
  let total = 0;
  for await (const c of req) {
    total += c.length;
    if (total > maxBytes) throw Object.assign(new Error("Payload too large"), { status: 413 });
    chunks.push(c);
  }
  return Buffer.concat(chunks).toString("utf8");
}

function parseJsonSafe(raw) {
  try {
    return JSON.parse(raw);
  } catch {
    throw Object.assign(new Error("Invalid JSON body"), { status: 400 });
  }
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
    if (req.method === "GET" && url.pathname === "/health") return sendJson(res, 200, { ok: true });

    if (url.pathname.startsWith("/v1/auth/")) {
      const retryAfter = checkRateLimit(req);
      if (retryAfter > 0) {
        return sendJson(res, 429, { error: "Слишком много попыток, повторите позже" }, { "Retry-After": String(retryAfter) });
      }
    }

    if (req.method === "GET" && url.pathname === "/v1/auth/kdf") {
      const u = (url.searchParams.get("username") || "").trim().toLowerCase();
      if (!u || FORBIDDEN_KEYS.has(u)) return sendJson(res, 404, { error: "Пользователь не найден" });
      const user = loadUsers()[u];
      if (!user) return sendJson(res, 404, { error: "Пользователь не найден" });
      return sendJson(res, 200, { vaultId: user.vaultId, kdfSaltB64: user.keyBundle.kdfSaltB64, kdfIterations: user.keyBundle.kdfIterations });
    }

    if (req.method === "POST" && url.pathname === "/v1/auth/register") {
      const body = parseJsonSafe(await readBody(req, MAX_AUTH_BYTES));
      const cleanUser = String(body.username || "").trim();
      const key = cleanUser.toLowerCase();
      const vid = String(body.keyBundle?.vaultId || "");
      if (cleanUser.length < 3 || cleanUser.length > 64 || FORBIDDEN_KEYS.has(key) || !body.authSecretB64 || !/^[A-Za-z0-9_-]{8,64}$/.test(vid)) {
        return sendJson(res, 400, { error: "Некорректные данные регистрации" });
      }
      return await withLock("users", async () => {
        const users = loadUsers();
        if (users[key] || Object.values(users).some((u) => u.vaultId === vid)) {
          return sendJson(res, 409, { error: "Логин или vaultId уже занят" });
        }
        users[key] = { username: cleanUser, vaultId: vid, verifier: hashVerifier(String(body.authSecretB64)), keyBundle: body.keyBundle };
        writeAtomic(USERS_FILE, JSON.stringify(users, null, 2));
        return sendJson(res, 201, { token: signToken(cleanUser, vid), vaultId: vid });
      });
    }

    if (req.method === "POST" && url.pathname === "/v1/auth/login") {
      const body = parseJsonSafe(await readBody(req, MAX_AUTH_BYTES));
      const key = String(body.username || "").trim().toLowerCase();
      if (!key || FORBIDDEN_KEYS.has(key)) return sendJson(res, 401, { error: "Неверный логин или пароль" });
      const user = loadUsers()[key];
      if (!user || !verifySecret(String(body.authSecretB64 || ""), user.verifier.saltHex, user.verifier.hashHex)) {
        return sendJson(res, 401, { error: "Неверный логин или пароль" });
      }
      return sendJson(res, 200, { token: signToken(user.username, user.vaultId), vaultId: user.vaultId, keyBundle: user.keyBundle });
    }

    if (url.pathname === "/v1/vault") {
      const claims = verifyToken(req.headers.authorization);
      if (!claims) return sendJson(res, 401, { error: "Требуется авторизация" });
      const safeId = String(claims.v);
      if (!/^[A-Za-z0-9_-]{8,64}$/.test(safeId)) return sendJson(res, 403, { error: "Некорректный vaultId" });
      const vaultFile = join(VAULTS_DIR, `${safeId}.json`);
      const readCurrent = () => {
        try {
          const rawNow = readFileSync(vaultFile, "utf8");
          const etagNow = `"${createHash("sha256").update(rawNow).digest("hex").slice(0, 24)}"`;
          return { rawNow, etagNow };
        } catch {
          return { rawNow: null, etagNow: null };
        }
      };

      if (req.method === "GET") {
        const { rawNow, etagNow } = readCurrent();
        if (!rawNow) return sendJson(res, 404, { error: "Хранилище пока пусто" });
        res.writeHead(200, {
          ...SECURITY_HEADERS,
          "Content-Type": "application/json; charset=utf-8",
          ETag: etagNow,
          "Content-Length": Buffer.byteLength(rawNow)
        });
        return res.end(rawNow);
      }
      if (req.method === "PUT") {
        const raw = await readBody(req, MAX_VAULT_BYTES);
        const snap = parseJsonSafe(raw);
        if (snap.vaultId !== claims.v) return sendJson(res, 403, { error: "Чужой vaultId" });
        return await withLock(`vault:${safeId}`, async () => {
          const { etagNow } = readCurrent();
          const ifMatch = req.headers["if-match"];
          const ifNoneMatch = req.headers["if-none-match"];
          if (etagNow && ifNoneMatch === "*") return sendJson(res, 409, { error: "Conflict: snapshot already exists" });
          if (etagNow && ifMatch && ifMatch !== etagNow) return sendJson(res, 409, { error: "Conflict: ETag mismatch" });
          writeAtomic(vaultFile, raw);
          const nextEtag = `"${createHash("sha256").update(raw).digest("hex").slice(0, 24)}"`;
          return sendJson(res, 200, { ok: true, revision: snap.revision }, { ETag: nextEtag });
        });
      }
    }
    sendJson(res, 404, { error: "Not Found" });
  } catch (err) {
    sendJson(res, err?.status || 500, { error: err?.message || "Server error" });
  }
});

server.listen(PORT, HOST, () => {
  const addr = server.address();
  const actualPort = typeof addr === "object" && addr ? addr.port : PORT;
  console.log(`LISTEN_PORT=${actualPort}`);
  console.log(`TuneArk E2EE Sync server listening on ${HOST}:${actualPort}`);
});
