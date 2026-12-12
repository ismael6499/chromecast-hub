# CastHub

Fast, lightweight multi-Chromecast & Android TV universal remote controller written in **100% Java** using the native **Android TV Remote v2** protocol (`_androidtvremote2._tcp`) with isolated persistent per-TV TLS pairing certificates, an optional **CastHub TV Companion** (`:tv-companion`) service, and a **Wear OS** (`:wear`) wrist controller configurable visually from the phone.

## Architecture

- `:remote-core` — Pure Java 17 library (`ProtoWriter`/`ProtoReader`, `PoloMessages`, `RemoteMessages`, `TvCertificateManager`, `PairingClient`, `RemoteSession`, `RemoteSessionPool`, `TvProfileStore`, `WearLayoutConfig`, `WearSyncPayload`) with JUnit 4 unit tests.
- `:app` — Mobile controller (`com.nitsutech.casthub`, v1.3.13) using Material Components 3, ViewBinding, `NsdManager`, `OnBackPressedDispatcher`, `CompanionClient`, `OmniTvClient`, `YoutubeQueueClient`, customizable pad/button layouts, drag-to-reorder saved TVs, live Wear state sync, and the visual **Galaxy Watch Layout Editor** (`WearConfiguratorActivity`) + Bluetooth DataLayer bridge (`PhoneWearListenerService`).
- `:tv-companion` — Android TV companion (`com.nitsutech.casthub.tv`, v1.0.2) hosting an embedded LAN HTTP API on port `8787`, `_casthub-companion._tcp.` mDNS beacon, `MediaProjection` on-demand preview, `NotificationListenerService` media session sync, and `AccessibilityService` pointer/OSD/text injection.
- `:wear` — Wear OS wrist remote (`com.nitsutech.casthub`, v1.2.10) in 100% Java with Material You remote card, pastel-blue live volume (`level/max` + `%`) and media rockers, colorful non-closing 2-column actions grid, streaming app launcher grid, OmniTV controls & brightness slider dialog, hybrid DataLayer bridge + direct Wi-Fi fallback, rotary bezel TV volume, voice-to-TV dictation, watch keyboard, and live synced layout pages/buttons.

## Features

- **Pair Once, Remember Forever**: Isolated PKCS#12 (`.p12`) client certificate and pinned server SHA-256 fingerprint per saved TV profile.
- **Auto-Discovery + Manual IP**: Local mDNS scanning (`_androidtvremote2._tcp.`) with automatic DHCP IP updates and manual `IP:port` fallback.
- **Full Material 3 Remote**: Classic D-Pad (hold-to-repeat), Touchpad swipe mode, Virtual TV Mouse Cursor mode, customizable pad dimensions & startup mode, reorderable remote buttons & extra action tiles, left/right volume rocker placement, navigation/transport/volume/power controls, and mobile Keyboard (IME + Companion clipboard/setText).
- **Global Batch Actions**: Concurrent *Pause All TVs*, *Mute All TVs*, and *Power Off All TVs* with per-TV result reporting.
- **TV Companion & OmniTV Hub**: Live 2 FPS TV screen preview (non-DRM content), universal Now Playing artwork + seekbar, YouTube Lounge queue browser, live volume slider, full installed TV apps list, corner OSD notices, URL launcher, storage/RAM diagnostics, and token-authenticated **OmniTV** LAN integration (`X-OmniTV-Token`) for brightness, blue light filter, grayscale, captions/translation, sleep timer, AI assistant actions, and voice dictation into focused TV text fields.
- **Wear OS + Visual Watch Configurator**: Live circular watch preview on the phone with drag-and-drop page/button reordering, corner slot customization, rotary bezel volume, voice-to-TV dictation, watch keyboard input, brightness slider dialog, and dedicated OmniTV watch controls.
- **Bilingual UI**: Full English (`values/strings.xml`) and Spanish (`values-es/strings.xml`) localization across all modules.

## Build & Test

```bash
node scripts/audit-i18n.js
node scripts/test-ui-audit.js
./gradlew test :app:assembleDebug :tv-companion:assembleDebug :wear:assembleDebug
```

## License

MIT
