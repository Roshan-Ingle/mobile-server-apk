# Mobile Server

A native Android app that turns any ARM64 phone into a portable web and Node.js server with built-in Cloudflare Tunnels.

Built as a personal hobby project to host static folders and lightweight Node.js apps directly from an Android phone without needing root access, a PC, or a paid VPS.

![Platform](https://img.shields.io/badge/Platform-Android%20ARM64-3DDC84?style=flat-square)
![Language](https://img.shields.io/badge/Language-Java%20%2F%20C%2B%2B-orange?style=flat-square)
![Runtime](https://img.shields.io/badge/Node.js-v18.20.4-339933?style=flat-square)
![Release](https://img.shields.io/badge/Release-v2.2.1-blue?style=flat-square)

---

## Overview

Most mobile networks sit behind Carrier-Grade NAT (CGNAT) and rotate IP addresses frequently, which blocks incoming traffic to a phone. Mobile Server solves this by pairing a local HTTP server and an embedded Node.js runtime with an outbound Cloudflare Tunnel (`cloudflared`), all running inside a foreground Android service.

## Key Features

- **Static Folder Hosting (`LocalHttpServer`)**: Pick any folder using Android's Storage Access Framework (SAF) and serve it on a local port (`1024-65535`). Serves `index.html` automatically, handles subfolder redirects, and renders a dark directory listing when no index file exists.
- **Built-in Node.js v18.20.4 (`NodeRunner`)**: Bundles `nodejs-mobile` (`libnode.so`) with a custom NDK-compiled C++ PIE launcher (`libnodeexec.so`) so pure-JavaScript servers (Express, Hono, Fastify, WebSockets, bots) run directly on the phone.
- **Bundled Cloudflare Tunnel (`TunnelManager`)**: Packages official `cloudflared-linux-arm64` as `libcloudflared.so` (`extractNativeLibs="true"`) to comply with Android 10+ W^X security rules.
- **Quick Tunnels & Custom Domains**: Launch an instant public `trycloudflare.com` URL with zero setup, or sign in via Cloudflare's browser redirect flow to attach a custom domain with automatic Named Tunnel and CNAME creation.
- **Multi-Site & Multi-Tunnel Support**: Run multiple static folders and Node.js apps at the same time, each with its own port, tunnel, live log viewer, and ON/OFF toggle.
- **Low Idle Battery Usage & Dynamic IP Recovery**: Uses `--ha-connections 1 --protocol http2` to cut idle radio wakeups, avoids unnecessary wake locks, and automatically reconnects tunnels when switching between Wi-Fi and 4G/5G.
- **Auto-Start on Reboot (`BootReceiver`)**: Restores active sites automatically after a phone restart when background autostart is allowed.
- **Material 3 Dark UI**: Clean dark interface with site cards, status badges, 1-tap copy/open actions, and live stdout/stderr log inspection.

## Tech Stack

- **Android App**: Java (Android SDK, Storage Access Framework, Foreground Service, `ConnectivityManager.NetworkCallback`)
- **Native Launcher**: C++ (`native/nodeexec.cpp`, compiled with Android NDK `aarch64-linux-android24-clang++`)
- **Bundled Binaries (ARM64)**: `cloudflared-linux-arm64` and `nodejs-mobile` v18.20.4 (`libnode.so` + `libc++_shared.so`)
- **Build Pipeline**: Custom headless Python APK builder (`build_mobile_server.py`) automated via GitHub Actions

## Project Structure

```text
mobile-server-apk/
├── .github/workflows/build.yml         # Automated ARM64 build & GitHub Release workflow
├── build_mobile_server.py              # Headless Android SDK APK compiler and signer
├── native/
│   └── nodeexec.cpp                    # PIE launcher that loads libc++_shared.so and libnode.so
└── src/com/onebit/mobileserver/
    ├── MainActivity.java               # Material 3 dark UI, site cards, CF login, and logs dialog
    ├── ServerService.java              # Persistent Foreground Service managing active sites
    ├── LocalHttpServer.java            # Lightweight HTTP server with SO_REUSEADDR & SAF streaming
    ├── NodeRunner.java                 # Node.js v18 process manager with node_modules preservation
    ├── TunnelManager.java              # cloudflared process manager, Android DNS fix, & CF API client
    ├── SiteConfig.java                 # Site model and local persistence
    └── BootReceiver.java               # Restarts active sites on BOOT_COMPLETED
```

## Download & Installation

1. Download the latest signed ARM64 APK from the [Releases](https://github.com/Roshan-Ingle/mobile-server-apk/releases/latest) page (`Mobile-Server.apk`, v2.2.1).
2. Install the APK on an Android ARM64 device (allow installation from unknown sources if prompted).
3. Tap **+ Add Site**, pick a static folder or a Node.js project folder, and toggle the site ON.
4. For 24/7 operation on OEM skins (such as vivo Funtouch OS or MIUI), set battery usage to **Unrestricted** and allow **Background Autostart** in Android App Settings.

## Building from Source

The repository builds automatically using GitHub Actions (`.github/workflows/build.yml`). To trigger a fresh build:

1. Fork or clone this repository.
2. Run the **Build Mobile Server APK** workflow from the **Actions** tab.
3. The workflow fetches `cloudflared-linux-arm64` and `nodejs-mobile` v18.20.4, compiles `libnodeexec.so` with the Android NDK, builds and signs `Mobile-Server.apk` via `build_mobile_server.py`, and publishes it as a release asset.

## Known Limitations

- **ARM64 Only**: Built specifically for `arm64-v8a` Android devices.
- **No Runtime `npm install`**: Dependencies for Node.js apps should be pre-installed in the project's `node_modules/` folder (pure-JS packages work smoothly; native C/C++ `.node` addons like `sharp` or `better-sqlite3` are not supported).

## Author

Built as a personal hobby project by **Roshan Ingle** ([GitHub](https://github.com/Roshan-Ingle)).
