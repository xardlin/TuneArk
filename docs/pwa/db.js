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

  function isIdbRequest(val) {
    return (typeof IDBRequest !== "undefined" && val instanceof IDBRequest) ||
      (Boolean(val) && typeof val === "object" && "readyState" in val && "result" in val);
  }

  function resolveTxOutput(out) {
    if (isIdbRequest(out)) return out.result;
    if (out && typeof out === "object" && out.result !== undefined) return out.result;
    return out;
  }

  function isInvalidStateError(err) {
    return Boolean(err && err.name === "InvalidStateError");
  }

  function resetDbIfCurrent(pending) {
    if (dbPromise === pending) dbPromise = null;
  }

  async function runTxOnce(storeNames, mode, fn, isMulti) {
    const pending = openDb();
    const db = await pending;
    let tx;
    try {
      tx = db.transaction(storeNames, mode);
    } catch (e) {
      if (isInvalidStateError(e)) resetDbIfCurrent(pending);
      throw e;
    }
    return new Promise((resolve, reject) => {
      let settled = false;
      const doneResolve = (val) => {
        if (settled) return;
        settled = true;
        resolve(val);
      };
      const doneReject = (err) => {
        if (settled) return;
        settled = true;
        if (isInvalidStateError(err)) resetDbIfCurrent(pending);
        reject(err);
      };
      let out;
      try {
        if (isMulti) {
          const stores = {};
          for (const name of storeNames) stores[name] = tx.objectStore(name);
          out = fn(stores, tx);
        } else {
          out = fn(tx.objectStore(storeNames), tx);
        }
      } catch (e) {
        try { tx.abort(); } catch {}
        doneReject(e);
        return;
      }
      tx.oncomplete = () => doneResolve(resolveTxOutput(out));
      tx.onerror = () => doneReject(tx.error || new Error("IndexedDB error"));
      tx.onabort = () => doneReject(tx.error || new Error("IndexedDB aborted"));
    });
  }

  async function execWithRetry(storeNames, mode, fn, isMulti) {
    try {
      return await runTxOnce(storeNames, mode, fn, isMulti);
    } catch (e) {
      if (!isInvalidStateError(e)) throw e;
      return runTxOnce(storeNames, mode, fn, isMulti);
    }
  }

  async function txRun(storeName, mode, fn) {
    return execWithRetry(storeName, mode, fn, false);
  }

  async function txRunMulti(storeNames, mode, fn) {
    const names = Array.isArray(storeNames) ? storeNames : [storeNames];
    return execWithRetry(names, mode, fn, true);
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
  async function deleteItemsBatch(storeName, keys) {
    if (!keys || !keys.length) return 0;
    return txRun(storeName, "readwrite", (s) => {
      for (const key of keys) s.delete(key);
      return keys.length;
    });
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

  root.TuneArkDb = {
    openDb,
    txRun,
    txRunMulti,
    getAll,
    putItem,
    putItemsBatch,
    deleteItem,
    deleteItemsBatch,
    putBlob,
    getBlob,
    deleteBlob,
    estimateUsage
  };
})(typeof globalThis !== "undefined" ? globalThis : this);
