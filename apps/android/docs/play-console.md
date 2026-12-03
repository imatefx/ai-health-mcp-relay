# Play Console answers

Paste-ready text for the Play Console forms. The facts come from the code: `app/src/main/AndroidManifest.xml`,
`relay/RelayService.kt`, `relay/RelayProtocol.kt`, `pairing/PairingClient.kt`, `health/HealthTypes.kt` and
`ui/PermissionsRationaleActivity.kt`. If any of those change, update this file. The store listing text and
graphics are in `../play/` (`listing.md`).

## Foreground service: special use

**Type:** `specialUse` (`RelayService`), with `FOREGROUND_SERVICE_SPECIAL_USE`.

**Description** (same text as `PROPERTY_SPECIAL_USE_FGS_SUBTYPE` in the manifest):

> Keeps a user-initiated, persistent connection to the relay the user paired (hosted or self-hosted) so the
> user's AI assistant can request their Health Connect data on demand. Data is read only when requested and sent
> only to that assistant; it is not stored on the relay. The user can pause the connection from the notification,
> or turn it off in the app, at any time.

**Why no other type fits:** the service holds an outbound WebSocket open so requests from the user's AI assistant
can reach the phone at any time. It is not media, location, a phone call, a data sync or a one-off transfer
(`dataSync` is limited in duration and does not cover an idle, long-lived connection), and there is no system API
that delivers these requests instead.

**User control:**
- The service runs only while **Keep connected** is on. Pairing the phone with the user's account turns it on
  (the pairing screen says so); for a self-hosted relay the user turns it on after entering the relay address.
- The ongoing notification ("Health relay connected / connecting / offline") has a **Pause** action. Pause stops the
  service, turns off Keep connected and posts a dismissible "Relay paused" notice with **Resume**.
- In the app the user can turn off Keep connected or **Unpair**.
- After a reboot or app update the service starts again only if Keep connected is on.

**Demo video checklist** (one take, about 1–2 minutes):
1. Fresh install. Open the app and show the home screen without a connection.
2. On the website choose **Pair a phone**; in the app tap **Enter pairing code** (or scan the QR), enter the
   code and confirm the relay host.
3. Grant the Health Connect permissions, including background and history access if offered.
4. Show the ongoing notification appearing: "Health relay connected".
5. Leave the app (home screen, screen off for a moment). In the AI assistant, ask a health question
   (for example "How many steps did I take this week?") and show the answer.
6. Pull down the notification: it now shows "Last request … (tool name)". No health values appear.
7. Tap **Pause** in the notification: the ongoing notification goes away and "Relay paused" appears. Ask the AI
   again and show that it cannot reach the phone.
8. Tap **Resume**, then show the in-app **Keep connected** switch and **Unpair**.

## Health Connect permissions

The app only reads. Write permissions exist only in the debug source set for instrumented tests
(`src/debug/AndroidManifest.xml`) and are not in release builds; `ReleaseManifestTest` checks this.

**Feature summary:** the user connects an AI assistant (for example Claude) to their phone through a relay. When
the user asks the assistant a question about their health or activity, the assistant calls a tool, the phone reads
just the Health Connect data that question needs and sends the answer back to that assistant. Nothing is read in
advance or uploaded in bulk, and the relay stores no health data.

| Permission | Data | Why |
|---|---|---|
| `READ_STEPS` | Steps | Daily step totals and trends ("How active was I this week?"). |
| `READ_DISTANCE` | Distance | Distance walked or run per day and per workout. |
| `READ_ACTIVE_CALORIES_BURNED` | Active calories | Energy burned through activity, per day and per workout. |
| `READ_TOTAL_CALORIES_BURNED` | Total calories | Total daily energy expenditure, for diet and activity questions. |
| `READ_EXERCISE` | Exercise sessions | Workout list with type, duration and per-session stats. |
| `READ_SLEEP` | Sleep sessions | Sleep duration and stages per night. |
| `READ_HEART_RATE` | Heart rate | Daily and hourly heart rate, and heart rate during workouts. |
| `READ_RESTING_HEART_RATE` | Resting heart rate | Daily resting heart rate trend. |
| `READ_HEART_RATE_VARIABILITY` | HRV (RMSSD) | Recovery and stress trends. |
| `READ_OXYGEN_SATURATION` | Blood oxygen (SpO2) | Vitals readings the user asks about. |
| `READ_BLOOD_PRESSURE` | Blood pressure | Vitals readings the user asks about. |
| `READ_WEIGHT` | Weight | Body measurement trends. |
| `READ_BODY_FAT` | Body fat | Body composition trends. |
| `READ_HEIGHT` | Height | Context for body measurements (for example BMI). |
| `READ_NUTRITION` | Nutrition | Meals and daily nutrient totals. |
| `READ_HYDRATION` | Hydration | Daily water intake. |

