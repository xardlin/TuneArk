/* TuneArk iOS PWA IndexedDB storage (tracks metadata + audio blobs). */
(function (root) {
  const DB_NAME = "tuneark-pwa-db";
  const DB_VERSION = 1;
  let dbPromise = null;

  function openDb() {
    if (dbPromise) return dbPromise;
    const pending = new Promise((resolve, reject) => {
      let rejected = false;
      const req = indexedDB.open(DB_NAME, DB_VERSION);
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains("tracks")) db.createObjectStore("tracks", { keyPath: "id" });
        if (!db.objectStoreNames.contains("playlists")) db.createObjectStore("playlists", { keyPath: "id" });
        if (!db.objectStoreNames.contains("blobs")) db.createObjectStore("blobs");
      };
      req.onsuccess = () => {
        const db = req.result;
        if (rejected) {
          try { db.close(); } catch {}
          return;
        }
        const reset = () => { if (dbPromise === pending) dbPromise = null; };
        db.onclose = reset;
        db.onversionchange = () => {
          try { db.close(); } catch {}
          reset();
        };
        resolve(db);
      };
      req.onerror = () => {
        rejected = true;
        if (dbPromise === pending) dbPromise = null;
        reject(req.error);
      };
      req.onblocked = () => {
        rejected = true;
        if (dbPromise === pending) dbPromise = null;
        reject(new Error("IndexedDB blocked"));
      };
    });
    dbPromise = pending;
    return pending;
  }

  async function txRun(storeName, mode, fn) {
    const db = await openDb();
    return new Promise((resolve, reject) => {
      const tx = db.transaction(storeName, mode);
      const store = tx.objectStore(storeName);
      let out;
      try { out = fn(store); } catch (e) { reject(e); return; }
      tx.oncomplete = () => resolve(out && out.result !== undefined ? out.result : out);
      tx.onerror = () => reject(tx.error || new Error("IndexedDB error"));
      tx.onabort = () => reject(tx.error || new Error("IndexedDB aborted"));
    });
  }

  async function getAll(storeName) {
    return txRun(storeName, "readonly", (s) => s.getAll());
  }
  async function putItem(storeName, item) {
    return txRun(storeName, "readwrite", (s) => s.put(item));
  }
  async function putItemsBatch(storeName, items) {
    if (!items || !items.length) return;
    return txRun(storeName, "readwrite", (s) => {
      for (const item of items) s.put(item);
      return items.length;
    });
  }
  async function deleteItem(storeName, key) {
    return txRun(storeName, "readwrite", (s) => s.delete(key));
  }
  async function putBlob(id, blob) {
    return txRun("blobs", "readwrite", (s) => s.put(blob, id));
  }
  async function getBlob(id) {
    return txRun("blobs", "readonly", (s) => s.get(id));
  }
  async function deleteBlob(id) {
    return txRun("blobs", "readwrite", (s) => s.delete(id));
  }
  async function estimateUsage() {
    if (navigator.storage && navigator.storage.estimate) {
      try { return await navigator.storage.estimate(); } catch {}
    }
    return { usage: 0, quota: 0 };
  }

  root.TuneArkDb = { openDb, getAll, putItem, putItemsBatch, deleteItem, putBlob, getBlob, deleteBlob, estimateUsage };
})(typeof globalThis !== "undefined" ? globalThis : this);
