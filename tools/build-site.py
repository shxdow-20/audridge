#!/usr/bin/env python3
"""Build the public GitHub Pages site in site/ from the pages the TV app serves.

The TV app (tv-bridge/app/src/main/assets/www) links to routes that only exist on
the TV, such as /listen and /Audridge.apk. This script copies landing.html and
guide.html into site/, points those links at the GitHub repository and its
releases instead, and adds the Ko-fi support button.

Run it after changing landing.html or guide.html:  python3 tools/build-site.py
"""
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WWW = os.path.join(ROOT, "tv-bridge", "app", "src", "main", "assets", "www")
SITE = os.path.join(ROOT, "site")

REPO = "https://github.com/anshmehta-20/audridge"
RELEASES = REPO + "/releases/latest"
KOFI_USER = "shadow_20"

DOWNLOAD_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4v11m0 0-4-4m4 4 4-4M5 20h14"/></svg>'

LANDING = [
    ('href="/" aria-label="Audridge home"', 'href="./" aria-label="Audridge home"'),
    ('<a class="hide" href="/guide">Setup guide</a>', '<a class="hide" href="guide.html">Setup guide</a>'),
    ('<a href="/listen">Open listener</a>', f'<a href="{REPO}">GitHub</a>'),
    (
        '<a class="btn main" href="/listen">Start listening on this phone</a>\n        <a class="btn quiet" href="/guide">Read the setup guide</a>',
        f'<a class="btn main" href="{RELEASES}">Download the TV app</a>\n        <a class="btn quiet" href="{REPO}">View the source</a>',
    ),
    ('<a href="/guide#requirements">', '<a href="guide.html#requirements">'),
    ('<a href="/guide#faq">', '<a href="guide.html#faq">'),
    ('<a href="/remote">Remote only</a>', f'<a href="{REPO}">Source code</a>'),
]

GUIDE = [
    ('href="/" aria-label="Audridge home"', 'href="./" aria-label="Audridge home"'),
    (
        '<a class="page-link" href="/listen">Audridge</a>\n      <a class="page-link" href="/audio">Audio only</a>\n      <a class="page-link" href="/remote">Remote only</a>',
        '<a class="page-link" href="./">Home</a>',
    ),
    ('<a class="page-link" href="/guide#requirements">', '<a class="page-link" href="#requirements">'),
    ('<a class="page-link" href="/guide#faq">', '<a class="page-link" href="#faq">'),
    (
        '<a class="page-link install-apk" href="/Audridge.apk" download>Install APK for TV</a>',
        f'<a class="page-link" href="{REPO}">GitHub</a>\n      <a class="page-link install-apk" href="{RELEASES}">Install APK for TV</a>',
    ),
    ('<a class="button primary" href="/listen">Open audio receiver</a>', f'<a class="button primary" href="{RELEASES}">Download the TV app</a>'),
    (
        '<a href="/listen">Open Audridge →</a>\n        <a href="/audio">Audio only →</a>\n        <a href="/remote">Remote only →</a>',
        f'<a href="{RELEASES}">Download APK →</a>\n        <a href="{REPO}">Source code →</a>\n        <a href="{REPO}/issues">Report a problem →</a>',
    ),
    ('<div class="buttons"><a class="button primary" href="/listen">Open Audridge</a></div>', f'<div class="buttons"><a class="button primary" href="{RELEASES}">Download Audridge</a></div>'),
]

