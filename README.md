<div align="center">

<img src="composeApp/src/commonMain/composeResources/drawable/app_icon.png" alt="EzHarmony Icon" width="128" height="128" />

# EzHarmony

**A native-feeling YouTube Music client for iOS, iPadOS, Android, and Desktop — built with Kotlin & Compose Multiplatform.**

Ported and maintained by **[danpropc](https://github.com/danpropc)**.

[![Latest Release](https://img.shields.io/github/v/release/danpropc/EzHarmony?include_prereleases&style=for-the-badge&color=ff2d55&label=Release)](https://github.com/danpropc/EzHarmony/releases)
[![Downloads](https://img.shields.io/github/downloads/danpropc/EzHarmony/total?style=for-the-badge&color=0a84ff&label=Downloads)](https://github.com/danpropc/EzHarmony/releases)
[![License: GPL v3](https://img.shields.io/github/license/danpropc/EzHarmony?style=for-the-badge&color=30d158)](LICENSE)

[![Build Unsigned iOS IPA](https://github.com/danpropc/EzHarmony/actions/workflows/ios-ipa.yml/badge.svg)](https://github.com/danpropc/EzHarmony/actions/workflows/ios-ipa.yml)
[![Auto-Sync Releases](https://github.com/danpropc/EzHarmony/actions/workflows/upstream-sync.yml/badge.svg)](https://github.com/danpropc/EzHarmony/actions/workflows/upstream-sync.yml)

[Download IPA](https://github.com/danpropc/EzHarmony/releases) • [Features](#-features) • [Installation](#-download--installation) • [Build from Source](#-building-from-source) • [License](#-license)

</div>

---

## ✨ Features

### 🎵 Native iOS & iPadOS Playback Engine
- Powered by Apple's native **`AVQueuePlayer`** with native Apple HLS ADTS-AAC audio stream playback.
- Full background audio, **Lock Screen**, **Dynamic Island**, **Control Center**, and **AirPods / Bluetooth** remote controls (`MPNowPlayingInfoCenter` & `MPRemoteCommandCenter`).
- Reliable automatic next-track queue progression, gapless playback, crossfade, and `0.25x`–`4.0x` playback speed control.

### 🎤 Apple Music–Style Synced Lyrics
- Enabled by default on iOS & iPadOS with an animated blurred-artwork backdrop.
- Word-by-word glow & character lift for rich-synced lyrics, spring-scaled active line focus, depth-of-field blur on surrounding lines, and pulsing `• • •` intro/interlude markers.
- Multi-source lyrics support (**LRCLIB**, **YouTube**, **Musixmatch**, **Spotify**) with romanization and AI translation options.

### 📱 Dedicated iPhone & iPad Layouts
- **iPad Split View**: Full-screen two-column Now Playing layout pairing artwork and playback controls side-by-side with live synced lyrics and queue.
- **iPhone Experience**: Liquid Glass–inspired folding bottom bar, Dynamic Island / notch safe-area tuning, and gesture-driven Now Playing sheet.

### 🔐 Zero-Friction Streaming & Native Sign-In
- **Works out of the box** without signing in (automatic anonymous YouTube `visitorData` provisioning).
- Built-in native **`WKWebView`** login for **YouTube Music**, **Spotify**, and **Discord** to sync playlists, likes, history, and Rich Presence.

### 🧩 Rich Music Experience & Multiplatform Core
- **SponsorBlock** & **Return YouTube Dislike** integration.
- **Offline caching**, custom playlists, queue management, **Sleep Timer**, **Listen Together**, **Equalizer / AutoEq**, and listening **Analytics**.
- Built on **Kotlin Multiplatform** & **Compose Multiplatform** supporting **iOS**, **iPadOS**, **Android**, and **Desktop (macOS / Windows / Linux)**.

---

## 📲 Download & Installation

### iPhone & iPad (`EzHarmony-iPhone.ipa` & `EzHarmony-iPad.ipa`)
> **Requirements:** iOS / iPadOS **16.0 or newer** • Bundle ID: `com.danpropc.ezharmony`

1. Download the build for your device from the [**Releases**](https://github.com/danpropc/EzHarmony/releases) page:
   - **`EzHarmony-iPhone.ipa`** — Dedicated iPhone build (`UIDeviceFamily = 1`, vertical Apple Music lyrics & player layout).
   - **`EzHarmony-iPad.ipa`** — Dedicated iPad build (`UIDeviceFamily = 2`, full-screen 2-column Apple Music Split View lyrics & player layout with Shuffle/Repeat, volume slider, and AirPlay).
2. Sideload the unsigned IPA using your preferred tool:
   - **TrollStore** (recommended on supported iOS/iPadOS versions): Share/open the `.ipa` directly in TrollStore for permanent installation.
   - **AltStore / SideStore**: Open the app → **My Apps** → **`+`** → select the `.ipa`.
   - **Sideloadly**: Connect your iPhone/iPad via USB, drag the `.ipa` into Sideloadly, and click **Start**.
   - **Feather / ESign / LiveContainer**: Import the `.ipa`, sign with your certificate, and install.

---

## 🤖 Automated CI/CD & Release Sync

This repository includes automated GitHub Actions pipelines so new builds stay fresh and reproducible:

| Workflow | Purpose |
|---|---|
| [`ios-ipa.yml`](.github/workflows/ios-ipa.yml) | Builds both unsigned **`EzHarmony-iPhone.ipa`** and **`EzHarmony-iPad.ipa`** on `macos-15` (Xcode + Kotlin/Native `iosArm64`) and attaches them automatically to GitHub Releases on `v*` tags. |
| [`upstream-sync.yml`](.github/workflows/upstream-sync.yml) | Runs every 6 hours (or manually via `workflow_dispatch`) to sync upstream updates while preserving the iOS/iPadOS port, EzHarmony branding, `README.md`, and `handoff.md`, verifying Kotlin/Native compilation before publishing a new release with both IPAs. |
| [`android.yml`](.github/workflows/android.yml) | Builds Android FOSS APKs. |
| [`desktop-package.yml`](.github/workflows/desktop-package.yml) | Packages Desktop builds for macOS, Windows, and Linux. |

---

## 🛠️ Building from Source

### Prerequisites
- **JDK 21** (Temurin recommended)
- **macOS 15+ with Xcode 16+** (required only for linking/packaging the `.ipa` on `iosArm64`)

### Build Unsigned iPhone & iPad IPAs (macOS)
```bash
git clone https://github.com/danpropc/EzHarmony.git
cd EzHarmony
./scripts/build-ios-ipa.sh --both
```
The two unsigned IPAs will be generated at:
```text
dist/EzHarmony-iPhone.ipa
dist/EzHarmony-iPad.ipa
```

### Verify Kotlin/Native iOS Compilation & Tests (Linux / macOS)
```bash
./gradlew \
  :kotlinYtmusicScraper:jvmTest \
  :kotlinYtmusicScraper:compileKotlinIosArm64 \
  :data:compileKotlinIosArm64 \
  :composeApp:compileKotlinIosArm64 \
  --no-configuration-cache
```

### Run Desktop App
```bash
./gradlew :composeApp:run
```

---

## 📁 Project Structure

```text
EzHarmony/
├── iosApp/                         # Xcode project, SwiftUI host, Assets/AppIcon, Config.xcconfig
├── composeApp/                     # Shared Compose Multiplatform UI + iOS/iPadOS/Android/Desktop targets
├── core/
│   ├── common/                     # Shared models, constants, utilities
│   ├── data/                       # Room/SQLite database, repositories, DataStore settings
│   ├── domain/                     # Domain models & use cases
│   ├── media/                      # Platform media players (AVQueuePlayer on iOS, ExoPlayer/VLC on Android/Desktop)
│   └── service/                    # YouTube Music scraper, lyrics providers, SponsorBlock, AI, etc.
├── scripts/                        # IPA build script, branding overlay script, handoff release updater
└── .github/workflows/              # Automated iOS IPA build & upstream sync workflows
```

---

## ⚖️ Legal Disclaimer

- **Free, Open-Source & Non-Commercial:** EzHarmony is a free, open-source project provided for personal and educational use with no ads, subscriptions, or monetization.
- **Third-Party Client:** EzHarmony acts solely as a third-party client interfacing with publicly accessible YouTube / YouTube Music endpoints. It does not host, store, or distribute copyrighted audio or video files.
- **Support Creators:** Please consider supporting artists and creators directly (e.g., via [YouTube Premium](https://www.youtube.com/premium)).
- **As-Is Warranty:** This software is provided *"AS IS"* without warranty of any kind. Users are responsible for complying with applicable local laws and platform Terms of Service. For code or repository inquiries, please open an issue on [GitHub Issues](https://github.com/danpropc/EzHarmony/issues).

---

## 📄 License

This project is licensed under the **GNU General Public License v3.0 (GPL-3.0)** — see the [LICENSE](LICENSE) file for full details.
