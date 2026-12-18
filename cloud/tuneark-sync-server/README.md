# TuneArk E2EE Cloud Sync Server

Zero-knowledge HTTPS relay для сквозной синхронизации плейлистов, лайков, статистики и метаданных между Android и Desktop без хранения ключей расшифровки на сервере.

## Безопасность

- Сервер **никогда** не получает пароль пользователя, `vaultKey` или `Recovery Key`.
- На сервере хранятся только `authVerifier` (scrypt/PBKDF2 + salt от отдельного `authSecret`), зашифрованный `keyBundle` и зашифрованный GZIP-снимок (`AES-256-GCM`).
- Атомарная защита от гонок между устройствами через `ETag` + `If-Match` / `409 Conflict` (in-process mutex + fsync в Node.js, strongly-consistent Durable Objects в Cloudflare Workers).
- Защита от перебора паролей (per-IP rate limit `429`), строгие заголовки безопасности (`nosniff`, `DENY`, `CSP: default-src 'none'`).

---

## Вариант 1: Без своего сервера (работает в РФ без VPN)

Выберите в TuneArk → **«Сеть и Cast»** (ПК) / **«Экспорт»** (Android) режим **«WebDAV / Яндекс.Диск (E2EE)»**:
- URL: `https://webdav.yandex.ru` (или ваш Nextcloud)
- Логин + пароль приложения WebDAV + ваш отдельный E2EE-пароль
- На диске будут храниться только зашифрованные `tuneark_keybundle.json` и `tuneark_vault.json`.

---

## Вариант 2: Docker + Caddy (авто-HTTPS на своём VPS за 1 минуту)

```bash
cd cloud/tuneark-sync-server
cat > .env <<EOF
SYNC_DOMAIN=sync.your-domain.ru
TOKEN_SECRET=$(openssl rand -hex 32)
EOF
docker compose up -d --build
```

Проверка: `curl https://sync.your-domain.ru/health` → `{"ok":true}`.
Затем укажите `https://sync.your-domain.ru` в TuneArk → **«Облачный аккаунт (E2EE)» → TuneArk Sync API (HTTPS)**.

*(Примечание: Node.js relay рассчитан на один экземпляр процесса — single-instance.)*

---

## Вариант 3: Cloudflare Workers (Durable Objects, бесплатно)

Использует strongly-consistent **Durable Objects** (в отличие от KV, гарантирует честные `ETag` / `409 Conflict` без рассинхрона):

```bash
cd cloud/tuneark-sync-server/cloudflare-worker
npx wrangler secret put TOKEN_SECRET   # вставьте случайную строку >= 32 символов (openssl rand -hex 32)
npx wrangler deploy
```

После деплоя укажите выданный URL `https://tuneark-e2ee-sync.<account>.workers.dev` в TuneArk на телефоне и ПК.
