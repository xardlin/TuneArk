import { createHash, createHmac, randomBytes, scryptSync, timingSafeEqual } from "node:crypto";
import { mkdirSync, readFileSync, renameSync, writeFileSync } from "node:fs";
import http from "node:http";
import { dirname, join } from "node:path";

const PORT = Number(process.env.PORT || 8787);
const DATA_DIR = process.env.DATA_DIR || "./data";
const TOKEN_SECRET = process.env.TOKEN_SECRET || randomBytes(32).toString("hex");
const MAX_BODY_BYTES = 24 * 1024 * 1024;
const USERS_FILE = join(DATA_DIR, "users.json");
const VAULTS_DIR = join(DATA_DIR, "vaults");

mkdirSync(VAULTS_DIR, { recursive: true });

function loadUsers() {
  try {
    return JSON.parse(readFileSync(USERS_FILE, "utf8"));
  } catch {
    return {};
  }
}

function writeAtomic(filePath, content) {
  mkdirSync(dirname(filePath), { recursive: true });
  const tmp = `${filePath}.${randomBytes(6).toString("hex")}.tmp`;
  writeFileSync(tmp, content, "utf8");
  renameSync(tmp, filePath);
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

function sendJson(res, status, obj, extraHeaders = {}) {
  const body = JSON.stringify(obj);
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8", "Content-Length": Buffer.byteLength(body), ...extraHeaders });
  res.end(body);
}

async function readBody(req) {
  const chunks = [];
  let total = 0;
  for await (const c of req) {
    total += c.length;
    if (total > MAX_BODY_BYTES) throw Object.assign(new Error("Payload too large"), { status: 413 });
    chunks.push(c);
  }
  return Buffer.concat(chunks).toString("utf8");
}

const server = http.createServer(async (req, res) => {
  try {
    const url = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
    if (req.method === "GET" && url.pathname === "/health") return sendJson(res, 200, { ok: true });

    if (req.method === "GET" && url.pathname === "/v1/auth/kdf") {
      const u = (url.searchParams.get("username") || "").trim().toLowerCase();
      const user = loadUsers()[u];
      if (!user) return sendJson(res, 404, { error: "Пользователь не найден" });
      return sendJson(res, 200, { vaultId: user.vaultId, kdfSaltB64: user.keyBundle.kdfSaltB64, kdfIterations: user.keyBundle.kdfIterations });
    }

    if (req.method === "POST" && url.pathname === "/v1/auth/register") {
      const body = JSON.parse(await readBody(req));
      const cleanUser = String(body.username || "").trim();
      const key = cleanUser.toLowerCase();
      const vid = String(body.keyBundle?.vaultId || "");
      if (cleanUser.length < 3 || cleanUser.length > 64 || !body.authSecretB64 || !/^[A-Za-z0-9_-]{8,64}$/.test(vid)) {
        return sendJson(res, 400, { error: "Некорректные данные регистрации" });
      }
      const users = loadUsers();
      if (users[key] || Object.values(users).some((u) => u.vaultId === vid)) {
        return sendJson(res, 409, { error: "Логин или vaultId уже занят" });
      }
      users[key] = { username: cleanUser, vaultId: vid, verifier: hashVerifier(String(body.authSecretB64)), keyBundle: body.keyBundle };
      writeAtomic(USERS_FILE, JSON.stringify(users, null, 2));
      return sendJson(res, 201, { token: signToken(cleanUser, vid), vaultId: vid });
    }

    if (req.method === "POST" && url.pathname === "/v1/auth/login") {
      const body = JSON.parse(await readBody(req));
      const key = String(body.username || "").trim().toLowerCase();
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
        res.writeHead(200, { "Content-Type": "application/json; charset=utf-8", ETag: etagNow, "Content-Length": Buffer.byteLength(rawNow) });
        return res.end(rawNow);
      }
      if (req.method === "PUT") {
        const raw = await readBody(req);
        const snap = JSON.parse(raw);
        if (snap.vaultId !== claims.v) return sendJson(res, 403, { error: "Чужой vaultId" });
        const { etagNow } = readCurrent();
        const ifMatch = req.headers["if-match"];
        const ifNoneMatch = req.headers["if-none-match"];
        if (etagNow && ifNoneMatch === "*") return sendJson(res, 409, { error: "Conflict: snapshot already exists" });
        if (etagNow && ifMatch && ifMatch !== etagNow) return sendJson(res, 409, { error: "Conflict: ETag mismatch" });
        writeAtomic(vaultFile, raw);
        const nextEtag = `"${createHash("sha256").update(raw).digest("hex").slice(0, 24)}"`;
        return sendJson(res, 200, { ok: true, revision: snap.revision }, { ETag: nextEtag });
      }
    }
    sendJson(res, 404, { error: "Not Found" });
  } catch (err) {
    sendJson(res, err?.status || 500, { error: err?.message || "Server error" });
  }
});

server.listen(PORT, "0.0.0.0", () => console.log(`TuneArk E2EE Sync server listening on :${PORT}`));
