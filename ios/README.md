# iPhone app

Open `TVLink.xcodeproj` in full Xcode, select an iPhone destination, then build and run. The app requests local-network access to discover `_tvaudio._tcp` and uses the iOS playback audio session so wired headphones take over automatically when connected.

The current source includes Bonjour discovery, the Audridge v1 TCP receiver, PCM playback, a configurable jitter buffer, background audio, stream stats, and Android TV Remote v2 pairing, text entry, and controls.

Before building, run `./ios/create-remote-identity.sh` once. This creates a private, app-specific certificate used for TV remote pairing. Keep `RemoteIdentity.p12` with the project between builds; regenerating it makes the TV require pairing again. The identity file is ignored by Git because it contains the private key. This is set up for a personal development build, not an app distributed to other people.

The current Mac has the command-line developer tools but not the full Xcode app/iOS SDK, so the iOS target cannot be compiled in this environment yet.
