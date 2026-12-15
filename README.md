# Smart Sentinel

**English** · [ไทย](README.th.md)

A desk-side home monitor built from two ESP32 boards and an Android app.

- **Hub (ESP32-S3).** Runs a web server all the time. It reads temperature, humidity, distance and ambient light, and drives a 1.3" OLED. It also raises alerts, fetches the weather and relays the camera stream.
- **Camera (ESP32-CAM, OV3660).** Streams only to the hub, over the hub's own Wi-Fi.
- **Android app.** Material 3 Expressive, Thai and English, minSdk 33, no ads, no tracking. Use it to watch, control and configure everything at home, offline through the hub's Wi-Fi, or remotely over pinned HTTPS.

| Home | Activity | Settings | Color |
|---|---|---|---|
| <img src="docs/screenshots/home.png" width="200"> | <img src="docs/screenshots/activity.png" width="200"> | <img src="docs/screenshots/settings.png" width="200"> | <img src="docs/screenshots/color-picker.png" width="200"> |

> **New here? Follow [docs/INSTALL.en.md](docs/INSTALL.en.md)** ([ไทย](docs/INSTALL.md)): a step-by-step guide from buying parts to Google Home, written for beginners.

```
 phone ──(away: HTTPS)──► Cloudflare Worker ◄──(outgoing wss from the hub)── hub
 phone ──(away: HTTPS, forwarded port e.g. 8443, optional)──► router ──► hub :443
 phone ──(home: HTTP :80 / mDNS sentinel.local)────────────────► hub :80
                                hub access point "SmartSentinel-XXXX" 192.168.4.1
                                          │  (the hub's own Wi-Fi)
                                camera 192.168.4.2 :80 / stream :81 (X-Sentinel-Key)
```

## Contents

