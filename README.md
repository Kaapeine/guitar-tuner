# Tuner

A guitar, bass, and ukulele tuner for Android, with custom tunings, a metronome, and a player for practising along to songs.

<!-- Screenshots: add docs/screenshots/{tuner,metronome,tunings}.png, then remove this comment wrapper.
<p align="center">
  <img src="docs/screenshots/tuner.png" width="30%" alt="Tuner screen">
  <img src="docs/screenshots/metronome.png" width="30%" alt="Metronome screen">
  <img src="docs/screenshots/tunings.png" width="30%" alt="Custom tuning editor">
</p>
-->

## Features

- **Tuner** for guitar, bass, and ukulele, using the YIN pitch-detection algorithm (FFT-accelerated).
- **Custom tunings**: build and save your own, alongside the standard presets.
- **One string at a time**: tap a string's name to tune only that one, for changing between tunings.
- **Metronome** with a dial or a wind-up pendulum, a speed trainer, and bars of silence to test your timing.
- **Practice** along to any audio file on your phone: loop a part, change the key, and record yourself over it.
- **Stem separation**: split a song into parts such as vocals, drums, bass, and guitar, each with its own fader. It runs on the phone (64-bit ARM only), and downloads an 89 MB model the first time.

## Install

1. On your Android phone (Android 8.0 or newer), download `tuner-<version>.apk` from the [latest release](https://github.com/Kaapeine/guitar-tuner/releases/latest).
2. Open the file. Android will ask you to allow installs from your browser or file manager; allow it.
3. Grant microphone access when the app asks. The tuner needs it to hear your instrument, and Practice to record you. Songs play without it.

## Roadmap

- An on-device neural pitch detector, running alongside YIN.
- A Play Store release.

## Building

Open the project in Android Studio, or from the command line:

```bash
./gradlew :app:assembleDebug
```

Release builds are signed only if a `keystore.properties` file is present; without it, `assembleRelease` produces an unsigned APK.

## Credits

Third-party code and assets are listed in [NOTICE.md](NOTICE.md), and in the app under Settings → Credits.
