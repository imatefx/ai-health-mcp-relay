# Changelog

All notable changes to this repository are recorded here, per component.
The format follows [Keep a Changelog](https://keepachangelog.com/en/1.1.0/) and each component uses
[Semantic Versioning](https://semver.org/). Every change lands through a pull request that adds an entry
under **Unreleased**. Releases are tagged per component:

| Component | Version lives in | Tag |
|---|---|---|
| Android app | `apps/android/app/build.gradle.kts` (`versionName`, `versionCode`) | `android-vX.Y.Z` |
| relay-core (npm) | `packages/relay-core/package.json` | `relay-core-vX.Y.Z` |
| Self-host relay | `services/mcp-relay/package.json` | `mcp-relay-vX.Y.Z` |

## [Unreleased]

### Docs
- README links the hosted beta and its privacy, terms, support and account-deletion pages; ChatGPT connector steps.
- README header: link rows and example questions centred; tagline no longer Claude-only.

## Android app 0.3.5 - 2026-12-03

### Added
- Release builds also produce a signed Android App Bundle (`.aab`), checked with `jarsigner` and attached to the
  GitHub release next to the APK. The bundle is what gets uploaded to Google Play.
- Play Store listing assets in `apps/android/play/`: the feature graphic and five framed phone screenshots (rendered
  by `render-store-assets.sh`) and paste-ready listing text in `listing.md`.

## Android app 0.3.4 - 2026-12-01

### Changed
- New app icon and logo: an adaptive launcher icon (with an Android 13+ themed-icon layer), a matching
  notification icon and home-screen header mark, the Play Store icon (`apps/android/play/icon-512.png`, rendered by
  `apps/android/play/render-icon.sh`) and the README logo (`docs/images/logo.svg`).

## Android app 0.3.3 - 2026-12-01

### Added
- An "About" section at the bottom of the home screen with links to the privacy policy, terms, account
  deletion and support pages on https://health.imatefx.com, the support email, the open source code and
  licenses on GitHub, and the app version. Links open in the browser (or mail app); no new dependency.
- Unit checks on the release manifest and XML resources: backup and device transfer stay off for the
  DataStore that holds the device token, no Health Connect write permissions, HTTPS only apart from
  device loopback, and the Health Connect permissions rationale entry points are declared.
- `android:fullBackupContent` rules for Android 11 and lower that exclude all app data, in addition to
  `allowBackup="false"` and the Android 12+ data extraction rules.
- `apps/android/docs/play-console.md`: paste-ready Play Console answers for the special-use foreground
  service (with a demo-video checklist), the Health Connect permission declarations and the Data safety form.
- The release manifest checks also fail if `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` comes back, and require the
  special-use foreground service subtype to cover self-hosted relays.

### Changed
- Rewrote the Health Connect permissions rationale screen (shown from Health Connect and, on Android 14+,
  from system settings): health data is read only when your connected AI client asks, sent only to that
  client through the relay, never stored on the relay's servers, and never used for ads. It links to the
  privacy policy and account deletion page.
- "Stay reachable" no longer asks for the battery exemption directly. Its **Open battery settings** button
  opens Android's battery optimisation list, where you pick the app and choose Don't optimise (on Samsung:
  Battery → Unrestricted); if a phone has no such list, it opens the app's settings page. The card still
  hides itself once the app is exempt.
- Reworded the special-use foreground service description for Play review: a user-initiated, persistent
  connection to the relay you paired (hosted or self-hosted), data read only on request and sent only to your
  assistant, not stored on the relay, and paused from the notification at any time. The README now matches
  (the notification action is Pause, not Stop).

### Removed
- The `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` permission, which Google Play restricts.

## Android app 0.3.2 - 2026-12-01

### Added
- Signed release APKs: every `android-v*` tag builds, signs and verifies the APK in CI and attaches it
  (with a SHA-256 checksum) to the GitHub release. Install it straight from the latest release.

### Docs
- New README with screenshots, a feature overview and a hosted quick start.

## Android app 0.3.1 - 2026-12-01

### Added
- The relay notification shows when your AI last read data ("Last request 2 min ago (get_steps)"):
  tool name and time only, never health values; the lock screen shows only the connection state.
- "Pause" replaces "Stop" and leaves a dismissible "Relay paused" notification with a Resume action.
- A separate "Account alerts" notification, posted once, when the phone is removed from your account.

### Changed
- Plain-language notification text, brand colour, silent updates, and no reposting when nothing changed.

## Android app 0.3.0 - 2026-12-01

### Added
- Pair with a hosted relay account by scanning the dashboard QR code, opening an `aihealthmcp://pair`
  link, or entering a pairing code. The confirm step ignores touches through overlays (tapjacking guard).
- "Pair with code" defaults to the hosted relay (https://health.imatefx.com); a self-hosted relay can
  still be entered, and an existing self-hosted address is never replaced silently.
- Unpair this phone, and a clear "removed from your account" state when the relay revokes the phone
  (close code 4003).

### Changed
- Redesigned the app: a live connection card (status, host, keep connected), a compact Health Connect
  permission summary, restyled pairing screens, Material You colours with light and dark themes.
- Manual relay URL and token setup moved into a collapsed "Self-hosted relay" section.

## Android app 0.2.0 - 2026-12-01

### Fixed
- Undercounted first day in grouped Health Connect aggregates (Samsung Health first-day quirk).

### Added
- Unit, integration and emulator e2e test layers with 80% line coverage enforced.

## relay-core 0.2.0 - 2026-12-01

### Added
- First npm release as `@imatefx/health-mcp-relay-core`: `DeviceHub`, `buildMcpServer`, manifest store.

## Self-host relay 0.2.0 - 2026-12-01

### Added
- Moleculer relay with OAuth 2.1 (dynamic client registration, PKCE, rotating refresh tokens),
  Docker image, and a `deploy/vps` Compose bundle with Caddy.
