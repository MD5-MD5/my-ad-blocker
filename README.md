# My Ad Blocker

A lightweight, open-source, **per-app DNS-only ad blocker** for Android (designed with **Motorola Edge 60 Pro / Android 15+** in mind).

It blocks ads **only on the apps you toggle ON**, and because only DNS lookups enter the local VPN interface, **everything else on each app** (HTTPS, video, gaming, VoIP, banking/UPI, logins, downloads, push notifications) goes straight over Wi-Fi / 5G at full speed.

## Features
- **Per-app protection**: Uses Android's `VpnService.Builder.addAllowedApplication()` so unselected apps are 100% untouched.
- **DNS-only routing (`/32` IPv4 + `/128` IPv6)**: Zero full-tunnel proxying, zero SSL certificates, zero speed penalty, fast TCP RST fallback so DNS never hangs.
- **Works offline out of the box**: Bundles a curated, low-breakage mobile ad-serving blocklist (AdMob, DoubleClick, Unity Ads, AppLovin, ironSource, InMobi, Vungle, Chartboost, Pangle, Mintegral, Taboola, Outbrain, etc.) plus a built-in safe allowlist protecting logins, push notifications, payments, and deep links.
- **Optional community blocklists**: One-tap download & update for AdAway Official, Peter Lowe's Ad Servers, OISD Small, HaGeZi Multi Light, and StevenBlack Unified.
- **Live Activity Log with one-tap Allow / Block**: Shows which app requested each domain (Android 10+). If any feature ever stops working in an app, tap **Allow** right on that domain.
- **Pause 15 min**: Quick button (and notification action) to temporarily allow rewarded ads in games.
- **Quick Settings tile** (`Ad Shield`) for your Motorola notification shade.
- **Auto-start after reboot** and **Auto Network DNS** (uses your Wi-Fi / Jio / Airtel DNS first with `1.1.1.1` fallback).

## How to Build & Install on Motorola Edge 60 Pro
1. Open the **Releases** tab on this GitHub repository (or the **Actions** tab → latest successful run → **MyAdBlocker-APK** artifact).
2. Download `app-debug.apk` on your Motorola Edge 60 Pro and install it (allow "Install unknown apps" when prompted).
3. Open **My Ad Blocker**, toggle **ON** only the apps where you want ads blocked, and flip **Ad Shield** ON (approve Android's local VPN prompt).

### Recommended Motorola Edge 60 Pro (Hello UI) Settings
- **Private DNS → Off**: Go to *Settings → Network & internet → Private DNS → Off* so apps don't bypass the local DNS filter via DNS-over-TLS. (The app automatically warns you if Private DNS is active.)
- **Battery → Unrestricted**: Go to *App Info → My Ad Blocker → Battery usage → Unrestricted* so Android keeps Ad Shield running smoothly.

## Honest Limitations
- DNS-based blocking stops third-party ad networks, banners, pop-ups, interstitials, and trackers.
- Ads served from the **exact same domain as regular content** (such as YouTube or Instagram in-feed video ads) cannot be separated by DNS alone.
- Android allows only **one active VPN app** at a time.

## Building Locally
```bash
gradle testDebugUnitTest
gradle assembleDebug
```
The compiled APK is written to `app/build/outputs/apk/debug/app-debug.apk`.
