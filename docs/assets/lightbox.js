/* TuneArk shared in-page screenshot lightbox (no new tab). */
(function () {
  var SELECTOR = ".shot-hero img, .step-shot, .phone-frame img, .shots img, #content img";
  var style = document.createElement("style");
  style.textContent =
    SELECTOR + " { cursor: zoom-in; }\n" +
    ".ta-lb { position:fixed; inset:0; z-index:9999; display:flex; flex-direction:column; align-items:center; justify-content:center; padding:24px; background:rgba(4,7,16,.92); backdrop-filter:blur(6px); }\n" +
    ".ta-lb[hidden] { display:none !important; }\n" +
    ".ta-lb-img { max-width:94vw; max-height:84vh; width:auto; height:auto; object-fit:contain; border-radius:14px; border:1px solid rgba(148,178,255,.28); box-shadow:0 24px 64px rgba(0,0,0,.65); background:#070a14; }\n" +
    ".ta-lb-cap { margin-top:12px; max-width:90vw; color:#d8e2ff; font-size:14px; text-align:center; line-height:1.45; }\n" +
    ".ta-lb-close { position:fixed; top:16px; right:18px; width:40px; height:40px; border-radius:50%; border:1px solid rgba(148,178,255,.35); background:rgba(15,23,42,.88); color:#edf2ff; font-size:24px; line-height:1; cursor:pointer; display:flex; align-items:center; justify-content:center; }\n" +
    ".ta-lb-close:hover { background:rgba(79,134,255,.35); }";
  document.head.appendChild(style);

  var box = document.createElement("div");
  box.className = "ta-lb";
  box.setAttribute("role", "dialog");
  box.setAttribute("aria-modal", "true");
  box.setAttribute("aria-label", "Увеличенный скриншот");
  box.hidden = true;

  var btn = document.createElement("button");
  btn.type = "button";
  btn.className = "ta-lb-close";
  btn.setAttribute("aria-label", "Закрыть");
  btn.textContent = "\u00d7";

  var pic = document.createElement("img");
  pic.className = "ta-lb-img";
  pic.alt = "";

  var cap = document.createElement("div");
  cap.className = "ta-lb-cap";

  box.appendChild(btn);
  box.appendChild(pic);
  box.appendChild(cap);
  document.body.appendChild(box);

  function closeLb() {
    box.hidden = true;
    pic.removeAttribute("src");
    document.body.style.overflow = "";
  }

  function openLb(src, alt) {
    pic.src = src;
    pic.alt = alt || "";
    cap.textContent = alt || "";
    box.hidden = false;
    document.body.style.overflow = "hidden";
    btn.focus();
  }

  document.addEventListener("click", function (e) {
    var img = e.target && e.target.closest ? e.target.closest(SELECTOR) : null;
    if (!img) {
      var wrap = e.target && e.target.closest ? e.target.closest(".step-shot-wrap") : null;
      img = wrap ? wrap.querySelector("img") : null;
    }
    if (!img) return;
    e.preventDefault();
    var src = img.currentSrc || img.getAttribute("src");
    if (src) openLb(src, img.getAttribute("alt"));
  });

  btn.addEventListener("click", closeLb);
  box.addEventListener("click", function (e) {
    if (e.target === box) closeLb();
  });
  document.addEventListener("keydown", function (e) {
    if (e.key === "Escape" && !box.hidden) closeLb();
  });
})();
