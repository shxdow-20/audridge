// Ko-fi support button for Audridge's pages.
// The button scrolls with the page (it is never fixed to the screen). On wide screens it
// sits at the top right under the header; on phones it sits at the end of the page.
// Its × hides it for good on this browser. Any element with data-kofi-open opens the
// tip panel, so a footer link still works after the button is hidden.
(() => {
  const USER = "shadow_20";
  const HIDDEN_KEY = "audridge.kofi";
  const WIDE = matchMedia("(min-width: 1280px)");

  const style = document.createElement("style");
  style.textContent = `
    .kofi { position: relative; z-index: 30; display: flex; justify-content: center; align-items: center; gap: 6px; margin: 28px auto 12px; font: 700 .8rem/1 ui-rounded, "SF Pro Rounded", system-ui, sans-serif; }
    .kofi.wide { position: absolute; right: 16px; margin: 0; }
    .kofi-btn { display: inline-flex; align-items: center; gap: 8px; padding: 11px 16px; border: 0; border-radius: 999px; color: #0d0b14; background: linear-gradient(135deg, #8ec5ff 0%, #5fa8f5 50%, #c7e2ff 100%); box-shadow: 0 0 24px rgba(142, 197, 255, .35), 0 4px 16px rgba(0, 0, 0, .3); font: inherit; cursor: pointer; transition: transform .2s; }
    .kofi-btn:hover { transform: scale(1.02); }
    .kofi-btn:active { transform: scale(.98); }
    .kofi button, .kofi-shade button { box-sizing: border-box; margin: 0; min-width: 0; min-height: 0; letter-spacing: normal; text-transform: none; }
    .kofi .kofi-btn { width: auto; }
    .kofi .kofi-hide { width: 30px; }
    .kofi-hide { flex: none; display: grid; place-items: center; width: 30px; height: 30px; padding: 0; border: 1px solid rgba(255, 255, 255, .18); border-radius: 50%; color: #d6d1e4; background: rgba(13, 11, 20, .75); font: 400 18px/1 system-ui, sans-serif; cursor: pointer; }
    .kofi-hide:hover { color: #f3efe8; background: rgba(255, 255, 255, .14); }
    .kofi-btn:focus-visible, .kofi-hide:focus-visible, .kofi-x:focus-visible { outline: 2px solid #f3efe8; outline-offset: 3px; }
    .kofi-cup { width: 23px; height: 17px; animation: kofi-wiggle 3s infinite ease-in-out; }
    @keyframes kofi-wiggle { 0%, 60% { transform: none; } 75% { transform: scale(1.15); } 80% { transform: scale(1.1); } 84%, 92% { transform: rotate(-10deg) scale(1.1); } 88%, 96% { transform: rotate(10deg) scale(1.1); } 100% { transform: none; } }
    .kofi-shade { position: fixed; inset: 0; z-index: 100; display: grid; place-items: end center; padding: 16px; background: rgba(0, 0, 0, .7); backdrop-filter: blur(4px); }
    .kofi-shade[hidden] { display: none; }
    @media (min-width: 640px) { .kofi-shade { place-items: center; } }
    .kofi-panel { position: relative; width: 100%; max-width: 340px; max-height: 88vh; overflow: auto; border-radius: 18px; background: #e4e4e7; color-scheme: light; box-shadow: 0 18px 42px -6px rgba(0, 0, 0, .5), 0 0 28px -8px rgba(142, 197, 255, .4); }
    .kofi-panel::before { content: ""; position: absolute; inset: 0 0 auto; z-index: 3; height: 2.5px; background: linear-gradient(to right, transparent, #8ec5ff, transparent); }
    .kofi-frame { position: relative; z-index: 1; height: 454px; overflow: hidden; border-radius: 0 0 18px 18px; background: #fff; box-shadow: 0 6px 16px rgba(0, 0, 0, .22); }
    .kofi-frame iframe { display: block; width: 100%; height: 620px; margin-top: -116px; border: 0; background: #fff; }
    .kofi-x { position: absolute; top: 12px; right: 12px; z-index: 4; display: grid; place-items: center; width: 28px; height: 28px; padding: 0; border: 0; border-radius: 50%; color: #3f3f46; background: rgba(228, 228, 231, .85); font: 400 20px/1 system-ui, sans-serif; cursor: pointer; }
    .kofi-by { display: block; margin-top: -10px; padding: 22px 0 12px; color: #3f3f46; font: 400 11px/1 system-ui, sans-serif; text-align: center; text-decoration: none; }
    .kofi-by strong { color: #18181b; }
    @media (prefers-reduced-motion: reduce) { .kofi-cup { animation: none; } .kofi-btn { transition: none; } }
    @media print { .kofi, .kofi-shade { display: none !important; } }
  `;
  document.head.append(style);

  let shade;
  let opener;
  function openPanel(from) {
    opener = from;
    if (!shade) {
      shade = document.createElement("div");
      shade.className = "kofi-shade";
      shade.setAttribute("role", "dialog");
      shade.setAttribute("aria-modal", "true");
      shade.setAttribute("aria-label", "Support Audridge on Ko-fi");
      shade.innerHTML = `
        <div class="kofi-panel">
          <button class="kofi-x" type="button" aria-label="Close">×</button>
          <div class="kofi-frame"><iframe title="Support Audridge on Ko-fi" src="https://ko-fi.com/${USER}/?hidefeed=true&widget=true&embed=true&preview=true"></iframe></div>
          <a class="kofi-by" href="https://ko-fi.com/${USER}" target="_blank" rel="noopener noreferrer">Powered by <strong>Ko-fi</strong></a>
        </div>`;
      shade.querySelector(".kofi-x").addEventListener("click", closePanel);
      shade.addEventListener("click", (event) => { if (event.target === shade) closePanel(); });
      document.body.append(shade);
    }
    shade.hidden = false;
    shade.querySelector(".kofi-x").focus();
  }
  function closePanel() {
    shade.hidden = true;
    if (opener && opener.isConnected) opener.focus();
  }
  addEventListener("keydown", (event) => { if (event.key === "Escape" && shade && !shade.hidden) closePanel(); });
  document.addEventListener("click", (event) => {
    const link = event.target.closest("[data-kofi-open]");
    if (!link) return;
    event.preventDefault();
    openPanel(link);
  });

  let hidden = false;
  try { hidden = localStorage.getItem(HIDDEN_KEY) === "hidden"; } catch {}
  if (hidden) return;

  const box = document.createElement("div");
  box.className = "kofi";
  box.innerHTML = `
    <button class="kofi-btn" type="button" aria-haspopup="dialog">
      <img class="kofi-cup" src="https://storage.ko-fi.com/cdn/cup-border.png" alt="" width="23" height="17">
      <span>Support Audridge on Ko-fi</span>
    </button>
    <button class="kofi-hide" type="button" aria-label="Hide the Ko-fi button" title="Hide">×</button>`;
  box.querySelector(".kofi-btn").addEventListener("click", (event) => openPanel(event.currentTarget));
  box.querySelector(".kofi-hide").addEventListener("click", () => {
    try { localStorage.setItem(HIDDEN_KEY, "hidden"); } catch {}
    box.remove();
  });

  // On wide screens the box is absolutely positioned against the page, not the screen,
  // so it scrolls away with the header. Elsewhere it sits in the flow before the footer.
  const footer = document.querySelector("body > footer");
  if (footer) footer.before(box); else document.body.append(box);
  const header = document.querySelector("header");
  function place() {
    const wide = WIDE.matches && header;
    box.classList.toggle("wide", Boolean(wide));
    box.style.top = wide ? `${header.getBoundingClientRect().bottom + scrollY + 14}px` : "";
  }
  place();
  WIDE.addEventListener("change", place);
  addEventListener("resize", place);
})();
