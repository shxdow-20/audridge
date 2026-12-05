# Audridge

**Big screen. Silent room. Your earphones.** Audridge sends your Android TV's sound to your phone over Wi‑Fi, so you can plug in wired earphones and keep watching while everyone else sleeps, without pairing Bluetooth headphones to the TV.

Website: https://shxdow-20.github.io/audridge/ · Download: [latest release](https://github.com/shxdow-20/audridge/releases/latest) · Support: [Ko-fi](https://ko-fi.com/shadow_20)

Audridge runs on Android TV and hosts its phone interface directly over your local Wi-Fi. Use it to listen to eligible TV audio in a phone browser and control the TV with the browser remote. A Mac relay and phone app are not required.

## Use Audridge

1. Download the APK from the [latest release](https://github.com/shxdow-20/audridge/releases/latest), then install and open Audridge on Android TV or Google TV.
2. Choose **Start bridge** and approve Android’s audio-capture prompt.
3. Connect the phone and TV to the same Wi-Fi network.
4. Scan the QR code shown on the TV (it opens `/listen`), or enter the displayed address in the phone browser.
5. Start listening, or open **Remote** to pair the TV remote the first time.

You can add the browser page to your phone’s home screen for quick access.

## Build the TV app

Requirements: Android SDK Platform 35, Android Build Tools, Platform Tools, and JDK 17.

```sh
cd tv-bridge
./gradlew :app:assembleDebug
```

The debug APK is at tv-bridge/app/build/outputs/apk/debug/app-debug.apk. Install it on Android TV or Google TV running Android 10 (API 29) or later.

## What it supports

- Local TV-to-phone audio over a WebSocket hosted by the TV app.
- Multiple browser listeners, normalization controls, playback status, and format status.
- Best-effort 48 kHz PCM capture: stereo or six-channel 5.1 PCM when the TV route exposes it. This is decoded PCM, not Dolby Digital Plus or Atmos bitstream passthrough. The phone output route must also support multichannel playback to preserve six channels.
- Surround for headphones: a phone-side toggle that renders 5.1 PCM (or stereo) as virtual speakers with the browser's binaural HRTF panner. It is not Dolby Atmos or Dolby Headphone, which need Dolby's licensed decoder.
- Dolby tracks are captured once the TV decodes them to PCM. If **Settings > Sound > Surround sound** is set to *Always* (passthrough), Dolby audio goes straight to HDMI and Audridge hears silence; use *Auto* or *Never*.
- Browser remote controls for navigation, app shortcuts, volume, mute, text entry, and touchpad gestures. The TV’s Android Remote service must allow pairing.
- TV app and phone browser connections on the same local network. Router client isolation can block them.

Some streaming apps restrict audio capture. Netflix opts out of Android playback capture, so its audio is silent; Audridge now detects this and tells the phone instead of staying mute. Audridge does not bypass app or DRM restrictions. To hear Netflix privately, pair Bluetooth headphones to the TV, or use the Netflix app on the phone. Samsung Tizen and LG webOS TVs are not supported by this Android TV app.

## Network and privacy

The TV hosts the phone pages and audio connection on port 8787, and a TCP audio stream on port 5004. These have no login, so keep the TV and phone on a trusted home network and never forward these ports to the internet. Audio and remote commands stay on the local network. See [SECURITY.md](SECURITY.md).

## Pages served by the TV

| Route | Page |
| --- | --- |
| `/` | Landing page |
| `/listen` | Listener (audio and remote) |
| `/audio` | Audio only |
| `/remote` | Remote only |
| `/guide` | Setup guide and FAQ |
| `/Audridge.apk` | The installed APK, for sideloading onto another TV |
| `/api/hello` | Name and app check, used by the website's Search Wi‑Fi |

## Project layout

- tv-bridge/ — Android TV app, audio capture, local web server, phone pages, and TV remote client
- site/ — public GitHub Pages site, generated from the TV pages by `python3 tools/build-site.py` and deployed by .github/workflows/pages.yml
- tools/ — `preview-server.py` (preview the TV pages locally) and `build-site.py`
- docs/ — protocol and compatibility notes, and the logo (docs/logo)
- ios/ — the earlier native iOS client (TVLink), kept for reference; the browser listener replaces it

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md). Audridge only captures audio that Android lets apps capture; it does not bypass app opt-outs or DRM.

## License

[MIT](LICENSE)
