# CastHub

Fast, lightweight multi-Chromecast & Android TV universal remote controller written in **100% Java** using the native **Android TV Remote v2** protocol (`_androidtvremote2._tcp`) with isolated persistent per-TV TLS pairing certificates, plus an optional **CastHub TV Companion** (`:tv-companion`) app for live screen preview, universal Now Playing media sync, full installed apps launcher, virtual mouse pointer, OSD notices, and TV diagnostics.

## Architecture

- `:remote-core` — Pure Java 17 library (`ProtoWriter`/`ProtoReader`, `PoloMessages`, `RemoteMessages`, `TvCertificateManager`, `PairingClient`, `RemoteSession`, `RemoteSessionPool`, `TvProfileStore`) with JUnit 4 unit tests.
- `:app` — Mobile controller (`com.nitsutech.casthub`, v1.1.0) using Material Components 3, ViewBinding, `NsdManager`, `OnBackPressedDispatcher`, and `CompanionClient`.
- `:tv-companion` — Android TV companion (`com.nitsutech.casthub.tv`, v1.0.0) hosting an embedded LAN HTTP API on port `8787`, `_casthub-companion._tcp.` mDNS beacon, `MediaProjection` on-demand preview, `NotificationListenerService` media session sync, and `AccessibilityService` pointer/OSD/text injection.

## Features

- **Pair Once, Remember Forever**: Isolated PKCS#12 (`.p12`) client certificate and pinned server SHA-256 fingerprint per saved TV profile.
- **Auto-Discovery + Manual IP**: Local mDNS scanning (`_androidtvremote2._tcp.`) with automatic DHCP IP updates and manual `IP:port` fallback.
- **Full Material 3 Remote**: Classic D-Pad (hold-to-repeat), Touchpad swipe mode, Virtual TV Mouse Cursor mode, navigation/transport/volume/power controls, and mobile Keyboard (IME + Companion clipboard/setText).
- **Global Batch Actions**: Concurrent *Pause All TVs*, *Mute All TVs*, and *Power Off All TVs* with per-TV result reporting.
- **TV Companion Hub**: Live 2 FPS TV screen preview (non-DRM content), universal Now Playing artwork + seekbar, live volume slider, full installed TV apps list, corner OSD notices, URL launcher, and storage/RAM diagnostics.
- **Bilingual UI**: Full English (`values/strings.xml`) and Spanish (`values-es/strings.xml`) localization.

## Build & Test

```bash
node scripts/audit-i18n.js
node scripts/test-ui-audit.js
./gradlew test :app:assembleDebug :tv-companion:assembleDebug
```

## Roadmap

- **Wear OS Companion (`:wear`)**: Wrist remote controls, voice-to-TV dictation, watch keyboard input, and quick media/volume controls.

## License

MIT
