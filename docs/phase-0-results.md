# Phase 0: capture compatibility

**Status: pass for YouTube; implementation backend selected.**

## Device and tools

- Device: Sony BRAVIA VU31 (model `BRAVIA_VU31`)
- Android version: 14
- scrcpy: 5.0.1
- Connection: TV advertised ADB over mDNS on port `5555`; ADB connection succeeded.

## Netflix sample

Netflix was already playing when checked. Each capture ran briefly and TV playback remained active afterward.

| scrcpy source | Duration | Capture result |
| --- | ---: | --- |
| `playback` with `--audio-dup` | 5 s | FLAC file was 48 kHz stereo, but silent (`mean_volume` and `max_volume`: −91 dB) |
| `output` | 4 s | FLAC file was 48 kHz stereo, but silent (`mean_volume` and `max_volume`: −91 dB) |

This is consistent with Netflix DRM blocking capture. It does not establish whether either source works for ordinary Android playback.

## YouTube sample

The official Blender Foundation *Big Buck Bunny* video was used as a non-DRM playback source. Both capture sources returned audible signal at 48 kHz stereo.

| scrcpy source | TV volume | Capture result |
| --- | --- | --- |
| `playback` with `--audio-dup` | Unmuted, 2/25 | Non-silent (`mean_volume` −19.5 dB, `max_volume` −7.2 dB) |
| `output` | Unmuted, 2/25 | Non-silent (`mean_volume` −22.3 dB, `max_volume` −7.2 dB) |
| `playback` with `--audio-dup` | Muted | Still non-silent (`mean_volume` −27.5 dB, `max_volume` −10.2 dB) |
| `output` | Muted | Silent (`mean_volume` and `max_volume`: −91 dB) |

The mute check means the standard playback-capture source supports the planned “mute the TV, listen on the phone” workflow. The output source does not.

## Local-media attempt

Local playback was skipped at the user's direction because there was no local media ready to play.

## HDMI inputs

Android reported all three HDMI inputs in connected-standby state (`1`); none was active. The TV was not switched to an inactive input. Android defines state `1` as connected standby, while `0` is connected and `2` is disconnected ([`TvInputManager`](https://developer.android.com/reference/android/media/tv/TvInputManager)). HDMI audio remains untested until a source is awake.

## Still needed

- Local media is skipped as requested.
- Test HDMI input when a source is awake, if it is a required listening source.
- For a meaningful source test, confirm the captured signal is non-silent. The TV's music volume was at 2/25 during the Netflix sample, so this was not the max-volume bit-exact check.

**Backend selected:** standard Android MediaProjection plus AudioPlaybackCapture. YouTube works, including while TV volume is muted. The shell-privileged scrcpy-style backend is not needed for the first implementation. Netflix opt-outs and DRM remain unsupported; HDMI will need a separate live-source test.
