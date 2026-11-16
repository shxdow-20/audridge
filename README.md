# Audridge

Audridge runs on Android TV and hosts its phone interface directly over your local Wi-Fi. Use it to listen to eligible TV audio in a phone browser and control the TV with the browser remote. A Mac relay and phone app are not required.

## Use Audridge

1. Install and open Audridge on Android TV or Google TV.
2. Choose **Start bridge** and approve Android’s audio-capture prompt.
3. Connect the phone and TV to the same Wi-Fi network.
4. Scan the QR code shown on the TV, or enter the displayed address in the phone browser.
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
- Browser remote controls for navigation, app shortcuts, volume, mute, text entry, and touchpad gestures. The TV’s Android Remote service must allow pairing.
- TV app and phone browser connections on the same local network. Router client isolation can block them.

Some streaming apps restrict audio capture. Netflix audio was silent in the Sony BRAVIA test. Audridge does not bypass app or DRM restrictions. Samsung Tizen and LG webOS TVs are not supported by this Android TV app.

## Network and privacy

The TV hosts the phone pages and audio connection on port 8787. Keep the TV and phone on a trusted home network. Do not forward this port to the public internet. Audio and remote commands stay on the local network.

## Project layout

- tv-bridge/ — Android TV app, audio capture, local web server, phone pages, and TV remote client
- site/ — product landing page source
- docs/ — audio and TV compatibility notes
