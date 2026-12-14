# Voice Recorder

[![GitHub Release](https://img.shields.io/github/v/release/uniqueselect/Voice-Recorder?color=A855F7&style=flat-square)](https://github.com/uniqueselect/Voice-Recorder/releases)
[![Android](https://img.shields.io/badge/Android-4.4%E2%80%9317%2B%20(API%2019%E2%80%9337)-A855F7?style=flat-square)](https://developer.android.com)
[![Offline](https://img.shields.io/badge/Network-100%25%20Offline-1f2937?style=flat-square)](https://github.com/uniqueselect/Voice-Recorder)
[![Developer](https://img.shields.io/badge/By-Unique%20Select-111827?style=flat-square)](https://github.com/uniqueselect)

Offline-first Android Voice Recorder by **Unique Select** — zero-scroll one-glance studio UI, bottom-anchored thumb controls, live waveform capture, bookmarks, trimming, and zero internet permission.

---

> [!TIP]
> **Branch & Release Layout**
> * **`main`**: Documentation hub (`README.md` only).
> * **`1.0`**: Full source, build script, and release assets under `releases/v1.0/` (future versions use dedicated `<version>` branches).
> * **Latest Release**: [Voice Recorder v1.0 APK](https://github.com/uniqueselect/Voice-Recorder/releases/download/v1.0/Unique-Select-Voice-Recorder-v1.0.apk) · [Source ZIP](https://github.com/uniqueselect/Voice-Recorder/releases/download/v1.0/Unique-Select-Voice-Recorder-v1.0-source.zip)

---

## Highlights

- **One-Glance Zero-Scroll UI**: Dark slate layout with bottom-anchored transport (`Record`, `Pause`, `Save`, `Discard`), segmented views (`Record`, `Recordings`, `Studio`), and bottom options (`Theme`, `Import`, `About & Support`).
- **Multi-Format Studio Capture**: Records in **M4A (AAC)**, **WAV (PCM 16-bit)**, or **3GP (AMR)** with selectable sample rate (`16–48 kHz`), bitrate (`64–256 kbps`), Mono/Stereo, and mic input mode — pause/resume works across all supported Android versions.
- **Live Waveform, Bookmarks & Trimming**: Real-time dB meter and waveform bars, timestamped bookmarks, built-in player (`0.5x–2.0x` speed & seek), lossless WAV/M4A trimming, `content://` sharing, and public `Recordings/` export.
- **Custom HEX Theme**: Default Studio Violet (`#A855F7`) with custom 6-digit `#RRGGBB` HEX accent support.

## Compatibility & Build

| Layer | Details |
| :--- | :--- |
| **Android Support** | `minSdkVersion 19` (Android 4.4) → `targetSdkVersion 37` (Android 17+) |
| **Permissions** | Microphone (`RECORD_AUDIO`), Foreground Service, Notifications (Android 13+), Legacy Write Storage (`≤ Android 9`) — **zero `INTERNET` permission** |
| **Build (`1.0` branch)** | `bash tools/build-apk.sh` (`aapt2`, `d8`, `zipalign`, `apksigner`, SDK 37) |
