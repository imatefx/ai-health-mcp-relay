# AI Health MCP Relay (Android)

Personal Android app that lets Claude query your health data **live** from **Health Connect**.

```
Claude ──MCP──► services/health-server (relay /mcp) ──WebSocket call──► this phone ──► Health Connect
```

The phone keeps one outbound WebSocket open to the relay (`<relay>/device/ws`). When Claude calls a tool,
the relay forwards a `call`. The phone runs the query against Health Connect and sends back a `result`.
Nothing is uploaded ahead of time, and the server stores no health data. The phone defines the tools: it
sends its tool manifest in `hello`. The wire format is defined in
[`docs/relay-protocol.md`](../../docs/relay-protocol.md).

Health Connect aggregates data written by Samsung Health / Galaxy Watch, Google Fit, Fitbit and other
apps, so this app only talks to Health Connect. The Google Fit APIs are deprecated and not used.

## Build

Requirements: JDK 21, and an Android SDK with platform 36 (`local.properties` → `sdk.dir=...`).

```sh
export JAVA_HOME=$(/usr/libexec/java_home -v 21)   # JDK 25 may break Gradle
./gradlew :app:assembleDebug :app:testDebugUnitTest :app:lintDebug
./gradlew :app:installDebug                         # install on a connected device/emulator
```

Stack: AGP 9.5.3 (built-in Kotlin), Kotlin 2.4.21, Jetpack Compose (Material 3), Health Connect client
1.1.0, OkHttp WebSocket, DataStore and kotlinx.serialization. minSdk is 28; compile and target SDK are 36.
Versions are in `gradle/libs.versions.toml`. The Compose BOM, core, lifecycle and OkHttp are pinned to the
newest releases that still compile against SDK 36. Newer releases require compileSdk 37.

## Setup on the phone

1. **Health Connect.** On Android 14+ it is built into the OS (Settings → Security & privacy → Privacy →
   Health Connect). On Android 9–13, install the Health Connect app from the Play Store. The app shows an
   "Open Play Store" button if Health Connect is missing or needs an update.
2. **Samsung Health → Health Connect.** Samsung Health does not share data until you turn it on:
   Samsung Health → ⋮ → Settings → **Health Connect**, then allow Samsung Health to *write* the data types
   you want (steps, sleep, heart rate, exercise, …). Galaxy Watch data reaches Health Connect through
   Samsung Health, so the watch must sync to Samsung Health first. Fitbit and Google Fit have similar
   "Health Connect" toggles in their own settings.
3. **App priority (de-duplication).** Several apps may write the same data, for example Samsung Health and
   Google Fit both counting steps. Set their order in Health Connect → App permissions / Data and access →
   *pick a data type* → **App priority**. Totals such as daily steps, sleep minutes and heart-rate averages
   come from Health Connect's aggregate API, which removes duplicates using that priority.
   `get_raw_records` returns individual records from every app, which can overlap.
4. In **AI Health MCP Relay**, tap **Grant permissions** and allow the data types. If your device supports
   them, you are also asked for:
   - **Access data in the background.** Allow it. Queries arrive while the app is not on screen, and
     Health Connect may refuse reads from an app that is not in the foreground. A foreground service
     alone is not guaranteed to count. Without this permission, such calls return an error that tells
     Claude to grant it.
   - **Access past data.** Without it, Health Connect only allows reads from up to 30 days before the
     app's first permission grant.
