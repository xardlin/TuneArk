# TuneArk E2EE Cloud Sync Server

Zero-knowledge HTTPS backend для синхронизации плейлистов, лайков, статистики и метаданных между Android и Desktop без хранения ключей расшифровки на сервере.

## Безопасность

- Сервер **никогда** не получает пароль пользователя, `vaultKey` или `Recovery Key`.
- На сервере хранятся только `authVerifier` (scrypt + salt от отдельного `authSecret`), зашифрованный `keyBundle` и зашифрованный GZIP-снимок (`AES-256-GCM`).
- Защита от гонок между двумя устройствами через `ETag` + `If-Match` / `409 Conflict`.

## Быстрый запуск (Docker)

```bash
cd cloud/tuneark-sync-server
docker build -t tuneark-sync .
docker run -d --name tuneark-sync --restart unless-stopped \
  -p 8787:8787 \
  -e TOKEN_SECRET="$(openssl rand -hex 32)" \
  -v tuneark_sync_data:/data \
  tuneark-sync
```

Поднимите перед контейнером Caddy или Nginx с HTTPS (`https://sync.your-domain.ru`), затем укажите URL в настройках TuneArk → «Облачный аккаунт (E2EE)».

> **Альтернатива без собственного сервера (работает в РФ без VPN):** выберите режим **«WebDAV / Яндекс.Диск (E2EE)»** прямо в приложении — зашифрованные `tuneark_keybundle.json` и `tuneark_vault.json` будут автоматически синхронизироваться через ваш Яндекс.Диск или Nextcloud.
