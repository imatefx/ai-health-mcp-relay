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