5. Enter the **relay base URL** and the **device token** (the server's `DEVICE_TOKEN`), then turn on
   **Keep connected**.
6. **Notification.** On Android 13+ you are asked to allow notifications. The relay runs as a
   `specialUse` foreground service: a user-initiated, persistent connection to the relay you paired
   (hosted or self-hosted), so your AI assistant can request Health Connect data on demand. Data is read
   only when requested and sent only to that assistant; the relay does not store it. The persistent
   "Health relay connected / connecting / offline" notification has a **Pause** action, which stops the
   service and turns off Keep connected until you tap **Resume**.
7. **Battery.** If the app is still battery-optimised, the home screen shows **Stay reachable**. Tap
   **Open battery settings**: Android opens its battery optimisation list, where you pick AI Health MCP
   Relay (switch the list to all apps if needed) and choose **Don't optimise**. On Samsung the same button
   opens the app battery list: pick the app and choose **Unrestricted** (also under Settings → Apps → AI
   Health MCP Relay → Battery), and keep the app out of "Sleeping apps". Otherwise Doze
   can suspend the socket and the phone shows as offline to Claude. The app does not declare
   `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (Play restricts it), so you make this choice in system settings.

With Keep connected on, the service starts again after a reboot or an app update.

**Test a tool locally** runs `get_health_overview` in-process, so you can check Health Connect access
without the server.

## Relay URL

| Where the relay runs          | URL to enter                         | Notes                                                    |
|-------------------------------|--------------------------------------|----------------------------------------------------------|
| Tailscale (recommended)       | `https://<machine>.<tailnet>.ts.net` | e.g. `tailscale serve --bg 3000`; uses `wss://`. Works in all builds. |
| Your Mac, app in an emulator  | `http://10.0.2.2:3000`               | `10.0.2.2` is the emulator's alias for the host.         |
| Your Mac, phone over USB      | `http://localhost:3000`              | after `adb reverse tcp:3000 tcp:3000`.                   |
| LAN IP                        | `http://192.168.x.y:3000`            | **debug builds only** (see below).                       |

`http://` becomes `ws://` and `https://` becomes `wss://`. The app connects to `<url>/device/ws`.

### Cleartext (http) policy

- `res/xml/network_security_config.xml` (all builds): HTTPS only, except `10.0.2.2`, `localhost` and
  `127.0.0.1`.
- `src/debug/`: the debug manifest sets `android:usesCleartextTraffic="true"`, and the debug
  `network_security_config.xml` permits cleartext everywhere. The override is needed because a network
  security config overrides the manifest attribute. Release builds stay HTTPS-only.

## Connection behaviour

- The phone sends `hello` (device, IANA timezone, tool manifest) on open. It reports **Connected** once
  the relay replies `welcome`.
- OkHttp sends a ping every 20 s. On any drop the phone reconnects with backoff: 1 s, doubling to a 60 s
  cap, with jitter. It also reconnects immediately when a network becomes available.
- Some failures stop reconnection until you toggle Keep connected again:
  - HTTP 401 (bad token).
  - Close code `4000`: another phone connection replaced this one.
  - Close code `4002`: the relay rejected `hello`.
- Each `call` runs in its own coroutine under its `timeoutMs`, with at most 4 running at once.
  Unknown tools, bad arguments, missing permissions and Health Connect errors become
  `isError: true` results.

## Tools

All dates are local `YYYY-MM-DD` dates in the phone's timezone. Ranges (`from`/`to`) are inclusive.
Each result is compact JSON in a single text item, kept under about 512 KiB.

| Tool                     | Default range  | Max span      | Notes                                                        |
|--------------------------|----------------|---------------|--------------------------------------------------------------|
| `get_health_overview`    | –              | –             | date, timezone, permissions, background/history access       |
| `get_daily_summaries`    | 7 days         | 92            | aggregate totals per day + dataOrigins                       |
| `get_sleep_sessions`     | 7 days         | 92            | dated by end date; in-bed/asleep/stage minutes               |
| `get_exercise_sessions`  | 14 days        | 366           | per-session distance/kcal/HR via aggregate (best effort)     |
| `get_heart_rate`         | 7 days / today | 92 / 7        | `bucket=day\|hour`; plus daily resting HR and HRV            |
| `get_vitals`             | 30 days        | 366           | SpO2 and blood pressure readings                             |
| `get_body_measurements`  | 90 days        | 731           | weight, body fat, height                                     |
| `get_nutrition`          | 7 days         | 92            | meals + aggregate daily totals                               |
| `get_raw_records`        | today          | 31            | `type` required, `limit` 1–500 (default 100); can overlap    |

## Security notes

- The relay URL, device token and device id are stored in **Preferences DataStore** in app-private
  storage. They are not additionally encrypted, because Jetpack Security's `EncryptedSharedPreferences`
  is deprecated. Backup and device transfer of app data are disabled (`allowBackup=false` plus
  `data_extraction_rules.xml` for Android 12+ and `backup_rules.xml` for older versions), so the token
  is not copied off the device. `ReleaseManifestTest` checks this.
- No secrets are hardcoded. Use a long random `DEVICE_TOKEN` and prefer the HTTPS (Tailscale) URL.
- The app only reads from Health Connect. It never writes.

## Layout

```
app/src/main/java/com/imatefx/healthmcp/
  data/SettingsStore.kt                 DataStore: relay URL, device token, keep-connected, device id
  health/HealthTypes.kt                 type name ↔ Health Connect record class ↔ permission
  health/HealthConnectGateway.kt        availability, feature checks, permissions, Play Store intent
  health/RecordMapper.kt                raw record → JSON; exercise/sleep/BP/meal enum names
  relay/RelayProtocol.kt                hello / call / result / welcome messages
  relay/RelayConnection.kt              OkHttp WebSocket, backoff, call dispatch (Semaphore(4), timeouts)
  relay/RelayService.kt                 specialUse foreground service + notification + network callback
  relay/RelayStatus.kt                  shared StateFlow, Backoff, URL mapping
  relay/BootReceiver.kt                 restart after boot / update when Keep connected is on
  relay/tools/                          HealthTool interface, ToolRegistry, Args/DateRange, one file per tool
  ui/MainActivity.kt, MainViewModel.kt  Compose screen
  ui/PermissionsRationaleActivity.kt    privacy rationale required by Health Connect
app/src/test/java/…                     JVM unit tests (protocol, args, registry manifest, sleep math)
```

Play Console answers (special-use foreground service, Health Connect declarations, Data safety) are in
[`docs/play-console.md`](docs/play-console.md).
