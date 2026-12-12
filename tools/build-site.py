#!/usr/bin/env python3
"""Build the public GitHub Pages site in site/ from the pages the TV app serves.

The TV app (tv-bridge/app/src/main/assets/www) links to routes that only exist on
the TV, such as /listen and /Audridge.apk. This script copies landing.html, guide.html
and the listener (index.html, published as listen.html) into site/, points those links
at the site, the GitHub repository and its releases, and copies kofi.js (the Ko-fi
support button).

Run it after changing any of those pages:  python3 tools/build-site.py
"""
import os
import shutil
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
WWW = os.path.join(ROOT, "tv-bridge", "app", "src", "main", "assets", "www")
SITE = os.path.join(ROOT, "site")

REPO = "https://github.com/shxdow-20/audridge"
RELEASES = REPO + "/releases/latest"

DOWNLOAD_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 4v11m0 0-4-4m4 4 4-4M5 20h14"/></svg>'

# "Open listener" goes to listen.html, the TV's listener page built with data-public.
# That page can't stream itself (an https page can't open ws:// to a TV on the home
# network), so its Connect button takes the TV's address and opens the TV's own page.
LISTENER_BUTTON = '<a class="nav-listen" href="listen.html">Open listener</a>'

NAV_LISTEN_STYLE = """  <style>
    .nav-listen { display: inline-flex; align-items: center; padding: 8px 14px; border-radius: 999px; color: #10203a !important; background: #8ec5ff; font-weight: 750; font-size: .86rem; line-height: 1; white-space: nowrap; text-decoration: none; }
    .nav-listen:hover { background: #b3d8ff; }
  </style>
</head>"""

LANDING = [
    ('href="/" aria-label="Audridge home"', 'href="./" aria-label="Audridge home"'),
    ('<a class="hide" href="/guide">Setup guide</a>', '<a class="hide" href="guide.html">Setup guide</a>'),
    ('<a href="/listen">Open listener</a>', f'<a class="hide" href="{REPO}">GitHub</a>\n        ' + LISTENER_BUTTON),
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
    ('<a class="button primary" href="/listen">Open audio receiver</a>', '<a class="button primary" href="listen.html">Open the listener</a>'),
    (
        '<a href="/listen">Open Audridge →</a>\n        <a href="/audio">Audio only →</a>\n        <a href="/remote">Remote only →</a>',
        f'<a href="{RELEASES}">Download APK →</a>\n        <a href="{REPO}">Source code →</a>\n        <a href="{REPO}/issues">Report a problem →</a>',
    ),
    ('<div class="buttons"><a class="button primary" href="/listen">Open Audridge</a></div>', f'<div class="buttons"><a class="button primary" href="{RELEASES}">Download Audridge</a></div>'),
]

LISTEN = [
    ('<html lang="en">', '<html lang="en" data-public>'),
    ('href="/" aria-label="Audridge home"', 'href="./" aria-label="Audridge home"'),
    ('<a href="/listen">Audridge</a><a href="/audio">Audio only</a><a href="/remote">Remote only</a>', '<a href="./">Home</a>'),
    ('<a href="/guide#requirements">', '<a href="guide.html#requirements">'),
    ('<a href="/guide#faq">', '<a href="guide.html#faq">'),
    ('<a class="install-apk" href="/Audridge.apk" download>', f'<a class="install-apk" href="{RELEASES}">'),
    ('<a href="/guide">Audridge setup and compatibility</a>', '<a href="guide.html">Audridge setup and compatibility</a>'),
]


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
    html = html.replace('<script src="/kofi.js"', '<script src="kofi.js"', 1)
    if name != "index.html":
        html = html.replace("</head>", NAV_LISTEN_STYLE, 1)
    for leftover in ('src="/kofi.js"', 'href="/listen">', 'href="/audio">', 'href="/remote">', 'href="/guide', 'href="/Audridge.apk"'):
        if leftover in html:
            sys.exit(f"{name}: a TV-only link is left: {leftover}")
    with open(os.path.join(SITE, out_name), "w", encoding="utf-8") as handle:
        handle.write(html)
    print(f"site/{out_name}")


if __name__ == "__main__":
    build("landing.html", "index.html", LANDING)
    build("guide.html", "guide.html", GUIDE)
    build("index.html", "listen.html", LISTEN)
    for asset in ("kofi.js", "jsqr.js"):
        shutil.copyfile(os.path.join(WWW, asset), os.path.join(SITE, asset))
        print(f"site/{asset}")
