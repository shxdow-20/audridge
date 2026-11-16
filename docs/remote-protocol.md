# Audridge TV remote

Audridge uses the Android TV Remote v2 service on the TV's local network, with TLS on port `6467` to pair and port `6466` for remote commands. The Audridge Android TV app connects to that service and receives remote actions from the phone browser over the TV-hosted WebSocket. A Mac is not part of the connection.

The first pairing asks the user to enter the six-character hexadecimal code shown on the TV. Audridge checks the code against both peers' RSA certificate keys before sending the pairing proof. The TV certificate and app identity are kept in the Audridge app's private preferences and checked on later remote connections. The app must be running on the TV to serve its browser interface and remote connection. Audio capture separately requires the Android capture permission.

The TV remote supports directional/media keys, volume and mute, app-link launch, text entry, and long-press key events.

The implemented messages support the TV's configuration and keepalive flow, directional and media keys, volume and mute, app-link launch, and text entry through the active TV input method. Long-press key events use `START_LONG` and `END_LONG` messages.

This protocol is reverse engineered and can vary between Android TV Remote Service versions. The implementation was cross-checked against the public [`androidtvremote2`](https://github.com/tronikos/androidtvremote2) and [`androidtv-remote`](https://github.com/louis49/androidtv-remote) implementations. Browser pairing and remote commands still need a live check against the BRAVIA.

Remote pairing is local to the Audridge app installation. Clearing its app data or reinstalling the app can require pairing again.
