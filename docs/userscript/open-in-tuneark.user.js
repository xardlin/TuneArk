// ==UserScript==
// @name         Open in TuneArk Desktop
// @namespace    https://github.com/tuneark/tuneark
// @version      1.0.0
// @description  Unobtrusive button that copies the current track/playlist URL for TuneArk Desktop (Ctrl+V import). Zero external requests or tracking.
// @author       TuneArk
// @match        https://music.yandex.ru/*
// @match        https://vk.com/audio*
// @match        https://vk.ru/audio*
// @match        https://zvuk.com/*
// @match        https://open.spotify.com/*
// @match        https://deezer.com/*
// @match        https://www.deezer.com/*
// @match        https://soundcloud.com/*
// @match        https://music.youtube.com/*
// @grant        none
// @run-at       document-idle
// ==/UserScript==

(function () {
    'use strict';

    if (window.top !== window.self) return;
    if (document.getElementById('tuneark-open-btn')) return;

    const TRACKING_PARAMS = new Set([
        'si', 'fbclid', 'yclid', 'gclid', 'igshid',
        'mc_eid', 'mc_cid', 'feature', 'spm', 'from'
    ]);

    function cleanUrl(raw) {
        try {
            const u = new URL(raw);
            for (const key of Array.from(u.searchParams.keys())) {
                const lower = key.toLowerCase();
                if (lower.startsWith('utm_') || TRACKING_PARAMS.has(lower)) {
                    u.searchParams.delete(key);
                }
            }
            return u.toString();
        } catch (_) {
            return raw;
        }
    }

    function fallbackCopy(text) {
        const ta = document.createElement('textarea');
        ta.value = text;
        ta.setAttribute('readonly', '');
        ta.style.cssText = 'position:fixed;left:-9999px;top:0;opacity:0;';
        document.body.appendChild(ta);
        ta.select();
        let ok = false;
        try {
            ok = document.execCommand('copy');
        } catch (_) {
            ok = false;
        }
        ta.remove();
        return ok;
    }

    async function copyText(text) {
        if (navigator.clipboard && typeof navigator.clipboard.writeText === 'function') {
            try {
                await navigator.clipboard.writeText(text);
                return true;
            } catch (_) {
                return fallbackCopy(text);
            }
        }
        return fallbackCopy(text);
    }

    let toastTimer = null;
    function showToast(message) {
        let el = document.getElementById('tuneark-open-toast');
        if (!el) {
            el = document.createElement('div');
            el.id = 'tuneark-open-toast';
            el.setAttribute('role', 'status');
            el.style.cssText = [
                'position:fixed',
                'right:20px',
                'bottom:132px',
                'z-index:2147483647',
                'max-width:300px',
                'padding:10px 14px',
                'border-radius:10px',
                'background:rgba(20,20,24,0.94)',
                'color:#f5f5f7',
                'font:500 13px/1.35 system-ui,-apple-system,Segoe UI,Roboto,sans-serif',
                'box-shadow:0 8px 24px rgba(0,0,0,0.35)',
                'border:1px solid rgba(255,255,255,0.12)',
                'opacity:0',
                'transform:translateY(6px)',
                'transition:opacity .18s ease,transform .18s ease',
                'pointer-events:none'
            ].join(';');
            document.body.appendChild(el);
        }
        el.textContent = message;
        requestAnimationFrame(() => {
            el.style.opacity = '1';
            el.style.transform = 'translateY(0)';
        });
        if (toastTimer) clearTimeout(toastTimer);
        toastTimer = setTimeout(() => {
            el.style.opacity = '0';
            el.style.transform = 'translateY(6px)';
        }, 2800);
    }

    const btn = document.createElement('button');
    btn.id = 'tuneark-open-btn';
    btn.type = 'button';
    btn.textContent = 'TuneArk';
    btn.title = 'Скопировать ссылку для TuneArk Desktop (Ctrl+V)';
    btn.style.cssText = [
        'position:fixed',
        'right:20px',
        'bottom:84px',
        'z-index:2147483647',
        'padding:8px 14px',
        'border-radius:999px',
        'border:1px solid rgba(255,255,255,0.18)',
        'background:rgba(24,24,30,0.88)',
        'color:#ffffff',
        'font:600 12px/1 system-ui,-apple-system,Segoe UI,Roboto,sans-serif',
        'letter-spacing:0.02em',
        'cursor:pointer',
        'box-shadow:0 4px 16px rgba(0,0,0,0.3)',
        'backdrop-filter:blur(8px)',
        'opacity:0.86',
        'transition:opacity .15s ease,transform .15s ease'
    ].join(';');

    btn.addEventListener('mouseenter', () => {
        btn.style.opacity = '1';
        btn.style.transform = 'translateY(-1px)';
    });
    btn.addEventListener('mouseleave', () => {
        btn.style.opacity = '0.86';
        btn.style.transform = 'translateY(0)';
    });
    btn.addEventListener('click', async () => {
        const url = cleanUrl(window.location.href);
        const ok = await copyText(url);
        showToast(
            ok
                ? 'Ссылка скопирована — вставьте в TuneArk Desktop (Ctrl+V)'
                : 'Не удалось скопировать ссылку автоматически'
        );
    });

    document.body.appendChild(btn);
})();
