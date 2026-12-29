<p align="center">
  <img src="docs/banner.png" alt="SwiftDM — Swift Download Manager" width="100%" />
</p>

<p align="center">
  <a href="https://github.com/salihdemirer123/SwiftDM/releases/latest">
    <img src="https://img.shields.io/github/v/release/salihdemirer123/SwiftDM?style=for-the-badge&color=00E5FF&labelColor=0D0F12&label=Release" alt="Latest Release" />
  </a>
  <a href="LICENSE">
    <img src="https://img.shields.io/badge/License-GPL--3.0-FF3358?style=for-the-badge&labelColor=0D0F12" alt="GPL-3.0 License" />
  </a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?style=for-the-badge&labelColor=0D0F12&logo=android&logoColor=white" alt="Android 8.0+" />
  <img src="https://img.shields.io/badge/Engine-Mozilla%20GeckoView-FF7139?style=for-the-badge&labelColor=0D0F12&logo=firefox&logoColor=white" alt="Mozilla GeckoView" />
  <img src="https://img.shields.io/badge/UI-EN%20%7C%20TR-5D9BFF?style=for-the-badge&labelColor=0D0F12" alt="Languages EN / TR" />
</p>

<p align="center">
  <strong>SwiftDM (Swift Download Manager)</strong> is an open-source, ad-free Android browser and IDM-style multi-thread media download manager powered by <strong>Mozilla GeckoView</strong>.
</p>

<p align="center">
  <a href="#-download">Download APK</a> •
  <a href="#-demo--screenshots">Demo & Screenshots</a> •
  <a href="#-features">Features</a> •
  <a href="#-tech-stack">Tech Stack</a> •
  <a href="#-building-from-source">Build from Source</a>
</p>

---

## 📥 Download