**Background read (`READ_HEALTH_DATA_IN_BACKGROUND`):**

> Requests from the user's AI assistant arrive while the app is not on screen: the user is typing in the
> assistant, not looking at this app. The app reads Health Connect from its user-initiated foreground service only
> to answer such a request, reading just the data that request needs. Without background access these reads fail
> and the assistant tells the user to grant it. The app never reads in the background on its own schedule.

**History read (`READ_HEALTH_DATA_HISTORY`):**

> Users ask about trends over months, for example weight over the last year or how sleep changed since last
> winter. Without history access Health Connect only allows reads from 30 days before the first permission grant,
> so these questions would get incomplete answers. Data older than 30 days is read only when the user's question
> asks for that period.

**Privacy policy and rationale:** the in-app rationale screen (`PermissionsRationaleActivity`, opened from Health
Connect and, on Android 14+, from system settings) links to https://health.imatefx.com/privacy.

## Data safety form

**Does the app collect or share any of the required user data types?** Yes.

**Is all of the user data encrypted in transit?** Yes. Release builds allow HTTPS/WSS only
(`network_security_config.xml`). Cleartext is allowed only to `localhost`, `127.0.0.1` and the emulator host
alias `10.0.2.2`, for local development; the hosted relay is HTTPS only.

**Do you provide a way for users to request that their data be deleted?** Yes:
https://health.imatefx.com/delete-account. The user can also unpair the phone in the app.

**Privacy policy URL:** https://health.imatefx.com/privacy

**Data types:**

| Data type | Collected | Shared | Ephemeral | Required | Purpose |
|---|---|---|---|---|---|
| Health and fitness → Health info | Yes | No | Yes | Required for the app's function | App functionality |
| Health and fitness → Fitness info | Yes | No | Yes | Required for the app's function | App functionality |
| Device or other IDs | Yes | No | No | Required | App functionality (identifies the paired phone) |

Notes for the answers above:
- **Health and fitness:** read from Health Connect only when the user's AI assistant asks, sent over WSS to the
  paired relay, which passes it straight to that assistant and does not store it, so it is processed
  ephemerally. Health info covers heart rate, HRV, resting heart rate, blood oxygen, blood pressure, weight, body
  fat, height, sleep, nutrition and hydration; fitness info covers steps, distance, calories and exercise.
- **Not shared:** the transfer to the user's own AI assistant is initiated by the user (they connect the
  assistant and ask the question), which Play does not count as sharing. Nothing goes to advertisers, analytics
  or data brokers. The app has no ads, analytics or crash-reporting SDK.
- **Device or other IDs:** a random per-install UUID, generated by the app, plus the device model and app version,
  sent when pairing (`/api/pair/redeem`) and in the relay `hello`. The relay also holds the device token it issued.
  The `hello` also carries the phone's IANA timezone, used to interpret dates.
- **Self-hosted relay:** if the user enters their own relay instead of pairing with the hosted one, the data goes
  only to their server and never reaches the developer.
- **Not collected:** location, contacts, messages, photos, files, the user's name or email (the account lives on
  the website, not in the app), app activity and web history.
- **Stored on the device only:** relay URL, device token, device id and the Keep connected setting, in app-private
  DataStore. Backup and device transfer are disabled.

## Why `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is not used

Play allows this permission only for apps whose core function cannot work otherwise and that fit a listed use
case. The app does not declare it, so there is nothing to declare in the Console, and `ReleaseManifestTest` fails
if it comes back into `src/main`.

Instead, when `PowerManager.isIgnoringBatteryOptimizations` (no permission needed) reports that the app is still
optimised, the home screen shows a **Stay reachable** card. Its **Open battery settings** button opens
`Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS`, the system list where the user picks the app and chooses
Don't optimise (on Samsung the same intent opens the app battery list: pick the app, choose Unrestricted). If that screen is missing on a
device, the button opens the app's details page in system settings. The exemption is optional: without it the
connection may drop while the phone dozes and reconnects when it wakes.