- [Step-by-step install guide](docs/INSTALL.en.md)
- [Features](#features)
- [Repository layout](#repository-layout)
- [Hardware and wiring](#hardware-and-wiring-esp32-s3-devkit)
- [Build and flash](#build-and-flash)
- [Setup](#setup)
- [Google Home](#google-home)
- [Documentation](#documentation)
- [License](#license)

## Features

**Hub screen (128×64 OLED)**
- **Pages:**
  - Main: clock with optional seconds, room temperature, outdoor weather, humidity
  - Weather: now, today's high and low, forecast for +3, +6, +9 and +12 hours
  - Network
  - Google Home devices
- **Status screens:** alert summary, pairing code, setup instructions, OTA progress
- **Always-on display:**
  - pick which items it shows
  - burn-in shift every minute
  - active only between set hours
  - optional timeout after which the screen goes fully dark
- **Animations:**
  - Fade in and out when the screen wakes or sleeps.
  - Main page → AOD: the clock and readings shrink and glide into place while everything else dissolves (ordered dither) and the brightness falls. Waking plays it in reverse.
  - Seconds toggle: the minutes slide aside and the seconds slide in.
- **Auto brightness:** from the light sensor, calibrated from the app with up to 20 points and interpolated between them.

**Touch-free controls**
- **Light sensor as a button:**
  - Cover it to tap, or hold your finger on it.
  - Pages: 1 tap = next page, 2 taps = AOD, 3 taps = on-screen settings menu.
  - Menu: 1 tap = next item, 2 taps = toggle or edit, hold = exit.
  - Editing a value: 1 tap = next preset (the same presets as the app), 2 taps = save, hold = cancel.
- **Distance sensor (VL53L0X):** a hand closer than 10 cm wakes the screen. Holding it there for 2 s turns the screen off. Both values can be changed.
- **BOOT button:** short press = next page, hold 1 s = show the pairing code.

**Alerts**
- Temperature and humidity ranges, a sensor fault, or the camera going offline.
- The hub checks on its own, even with the phone off.
- It blinks the RGB LED (optional), shows the alert on the screen and notifies the phone.

**App:** three tabs (Home, Activity, Settings), laid out after Google's own M3 Expressive apps.
- **Home** (the layout of Pixel Weather's detail screen):
  - the room temperature, large, with its status in words;
  - a warning card while something is wrong;
  - a one-line summary of the last hour;
  - the last 24 hours as a row of hourly values;
  - humidity and outdoor PM2.5 cards;
  - the camera card;
  - devices, including Google Home's.
- **Reading detail:** tap any reading. It shows:
  - the value now;
  - 24 hours as hourly values;
  - 7 days as daily low–high ranges;
  - indoor next to outdoor;
  - highest, lowest and average.
- **Camera** (opened from its card): live view, snapshot, flip and mirror, resolution.
- **Devices** (opened from Home): RGB LED colour, the GPIO 6 output, camera light, Google Home.
- **Activity:** alert limits and history.
- **Settings:** hub screen, weather location, AOD, brightness calibration, connection, notifications, language, and a demo mode that needs no hardware.

**Weather.** [Open-Meteo](https://open-meteo.com/), with no API key needed.
- The location comes automatically from the home's public IP via [ip-api.com](https://ip-api.com/), or you pick a place in the app.
- The hub refreshes every 15 minutes in its own task.

**Security**
- Pairing works only from the LAN, using a 6-digit code shown on the hub screen.
- Each phone gets a long random token.
- Remote access uses HTTPS, and the app pins the certificate it saw when pairing.
- After too many failed tokens the hub locks for 60 s and notifies the app.
- OTA updates work on the LAN only, with their own password (`SENTINEL_OTA_PASS`, which the camera never holds).
- The Wi-Fi setup page answers only before the first setup, or for 2 minutes after BOOT is held. Pairing is never served on the HTTPS port.
- Outgoing HTTPS (weather, IQAir) checks the server certificate against the built-in root store.

## Repository layout

| Path | What it is |
|---|---|
| [`firmware/sentinel-hub`](firmware/sentinel-hub) | ESP32-S3 hub firmware (Arduino, esp32 core 4.x): web API, OLED UI, sensors, alerts, Matter, cloud link |
| [`firmware/sentinel-cam`](firmware/sentinel-cam) | ESP32-CAM firmware: stream and snapshots for the hub only |
| [`android`](android) | Android app (Kotlin, Jetpack Compose, Material 3 Expressive) |
| [`cloud`](cloud) | Cloudflare Worker for Google Home cloud-to-cloud and Report State |
| [`tools`](tools) | `gen-secrets.sh` (per-install keys and certificate), `get-home-sdk.sh` (Google Home APIs SDK) |
| [`docs`](docs) | User guide, code walkthrough, wiring diagram |
| [`docs/screenshots`](docs/screenshots) | App screenshots |

Secrets are never committed: `firmware/*/secrets.h`, `cloud/.secrets.env` and `cloud/.homegraph-key.pem` are git-ignored, and every install generates its own. For the same reason [Releases](https://github.com/krichanat/SmartSentinel/releases) carry only the app APK: a compiled firmware `.bin` contains that install's secrets, so build your own and never share it.

## Hardware and wiring (ESP32-S3 DevKit)

| Part | Pins | ESP32-S3 |
|---|---|---|
| OLED 1.3" SH1106 (I²C 0x3C) | VCC / GND / SDA / SCL | 3V3 / GND / **GPIO8** / **GPIO9** |
| DHT11 (3-pin module) | + / − / DATA | 3V3 / GND / **GPIO4** |
| VL53L0X ToF (I²C 0x29) | VIN / GND / SDA / SCL / XSHUT | 3V3 / GND / **GPIO8** / **GPIO9** / **GPIO15** (XSHUT optional) |
| Light sensor (LDR module, analog OUT) | VCC / GND / OUT | 3V3 / GND / **GPIO7** |
| Output 2 (relay or LED) | IN | **GPIO6** |
| On-board RGB LED | | GPIO48 |
| BOOT button | | GPIO0 |

Diagram: [docs/wiring-desk.png](docs/wiring-desk.png). The ESP32-CAM needs no wires to the hub, just a 5 V supply rated for at least 1 A.

## Build and flash

The short version for people who have done this before. Beginners: use [docs/INSTALL.en.md](docs/INSTALL.en.md).

1. **Generate the secrets.** This creates the hub AP password, the camera key, the HTTPS certificate, the OTA password and the cloud key, written to `firmware/*/secrets.h`, which git ignores. Run it once per installation:

   ```bash
   tools/gen-secrets.sh
   ```

2. **Install the Arduino libraries:** esp32 core 4.x (board **ESP32S3 Dev Module**, N16R8), U8g2, ArduinoJson 7, Pololu VL53L0X.

3. **Compile and flash.**

   ```bash
   A=arduino-cli
   HUB="esp32:esp32:esp32s3:CDCOnBoot=cdc,USBMode=hwcdc,PSRAM=opi,FlashSize=16M,PartitionScheme=app3M_fat9M_16MB"
   $A compile -b "$HUB" --output-dir firmware/sentinel-hub/build firmware/sentinel-hub
   $A upload  -b "$HUB" -p /dev/ttyACM0 --input-dir firmware/sentinel-hub/build firmware/sentinel-hub
   # later updates over Wi-Fi (same LAN): -p <hub IP>, password = SENTINEL_OTA_PASS

   $A compile -b esp32:esp32:esp32cam --output-dir firmware/sentinel-cam/build firmware/sentinel-cam
   $A upload  -b esp32:esp32:esp32cam -p /dev/ttyUSB0 --input-dir firmware/sentinel-cam/build firmware/sentinel-cam
   ```

4. **Build the Android app** (JDK 17 or later). Download the Google Home APIs SDK first (`tools/get-home-sdk.sh`); the build needs it. It also needs the Android SDK with platform 37 (minor 2): open `android/` once in Android Studio, or set `ANDROID_HOME` / write `sdk.dir` in `android/local.properties`. Use a release build to judge smoothness; debug Compose builds are much slower:

   ```bash
   tools/get-home-sdk.sh
   cd android && ./gradlew :app:assembleRelease
   ```

   With a phone connected over adb you can also generate the Baseline Profile, and measure frame timings with and without it:

   ```bash
   ./gradlew :app:generateBaselineProfile
   ./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest
   ```

**Hub serial commands** (115200 baud):

| Command | What it does |
|---|---|
| `status` | Print the hub status |
| `i2c` | Scan the I²C bus |
| `tof [s]` | Show live distance readings |
| `dht` | Test the DHT11 |
| `camtest` | Test the camera link |
| `page` | Next page |
| `pair` | Show the pairing code |
| `wifi <ssid> <password>` | Set the home Wi-Fi |
| `forget` | Forget the home Wi-Fi |
| `out <id> <0\|1>` | Switch an output |
| `reboot` | Restart the hub |

## Setup

1. **Home Wi-Fi.** On first boot the screen shows the hub's own Wi-Fi name and password. Join it, open `http://192.168.4.1` and choose your home network. You can also use the serial `wifi` command. The hub keeps its own access point on for the camera and for offline use.
2. **Pair the app.** Use the home network or the hub's Wi-Fi. Hold BOOT for 1 s, then enter the 6-digit code in the app.
3. **Remote access.** If the hub is linked to the cloud Worker (see [cloud-to-cloud](#without-a-google-home-hub-cloud-to-cloud)), the app reaches it from anywhere through the Worker: nothing to set up on the router, and it works behind double NAT or CGNAT. The hub reports the Worker's address, so the app learns it by itself the first time it connects at home.
4. **Remote access by port forward** (optional, instead of the Worker):
   - Reserve the hub's IP on your router.
   - Forward an external TCP port (e.g. 8443) to the hub's port **443**. Never forward port 80.
   - In the app, set **Settings → Remote address** to `your-public-ip-or-ddns:8443`.
   - If the router's WAN IP is in `100.64.0.0/10`, you are behind CGNAT and port forwarding will not work.

The app tries these in order: home address → `sentinel.local` → the hub's Wi-Fi → the remote address → the cloud Worker. While away it checks for a closer route once a minute, so it moves back to the home network when you get home.

## Google Home

There are three separate links to Google Home. Use one or more of them:

| | What it does | Needs |
|---|---|---|
| [Matter](#matter) | The hub joins Google Home directly as a Matter device | A Google Home hub (Nest speaker or display, Google TV, Nest Wifi Pro) |
| [Cloud-to-cloud](#without-a-google-home-hub-cloud-to-cloud) | Google Home controls the hub through a small Cloudflare Worker; Report State keeps values live | A free Cloudflare account and a Google Home Developer Console project |
| [App → Google Home](#controlling-google-home-from-the-app) | The Android app lists and switches the lights, plugs and switches already in your Google Home | Google Home APIs SDK and an Android OAuth client; your account as a test user |

### Matter

The hub is a **Matter** device over Wi-Fi with four endpoints: temperature sensor, humidity sensor, on/off plug (the screen) and colour light (the RGB LED).

- The setup code is random per hub and kept in NVS. The app shows it, the hub menu shows a QR code, and the app's **Add to Google Home** button starts Google Play services' Matter commissioning (`play-services-home`).
- The firmware uses the test vendor ID `0xFFF1` / product ID `0x8000`. Register these in the [Google Home Developer Console](https://console.home.google.com) (Matter integration) with the same Google account the Google Home app uses.
- Google Home needs a **Google Home hub** (Nest speaker or display, Google TV, Nest Wifi Pro) on the same network to keep Matter devices.
- `POST /api/display {"matterReset":true}` leaves every Matter fabric and restarts; Wi-Fi and settings stay.
- `GET /api/oled` one frame of the OLED (8-byte header + 1024-byte U8g2 buffer); `GET /api/oled/stream` the same frames back to back while the panel changes (home network only).

### Without a Google Home hub: cloud-to-cloud

`cloud/` is a Cloudflare Worker (free plan) that Google Home talks to instead:

- The hub keeps an outgoing WebSocket (wss) open to the Worker, so no port forwarding is needed. It sends its state when something changes and answers commands.
- The same socket carries the app's **remote access**. The app calls `https://<worker>/api/...` with its own token; the Worker forwards only the read and control calls (`info`, `state`, `events`, `history`, `camera/snapshot`, `camera/control`, `output`, `thresholds`, `ghome`, `display`) and never pairing, Wi-Fi setup or the MJPEG stream. The hub checks the token itself with the same lockout as on the LAN, and the Worker blocks an address for 15 minutes after 10 wrong tokens in 10 minutes. Through the Worker the camera is a still every second, and the app polls every 3 s (15 s in the background) to stay well inside the free plan.
- The Worker does OAuth account linking (one-time link code), and Google's SYNC / QUERY / EXECUTE / DISCONNECT intents. Google sees: desk climate, outdoor air (PM2.5, temperature, humidity), the screen, the RGB light and the GPIO 6 output.

Setup:

1. `cd cloud && npm install && npx wrangler login && npx wrangler deploy`
2. Make `HUB_KEY`, `LINK_CODE`, `CLIENT_ID`, `CLIENT_SECRET` (random strings) and upload them with `npx wrangler secret put NAME`.
3. In `firmware/sentinel-hub/secrets.h` set `SENTINEL_CLOUD_HOST` to the Worker host and `SENTINEL_CLOUD_KEY` to `HUB_KEY`, then flash. `/api/info` shows `"cloud":"up"`.
4. Google Home Developer Console → Cloud-to-cloud: client ID and secret, Authorization URL `https://<worker>/oauth/authorize`, Token URL `https://<worker>/oauth/token`, Fulfillment URL `https://<worker>/smarthome`.
5. Google Home app → Add → Works with Google → search for the integration (shown as "[test]") → type the link code.

#### Report State

The Worker also pushes state changes to Google's HomeGraph, so Google Home shows live values without polling:

1. Google Cloud console (same project) → enable the HomeGraph API → create a service account (no role needed).
2. Make a key pair locally (`openssl req -x509 -nodes -newkey rsa:2048 -days 3650 -keyout key.pem -out cert.pem -subj /CN=homegraph`), upload `cert.pem` under the service account's Keys → Add key → Upload existing key.
3. `npx wrangler secret put HG_KEY` with the private key (PKCS#8 PEM) and `HG_EMAIL` with the service account email.

### Controlling Google Home from the app

Uses Google Home APIs 1.12 (`android/.../ghome/SdkHomeBridge.kt`). Setup:

1. `tools/get-home-sdk.sh` downloads the SDK (not on Google Maven) into `android/third_party/home-sdk`. Downloading means agreeing to the Terms of Service for Google Home Developers.
2. Google Cloud console → Google Auth Platform: External audience in Testing, add your Google account as a test user, then an **Android** OAuth client with package `com.smartsentinel` and the SHA-1 of the key that signs the APK (`keytool -list -v -keystore ~/.android/debug.keystore`).
3. In the app: Google Home → **Connect Google Home** → pick the account and the home. The app lists that home's lights, plugs and switches and switches them.

While the app is unverified only test users (up to 100) can connect; anyone else sees "Access blocked".

## Documentation

- [docs/INSTALL.en.md](docs/INSTALL.en.md) / [docs/INSTALL.md](docs/INSTALL.md): step-by-step install, remote access and Google Home, for beginners.
- [SECURITY.md](SECURITY.md): how to report a security problem.
- [docs/USER-GUIDE.md](docs/USER-GUIDE.md): user guide in Thai. Covers every screen, the hub menu and troubleshooting.
- [docs/CODE.md](docs/CODE.md): code walkthrough in Thai. Covers firmware, app and Worker.
- [README.th.md](README.th.md): this page in Thai, as a setup checklist.

## License

[MIT](LICENSE)

## Built with Claude and Gemini

This project was built together with [Claude](https://claude.ai) (Claude Opus 5.5, Anthropic) using Claude Code, and with [Gemini](https://gemini.google.com) (Gemini 4 Carbon, Google) using [Antigravity](https://antigravity.google).
