# Contributing to Audridge

Thanks for helping. Bug reports, fixes, TV compatibility notes and design improvements are all welcome.

## Reporting a problem

Open an issue with your TV model, Android TV or Google TV version, the phone and browser you used, and the app you were watching. Many problems are caused by apps that block audio capture (such as Netflix) or by the TV's surround passthrough setting, so please include those details.

## Building

Requirements: JDK 17 and the Android SDK (Platform 35, Build Tools, Platform Tools).

```sh
cd tv-bridge
./gradlew :app:assembleDebug
```

Install tv-bridge/app/build/outputs/apk/debug/app-debug.apk on an Android TV or Google TV running Android 10 or later.

## Working on the web pages

The phone pages live in tv-bridge/app/src/main/assets/www and are served by the TV app. To preview them on a computer with the same routes:

```sh
python3 tools/preview-server.py
```

The public GitHub Pages site in site/ is generated from landing.html and guide.html. After changing either page, regenerate it:

```sh
python3 tools/build-site.py
```

## Pull requests

- Keep each pull request focused on one change and describe how you tested it (TV model, phone, browser).
- Match the existing code style; don't reformat unrelated code.
- Audridge only captures audio that Android allows apps to capture. Pull requests that bypass an app's capture opt-out or DRM will not be accepted.

By contributing, you agree that your contributions are licensed under the MIT License.
