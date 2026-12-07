# CastHub

Fast, lightweight multi-Chromecast & Android TV universal remote controller written in **100% Java** using the native **Android TV Remote v2** protocol (`_androidtvremote2._tcp`) with isolated persistent per-TV TLS pairing certificates.

Pair each Chromecast once, store its isolated PKCS#12 client identity, and switch between all your TVs in one tap without ever re-entering screen codes.

## Features

- **Pair Once, Remember Forever**: Isolated PKCS#12 (`.p12`) client certificate and pinned server SHA-256 fingerprint per saved TV profile (`TvCertificateManager` + `TvProfileStore`).
- **Auto-Discovery + Manual IP**: Local mDNS scanning (`_androidtvremote2._tcp.`) via `NsdManager` with `WifiManager.MulticastLock`, automatic DHCP IP synchronization, and manual `IP:port` pairing fallback.
- **Instant Reopen & On-Demand Session Pool**: Restores the last active TV on startup and maintains lightweight `RemoteSession` connections keyed by `tvId`.
- **Full Material 3 Dark-First Remote**:
  - Classic **D-Pad** with hold-to-repeat (`START_LONG` / `END_LONG`) and **Touchpad** swipe mode (swipe navigation, tap OK, two-finger tap Back).
  - Navigation, transport, CEC Power, Volume/Mute controls, and mobile **Keyboard (IME)** text injection.
  - **Live TV Telemetry**: Displays power state, volume level/mute, and active foreground app package when reported by the TV.
  - **Quick App Launcher**: Preconfigured shortcuts (YouTube, Netflix, Prime Video, Disney+, Twitch, Spotify) plus custom deep-link shortcuts.
- **Global Batch Actions**: Execute *Pause All TVs*, *Mute All TVs*, or *Power Off All TVs* concurrently across all paired TVs with per-TV result reporting.
- **Bilingual UI**: Full English (`values/strings.xml`) and Spanish (`values-es/strings.xml`) localization.

## Architecture

- `:remote-core` — Pure Java 17 library (`ProtoWriter`/`ProtoReader`, `PoloMessages`, `RemoteMessages`, `TvCertificateManager`, `PairingClient`, `RemoteSession`, `RemoteSessionPool`, `TvProfileStore`) with JUnit 4 tests.
- `:app` — Native Android application (`com.nitsutech.casthub`) using Material Components 3, ViewBinding, `NsdManager`, and `OnBackPressedDispatcher`.

## Build & Test

```bash
# Run i18n and layout audits
node scripts/audit-i18n.js
node scripts/test-ui-audit.js

# Run unit tests and build debug APK
./gradlew test assembleDebug
```

The compiled debug APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

## Roadmap

- **Wear OS Companion**: Wrist remote controls, voice-to-TV text dictation, and watch keyboard input.
- **Non-Invasive Now Playing Telemetry**: Optional CastV2 (`8009`) / DIAL metadata reader for media title and artwork.

## License

MIT
