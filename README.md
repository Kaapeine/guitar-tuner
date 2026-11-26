# Tuner

A guitar, bass, and ukulele tuner for Android, with custom tunings and a metronome.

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
- **Metronome** with a dial face.

## Install

1. On your Android phone (Android 8.0 or newer), download `tuner-<version>.apk` from the [latest release](https://github.com/Kaapeine/guitar-tuner/releases/latest).
2. Open the file. Android will ask you to allow installs from your browser or file manager; allow it.
3. Grant microphone access when the app asks. The tuner needs it to hear your instrument.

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

Third-party assets are listed in [NOTICE.md](NOTICE.md).
