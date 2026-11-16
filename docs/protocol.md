# Audridge audio protocol v2

This document defines the wire format used by the Android TV bridge and phone receivers. Version 2 streams uncompressed 48 kHz, 16-bit PCM in stereo or 5.1 channel layouts. FLAC is reserved for a later version.

## Discovery and connection

- Android advertises `_tvaudio._tcp.` with DNS-SD/mDNS.
- TCP listens on port `5004`.
- Native receivers use a dedicated TCP connection to the discovered service. Phone browsers connect directly to the WebSocket server hosted by the Audridge Android TV app; no Mac relay is involved.
- The server accepts multiple clients at once. Each client has an independent control session and audio sequence.
- Each receiver starts and stops its own audio delivery. TV capture remains active while at least one receiver is listening.
- The server keeps a bounded queue of 50 audio frames per receiver. If a receiver falls behind, its oldest queued frames are dropped; other receivers continue independently.
- Both ends enable `TCP_NODELAY`.

## Server handshake

Immediately after accepting a connection, the server writes this fixed 16-byte header. Multibyte fields are unsigned big-endian integers.

| Offset | Size | Field | Version 2 value |
| ---: | ---: | --- | --- |
| 0 | 4 | Magic | ASCII `TVAU` |
| 4 | 2 | Protocol version | `2` |
| 6 | 1 | Codec | `1` = PCM signed 16-bit little-endian |
| 7 | 1 | Channels | `0` = selected when audio starts |
| 8 | 4 | Sample rate | `48000` |
| 12 | 1 | Bits per sample | `16` |
| 13 | 3 | Reserved | zero |

The client must reject an unknown magic, protocol version, codec, sample rate, or bit depth. The channel count is zero in the initial header because capture has not started; the server reports each receiver's actual channel count in the streaming status. It may ignore nonzero reserved bytes in future compatible versions.

## Framed messages

After the handshake, each message uses a 4-byte unsigned big-endian length followed by a one-byte type and a body. The length counts the type byte and body, but not the 4-byte prefix. Lengths outside `1...65536` are invalid.

| Type | Name | Body |
| ---: | --- | --- |
| `0x01` | Control | UTF-8 JSON object |
| `0x02` | Audio | Audio packet described below |

The server sends the handshake, then a `hello` control message. Control messages in either direction use a `type` string. A v2 receiver advertises the layouts it can consume; a v1 receiver receives stereo:

```json
{"type":"hello","client":"Audridge browser","protocolVersion":2,"supportedChannels":[2,6]}
{"type":"start"}
{"type":"stop"}
{"type":"status"}
{"type":"set_codec","codec":"PCM_S16LE"}
```

The server responds with `hello_ack`, `status`, or `error` messages. Status has `state` (`ready`, `streaming`, or `error`), `codec`, `sampleRate`, `channels`, `bitsPerSample`, and an optional `message`. During streaming, `channels` is `2` or `6` for that receiver. The TV bridge attempts six-channel PCM capture and falls back to stereo if the TV route does not initialize it. A receiver that advertises only two channels gets a stereo fold-down even when the TV capture is six-channel. The server supports only `PCM_S16LE`; unsupported codec requests return an `error` with code `unsupported_codec` and the supported codec list.

The phone sends `start` after it is ready to receive audio. `stop` ends that receiver's audio delivery while keeping the TCP connection alive. TV capture stops after the last active receiver stops or disconnects. Closing one connection does not interrupt other receivers.

## Audio packet

The body of an `0x02` message is:

| Offset | Size | Field |
| ---: | ---: | --- |
| 0 | 4 | Sequence number, wrapping unsigned 32-bit big-endian |
| 4 | 8 | Capture timestamp in monotonic nanoseconds, unsigned big-endian |
| 12 | 4 | Audio payload length in bytes, unsigned big-endian |
| 16 | N | PCM payload, signed 16-bit little-endian interleaved stereo or 5.1 |

Each packet contains 10 ms of audio: 480 frames × channels × 2 bytes. Stereo payloads are 1,920 bytes; 5.1 payloads are 5,760 bytes. Sequence numbers begin at zero for each client connection and can skip when that client's bounded queue drops frames. Timestamps use the TV's monotonic clock and are for ordering/diagnostics; the receiver must not compare them directly with the phone's wall clock.

The six-channel PCM layout is interleaved `FL, FR, FC, LFE, SL, SR`. It is a best-effort capture format: the TV's Android playback-capture route must expose these channels, and the source app must allow capture. AudioPlaybackCapture transports decoded PCM, not a Dolby Digital Plus bitstream or Atmos object metadata. A phone output route limited to stereo downmixes the six channels for headphones.

The browser shows received-frame, sequence-gap, playback-buffer, and underrun counts. These counters do not measure capture buffering or network transit time.

## DNS-SD TXT attributes

- `proto=2`
- `codec=PCM_S16LE`
- `rate=48000`
- `channels=2,6`
- `bits=16`