Get the latest signed APK directly from **[GitHub Releases](https://github.com/salihdemirer123/SwiftDM/releases/latest)**:

| Architecture | File | Recommended For |
| :--- | :--- | :--- |
| **`arm64-v8a`** | `SwiftDM-v1.1.0-arm64-v8a.apk` | **Modern 64-bit Android phones (95%+ of devices)** |
| **`armeabi-v7a`** | `SwiftDM-v1.1.0-armeabi-v7a.apk` | Older 32-bit Android devices |

### Automatic Updates (Obtainium)
Prefer automatic updates directly from GitHub? Add `https://github.com/salihdemirer123/SwiftDM` in **[Obtainium](https://github.com/ImranR98/Obtainium)** — SwiftDM follows clean ABI-tagged GitHub Release naming so Obtainium detects your architecture automatically.

---

## 🎬 Demo & Screenshots

<p align="center">
  <img src="docs/demo.gif" alt="SwiftDM Demo — Splash to HLS Capture & 8-Thread Download" width="270" />
</p>

<p align="center">
  <sub>Splash animation → Real GeckoView browsing → Automatic HLS stream capture → Quality & size picker → 8-thread download</sub>
</p>

<table>
  <tr>
    <td align="center" width="25%">
      <img src="docs/screenshots/01_browser_capture.png" alt="GeckoView Browser & Floating Download Button" />
      <br /><sub><b>1. Built-in GeckoView & Floating Capture</b></sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/02_captured_sheet.png" alt="Captured Media Sheet" />
      <br /><sub><b>2. Smart Stream Grouping & Headers</b></sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/03_quality_picker.png" alt="Quality & Size Selector" />
      <br /><sub><b>3. Clean Quality & Size Picker</b></sub>
    </td>
    <td align="center" width="25%">
      <img src="docs/screenshots/04_downloads.png" alt="8-Thread Downloads Manager" />
      <br /><sub><b>4. Multi-Thread Manager & Live Progress</b></sub>
    </td>
  </tr>
</table>

---

## ✨ Features

- **Real Mozilla GeckoView Browser (Never Android WebView)**
  - Uses Firefox's Gecko engine so sites treat it like a real mobile browser instead of an in-app WebView.
  - Embeds an internal **Firefox WebExtension** (`webRequest.onHeadersReceived` + Native Messaging) to detect `.mp4`, `.webm`, and `.m3u8` streams automatically.
- **Full Session Header Transfer**
  - Every captured stream is handed off to the download engine with the active `Cookie`, `User-Agent`, and `Referer` headers so session-gated links download reliably.
- **IDM-Style Draggable Floating Button (Zero Overlay Permission)**
  - Appears automatically inside the browser when playable media is detected—no `SYSTEM_ALERT_WINDOW` permission required.
- **Multi-Threaded Range Engine (Up to 8 Parallel Threads)**
  - Probes HTTP `206 Partial Content` support, splits files across 4–8 parallel OkHttp streams with `RandomAccessFile`, and falls back seamlessly to single-thread downloads when needed.
  - Full **Pause / Resume / Retry**, persistent Room database history, Android Foreground Service with live speed & progress notifications, and direct export to your public `Downloads/` folder via `MediaStore`.
- **Adaptive HLS (`.m3u8`) Downloader & Lossless MP4 Remux**
  - Master & Media playlist parser with resolution/size selector, relative URL resolution, `EXT-X-KEY` (AES-128), `EXT-X-MAP` (fMP4), and separate audio tracks.
  - **AIMD Dynamic Concurrency Controller** automatically throttles down on HTTP `429`/`503` rate limits and ramps back up to 8 parallel threads cleanly.
  - Remuxes segments losslessly into standard `.mp4` via bundled FFmpeg (`-c copy -bsf:a aac_adtstoasc -movflags +faststart`) for smooth playback across every Android video player.
- **Fast YouTube & Social Media Support (Share Intent + In-Browser)**
  - Share any link from **YouTube, X (Twitter), Instagram, TikTok, Reddit, Twitch, Vimeo**, and more directly to **SwiftDM** for an instant translucent quality picker without opening the full browser.
  - **Hybrid Extraction Engine:** Ultra-fast YouTube extraction via **NewPipeExtractor** (~3s) routed to the 8-thread OkHttp engine, paired with **yt-dlp** (with automatic 24-hour background self-updates) for broad social media coverage.
- **Social Sessions Manager & Anonymous-First Cookie Bridge (`v1.1`)**
  - Built-in **Sessions (Cookies)** manager for **TikTok, Instagram, X (Twitter), and YouTube** with real auth-cookie detection (`sessionid`, `sid_tt`, `ds_user_id`, `auth_token`, `SAPISID`) and per-platform cookie clearing.
  - All requests run **anonymous by default**; if a post hits age/login restrictions, SwiftDM temporarily bridges live GeckoView cookies for that single request (immediately wiping the temp file afterward) or opens it straight inside GeckoView with one tap.
- **Clean, Bilingual & Privacy-First**
  - Full **English & Turkish** UI with first-launch language picker and one-tap `EN / TR` switcher.
  - **Zero ads, zero analytics, zero trackers.**

---

## 🛠️ Tech Stack

| Layer | Technology |
| :--- | :--- |
| **Language & UI** | Kotlin, Jetpack Compose, Material 3 |
| **Browser Engine** | Mozilla GeckoView + Built-in WebExtension |
| **Download Engine** | OkHttp 4 + Kotlin Coroutines (`Range` 206 + AIMD HLS) |
| **Media Extraction & Remux** | NewPipeExtractor, `youtubedl-android` (`yt-dlp` + FFmpeg), Android `MediaMuxer` |
| **Storage & Background** | Room Database, Android Foreground Service (`dataSync`), `MediaStore` |

---

## 🏗️ Building from Source

### Prerequisites
- JDK 17
- Android SDK (compileSdk 37.2 / targetSdk 36 / minSdk 26)

### Debug Build (`arm64-v8a`)
```bash
git clone https://github.com/salihdemirer123/SwiftDM.git
cd SwiftDM
./gradlew assembleDebug
```

### Signed Split Release APKs (`arm64-v8a` & `armeabi-v7a`)
Create a `keystore.properties` file in the project root (ignored by git):
```properties
storeFile=your-release-key.jks
storePassword=your_store_password
keyAlias=your_alias
keyPassword=your_key_password
```
Then run:
```bash
./gradlew assembleRelease
```

---

## ⚖️ Disclaimer & License

- **No DRM Bypass:** SwiftDM is strictly designed for standard web media and supported open streams. It does **not** include any Widevine/DRM decryption or circumvention functionality.
- Users are responsible for complying with the terms of service and copyright laws applicable to the content they download.
- Licensed under the **[GNU General Public License v3.0 (GPL-3.0)](LICENSE)**.
