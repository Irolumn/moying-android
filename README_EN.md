<div align="center">

<img src="docs/assets/logo.svg" width="88" height="88" alt="Moying Logo" />

# Moying (墨映)

**Native Android Liquid Glass Video Player built with Kotlin & Jetpack Compose**

[简体中文](README.md) · English

[![Release](https://img.shields.io/github/v/release/Irolumn/moying-android?style=flat-square&color=8FB8FF&labelColor=0D1728&label=Release)](https://github.com/Irolumn/moying-android/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/Irolumn/moying-android/total?style=flat-square&color=5B9BFF&labelColor=0D1728&label=Downloads)](https://github.com/Irolumn/moying-android/releases)
[![Stars](https://img.shields.io/github/stars/Irolumn/moying-android?style=flat-square&color=F5C451&labelColor=0D1728&label=Stars)](https://github.com/Irolumn/moying-android/stargazers)
[![Android](https://img.shields.io/badge/Android-8.0%2B%20(Liquid%20Glass%2013%2B)-3DDC84?style=flat-square&labelColor=0D1728)](#download--install)
[![Kotlin & Compose](https://img.shields.io/badge/Kotlin%20%2B%20Compose-Native-7F52FF?style=flat-square&labelColor=0D1728)](#architecture--liquid-glass-engine)
[![License](https://img.shields.io/badge/License-PolyForm%20Noncommercial%201.0.0-D97706?style=flat-square&labelColor=0D1728)](LICENSE)

[**Download Latest APK**](https://github.com/Irolumn/moying-android/releases/latest) · [Highlights](#highlights) · [Screenshots](#screenshots) · [Liquid Glass Engine](#architecture--liquid-glass-engine) · [Build](#build-from-source)

<br />

<img src="docs/assets/social-preview.png" width="100%" alt="Moying’s new icon and Sakura theme with the Clear Liquid Glass preset on Home, Player, and Appearance" />

</div>

---

**Moying (墨映)** is an open-source native Android video player crafted with pure **Kotlin** and **Jetpack Compose**. On Android 13+, it renders **real-time optical Liquid Glass refraction** powered by custom **AGSL (`RuntimeShader`)** and GPU `RenderEffect` pipelines — paired with **on-device audio-fingerprint intro skipping**, a **resizable spring-physics floating window**, **TVBox / AppleCMS / M3U8 multi-source support**, and **offline episode caching**. Zero ads, zero trackers.

> If you enjoy the Liquid Glass shader architecture or the player experience, consider giving the repo a **Star**!

## Highlights

**3.1.8 · Momo (墨墨) AI Companion** — Ask Momo for taste-aware recommendations in Search or chat scene-by-scene inside the player with cast/character maps, a 60-second rolling subtitle window, optional video frame capture, **live collapsible thinking & research chains**, **multi-site autonomous web search + full webpage reading**, an **on-device editable memory bank**, **customizable persona**, and flexible spoiler controls. Bring your own DeepSeek API key. [Setup and privacy details (Chinese)](docs/deepseek.md)

| Feature | Details |
| --- | --- |
| **Real-Time AGSL Liquid Glass** | On Android 13+, combines shared GPU `GraphicsLayer`, `RenderEffect`, and analytical dual-lens AGSL shaders for live optical refraction, chromatic dispersion, tilt-responsive lighting, and press deformation. Gracefully falls back on Android 8.0–12. |
| **On-Device Audio Intro Skipper** | Compares opening audio fingerprints between consecutive episodes locally (MP4 & HLS VOD), supporting automatic skip or custom intro durations with zero cloud dependency. |
| **Resizable Fluid Floating Window** | Beyond system PiP, includes a custom resizable overlay player with seek scrubbing, episode controls, velocity-projected momentum, and critically damped 2D edge-snap springs. |
| **Flexible Source & Stream Support** | Plays MP4 and HLS (M3U8) streams and imports **TVBox** single/multi-repo configs, **AppleCMS** JSON/XML, **M3U/M3U8** playlists, TXT lists, and direct HTTP(S) URLs with custom headers (`User-Agent`, `Referer`, `Origin`). |
| **Gestures & Offline Downloads** | Brightness/volume swipes, horizontal seek, double-tap pause, hold-for-3× speed, fullscreen glass lock, sleep timer, single/batch resumable offline downloads, local watch history, and favorites. |
| **Fluid Motion & Theme Studio** | Follows Apple HIG-inspired motion & contrast principles ([DESIGN.md](DESIGN.md)) with 1:1 drag-to-dismiss sheets, dynamic cinema color extraction, time-of-day themes, custom wallpapers, and per-zone glass tuning. |

## Screenshots

### v3.1.8 Real-Device Showcase (Journal Light · Liquid Glass)

| Home & Liquid Glass Dock | Light Liquid Glass Settings | Global Search · Ask Momo | In-Player Scene Chat |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/v3.1.8/home-light.jpg" width="210" alt="Moying v3.1.8 Light Journal home screen and Liquid Glass dock"> | <img src="docs/screenshots/v3.1.8/settings-light.jpg" width="210" alt="Moying v3.1.8 Light Liquid Glass appearance settings"> | <img src="docs/screenshots/v3.1.8/ask-momo-light.jpg" width="210" alt="Moying v3.1.8 Ask Momo floating glass search sheet"> | <img src="docs/screenshots/v3.1.8/momo-reply-light.jpg" width="210" alt="Moying v3.1.8 in-player Momo chat with collapsible thinking chain"> |

| Live Thinking & Multi-Site Search | On-Device Memory Bank | Customizable Persona Editor |
| :---: | :---: | :---: |
| <img src="docs/screenshots/v3.1.8/momo-thinking-light.jpg" width="210" alt="Moying v3.1.8 expanded thinking chain showing memory recall and multi-site web search"> | <img src="docs/screenshots/v3.1.8/momo-memory-light.jpg" width="210" alt="Moying v3.1.8 on-device editable memory bank"> | <img src="docs/screenshots/v3.1.8/momo-persona-light.jpg" width="210" alt="Moying v3.1.8 customizable AI companion persona dialog"> |

[**2.7.0 playback changes and test results (Chinese)**](docs/experience-review/playback-2.7.0.md) · Gesture guide, bilingual subtitles, timed comments and glass sampling

[2.6.0 design review (Chinese)](docs/experience-review/README.md) · [Before and after](docs/experience-review/validation.md) · [64 task walkthroughs](docs/experience-review/walkthrough.md) · [Component index](docs/experience-review/inventory.md)

| Cinema home | Search | Library | Offline |
| :---: | :---: | :---: | :---: |
| ![Home](docs/experience-review/images/home.png) | ![Search](docs/experience-review/images/search.png) | ![Library](docs/experience-review/images/library.png) | ![Offline](docs/experience-review/images/offline.png) |

### Previous version

Captured in Moying v2.2.20 on an Android 13 emulator using the light Sakura theme and the Clear Liquid Glass preset.

| Home & Floating Glass Nav | Player & Controls | Library & Watch Progress | Theme & Appearance |
| :---: | :---: | :---: | :---: |
| <img src="docs/screenshots/home.jpg" width="210" alt="Moying Home screen with Liquid Glass navigation capsule and poster grid"> | <img src="docs/screenshots/player.jpg" width="210" alt="Moying Player screen with the Sakura seek bar, subtitle and cast controls"> | <img src="docs/screenshots/history.jpg" width="210" alt="Moying Watch History with resume progress"> | <img src="docs/screenshots/appearance.jpg" width="210" alt="Moying Appearance settings with the Sakura theme selected"> |

The screenshots show Blender Foundation open movies, including Big Buck Bunny and Sintel. [Sintel trailer](https://media.w3.org/2010/05/sintel/trailer.webm) · [CC BY 3.0](https://creativecommons.org/licenses/by/3.0/)

## Download & Install

1. Grab the latest signed APK from [GitHub Releases](https://github.com/Irolumn/moying-android/releases/latest).
2. **Requirements**: Android 8.0+ (API 26); full AGSL Liquid Glass requires **Android 13+ (API 33)**.
3. **In-place upgrades**: All official releases share the same signing certificate so updates preserve your imported sources, favorites, and watch history.

## Architecture & Liquid Glass Engine

Built for Android engineers exploring custom Compose rendering without heavy third-party UI dependencies:

- **Minimal Dependency Footprint**: Built directly on `androidx.core`, `activity-compose`, and `compose-bom` — custom design system, typography scale, icons, and physics live in pure Kotlin.
- **Dual Real-Time Refraction Pipelines**:
  - **UI Surface Glass** ([PageBackdrop.kt](app/src/main/java/com/moying/app/PageBackdrop.kt), [AmbientGlass.kt](app/src/main/java/com/moying/app/AmbientGlass.kt), [NavLiquidGlass.kt](app/src/main/java/com/moying/app/NavLiquidGlass.kt), [NavigationGlassEffect.kt](app/src/main/java/com/moying/app/NavigationGlassEffect.kt)): Shared GPU `GraphicsLayer` → narrow-strip `RenderEffect` → analytical SDF dual-lens AGSL shader with zero CPU bitmap readbacks.
  - **Video Plane Glass** ([VideoBackdrop.kt](app/src/main/java/com/moying/app/VideoBackdrop.kt), [VideoRefraction.kt](app/src/main/java/com/moying/app/VideoRefraction.kt)): Triple-buffered `SurfaceView` `PixelCopy` feeding a dedicated AGSL refraction shader over video overlays, automatically freezing to a single static frame while paused to eliminate idle GPU drain.
- **Interruptible Spring Physics** ([FloatingPlayerWindow.kt](app/src/main/java/com/moying/app/FloatingPlayerWindow.kt), [CapsulePanel.kt](app/src/main/java/com/moying/app/CapsulePanel.kt)): Screen-space velocity tracking, exponential deceleration projection, and Choreographer-driven critically damped springs.
- **Docs**: [Project Map (GEMINI.md)](GEMINI.md) · [Design System (DESIGN.md)](DESIGN.md) · [Release Process (AGENTS.md)](AGENTS.md)

## Build from Source

- **Toolchain**: JDK 17 · Kotlin & Compose Compiler `2.2.21` · AGP `8.7.3` · Gradle `8.9` · Compose BOM `2024.12.01` · `minSdk 26` / `compileSdk 35`
- **Bundled proxy** · [Moying's lightweight core](app/moying-core) for Android arm64 builds on [FlClash at fea29264](https://github.com/chen08209/Clash.Meta/tree/fea29264f541cba170bb8b7dda84697aa1dbcc3b). Mixed subscriptions skip EasyTier, ZeroTier, Tailscale and nodes requiring gVisor. WireGuard with its default stack remains available. For mesh networks, use an external HTTP or SOCKS5 proxy.
- **Building the core** · Put Go 1.21+ on PATH or point `MOYING_GO` to the executable. The first build needs GitHub and Go module access. Gradle pins Go 1.27.5, checks the source and binary SHA-256 hashes and caches the binary under `moying-flclash` in Gradle user home. APK users need no extra software. See [third-party notices](THIRD_PARTY_NOTICES.md).

```bash
# macOS / Linux
./gradlew :app:assembleDebug
```

```powershell
# Windows (handles non-ASCII workspace paths automatically)
.\build-debug.ps1 -JdkPath 'C:\path\to\jdk-17' -SkipInstall
```

## License, Authenticity & Contributing

- **Source License**: Moying’s original source code, shaders, and documentation are licensed under the [PolyForm Noncommercial License 1.0.0](LICENSE) — open for personal study, experimentation, PRs, and noncommercial use; **commercial redistribution, ad-injected repackaging, and paid forks are strictly prohibited** without prior written authorization.
- **Trademarks & Official Builds**: The "墨映" / "Moying" name, icon, and package identity (`com.moying.app`, signing certificate SHA-256 `6D:4A:F5:50:62:2F:76:EC:A7:53:DA:11:F8:04:B0:1D:DC:4D:DE:12:5E:33:70:B4:67:D8:17:73:DE:FC:01:07`) are reserved for official unmodified builds. See [TRADEMARK.md](TRADEMARK.md).
- **Third-Party Components**: Third-party notices and upstream licenses (Apache-2.0 for adapted Kyant Backdrop optical lens code; GNU GPL v3 for the standalone `libmihomo.so` executable and `app/moying-core`) are documented in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) and `app/src/main/assets/licenses/`.
- Bug reports, feature ideas, and pull requests are welcome! See [CONTRIBUTING.md](CONTRIBUTING.md) or join [GitHub Discussions](https://github.com/Irolumn/moying-android/discussions).
