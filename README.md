# Dan Player

## ⬇️ [Download Dan Player V1.60 (APK)](https://github.com/DanFactory/Dan-Player/releases/download/V1.60/Dan-Player-V1.60.apk)

For Android TV and TV boxes, Android 11 or newer.

A video, music and picture player for **Android TV and TV boxes**, made to be used from the remote control.
Based on [VLC for Android](https://code.videolan.org/videolan/vlc-android) 3.7.1 by VideoLAN.

*[Română](README.ro.md)* · [What it adds](DESCRIPTION.md) · [Terms](TERMS.md)

> Version **V1.60**, for Android TV. Dan Player is an independent project. It is not made, endorsed or supported by VideoLAN.

## Highlights

I am not a coder. I am someone with a passion for Android TV boxes. I made the code with Claude, and I worked on it day and night for a year to make a dream come true.

My dream was simple: one easy, intuitive place on my own TV where I can keep, organize and enjoy my personal files. A player that has everything I need and does not stumble over firmware limitations.

- **DNO (Direct Network Opening), with subtitles loaded**: open a network film from another app, and Dan Player looks it up on your server and plays it from there, with its external subtitle already loaded. As far as we know, no other player does this.
- **Playback rules by codec and resolution**: you decide what the video chip (HW) plays and what the processor (SW) plays. Films your box does not support well can still play.
- **A native PIP window, built for TV**: the film goes on in a small window, also over the Android TV system interface, and returns to full screen without restarting.
- **Picture settings**: brightness, contrast, saturation, hue and sharpness, for films up to 1080p; with the "Enable up to 4K" option also on larger films, up to the resolution you choose (shown at 1080p, and at 4K on Shield). This is a firmware limitation imposed by manufacturers; on 4K TVs up to 50 inches the downscaling difference is hard to notice, and in the future, as TV boxes become as powerful as the Shield, the feature will probably be usable to the full.
- **Mixed playlists with thousands of items**: music and films together, without freezing the screen, also playing in PIP over the system interface.
- **TV and radio channels**: each channel in a playlist file gets its own card.
- **History** with pictures from the film, where a playlist takes a single place. **Incognito** with three modes.
- **Audio output**: Automatic, Stereo or Passthrough.
- **Your own colors and backgrounds**, still or animated.

More: [DESCRIPTION.md](DESCRIPTION.md). Full list, in Romanian: [FUNCTII.md](FUNCTII.md).

## Requirements

- Android 11 or newer.
- 32-bit or 64-bit ARM processor (`armeabi-v7a`, `arm64-v8a`).
- An Android TV / Google TV device with a remote control. The phone and tablet interface is not ready yet.

Checked on: Google TV Streamer, NVIDIA Shield TV Pro 2019, Xiaomi Mi TV Stick, Xiaomi Mi Box S (2nd and 3rd gen.),
Nokia Streaming Box 8010. Other devices use general settings.

## Install

1. Download the APK from **Releases**.
2. Open it on the TV device and allow installation from this source when Android asks.
3. Follow the short first-start steps: they ask for file access and for display over other apps (used by the PIP window).

## Known limits

- Some things may not work on every device.
- Software decoding of heavy films can show artifacts for a few seconds after switching decoder or entering PIP, depending on the device.
- DRM-protected content is not supported.
- Online subtitle download needs an OpenSubtitles API key at build time; without one it does not work.

## Build

The repository holds the source of the app and of its engine: `libvlcjni`, `libvlcjni/vlc`, `medialibrary` and `libvlcpp`.
They contain Dan Player changes, so do not replace them with the official versions.

You need Linux or WSL, the Android SDK, and Android NDK r21e.

Get the code with `git clone`. "Download ZIP" does not build, because the version is read from git.

```sh
git clone https://github.com/DanFactory/Dan-Player.git
cd Dan-Player

# 1. native libraries, one architecture at a time (SDK in ~/android-sdk, NDK in ~/android-ndk-r21e)
sh wsl_compile.sh arm
sh wsl_compile.sh arm64

# 2. the app
./gradlew :application:app:assembleDebug
```

The accessibility service for the PIP menu is an optional module, off by default and not packaged. To turn it back on, read [application/pip-accessibility/README.md](application/pip-accessibility/README.md).

The first native build also downloads third-party sources. A copy of them is attached to each release.

## Report a problem

Open an **Issue** here, with the device model, the Android version, the Dan Player version (shown in Settings) and the steps.
Please do not report Dan Player problems to VideoLAN.

## License

Dan Player is free software under the **GNU General Public License, version 2 or later**. Because it includes Apache 2.0
libraries, the complete app is in practice distributed under version 3. The engine (libVLC) is under the **GNU Lesser General
Public License, version 2.1 or later**. See `COPYING` and [TERMS.md](TERMS.md).

Original code © VideoLAN and the VLC authors.
Dan Player modifications © 2026 Daniel Iorga.

VLC and the VLC cone are trademarks of VideoLAN.