KOFI = """
  <!-- Ko-fi support button (public site only). -->
  <style>
    .kofi { position: fixed; right: 18px; bottom: 18px; z-index: 60; font: 700 .8rem/1 ui-rounded, "SF Pro Rounded", system-ui, sans-serif; }
    .kofi-btn { display: inline-flex; align-items: center; gap: 8px; padding: 11px 16px; border: 0; border-radius: 999px; color: #0d0b14; background: linear-gradient(135deg, #8ec5ff 0%, #5fa8f5 50%, #c7e2ff 100%); box-shadow: 0 0 24px rgba(142, 197, 255, .4), 0 4px 16px rgba(0, 0, 0, .3); font: inherit; cursor: pointer; transition: transform .2s; }
    .kofi-btn:hover { transform: scale(1.02); }
    .kofi-btn:active { transform: scale(.98); }
    .kofi-btn:focus-visible, .kofi-x:focus-visible { outline: 2px solid #f3efe8; outline-offset: 3px; }
    .kofi-cup { width: 23px; height: 17px; animation: kofi-wiggle 3s infinite ease-in-out; }
    @keyframes kofi-wiggle { 0%, 60% { transform: none; } 75% { transform: scale(1.15); } 80% { transform: scale(1.1); } 84%, 92% { transform: rotate(-10deg) scale(1.1); } 88%, 96% { transform: rotate(10deg) scale(1.1); } 100% { transform: none; } }
    .kofi-shade { position: fixed; inset: 0; z-index: 70; display: grid; place-items: end center; padding: 16px; background: rgba(0, 0, 0, .7); backdrop-filter: blur(4px); }
    .kofi-shade[hidden] { display: none; }
    @media (min-width: 640px) { .kofi-shade { place-items: center; } }
    .kofi-panel { position: relative; width: 100%; max-width: 340px; max-height: 88vh; overflow: auto; border-radius: 18px; background: #e4e4e7; color-scheme: light; box-shadow: 0 18px 42px -6px rgba(0, 0, 0, .5), 0 0 28px -8px rgba(142, 197, 255, .4); }
    .kofi-panel::before { content: ""; position: absolute; inset: 0 0 auto; z-index: 3; height: 2.5px; background: linear-gradient(to right, transparent, #8ec5ff, transparent); }
    .kofi-frame { height: 454px; overflow: hidden; border-radius: 0 0 18px 18px; background: #fff; box-shadow: 0 6px 16px rgba(0, 0, 0, .22); position: relative; z-index: 1; }
    .kofi-frame iframe { display: block; width: 100%; height: 620px; margin-top: -116px; border: 0; background: #fff; }
    .kofi-x { position: absolute; top: 12px; right: 12px; z-index: 4; display: grid; place-items: center; width: 28px; height: 28px; border: 0; border-radius: 50%; color: #3f3f46; background: rgba(228, 228, 231, .85); font: 400 20px/1 system-ui; cursor: pointer; }
    .kofi-by { display: block; padding: 22px 0 12px; margin-top: -10px; color: #3f3f46; font: 400 11px/1 system-ui, sans-serif; text-align: center; text-decoration: none; }
    .kofi-by strong { color: #18181b; }
    @media (prefers-reduced-motion: reduce) { .kofi-cup { animation: none; } .kofi-btn { transition: none; } }
    @media print { .kofi, .kofi-shade { display: none !important; } }
  </style>
  <div class="kofi">
    <button class="kofi-btn" type="button" aria-haspopup="dialog" aria-controls="kofi-dialog">
      <img class="kofi-cup" src="https://storage.ko-fi.com/cdn/cup-border.png" alt="" width="23" height="17">
      <span>Support Audridge on Ko-fi</span>
    </button>
  </div>
  <div class="kofi-shade" id="kofi-dialog" role="dialog" aria-modal="true" aria-label="Support Audridge on Ko-fi" hidden>
    <div class="kofi-panel">
      <button class="kofi-x" type="button" aria-label="Close">×</button>
      <div class="kofi-frame"></div>
      <a class="kofi-by" href="https://ko-fi.com/KOFI_USER" target="_blank" rel="noopener noreferrer">Powered by <strong>Ko-fi</strong></a>
    </div>
  </div>
  <script>
    (() => {
      const open = document.querySelector(".kofi-btn");
      const shade = document.getElementById("kofi-dialog");
      const frame = shade.querySelector(".kofi-frame");
      const close = () => { shade.hidden = true; open.focus(); };
      open.addEventListener("click", () => {
        if (!frame.firstChild) {
          const iframe = document.createElement("iframe");
          iframe.src = "https://ko-fi.com/KOFI_USER/?hidefeed=true&widget=true&embed=true&preview=true";
          iframe.title = "Support Audridge on Ko-fi";
          frame.append(iframe);
        }
        shade.hidden = false;
        shade.querySelector(".kofi-x").focus();
      });
      shade.querySelector(".kofi-x").addEventListener("click", close);
      shade.addEventListener("click", (e) => { if (e.target === shade) close(); });
      addEventListener("keydown", (e) => { if (e.key === "Escape" && !shade.hidden) close(); });
    })();
  </script>
""".replace("KOFI_USER", KOFI_USER)


def replace_hero_actions(html):
    """Swap the landing hero's two TV-only buttons for a download and a guide link."""
    start = html.index('<a class="btn main" href="/listen"><svg')
    end = html.index("Download the TV app</a>", start) + len("Download the TV app</a>")
    return html[:start] + (
        f'<a class="btn main" href="{RELEASES}">{DOWNLOAD_ICON}Download the TV app</a>\n'
        '          <a class="btn quiet" href="guide.html">Read the setup guide</a>'
    ) + html[end:]


def build(name, out_name, edits):
    with open(os.path.join(WWW, name), encoding="utf-8") as handle:
        html = handle.read()
    if name == "landing.html":
        html = replace_hero_actions(html)
    for old, new in edits:
        count = html.count(old)
        if count != 1:
            sys.exit(f"{name}: expected one match, found {count}: {old[:70]!r}")
        html = html.replace(old, new)
    html = html.replace("</body>", KOFI + "</body>", 1)
    for leftover in ('href="/listen"', 'href="/audio"', 'href="/remote"', 'href="/guide', 'href="/Audridge.apk"'):
        if leftover in html:
            sys.exit(f"{name}: a TV-only link is left: {leftover}")
    with open(os.path.join(SITE, out_name), "w", encoding="utf-8") as handle:
        handle.write(html)
    print(f"site/{out_name}")


if __name__ == "__main__":
    build("landing.html", "index.html", LANDING)
    build("guide.html", "guide.html", GUIDE)
