# Installing Smart Sentinel, step by step

**English** · [ไทย](INSTALL.md)

This guide is written for someone who has never done this before. Do the steps in order and don't skip any.
Each step says what to do and what you should see when it worked.

> **Words used here**
> - **Hub**: the ESP32-S3 board with the screen. It runs everything.
> - **Camera**: the ESP32-CAM board.
> - **App**: the Smart Sentinel Android app.
> - **Terminal**: a command window. On Linux and macOS use Terminal; on Windows use **Git Bash**.

## Contents

| Step | What | Needed? |
|---|---|---|
| [1](#1-buy-the-parts) | Buy the parts | Yes |
| [2](#2-wire-it-up) | Wire it up | Yes |
| [3](#3-install-the-software-on-your-computer) | Install the software on your computer | Yes |
| [4](#4-get-the-code-and-make-your-secrets) | Get the code and make your secrets | Yes |
| [5](#5-flash-the-hub-esp32-s3) | Flash the hub | Yes |
| [6](#6-flash-the-camera-esp32-cam) | Flash the camera | If you have one |
| [7](#7-connect-the-hub-to-your-wi-fi) | Connect the hub to your Wi-Fi | Yes |
| [8](#8-install-the-app-and-pair) | Install the app and pair | Yes |
| [9](#9-use-it-away-from-home) | Use it away from home | Optional |
| [10](#10-google-home) | Google Home | Optional |
| [11](#11-iqair-air-quality) | IQAir air quality | Optional |
| [12](#12-updating-the-firmware-later) | Updating the firmware later | |
| [13](#13-troubleshooting) | Troubleshooting | |
| [14](#14-security-read-this) | Security | Read it |

After step 8 everything works at home. Steps 9 and 10 are extras.

---

## 1. Buy the parts

| Part | Qty | Notes |
|---|---|---|
| **ESP32-S3 DevKitC-1, N16R8** (16 MB flash, 8 MB PSRAM) | 1 | Must be **N16R8**; the firmware does not fit smaller boards. The module is marked `N16R8`. |
| 1.3" **SH1106** I²C OLED (4 pins: VCC GND SCL SDA) | 1 | A 0.96" SSD1306 will not work. |
| DHT11, 3-pin module | 1 | Temperature and humidity |
| VL53L0X distance module | 1 | Optional: wave to wake the screen |
| Light sensor (LDR) module with an AO (analog) pin | 1 | Optional: auto brightness and tap control |
| **ESP32-CAM (AI-Thinker)** | 1 | Optional: the camera |
| USB-to-serial adapter (FT232 or CP2102) | 1 | Only for flashing the camera. An ESP32-CAM-MB base board also works. |
| Female-female jumper wires | ~20 | |
| USB-C cable that **carries data** | 1 | A charge-only cable won't show the board on your computer. |
| 5 V power adapter, 1 A or more | 1–2 | One for the hub, one for the camera |
| Android phone, Android 13 or newer | 1 | |

## 2. Wire it up

**Unplug USB before changing any wire.**

| Part | Part pin | ESP32-S3 pin |
|---|---|---|
| OLED | VCC / GND / SDA / SCL | 3V3 / GND / **GPIO 8** / **GPIO 9** |
| DHT11 | + / − / DATA | 3V3 / GND / **GPIO 4** |
| VL53L0X | VIN / GND / SDA / SCL / XSHUT | 3V3 / GND / **GPIO 8** / **GPIO 9** / **GPIO 15** (XSHUT optional) |
| Light sensor | VCC / GND / AO | **3V3** (never 5 V) / GND / **GPIO 7** |
| Output 2 (relay or LED, optional) | IN | **GPIO 6** |

- The OLED and the VL53L0X **share** SDA and SCL.
- The RGB LED and the BOOT button are already on the board.
- **The camera has no wires to the hub.** It talks to the hub over Wi-Fi and only needs 5 V.
- Diagram: [wiring-desk.png](wiring-desk.png)

## 3. Install the software on your computer

### 3.1 Git
- **Windows:** install from <https://git-scm.com/download/win> with the default options. It includes **Git Bash**, which has openssl.
- **macOS:** run `git --version` in Terminal; macOS offers to install it if it is missing.
- **Ubuntu/Debian:** `sudo apt install git openssl python3`

### 3.2 Arduino IDE 2
1. Install it from <https://www.arduino.cc/en/software>.
2. Open **File → Preferences** (macOS: **Arduino IDE → Settings**).
3. In **Additional boards manager URLs** paste the following, then click OK:
   ```
   https://espressif.github.io/arduino-esp32/package_esp32_index.json
   ```
4. **Tools → Board → Boards Manager**: search `esp32` and install **esp32 by Espressif Systems**, version **4.0.0 or newer**.
5. **Tools → Manage Libraries**: install these:

   | Search | Pick |
   |---|---|
   | `U8g2` | U8g2 by oliver |
   | `ArduinoJson` | ArduinoJson by Benoit Blanchon (version 7) |
   | `VL53L0X` | VL53L0X by **Pololu** |

   The DHT11 needs no library; the firmware has its own driver.

> **Linux:** if upload says permission denied, run `sudo usermod -aG dialout $USER`, then log out and back in.
> **Windows:** if no COM port appears, install the CP210x or CH340 driver for your board's USB chip.

## 4. Get the code and make your secrets

1. In a terminal (Windows: **Git Bash**):
   ```bash
   git clone https://github.com/krichanat/SmartSentinel.git
   cd SmartSentinel
   ```
   Or use **Code → Download ZIP** on GitHub, unzip it and open a terminal in that folder.
2. Make your own secrets:
   ```bash
   tools/gen-secrets.sh
   ```
   **It worked** when it prints `wrote firmware/sentinel-hub/secrets.h` and `wrote firmware/sentinel-cam/secrets.h`.

This creates the hub's Wi-Fi password, the camera key, the HTTPS certificate, the OTA password and the cloud key, different for every home.
- **Never share `secrets.h` or upload it anywhere.** Git already ignores it.
- Run it once. Running it again makes new secrets; you then have to re-flash both boards and pair the app again.

## 5. Flash the hub (ESP32-S3)

1. Plug USB into the port marked **USB**. If no port appears, try the one marked **COM/UART**.
2. Arduino IDE → **File → Open** → `firmware/sentinel-hub/sentinel-hub.ino`.
3. Set **every** item in the **Tools** menu:

   | Tools menu | Choose |
   |---|---|
   | Board | esp32 → **ESP32S3 Dev Module** |
   | Port | the port that appeared when you plugged in (Windows COMx, Linux /dev/ttyACM0, macOS /dev/cu.usbmodem…) |
   | USB CDC On Boot | **Enabled** |
   | USB Mode | **Hardware CDC and JTAG** |
   | PSRAM | **OPI PSRAM** |
   | Flash Size | **16MB (128Mb)** |
   | Partition Scheme | **16M Flash (3MB APP/9.9MB FATFS)** |

4. Click **Upload** (→). The first build takes 3–10 minutes.
5. **It worked** when the log ends with `Hard resetting via RTS pin...` and the OLED shows the Wi-Fi name `SmartSentinel-XXXX` and a password.

If upload fails: hold **BOOT**, press **RST** once, release BOOT, then upload again.

<details>
<summary>arduino-cli instead of the IDE</summary>

```bash
HUB="esp32:esp32:esp32s3:CDCOnBoot=cdc,USBMode=hwcdc,PSRAM=opi,FlashSize=16M,PartitionScheme=app3M_fat9M_16MB"
arduino-cli compile -b "$HUB" --output-dir firmware/sentinel-hub/build firmware/sentinel-hub
arduino-cli upload  -b "$HUB" -p /dev/ttyACM0 --input-dir firmware/sentinel-hub/build firmware/sentinel-hub
```
</details>

## 6. Flash the camera (ESP32-CAM)

The ESP32-CAM has no USB port. Use the USB-to-serial adapter, or an ESP32-CAM-MB base board (then skip 1–2).

1. Wire it:

   | Adapter | ESP32-CAM |
   |---|---|
   | 5V | 5V |
   | GND | GND |
   | TX | U0R |
   | RX | U0T |
   | | **IO0 to GND** (only while flashing) |

   Set the adapter's jumper to **5V**.
2. Plug the adapter in and press **RST** on the camera once.
3. Arduino IDE → **File → Open** → `firmware/sentinel-cam/sentinel-cam.ino`.
4. **Tools → Board** → esp32 → **AI Thinker ESP32-CAM**, and pick the adapter's port.
5. Click **Upload**.
6. **It worked** when you see `Hard resetting via RTS pin...`. Now **remove the IO0–GND wire** and press RST.
7. Power the camera from 5 V, 1 A or more. It can sit anywhere within the hub's Wi-Fi range.

The camera finds the hub's `SmartSentinel-XXXX` Wi-Fi and joins it by itself.

## 7. Connect the hub to your Wi-Fi

1. Read the Wi-Fi name (`SmartSentinel-XXXX`) and password on the OLED.
2. On your phone, join `SmartSentinel-XXXX` with that password. If the phone says "no internet", choose **stay connected**.
3. Open a browser at `http://192.168.4.1`.
4. Pick your home Wi-Fi, type its password and tap **Save**.
5. **It worked** when the OLED shows the clock and temperature instead of the setup screen.
6. Put your phone back on your home Wi-Fi.

- Your home Wi-Fi must be **2.4 GHz**. ESP32 has no 5 GHz.
- **To change the home Wi-Fi later:** hold BOOT for 1 second first, then do 2–4 within 2 minutes. After the first setup the page only opens then, so nobody else can re-point the hub. Or type `wifi <name> <password>` in the Serial Monitor.
- The clock follows the time zone of your home's location automatically.
- The hub always keeps its own Wi-Fi on: the camera needs it, and the app can still reach the hub through it when your internet is down.

## 8. Install the app and pair

### 8.1 Install
**Easy way:** on the phone, open the [Releases page](https://github.com/krichanat/SmartSentinel/releases), tap the latest `SmartSentinel-….apk` and open it.
- If the phone asks about installing unknown apps, allow it for that browser.
- If Play Protect warns you, tap **Install anyway**. The app isn't from the Play Store.

**Build it yourself:** see [8.3](#83-build-the-app-yourself-optional).

### 8.2 Pair
1. Put the phone on **the same Wi-Fi as the hub**, or join `SmartSentinel-XXXX`. Pairing from outside the home is refused on purpose.
2. Open the app and tap **Pair hub**.
3. The app finds the hub. Pick it.
4. On the hub, **hold BOOT for 1 second**. A 6-digit code shows for 2 minutes.
5. Type the code in the app.
6. **It worked** when you see the room temperature on Home.
7. When the app asks to send notifications, tap **Allow**.

No hardware yet? Tap **Try demo** on the first screen.

### 8.3 Build the app yourself (optional)
Needed for "app → Google Home" (10.3), or to change the code.
1. Install [Android Studio](https://developer.android.com/studio).
2. In the `SmartSentinel` folder:
   ```bash
   tools/get-home-sdk.sh
   ```
   This downloads the Google Home APIs SDK, which is not on Google Maven. **The build fails without it.** Downloading it means you accept the [Terms of Service for Google Home Developers](https://developers.home.google.com/tos).
3. Android Studio → **Open** → `SmartSentinel/android`. Wait for Gradle sync.
4. Plug in the phone with USB debugging on and press Run ▶, or build from a terminal:
   ```bash
   cd android && ./gradlew :app:assembleRelease
   ```
   The APK is at `android/app/build/outputs/apk/release/app-release.apk`.

## 9. Use it away from home

Pick **one**:

| | A: Cloudflare Worker (recommended) | B: Port forward |
|---|---|---|
| Router settings | None | Needed |
| Works behind CGNAT | Yes | No |
| Camera | A still every second | Live video |
| Cost | Free (Cloudflare free plan) | Free |
| Also enables Google Home without a Nest device | Yes (10.2) | No |

### A: Cloudflare Worker

**You need** a free Cloudflare account ([dash.cloudflare.com/sign-up](https://dash.cloudflare.com/sign-up)) and [Node.js LTS](https://nodejs.org).

1. In a terminal in `SmartSentinel/cloud`:
   ```bash
   npm install
   npx wrangler login
   ```
   A browser opens; log in to Cloudflare and click **Allow**.
2. Deploy:
   ```bash
   npx wrangler deploy
   ```
   The first time, Cloudflare may ask you to pick a workers.dev subdomain.
   **It worked** when it prints an address like `https://sentinel-gh.yourname.workers.dev`. **Write it down**; below it is called `<worker>`.
3. Give the Worker its 4 secrets. Each command asks for a value; paste it and press Enter:
   ```bash
   npx wrangler secret put HUB_KEY
   npx wrangler secret put LINK_CODE
   npx wrangler secret put CLIENT_ID
   npx wrangler secret put CLIENT_SECRET
   ```
   - **HUB_KEY:** open `firmware/sentinel-hub/secrets.h` in a text editor and copy the value inside the quotes on the `SENTINEL_CLOUD_KEY` line, without the quotes.
   - **LINK_CODE, CLIENT_ID, CLIENT_SECRET:** make each with `openssl rand -hex 16`, running it again for each one. **Write all three down**; 10.2 needs them.
4. In `firmware/sentinel-hub/secrets.h` set `SENTINEL_CLOUD_HOST` to the Worker host **without https://**:
   ```c
   #define SENTINEL_CLOUD_HOST "sentinel-gh.yourname.workers.dev"
   ```
5. Flash the hub again (step 5).
6. Open the app once while at home. It learns the Worker address from the hub.
7. **Test:** turn off the phone's Wi-Fi, use mobile data, and open the app. You should see the temperature and the connection shown as the cloud.

### B: Port forward on the router

1. **Reserve the hub's IP:** open the router's admin page (often `192.168.1.1` or `192.168.0.1`; see the label under the router). Under *DHCP / Static IP / Address Reservation*, find the device with the hub's IP (the app shows it under **Settings → Hub**, in the line `Firmware … · 192.168.x.x · …`) and reserve that IP. For the MAC, type `status` in the Serial Monitor.
2. **Port forward:** under *Port Forwarding / Virtual Server / NAT* add:
   - External port `8443`, TCP
   - Internal IP: the hub's reserved IP
   - Internal port `443`
   - **Never forward port 80.** It is unencrypted.
3. **Check for CGNAT:** compare the WAN IP on the router's page with <https://ifconfig.me>.
   - If they differ, or the WAN IP is in `100.64`–`100.127`, you are behind CGNAT and this will not work. Use A, or ask your ISP for a public IP.
4. **DDNS**, if your home IP changes: get a free name from DuckDNS or your router's DDNS, e.g. `myhome.duckdns.org`.
5. In the app: **Settings → Connection → Remote address** → `myhome.duckdns.org:8443` (or `your-ip:8443`).

The app always tries, in order: home address → `sentinel.local` → the hub's Wi-Fi → remote address → Worker.

## 10. Google Home

Three ways. Use any or all:

| Way | What you get | You need | Difficulty |
|---|---|---|---|
| [10.1 Matter](#101-matter) | The hub shows up in Google Home as 4 devices | A Nest speaker or display, Google TV or Nest Wifi Pro at home | Easy |
| [10.2 Cloud-to-cloud](#102-cloud-to-cloud-no-nest-device-needed) | Google Home controls the hub; live values | Way A of step 9 done | Medium |
| [10.3 App → Google Home](#103-control-google-home-devices-from-the-app) | The app switches the lights, plugs and switches in your Google Home | Your own app build (8.3) | Hard |

### 10.1 Matter

The hub is a Matter-over-Wi-Fi device. Google Home sees: temperature, humidity, the hub screen (on/off) and the RGB light.

1. Make sure a Google Home hub (Nest speaker or display, Google TV, Nest Wifi Pro) is **on the same Wi-Fi as the hub**. Without one, Google Home won't keep Matter devices; use 10.2 instead.
2. Register the test device once:
   1. Open <https://console.home.google.com> with **the same Google account the Google Home app uses**.
   2. **Create a project** with any name.
   3. **Add Matter integration** and click Next to the device page.
   4. Enter **Vendor ID** `0xFFF1` and **Product ID** `0x8000`, choose a device type and **Save**.
3. In Smart Sentinel: **Settings → Google Home → Add to Google Home**.
   (The **Connect Google Home** button on Home is for 10.3, a different thing.)
4. Follow Google's screens (home and room).
5. **It worked** when the 4 devices appear in the Google Home app and "Hey Google, turn off the light" works.

To remove it: open any of its devices in the Google Home app → settings → **Remove device**, then in our app tap **Reset Google Home link**.

### 10.2 Cloud-to-cloud (no Nest device needed)

**Finish way A of step 9 first.** You need `<worker>`, `LINK_CODE`, `CLIENT_ID` and `CLIENT_SECRET`.

1. Open <https://console.home.google.com> with the account your Google Home app uses.
2. **Create a project**, or reuse the one from 10.1.
3. **Add cloud-to-cloud integration**.
4. Fill in:

   | Field | Value |
   |---|---|
   | Integration name | The name to show in Google Home, e.g. `Smart Sentinel` |
   | Device types | Sensor, Light, Outlet, Switch |
   | OAuth Client ID | `CLIENT_ID` |
   | Client secret | `CLIENT_SECRET` |
   | Authorization URL | `https://<worker>/oauth/authorize` |
   | Token URL | `https://<worker>/oauth/token` |
   | Cloud fulfillment URL | `https://<worker>/smarthome` |

5. **Save**, then on the **Test** tab click **Start testing** if it is there.
6. In the **Google Home** app: **+** → **Device** → **Works with Google** → search for your integration name (shown with `[test]`).
7. A "Link Smart Sentinel" page opens. Type `LINK_CODE` and tap Link.
8. **It worked** when Google Home lists desk climate, outdoor air, the screen, the RGB light and the outputs.

#### Live values (Report State, optional)
Google Home works without this, but values may update slowly.
1. Open <https://console.cloud.google.com> and pick the same project as above.
2. **APIs & Services → Library** → `HomeGraph API` → **Enable**.
3. **IAM & Admin → Service Accounts → Create service account**, e.g. `homegraph`, no role, Done.
4. In a terminal **in `SmartSentinel/cloud`** (the same folder as way A of step 9), make a key pair:
   ```bash
   openssl req -x509 -nodes -newkey rsa:2048 -days 3650 -keyout .homegraph-key.pem -out homegraph-cert.pem -subj /CN=homegraph
   ```
   Git ignores both files.
5. On the service account: **Keys → Add key → Upload existing key** → `SmartSentinel/cloud/homegraph-cert.pem`.
6. Still in `SmartSentinel/cloud`:
   ```bash
   npx wrangler secret put HG_KEY < .homegraph-key.pem
   npx wrangler secret put HG_EMAIL
   ```
   `HG_EMAIL` is the service account's email, like `homegraph@your-project.iam.gserviceaccount.com`.

### 10.3 Control Google Home devices from the app

The app lists and switches the lights, plugs and switches in your Google Home, any brand.

**You must build the app yourself (8.3).** Google ties access to the key that signs the app, so the APK from Releases can't do this.

1. Get the SHA-1 of your signing key (a local build uses the debug key):
   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android | grep SHA1
   ```
2. Open <https://console.cloud.google.com> and create or pick a project.
3. **Google Auth Platform → Branding**: app name and your email, Save.
4. **Audience**: **External**, leave it in **Testing**, and **Add users** with the Gmail you'll use in the app.
5. **Clients → Create client → Android**: package `com.smartsentinel`, the SHA-1 from step 1, Create.
6. Install your build, open Google Home in the app → **Connect Google Home** → pick the account → allow → pick the home.
7. **It worked** when the lights, plugs and switches show and switch.

In Testing only the accounts from step 4 can connect (up to 100); anyone else sees "Access blocked".

## 11. IQAir air quality

Without it, PM2.5 comes from Open-Meteo with no sign-up.

For AirVisual numbers:
1. Sign up for the free Community plan at <https://dashboard.iqair.com>.
2. **API → Create key**, copy the key.
3. In the app: **Settings → Hub screen → Weather → IQAir key**, paste it.
4. **It worked** when "Air outside" says it comes from IQAir.
5. To choose the area yourself: **IQAir city** → pick a city (it opens on your current state; Back changes the state or country). A free IQAir key can't choose a station.

### One station's own reading (OpenAQ, free)
The IQAir app often shows a nearby station (an AirGradient sensor, for example), and many of those also report to OpenAQ. To read that station:
1. Sign up free at <https://explore.openaq.org/register> and copy the API key from your account page.
2. In the app: **Settings → Hub screen → Weather → OpenAQ key**, paste it.
3. **OpenAQ station** → pick one from the list (nearest first, with when it last reported), or leave it on "nearest".
4. **It worked** when "Air outside" says it comes from OpenAQ with the station's name.

If the station hasn't reported for 3 hours, the hub falls back to IQAir or Open-Meteo on its own.

## 12. Updating the firmware later

No cable needed when your computer is on the same Wi-Fi as the hub:
1. Arduino IDE → **Tools → Port** → the network port named `smartsentinel`.
2. Upload. If asked for a password, use `SENTINEL_OTA_PASS` from `firmware/sentinel-hub/secrets.h`.

Updates from outside the home are not possible, on purpose.

## 13. Troubleshooting

| Problem | Try |
|---|---|
| No port appears | Another USB cable (charge-only cables don't work), the other USB port on the board, the CP210x/CH340 driver |
| Upload stuck at `Connecting....` | Hold BOOT, press RST, release BOOT, upload again (camera: IO0 must be on GND) |
| `secrets.h: No such file` | Run `tools/gen-secrets.sh` (step 4) |
| `Sketch too big` | Wrong Partition Scheme; see step 5 |
| Black screen | SDA = 8, SCL = 9, and it must be an SH1106. Type `i2c` in the Serial Monitor; you should see `0x3C`. |
| No temperature / "Sensor not responding" | Check the DHT11 on GPIO 4 and type `dht` in the Serial Monitor. Old DHT11s fail now and then. |
| Hub won't join Wi-Fi | It must be 2.4 GHz. Check the password, or type `wifi <name> <password>` in the Serial Monitor. |
| App can't find the hub | Same Wi-Fi, turn off VPN / Private DNS for a moment, or join `SmartSentinel-XXXX` directly |
| Pairing fails | The code lasts 2 minutes; hold BOOT again, and be at home |
| No camera | 5 V 1 A supply, IO0–GND wire removed, press RST; type `camtest` in the hub's Serial Monitor |
| Away from home fails (A) | Open the app at home once after setting up the Worker; `SENTINEL_CLOUD_HOST` has no `https://`; `HUB_KEY` equals `SENTINEL_CLOUD_KEY` |
| Away from home fails (B) | Check CGNAT (B, item 3) and that you forward to port **443**, not 80 |
| Google Home can't find the integration | Same account in the Developer Console and the Google Home app; Start testing clicked |
| Google Home says "Couldn't update the setting" | A Worker secret is missing, or the hub is offline |

Serial Monitor (Arduino IDE → Tools → Serial Monitor, **115200** baud, line ending **Newline**):
`status`, `i2c`, `dht`, `tof`, `camtest`, `pair`, `page`, `wifi <name> <password>`, `forget`, `reboot`

## 14. Security: read this

- **Never share `secrets.h`, `cloud/.secrets.env`, `cloud/.homegraph-key.pem`, or a `.bin` you compiled.** They carry your home's secrets. Git ignores them.
- Releases carry the app (.apk) only, never firmware: firmware needs each home's own secrets, so everyone compiles their own.
- Never forward port 80 or 3232 (OTA) to the internet.
- Upgrading from an earlier version: run `tools/gen-secrets.sh` again. It only adds the missing `SENTINEL_OTA_PASS`; the other secrets stay.
- If you think a secret leaked: delete `firmware/*/secrets.h`, run `tools/gen-secrets.sh` again, re-flash both boards, pair the app again, and give the Worker the new `HUB_KEY`.

For every screen and feature, see [USER-GUIDE.md](USER-GUIDE.md).
