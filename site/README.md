# Audridge website

The public site published to GitHub Pages by .github/workflows/pages.yml.

index.html and guide.html are generated from the pages the TV app serves (tv-bridge/app/src/main/assets/www/landing.html and guide.html). Don't edit them here: change the TV pages, then run

    python3 tools/build-site.py

The script swaps links that only work on the TV (/listen, /Audridge.apk and so on) for the GitHub repository and its releases, and copies kofi.js, the Ko-fi support button the TV pages share.
