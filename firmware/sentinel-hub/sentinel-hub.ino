// Smart Sentinel — main controller (ESP32-S3 DevKit)
//
// Wiring (see README):  OLED 1.3" SH1106 I2C: SDA GPIO8, SCL GPIO9, VCC 3V3
//                       DHT11 module: DATA GPIO4, VCC 3V3
//                       VL53L0X ToF: I2C as the OLED, XSHUT GPIO15 (optional); light sensor AO: GPIO7
//                       Outputs: on-board RGB LED, GPIO6 (relay or MOSFET input)
//
// Networking
//  * Always runs its own WPA2 access point "SmartSentinel-XXXX" (192.168.4.1).
//    The camera joins it; a phone can join it too when the home router is down.
//  * Joins the home Wi-Fi as a station once it has been given credentials (setup page or serial).
//  * mDNS: sentinel.local, service _sentinel._tcp
//
// Security: every /api call except /api/info and /api/pair needs "Authorization: Bearer <token>".
// A phone gets a token by sending the 6-digit pairing code shown on the OLED (hold BOOT to show it).
// Pairing only works from the local network, over HTTP. Two servers run all the time:
//   port 80  HTTP  - home network and the hub's own Wi-Fi (fast, used for video at home)
//   port 443 HTTPS - the port to forward on the router; self-signed certificate pinned by the app.
//                    It serves the API without pairing and the Wi-Fi setup pages.
// Repeated bad tokens lock the API for a minute (slows down guessing from the internet).
//
// Board: ESP32S3 Dev Module, USB CDC on boot enabled.

#include <WiFi.h>
#include <ESPmDNS.h>
#include <Preferences.h>
#include <Wire.h>
#include <U8g2lib.h>
#include <driver/gpio.h>
#include <VL53L0X.h>
#include <ArduinoOTA.h>
#include <HTTPClient.h>
#include <WiFiClientSecure.h>
#include <esp_timer.h>
#include <ArduinoJson.h>
#include <esp_wifi.h>
#include <esp_sleep.h>
#include <driver/rtc_io.h>

// ArduinoJson takes its memory from PSRAM: with malloc() every small block would land in internal RAM,
// which Wi-Fi, TLS and Matter need (a state reply alone is several KB).
struct PsramJsonAllocator : ArduinoJson::Allocator {
  void *allocate(size_t n) override { return heap_caps_malloc(n, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT); }
  void deallocate(void *p) override { heap_caps_free(p); }
  void *reallocate(void *p, size_t n) override { return heap_caps_realloc(p, n, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT); }
};
static PsramJsonAllocator psJson;
#include <esp_http_server.h>
#include <esp_https_server.h>
#include <esp_random.h>
#include <time.h>
#include <FFat.h>
#include <Matter.h>
#include <qrcode.h>
#include <app/server/Server.h>
#include <esp_transport.h>
#include <esp_transport_ssl.h>
#include <esp_transport_ws.h>
#include <esp_crt_bundle.h>
#include <mbedtls/platform.h>
#include <mbedtls/base64.h>
#include "secrets.h"
#ifndef SENTINEL_OTA_PASS
#error "secrets.h has no SENTINEL_OTA_PASS: run tools/gen-secrets.sh again (it only adds what is missing)"
#endif
// Mozilla's root certificates, built into the core: outgoing HTTPS (weather, IQAir) checks the server.
extern const uint8_t crtBundleStart[] asm("_binary_x509_crt_bundle_start");
extern const uint8_t crtBundleEnd[] asm("_binary_x509_crt_bundle_end");
#ifndef SENTINEL_CLOUD_HOST
#define SENTINEL_CLOUD_HOST ""  // Google Home cloud link (cloud/ Worker); empty = off
#define SENTINEL_CLOUD_KEY ""
#endif
static volatile bool cloudUp = false;  // WebSocket to the Google Home Worker is open

static const char *FW_VERSION = "1.0.0";

// Types used by the main page <-> AOD morph (declared first: the Arduino builder puts function
// prototypes above the first function).
struct Box { float x, y, w, h; };
struct Sprite { int16_t x, y, w, h; uint8_t px[100 * 28]; };
static const uint8_t BAYER[4][4] = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};  // ordered dither
static int8_t morphDir = 0;  // -1 main -> AOD, +1 AOD -> main

// ---------- pins ----------
#define PIN_SDA 8
#define PIN_SCL 9
#define PIN_DHT 4
#define PIN_BOOT 0  // BOOT button, read after start-up only
#define PIN_LIGHT 7   // light sensor OUT/AO (ADC1_CH6, same header as the other sensors)
#define PIN_TOF_XSHUT 15  // optional
#ifndef PIN_RGB_LED
#define PIN_RGB_LED 48
#endif

static const IPAddress AP_IP(192, 168, 4, 1), AP_MASK(255, 255, 255, 0);
static const char *CAM_HOST = "192.168.4.2";

// ---------- shared state (guarded by `stateLock`) ----------
static SemaphoreHandle_t stateLock;
// Diagnostics: the longest time any task held the lock, and which task (shown in /api/info as "lock").
static volatile uint32_t lockMaxMs = 0, lockWaitMaxMs = 0;
static char lockMaxTask[16] = "";
struct Guard {
  uint32_t at;
  Guard() {
    uint32_t t0 = millis();
    xSemaphoreTakeRecursive(stateLock, portMAX_DELAY);
    at = millis();
    if (at - t0 > lockWaitMaxMs) lockWaitMaxMs = at - t0;
  }
  ~Guard() {
    uint32_t held = millis() - at;
    if (held > lockMaxMs) { lockMaxMs = held; strlcpy(lockMaxTask, pcTaskGetName(nullptr), sizeof(lockMaxTask)); }
    xSemaphoreGiveRecursive(stateLock);
  }
};

struct Output {
  const char *id;
  const char *name;
  int pin;      // -1 = RGB LED
  bool on;
  uint8_t r, g, b;  // RGB LED only
};
static Output outputs[] = {
  {"led", "RGB LED", -1, false, 255, 255, 255},
  {"out2", "Output 2 (GPIO 6)", 6, false, 0, 0, 0},
};
static const int OUTPUT_COUNT = sizeof(outputs) / sizeof(outputs[0]);

struct Thresholds {
  float tempHigh = 35, tempLow = 15, humHigh = 80, humLow = 25;
  bool enabled = true;
  bool light = true;  // blink the RGB LED red while an alert is active
} thr;

static float temperature = NAN, humidity = NAN;
static uint32_t sensorReadAt = 0;
static int sensorFails = 0;
// Raw readings for the developer page (7 taps, then 2 to confirm).
static uint8_t dhtRaw[5];
static int tofRawMm = -1, tofSt = 0, lightRaw = 0;
static float tofSig = 0, tofAmb = 0;

enum AlertBits : uint8_t { A_TEMP_HIGH = 1, A_TEMP_LOW = 2, A_HUM_HIGH = 4, A_HUM_LOW = 8, A_SENSOR = 16, A_CAMERA = 32 };
static uint8_t activeAlerts = 0;

struct Event {
  uint32_t id;
  uint32_t uptime;  // seconds since boot
  time_t epoch;     // 0 if the clock was never set
  char type[16];
  bool active;      // raised (true) or cleared (false)
  float value;
};
static Event events[32];
static uint32_t nextEventId = 1;

struct GHomeDevice {
  char id[96];
  char name[48];   // as in Google Home (may be Thai, which the OLED font does not have)
  char alias[24];  // the name given on the hub (Latin letters), shown instead
  char kind[12];
  bool on;
  bool online;
};
static const int GH_MAX = 8;
static GHomeDevice *ghome = nullptr;  // [GH_MAX], PSRAM (internal RAM is short)
static Preferences aliasPrefs;        // "alias": hub-only names, keyed by a hash of the device id
static int ghomeCount = 0;
static uint32_t ghomeAt = 0;

static bool camOnline = false;
static char camInfo[200] = "{}";

static char staSsid[33], staPass[65];
static bool staConfigured = false;
static char apSsid[24];
static String tokens[4];
static char pairCode[7] = "";
static uint32_t pairUntil = 0;
static uint8_t pairFails = 0;

static Preferences prefs;
static U8G2_SH1106_128X64_NONAME_F_HW_I2C oled(U8G2_R0, U8X8_PIN_NONE);
static bool oledOk = false;
// DHT11 is read by our own code below, not the Adafruit library: that library disables interrupts for
// the whole read and times pulses by counting digitalRead() loops, which on esp32 core 4.x can keep
// interrupts off long enough to trip the interrupt watchdog (seen as a CPU1 panic in DHT::expectPulse).
static int32_t dhtWait(int level, uint32_t maxUs) {
  int64_t start = esp_timer_get_time();
  while (gpio_get_level((gpio_num_t)PIN_DHT) != level)
    if (esp_timer_get_time() - start > maxUs) return -1;
  return (int32_t)(esp_timer_get_time() - start);
}

// One DHT11 transaction with interrupts left on. Every wait has a timeout, so it never takes more than
// a few milliseconds; a measurement disturbed by an interrupt just fails the checksum and is retried later.
static int dhtStage = 0;
static uint32_t lastSensor = 0;  // when the last DHT11 read started
static bool dhtPending = false;  // the start signal is out (line held low), the answer is read next  // where the last failed read stopped (for the "dht" serial command)

// The start signal (18+ ms low) is split from the rest so the loop can do other work meanwhile.
static void dhtStart() {
  pinMode(PIN_DHT, OUTPUT);
  digitalWrite(PIN_DHT, LOW);
}

static bool dhtFinish(float &t, float &h) {
  uint8_t d[5] = {0, 0, 0, 0, 0};
  dhtStage = 0;
  pinMode(PIN_DHT, INPUT_PULLUP);
  // Response: the sensor pulls low ~80 us, releases ~80 us, then starts the first bit.
  if (dhtWait(0, 200) < 0) { dhtStage = 1; return false; }  // no answer at all: wiring or power
  if (dhtWait(1, 200) < 0) { dhtStage = 2; return false; }
  if (dhtWait(0, 200) < 0) { dhtStage = 3; return false; }
  for (int i = 0; i < 40; i++) {
    if (dhtWait(1, 200) < 0) { dhtStage = 10 + i; return false; }  // ~50 us low before each bit
    int32_t high = dhtWait(0, 200);         // high ~27 us = 0, ~70 us = 1
    if (high < 0) { dhtStage = 60 + i; return false; }
    if (high > 45) d[i / 8] |= 0x80 >> (i % 8);
  }
  memcpy(dhtRaw, d, 5);
  if (((d[0] + d[1] + d[2] + d[3]) & 0xFF) != d[4]) { dhtStage = 100; return false; }
  h = d[0] + d[1] * 0.1f;
  t = (d[2] & 0x7F) + d[3] * 0.1f;
  if (d[2] & 0x80) t = -t;
  return true;
}

static bool dhtRead(float &t, float &h) {  // blocking, for the "dht" serial command
  dhtStart();
  delay(20);
  return dhtFinish(t, h);
}
// Local time zone. Open-Meteo answers with the UTC offset of the weather location (timezone=auto), so
// the clock follows wherever the hub is; the offset is kept in NVS for the next boot. Default UTC+7.
static int32_t tzOffset = 25200;
static void applyTz(int32_t off) {
  char tz[24];
  int32_t a = off < 0 ? -off : off;
  // POSIX TZ counts west-positive: UTC+7 is "<+07>-7", UTC+5:30 is "<+0530>-5:30".
  if (a % 3600) snprintf(tz, sizeof(tz), "<%c%02ld%02ld>%c%ld:%02ld", off < 0 ? '-' : '+', (long)(a / 3600), (long)(a % 3600 / 60),
                         off < 0 ? '+' : '-', (long)(a / 3600), (long)(a % 3600 / 60));
  else snprintf(tz, sizeof(tz), "<%c%02ld>%c%ld", off < 0 ? '-' : '+', (long)(a / 3600), off < 0 ? '+' : '-', (long)(a / 3600));
  setenv("TZ", tz, 1);
  tzset();
}
static httpd_handle_t http = nullptr, https = nullptr;

// ---------- helpers ----------

static void addEvent(const char *type, bool active, float value) {
  Guard g;
  Event &e = events[(nextEventId - 1) % 32];
  e.id = nextEventId++;
  e.uptime = millis() / 1000;
  time_t now = time(nullptr);
  e.epoch = now > 1700000000 ? now : 0;
  strlcpy(e.type, type, sizeof(e.type));
  e.active = active;
  e.value = value;
  Serial.printf("[event] %s %s %.1f\n", type, active ? "raised" : "cleared", value);
}

static void applyOutput(Output &o) {
  if (o.pin < 0) {
    if (o.on) rgbLedWrite(PIN_RGB_LED, o.r / 4, o.g / 4, o.b / 4);  // full brightness is blinding
    else rgbLedWrite(PIN_RGB_LED, 0, 0, 0);
  } else {
    digitalWrite(o.pin, o.on ? HIGH : LOW);
  }
}

static Output *findOutput(const char *id) {
  for (auto &o : outputs) if (!strcmp(o.id, id)) return &o;
  return nullptr;
}

static void saveOutputs() {
  for (auto &o : outputs) prefs.putBool((String("o_") + o.id).c_str(), o.on);
  prefs.putUInt("led_rgb", (outputs[0].r << 16) | (outputs[0].g << 8) | outputs[0].b);
}

static void saveThresholds() {
  prefs.putFloat("t_hi", thr.tempHigh);
  prefs.putFloat("t_lo", thr.tempLow);
  prefs.putFloat("h_hi", thr.humHigh);
  prefs.putFloat("h_lo", thr.humLow);
  prefs.putBool("t_en", thr.enabled);
  prefs.putBool("t_light", thr.light);
}

static void saveTokens() {
  for (int i = 0; i < 4; i++) prefs.putString((String("tok") + i).c_str(), tokens[i]);
}

static String newToken() {
  char buf[49];
  static const char *abc = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";
  for (int i = 0; i < 48; i++) buf[i] = abc[esp_random() % 62];
  buf[48] = 0;
  return String(buf);
}

static void startPairing() {
  Guard g;
  snprintf(pairCode, sizeof(pairCode), "%06lu", (unsigned long)(esp_random() % 1000000));
  pairUntil = millis() + 120000;
  pairFails = 0;
  Serial.printf("[pair] code %s (valid 2 min)\n", pairCode);
}

static bool pairingActive() { return pairCode[0] && (int32_t)(pairUntil - millis()) > 0; }

// ---------- sensor + alerts ----------

// ---------- screen power, ToF wake and brightness ----------
static int page = 0;
static uint32_t pageAt = 0;
static uint16_t pageSeconds = 4;  // 0 = pages change only with BOOT or the app
static VL53L0X tofDev;
static bool tofOk = false;
static int tofMm = -1;             // last valid distance, -1 = nothing in range
static bool screenOn = true;
static uint32_t screenWakeAt = 0;
static uint16_t sleepSeconds = 60; // 0 = never sleeps
static uint16_t wakeMm = 100;      // ToF closer than this (10 cm) wakes the screen
static uint8_t handOffSeconds = 2; // a hand held that close this long turns the screen off (0 = never)
static bool showSeconds = false;   // seconds after the clock on the main page
static bool wakeToMain = true;     // waking from off/AOD shows the main page (false = the page it slept on)
static uint32_t secAnimAt = 0;     // start of the seconds slide-in/out
static const uint16_t SEC_ANIM_MS = 450;

// Weather from Open-Meteo (no key). Place: found from the home's public IP (wxAuto) or chosen in the app.
static bool wxOn = true, wxAuto = true;
static float wxLat = NAN, wxLon = NAN;
static char wxPlace[48] = "";
static float wxTemp = NAN;
static int wxCode = -1;
static bool wxDay = true;
static uint32_t wxAt = 0;
static volatile bool wxRefresh = true;
static float wxRh = NAN, wxHi = NAN, wxLo = NAN;  // now: humidity; today: high / low
static const int WX_HOURS = 16;                   // hourly forecast from the current hour
static int wxHN = 0;
static time_t wxHourStart = 0;                    // unix time of the first hourly entry
static float wxHTemp[WX_HOURS];
static uint8_t wxHRh[WX_HOURS];
static int16_t wxHCode[WX_HOURS];
static bool wxHDay[WX_HOURS];
// Outdoor air from the Open-Meteo air-quality API, same place as the weather.
static float aqPm25 = NAN;     // µg/m³, this hour
static int aqAqi = -1;         // US AQI (the API has no Thai AQI; the app grades PM2.5 by Thai PCD levels)
static uint32_t aqAt = 0;
static bool aqFresh() { return !isnan(aqPm25) && aqAt && millis() - aqAt < 3 * 3600000UL; }
// IQAir (the AirVisual app's data): used when the user has saved their own API key (free Community plan,
// 10,000 calls a month; the hub asks every 20 minutes). Its US AQI is what AirVisual shows; the PM2.5
// figure is worked back from that AQI when PM2.5 is the main pollutant, else Open-Meteo's is kept.
static char iqKey[48] = "";          // never sent back out (state only says whether one is set)
static char aqSource[12] = "";       // "iqair" or "open-meteo"
static char aqCity[32] = "";         // IQAir's nearest city
static char aqState[40] = "", aqCountry[40] = "";  // and its state and country, where the app's city picker opens
static char iqErr[24] = "";          // last IQAir problem ("bad_key", "limit", "http 500", ...)
// The IQAir city the user picked in the app (country, state, city as IQAir names them). Empty city: the
// nearest city to the weather place. The free plan has city data only; stations need a paid plan.
static char iqCountry[40] = "", iqState[48] = "", iqCity[48] = "";
// OpenAQ (free key from explore.openaq.org): one monitoring station's own PM2.5, the same stations the
// IQAir app shows for community sensors. Used first when a key is saved. oaSensor 0 = nearest station.
static char oaKey[72] = "";          // never sent back out
static int32_t oaSensor = 0;         // the chosen station's PM2.5 sensor id
static char oaName[64] = "";         // its name, as the app showed it
static char oaProvider[40] = "";     // and who runs it
static char oaErr[24] = "";
static char aqProvider[40] = "";     // who runs the station (OpenAQ asks for attribution)
static volatile bool iqRefresh = false;
static bool tofNear = false;         // a hand is in front of the distance sensor (same streak rule as the screen)

// OLED burn-in guard: the picture drifts by one pixel every 2 minutes (the AOD has its own, larger drift).
static bool pixelShift = true;

// History for the app's charts: one point every 5 minutes for 7 days, in PSRAM, saved to the FAT
// partition every 30 minutes (and before an update) so a restart keeps it.
struct HistPoint { uint32_t t; int16_t temp, pm, outT; uint8_t hum, outH; } __attribute__((packed));
static const int HIST_N = 7 * 24 * 12;
static const uint32_t HIST_EVERY = 300;  // seconds
static HistPoint *hist = nullptr;
static int histHead = 0, histCount = 0;  // ring: next write position, points stored
static volatile bool histSaveNow = false;
static const int16_t H_NONE = INT16_MIN;

// Matter: the hub as a Matter device, so Google Home (or any Matter app) sees its temperature and
// humidity and can switch the screen and the RGB LED. Commissioned with the code on the OLED.
static MatterTemperatureSensor mtTemp;
static MatterHumiditySensor mtHum;
static MatterOnOffPlugin mtScreen;
static MatterColorLight mtLed;
static bool matterUp = false;
static int crashRun = 0;  // crash restarts in a row (see matterStart)
static volatile int8_t mtScreenReq = -1;  // set by the Matter task, done in loop()
static volatile bool mtLedReq = false;
static volatile bool mtLedOn = false;
static espHsvColor_t mtLedHsv = {0, 0, 0};
static volatile bool mtSyncing = false;  // our own updates to Matter also fire onChange: ignore those
static bool autoBright = true;
static uint8_t manualBright = 200; // 1..255, used when auto is off or not calibrated
static uint8_t curBright = 0;
static float lightAvg = -1;        // smoothed ADC reading of the light sensor (0..4095)
static int16_t previewBright = -1; // the app's calibration slider, shown live for a while
static uint32_t previewUntil = 0;
struct CalPoint { uint16_t light; uint8_t b; };
static CalPoint cal[20];           // sorted by light
static int calCount = 0;

static bool tapEnabled = true;     // a finger on the light sensor works like BOOT
static bool aodEnabled = false;    // always-on display instead of switching the panel off
static uint8_t aodItems = 0x0F;    // AOD_* bits below
static bool aodActive = false;     // showing the always-on display right now
enum { AOD_TIME = 1, AOD_TEMP = 2, AOD_HUM = 4, AOD_ALERTS = 8, AOD_STATUS = 16 };
static uint32_t wokeFromOffAt = 0; // when the screen last came on from off/AOD
static uint16_t aodFrom = 0, aodTo = 0; // AOD allowed between these minutes of the day (equal = all day)
static uint16_t aodSeconds = 0;    // AOD switches the panel off after this long (0 = stays)
static uint32_t aodAt = 0;
static bool aodForce = false, aodForced = false;  // unused now: the AOD hours always apply

// Is the always-on display allowed now? Without the time (no internet yet) it always is.
// Is now between these minutes of the day? Equal = all day; without the time (no internet yet) always.
static bool inHours(uint16_t from, uint16_t to) {
  if (from == to) return true;
  time_t t = time(nullptr);
  if (t < 1700000000) return true;
  struct tm tm;
  localtime_r(&t, &tm);
  int m = tm.tm_hour * 60 + tm.tm_min;
  return from < to ? (m >= from && m < to) : (m >= from || m < to);
}
static bool aodAllowedNow() { return inHours(aodFrom, aodTo); }

// The distance sensor wakes the screen only between these minutes (equal = all day).
static uint16_t tofFrom = 0, tofTo = 0;

// Set when something on screen changed because of an input; the loop redraws straight away.
static volatile bool uiDirty = false;
// Longest gap between two passes of loop() in the last 10 s, and the one before (state: display.loopMs).
static uint32_t loopMaxMs = 0, loopMaxShown = 0;

// What woke the screen last (shown in the app's state as display.wakeLog), to find unexpected wakes.
static const char *wakeSrc = "?";
static char wakeDetail[24] = "";
struct WakeLog { uint32_t at; char what[40]; };
static WakeLog wakeLog[12];
static int wakeLogN = 0;

static int8_t fadeDir = 0;    // +1 fading in, -1 fading out (powers off at the end), 0 steady

// Switching a Google Home device from the hub's screen: the app picks the command up from /api/state
// (it switches the device through Google Home) and reports back with {done}.
enum CmdStatus : uint8_t { CS_PENDING, CS_DONE, CS_FAILED };
static char cmdLine1[24] = "";
static uint8_t cmdStatus = CS_DONE;
static uint32_t cmdDoneAt = 0;
static uint32_t cmdSeq = 0, cmdAt = 0;
static char cmdDevId[96] = "";
static bool cmdDevOn = false, cmdWaiting = false;  // a device command the app has not reported on yet
static const uint32_t CMD_TIMEOUT_MS = 10000;

static bool latinName(const char *s) {
  if (!*s) return false;
  for (; *s; s++) if (*s < 32 || *s > 126) return false;
  return true;
}

static void aliasKey(const char *id, char *key) {
  uint32_t h = 2166136261u;  // FNV-1a: NVS keys are at most 15 characters
  for (; *id; id++) h = (h ^ (uint8_t)*id) * 16777619u;
  snprintf(key, 12, "a%08lx", (unsigned long)h);
}

// The name the hub shows for device i: its hub name, else its Google Home name if the font can show it,
// else its kind and number ("Light 2").
static const char *ghLabel(int i, char *buf, size_t n) {
  const GHomeDevice &d = ghome[i];
  if (d.alias[0]) return d.alias;
  if (latinName(d.name)) return d.name;
  char k[12];
  strlcpy(k, d.kind[0] ? d.kind : "device", sizeof(k));
  k[0] = toupper(k[0]);
  snprintf(buf, n, "%s %d", k, i + 1);
  return buf;
}

// The light sensor; -1 = no reading yet.
static int lightRead() { return analogRead(PIN_LIGHT); }

// ----- mirror of the panel for the app -----
// Every frame sent to the OLED is also copied here, with the panel's contrast and power, so the app can
// draw exactly what the panel shows (animations included) from GET /api/oled or /api/oled/stream.
static uint8_t mirror[1024];
static uint8_t mirrorLevel = 0;       // contrast last sent to the panel, 0..255
static bool mirrorPower = true;       // false while the panel is in power save (black)
static volatile uint32_t mirrorSeq = 0;  // changes on every new frame, contrast or power change
static portMUX_TYPE mirrorMux = portMUX_INITIALIZER_UNLOCKED;

static void oledShow() {
  portENTER_CRITICAL(&mirrorMux);
  memcpy(mirror, oled.getBufferPtr(), sizeof(mirror));
  mirrorSeq++;
  portEXIT_CRITICAL(&mirrorMux);
  oled.sendBuffer();
}

static void oledContrast(uint8_t v) {
  oled.setContrast(v);
  portENTER_CRITICAL(&mirrorMux);
  if (mirrorLevel != v) { mirrorLevel = v; mirrorSeq++; }
  portEXIT_CRITICAL(&mirrorMux);
}

static void oledPower(uint8_t save) {
  oled.setPowerSave(save);
  portENTER_CRITICAL(&mirrorMux);
  if (mirrorPower != !save) { mirrorPower = !save; mirrorSeq++; }
  portEXIT_CRITICAL(&mirrorMux);
}

// One frame for the app: "OL", power (0/1), contrast, seq (4 bytes, little endian), then the 1024-byte
// U8g2 buffer (8 rows of 128 bytes, each byte 8 pixels tall, bit 0 on top).
static const size_t MIRROR_LEN = 8 + 1024;
static uint32_t mirrorCopy(uint8_t *out) {
  portENTER_CRITICAL(&mirrorMux);
  uint32_t seq = mirrorSeq;
  out[0] = 'O'; out[1] = 'L'; out[2] = mirrorPower; out[3] = mirrorLevel;
  memcpy(out + 4, &seq, 4);
  memcpy(out + 8, mirror, sizeof(mirror));
  portEXIT_CRITICAL(&mirrorMux);
  return seq;
}
static uint32_t fadeStart = 0;
static const uint16_t FADE_IN_MS = 500, FADE_OUT_MS = 350;

// Turns the screen on with a fade-in from black. Also cancels a fade-out in progress.
static bool morphWake();
static bool morphSleep();

static void wakeScreen() {
  screenWakeAt = millis();
  uiDirty = true;
  if (!screenOn || aodActive || fadeDir == -1 || morphDir == -1) {
    memmove(&wakeLog[1], &wakeLog[0], sizeof(WakeLog) * 11);
    wakeLog[0].at = time(nullptr) > 1700000000 ? (uint32_t)time(nullptr) : millis() / 1000;
    snprintf(wakeLog[0].what, sizeof(wakeLog[0].what), "%s %s", wakeSrc, wakeDetail);
    wakeLogN = min(wakeLogN + 1, 12);
  }
  wakeSrc = "?";
  wakeDetail[0] = 0;
  if (!screenOn && wakeToMain && page != 0) { page = 0; pageAt = millis(); }
  if (morphWake()) return;
  if (screenOn && fadeDir != -1) return;
  if (!screenOn) {
    screenOn = true;
    aodActive = false;
    wokeFromOffAt = millis();
    curBright = 0;
    if (oledOk) { oledContrast(0); oledPower(0); }
  }
  fadeDir = 1;
  fadeStart = millis();
}

// Fades out; the panel is powered down when the fade ends (see the brightness step in loop()).
static void sleepScreen() {
  if (!screenOn || fadeDir == -1) return;
  if (morphSleep()) return;
  fadeDir = -1;
  fadeStart = millis();
}

static void nextPage();
static void matterShowCode();

// BOOT short press or a tap on the light sensor: wake the screen if it is off (or was woken just now,
// e.g. by the hand passing the distance sensor on its way), otherwise show the next page. Either way
// the sleep countdown starts again.
// ---------- on-screen settings, driven by taps on the light sensor ----------
// Pages: 1 tap = next page, 2 = always-on display, 3 = settings.
// Settings list: 1 tap = next item (wraps), 2 = toggle / edit the item, hold = back to the pages.
// Editing a value: 1 tap = next preset (wraps), 2 taps = save, hold = cancel. The same presets as the app.
enum UiMode { UI_PAGES, UI_MENU, UI_EDIT, UI_DEVASK, UI_DEV, UI_QR, UI_POWER, UI_GHOME };

// Power menu (see "Power menu" further down). Holding the light sensor (or the app's Tap button) on a page
// for powerHoldS seconds opens it; holding for powerConfirmS seconds there runs the selected item.
static uint8_t powerHoldS = 3, powerConfirmS = 3;  // 1..10, saved as "pw_hold" / "pw_conf"
static uint16_t powerTofMm = 200;                  // a hand closer than this at the ToF confirms (50..500, "pw_tof")
static bool pwNear = false;                        // a hand within powerTofMm (own streak, see the ToF step)
static uint32_t pwNearSince = 0;
static uint32_t holdBeganAt = 0;                   // start of the current hold, 0 = none
static uint32_t serialHoldUntil = 0, serialHoldAt = 0;
// Suspend turns Wi-Fi off, so the camera (on the hub's own Wi-Fi) drops and comes back some seconds after.
// Until resumeAt + 60 s the camera watch raises no "camera offline" alert, and none at all while suspended.
static volatile bool suspended = false;
static volatile uint32_t resumeAt = 0;  // "hold <s>" on the serial port: a test finger
static volatile uint32_t appHoldAt = 0;            // last hold message from the app, 0 = released
static bool lightHeld = false;                     // a finger is on the light sensor, counted as a hold
static bool lightMute = false;                     // ignore the sensor until the finger is lifted (after suspend)
// Until then a jump in the light reading is the room light changing (a lamp was just switched from the
// hub), not a finger: the room level follows it and no tap or hold is counted.
static uint32_t lightQuietUntil = 0;
static bool bootIgnore = false;                    // ignore BOOT until it is let go (it just woke the hub)
static void powerTap();
static bool holdNeedRelease = false;  // a hold just closed a menu: let go before a hold can open the power menu
#define PAGE_GHOME 4                  // the Google Home page (see pageCount())
#define GH_IDLE_MS 300000             // Google Home control keeps the screen on this long after the last touch
static uint32_t ghInputAt = 0;
static void ghomeOpen();
static void ghomeClose();
static void ghomeTap();
static void ghomeToggle();
// Diagnostics: the last UI events (shown in /api/info as "ui"), to see what closed a menu.
static char uiLog[10][24];
static uint8_t uiLogN = 0;
static void uiEvt(const char *fmt, ...) {
  char b[20];
  va_list ap; va_start(ap, fmt); vsnprintf(b, sizeof b, fmt, ap); va_end(ap);
  memmove(&uiLog[1], &uiLog[0], sizeof(uiLog[0]) * 9);
  snprintf(uiLog[0], sizeof(uiLog[0]), "%lu %s", (unsigned long)(millis() / 100 % 100000), b);
  uiLogN = min(uiLogN + 1, 10);
  Serial0.printf("[ui] %s\n", b);  // also on the UART0 pins, for a USB-serial adapter
}
static uint32_t tofNearSince = 0;  // when the current hand-near streak began

static UiMode uiMode = UI_PAGES;
static int menuIndex = 0;
static int editBefore = 0;  // the value when editing started, for cancel
enum ItemKind { K_BOOL, K_NUM, K_EXIT, K_QR };
// What each menu row sets; the order of MENU is the order on screen (most used first).
enum ItemId { I_BRIGHT, I_AUTOB, I_SLEEP, I_WAKE, I_HAND, I_AOD, I_AODOFF, I_PAGE, I_TAP, I_SECS, I_MAIN, I_SHIFT, I_ALERT, I_QR, I_BACK };
enum Fmt { F_PLAIN, F_DUR };
struct MenuItem { ItemId id; const char *name; ItemKind kind; Fmt fmt; const char *unit; const char *zero; const int16_t *presets; uint8_t np; };
static const int16_t PR_BRIGHT[] = {10, 20, 30, 40, 50, 60, 70, 80, 90, 100};
static const int16_t PR_SLEEP[] = {15, 30, 60, 120, 300, 600, 0};
static const int16_t PR_WAKE[] = {5, 10, 15, 20, 30, 50, 80};
static const int16_t PR_HAND[] = {0, 1, 2, 3, 5, 10};
static const int16_t PR_AODOFF[] = {0, 30, 60, 300, 600, 1800};
static const int16_t PR_PAGE[] = {0, 4, 8, 15, 30, 60};
#define PR(a) a, (uint8_t)(sizeof(a) / sizeof(a[0]))
static const MenuItem MENU[] = {
  {I_BRIGHT, "Brightness", K_NUM, F_PLAIN, "%", nullptr, PR(PR_BRIGHT)},
  {I_AUTOB, "Auto brightness", K_BOOL, F_PLAIN, "", nullptr, nullptr, 0},
  {I_SLEEP, "Screen off after", K_NUM, F_DUR, "", "never", PR(PR_SLEEP)},
  {I_WAKE, "Wake distance", K_NUM, F_PLAIN, "cm", nullptr, PR(PR_WAKE)},
  {I_HAND, "Hand to sleep", K_NUM, F_DUR, "", "off", PR(PR_HAND)},
  {I_AOD, "Always-on", K_BOOL, F_PLAIN, "", nullptr, nullptr, 0},
  {I_AODOFF, "Always-on for", K_NUM, F_DUR, "", "stays", PR(PR_AODOFF)},
  {I_PAGE, "Change page", K_NUM, F_DUR, "", "BOOT", PR(PR_PAGE)},
  {I_TAP, "Tap sensor", K_BOOL, F_PLAIN, "", nullptr, nullptr, 0},
  {I_SECS, "Show seconds", K_BOOL, F_PLAIN, "", nullptr, nullptr, 0},
  {I_MAIN, "Wake to main", K_BOOL, F_PLAIN, "", nullptr, nullptr, 0},
  {I_SHIFT, "Burn-in shift", K_BOOL, F_PLAIN, "", nullptr, nullptr, 0},
  {I_ALERT, "Alert light", K_BOOL, F_PLAIN, "", nullptr, nullptr, 0},
  {I_QR, "Google Home", K_QR, F_PLAIN, "", nullptr, nullptr, 0},
  {I_BACK, "Back", K_EXIT, F_PLAIN, "", nullptr, nullptr, 0},
};
static const int MENU_N = sizeof(MENU) / sizeof(MENU[0]);

static int menuGet(int i) {
  switch (MENU[i].id) {
    case I_AUTOB: return autoBright;
    case I_BRIGHT: return (manualBright * 100 + 127) / 255;
    case I_SLEEP: return sleepSeconds;
    case I_PAGE: return pageSeconds;
    case I_WAKE: return wakeMm / 10;
    case I_TAP: return tapEnabled;
    case I_AOD: return aodEnabled;
    case I_AODOFF: return aodSeconds;
    case I_ALERT: return thr.light;
    case I_HAND: return handOffSeconds;
    case I_SECS: return showSeconds;
    case I_MAIN: return wakeToMain;
    case I_SHIFT: return pixelShift;
    default: return 0;
  }
}

static void menuSet(int i, int v) {
  switch (MENU[i].id) {
    case I_AUTOB: autoBright = v; break;
    case I_BRIGHT: manualBright = max(1, constrain(v, 1, 100) * 255 / 100); break;
    case I_SLEEP: sleepSeconds = constrain(v, 0, 3600); break;
    case I_PAGE: pageSeconds = constrain(v, 0, 300); break;
    case I_WAKE: wakeMm = constrain(v, 2, 100) * 10; break;
    case I_TAP: tapEnabled = v; break;
    case I_AOD: aodEnabled = v; break;
    case I_AODOFF: aodSeconds = constrain(v, 0, 3600); break;
    case I_ALERT: thr.light = v; break;
    case I_HAND: handOffSeconds = constrain(v, 0, 30); break;
    case I_SECS: setSeconds(v); break;
    case I_MAIN: wakeToMain = v; break;
    case I_SHIFT: pixelShift = v; break;
    default: break;
  }
}

static void menuSave(int i) {
  switch (MENU[i].id) {
    case I_AUTOB: prefs.putBool("auto_b", autoBright); break;
    case I_BRIGHT: prefs.putUChar("man_b", manualBright); break;
    case I_SLEEP: prefs.putUShort("sleep_s", sleepSeconds); break;
    case I_PAGE: prefs.putUShort("page_s", pageSeconds); break;
    case I_WAKE: prefs.putUShort("wake_mm", wakeMm); break;
    case I_TAP: prefs.putBool("tap", tapEnabled); break;
    case I_AOD: prefs.putBool("aod", aodEnabled); break;
    case I_AODOFF: prefs.putUShort("aod_s", aodSeconds); break;
    case I_ALERT: prefs.putBool("t_light", thr.light); break;
    case I_HAND: prefs.putUChar("hand_s", handOffSeconds); break;
    case I_SECS: prefs.putBool("secs", showSeconds); break;
    case I_MAIN: prefs.putBool("wake_main", wakeToMain); break;
    case I_SHIFT: prefs.putBool("shift", pixelShift); break;
    default: break;
  }
}

// Index of the value among the item's presets; a value set from the app that is not a preset
// counts as the one just before the next larger preset.
static int presetPos(int i, int v) {
  const MenuItem &m = MENU[i];
  for (int k = 0; k < m.np; k++) if (m.presets[k] == v) return k;
  return -1;
}

// The next preset after the current value (wraps).
static int nextPreset(int i) {
  const MenuItem &m = MENU[i];
  int v = menuGet(i), k = presetPos(i, v);
  if (k >= 0) return m.presets[(k + 1) % m.np];
  for (int j = 0; j < m.np; j++) if (m.presets[j] > v && m.presets[j] != 0) return m.presets[j];
  return m.presets[0];
}

// (Takes the row index: Arduino writes prototypes above the struct, so it can't be a parameter type.)
static void fmtValue(int i, int v, char *out, size_t n) {
  const MenuItem &m = MENU[i];
  if (m.kind == K_BOOL) snprintf(out, n, "%s", v ? "on" : "off");
  else if (v == 0 && m.zero) snprintf(out, n, "%s", m.zero);
  else if (m.fmt == F_DUR) {
    if (v >= 60 && v % 60 == 0) snprintf(out, n, "%d min", v / 60);
    else snprintf(out, n, "%d s", v);
  } else snprintf(out, n, "%d%s%s", v, m.unit[0] && m.unit[0] != '%' ? " " : "", m.unit);
}

static void menuValueText(int i, char *out, size_t n) { fmtValue(i, menuGet(i), out, n); }

static void menuExit() {
  uiEvt("menuExit m%d", uiMode);
  if (uiMode == UI_EDIT) menuSave(menuIndex);
  uiDirty = true;
  uiMode = UI_PAGES;
  pageAt = millis();
}

// Double tap on a page: fade to the always-on display (or fully off when AOD is off or outside its hours).
static void goAod() {
  menuExit();
  sleepScreen();
}

// Off, or still animating on/off: a touch then only wakes the screen. Once the wake animation has
// finished, taps act straight away.
static bool screenAsleep() { return !screenOn || fadeDir != 0 || morphDir != 0; }

static void onTaps(int n) {
  uiDirty = true;
  if (screenAsleep()) { wakeScreen(); return; }  // the first touch only wakes the screen
  wakeScreen();                                  // restarts the sleep countdown
  Serial.printf("[tap] %d (mode %d)\n", n, uiMode);
  uiEvt("tap%d m%d %s", n, uiMode, wakeSrc);
  if (uiMode == UI_POWER) { if (n == 1) powerTap(); return; }  // 1 tap: frame to the next item
  if (uiMode == UI_GHOME) { if (n == 1) ghomeTap(); else if (n == 2) ghomeToggle(); return; }
  if (n == 7) { if (uiMode == UI_EDIT) menuSave(menuIndex); uiMode = UI_DEVASK; return; }  // developer mode?
  if (n > 3) return;                                                                     // 4-6 taps: nothing
  if (uiMode == UI_DEVASK) { uiMode = n == 2 ? UI_DEV : UI_PAGES; pageAt = millis(); return; }
  if (uiMode == UI_DEV) { if (n == 1) { uiMode = UI_PAGES; pageAt = millis(); } return; }
  if (uiMode == UI_QR) { if (n == 1) uiMode = UI_MENU; return; }
  if (uiMode == UI_PAGES) {
    if (n == 1) nextPage();
    else if (n == 2) { if (page == PAGE_GHOME && ghomeCount) ghomeOpen(); else goAod(); }
    else { uiMode = UI_MENU; menuIndex = 0; }
  } else if (uiMode == UI_MENU) {
    if (n == 1) menuIndex = (menuIndex + 1) % MENU_N;
    else if (n == 2) {
      const MenuItem &m = MENU[menuIndex];
      if (m.kind == K_BOOL) { menuSet(menuIndex, !menuGet(menuIndex)); menuSave(menuIndex); }
      else if (m.kind == K_NUM) { editBefore = menuGet(menuIndex); uiMode = UI_EDIT; }
      else if (m.kind == K_QR) matterShowCode();
      else menuExit();
    }
  } else {
    if (n == 1) menuSet(menuIndex, nextPreset(menuIndex));
    else if (n == 2) { menuSave(menuIndex); uiMode = UI_MENU; }
  }
}

// Holding a finger on the sensor: first = the moment it counts as a hold, then every 0.5 s.
static void onHold(bool first) {
  uiDirty = true;
  if (screenAsleep()) { if (first) wakeScreen(); return; }
  wakeScreen();
  if (first) holdBeganAt = millis() - 700;  // a hold is reported 0.7 s after the finger went down
  if (uiMode == UI_GHOME) { if (first) { uiEvt("ghold"); ghomeClose(); } return; }  // hold = back to the page
  if (uiMode == UI_EDIT) { if (first) { menuSet(menuIndex, editBefore); uiMode = UI_MENU; } }  // hold = cancel
  else if ((uiMode == UI_MENU || uiMode == UI_DEV || uiMode == UI_DEVASK || uiMode == UI_QR) && first) menuExit();
}

static void userPress() { wakeSrc = "boot"; onTaps(1); }

static void drawHeader(const char *title);

static void matterShowCode();
static void drawMatterCode();

static void drawDev() {
  char l[40];
  oled.clearBuffer();
  if (uiMode == UI_DEVASK) {
    drawHeader("Developer mode?");
    oled.setFont(u8g2_font_6x12_tr);
    oled.drawStr(0, 32, "Show raw sensor data");
    oled.drawStr(0, 48, "2 taps: enter");
    oled.drawStr(0, 60, "1 tap:  cancel");
    oledShow();
    return;
  }
  oled.setFont(u8g2_font_5x8_tf);
  int y = 7;
  auto line = [&](const char *t) { oled.drawStr(0, y, t); y += 8; };
  snprintf(l, sizeof(l), "DEV up%lus loop%lums %.0fC", (unsigned long)(millis() / 1000), (unsigned long)max(loopMaxShown, loopMaxMs), temperatureRead());
  line(l);
  snprintf(l, sizeof(l), "DHT %02X %02X %02X %02X %02X st%d f%d", dhtRaw[0], dhtRaw[1], dhtRaw[2], dhtRaw[3], dhtRaw[4], dhtStage, sensorFails);
  line(l);
  snprintf(l, sizeof(l), "    %.1fC %.0f%% age%lus", temperature, humidity, (unsigned long)((millis() - sensorReadAt) / 1000));
  line(l);
  snprintf(l, sizeof(l), "ToF %dmm st%d sig%.2f", tofRawMm, tofSt, tofSig);
  line(l);
  snprintf(l, sizeof(l), "    amb%.2f near%dmm %s", tofAmb, wakeMm, tofOk ? "ok" : "none");
  line(l);
  snprintf(l, sizeof(l), "LDR %d avg%d b%u/%u", lightRaw, (int)lightAvg, curBright, manualBright);
  line(l);
  snprintf(l, sizeof(l), "WiFi %ddBm ch%d cam%d", WiFi.status() == WL_CONNECTED ? (int)WiFi.RSSI() : 0, WiFi.channel(), camOnline);
  line(l);
  snprintf(l, sizeof(l), "heap%uk psram%uk", (unsigned)(ESP.getFreeHeap() / 1024), (unsigned)(ESP.getFreePsram() / 1024));
  line(l);
  oledShow();
}

// A small on/off switch (15x8) drawn in the current draw colour: filled with a hole on the right when on,
// an outline with a dot on the left when off.
static void drawSwitch(int x, int y, bool on) {
  if (on) {
    oled.drawRBox(x, y, 15, 8, 3);
    uint8_t c = oled.getDrawColor();
    oled.setDrawColor(c ? 0 : 1);
    oled.drawBox(x + 9, y + 2, 4, 4);
    oled.setDrawColor(c);
  } else {
    oled.drawRFrame(x, y, 15, 8, 3);
    oled.drawBox(x + 2, y + 2, 4, 4);
  }
}

// The gesture hint at the bottom of the menu screens.
static void drawHint(const char *t) {
  oled.drawHLine(0, 54, 128);
  oled.setFont(u8g2_font_5x8_tr);
  oled.drawStr((128 - oled.getStrWidth(t)) / 2, 63, t);
}

static void drawPower();
static void drawGhome();

// ---- Power menu -------------------------------------------------------------------------------------
// Four items in a 2 x 2 grid: Off, Restart, Suspend, Cancel. One tap moves the frame to the next item
// (sliding there with the standard easing); holding the light sensor, the app's Tap button or a hand over
// the ToF sensor fills the framed item from left to right over powerConfirmS seconds, and when it is full
// the item runs. Letting go earlier empties it again. Nothing for 10 s closes the menu.
//   Off     = deep sleep; the BOOT button turns the hub on again (a normal start).
//   Restart = ESP.restart().
//   Suspend = light sleep with Wi-Fi off; touching the light sensor (or BOOT) wakes it where it was.
static float easeStandard(float x);
enum { PW_OFF, PW_RESTART, PW_SUSPEND, PW_CANCEL, PW_N };
#define PW_MOVE_MS 300     // frame slide
#define PW_OPEN_MS 250     // items rise into place
#define PW_EMPTY_MS 250    // fill drains after letting go
#define PW_ACTION_MS 1400  // goodbye animation before the action runs
#define PW_IDLE_MS 10000
static const char *const PW_LABEL[PW_N] = {"Off", "Restart", "Suspend", "Cancel"};
static const uint8_t PW_ICON[PW_N][8] = {  // 8 x 8 XBM
  {0x08, 0x2A, 0x49, 0x49, 0x41, 0x41, 0x22, 0x1C},  // power
  {0x5C, 0x62, 0x71, 0x01, 0x01, 0x41, 0x22, 0x1C},  // circular arrow
  {0x1C, 0x06, 0x03, 0x03, 0x03, 0x43, 0x66, 0x3C},  // moon
  {0x81, 0x42, 0x24, 0x18, 0x18, 0x24, 0x42, 0x81},  // cross
};
static int8_t pwSel = 0, pwFrom = 0, pwAction = -1;
static volatile int8_t pwDo = -1;  // the action for loop() to run, outside the state lock
static uint32_t pwOpenAt = 0, pwMoveAt = 0, pwInputAt = 0, pwHoldStart = 0, pwEmptyAt = 0, pwActionAt = 0;
static float pwEmptyFrom = 0;
static bool pwArmed = false;  // everything was let go since the menu opened (that hold must not confirm)

static void powerOpen() {
  uint32_t now = millis();
  uiMode = UI_POWER;
  pwSel = pwFrom = PW_OFF;
  pwOpenAt = pwInputAt = now;
  pwMoveAt = now - PW_MOVE_MS;
  pwHoldStart = pwEmptyAt = 0;
  pwArmed = false;
  pwAction = -1;
  wakeSrc = "power";
  uiDirty = true;
  uiEvt("popen");
}

static void powerClose(const char *why) { uiEvt("pclose %s", why); holdNeedRelease = true; uiMode = UI_PAGES; pageAt = millis(); uiDirty = true; }

static bool pwByTouch = false;  // the running countdown is a finger (sensor or app), not the ToF

static void powerTap() {
  if (pwAction >= 0 || (pwHoldStart && pwByTouch)) return;
  pwHoldStart = 0;  // a tap means the hand at the ToF was only passing by
  pwEmptyAt = 0;
  pwFrom = pwSel;
  pwSel = (pwSel + 1) % PW_N;
  pwMoveAt = pwInputAt = millis();
}

// A hand counts at the ToF after 0.8 s in front of it: tapping the light sensor next to it passes by quicker.
static bool tofHand() { return tofOk && pwNear && millis() - pwNearSince >= 800; }

static void powerTick(uint32_t) {
  // Its own clock: a tap earlier in this loop pass may have stamped pwInputAt after loop()'s `now`, and
  // now - pwInputAt would then wrap to ~49 days, closing the menu as "idle" on every tap.
  uint32_t now = millis();
  // The app repeats every 0.5 s and says "end". Signed: appHoldAt is millis() | 1, which can be 1 ms ahead
  // of `now`, and an unsigned difference would then wrap and drop the hold.
  uint32_t ah = appHoldAt;
  bool held = lightHeld || (ah && (int32_t)(now - ah) < 1500);
  if (!held) { holdBeganAt = 0; holdNeedRelease = false; }
  if (uiMode == UI_GHOME) {
    // Only a hold leaves (the device list can be empty for a moment while the app refreshes it).
    // The screen stays on until GH_IDLE_MS after the last touch, then sleeps as usual (burn-in).
    if (now - ghInputAt < GH_IDLE_MS) screenWakeAt = now;
    return;
  }
  if (uiMode == UI_PAGES) {
    if (held && holdBeganAt && !holdNeedRelease && screenOn && !screenAsleep() && !pairingActive() && staConfigured &&
        now - holdBeganAt >= powerHoldS * 1000UL) powerOpen();
    return;
  }
  if (uiMode != UI_POWER) return;
  screenWakeAt = now;  // the screen stays on while the menu is up
  if (pwAction >= 0) { if (now - pwActionAt >= PW_ACTION_MS && pwDo < 0) pwDo = pwAction; return; }
  bool any = held || tofHand();
  if (!pwArmed) { if (any) return; pwArmed = true; }
  if (any) {
    if (!pwHoldStart) { pwHoldStart = now; pwEmptyAt = 0; pwByTouch = held; uiEvt("count %s", held ? "touch" : "tof"); }
    pwInputAt = now;
    if (now - pwHoldStart >= powerConfirmS * 1000UL) {
      pwHoldStart = 0;
      if (pwSel == PW_CANCEL) { powerClose("cancel"); return; }
      pwAction = pwSel;
      pwActionAt = now;
      Serial.printf("[power] %s\n", PW_LABEL[pwAction]);
    }
  } else if (pwHoldStart) {
    pwEmptyFrom = min(1.0f, (now - pwHoldStart) / (powerConfirmS * 1000.0f));
    pwEmptyAt = now;
    pwHoldStart = 0;
  }
  if (!pwHoldStart && now - pwInputAt > PW_IDLE_MS) powerClose("idle");
}

static void pwCell(int i, int &x, int &y) { x = (i % 2) * 64; y = 16 + (i / 2) * 24; }

// The goodbye screen: Off = a disc that shrinks away, Restart = a dot running round a ring of dots,
// Suspend = a full disc that a shadow turns into a crescent. Then the screen goes dark.
static void drawPowerAction(uint32_t now) {
  float t = min(1.0f, (now - pwActionAt) / float(PW_ACTION_MS - 200));
  float e = easeStandard(t);
  const int cx = 64, cy = 22;
  if (pwAction == PW_OFF) {
    int r = lroundf(14 * (1 - e));
    oled.drawCircle(cx, cy, 15);
    if (r > 0) oled.drawDisc(cx, cy, r);
  } else if (pwAction == PW_RESTART) {
    float a0 = e * 2 * PI * 1.5f - PI / 2;
    for (int k = 0; k < 8; k++) {
      float a = k * PI / 4;
      oled.drawCircle(cx + lroundf(13 * cosf(a)), cy + lroundf(13 * sinf(a)), 1);
    }
    oled.drawDisc(cx + lroundf(13 * cosf(a0)), cy + lroundf(13 * sinf(a0)), 3);
  } else {
    oled.drawDisc(cx, cy, 13);
    oled.setDrawColor(0);
    oled.drawDisc(cx + lroundf(28 - 21 * e), cy - lroundf(6 * e), 12);
    oled.setDrawColor(1);
  }
  const char *title = pwAction == PW_OFF ? "Turning off" : pwAction == PW_RESTART ? "Restarting" : "Suspending";
  const char *sub = pwAction == PW_OFF ? "Press BOOT to turn on" : pwAction == PW_RESTART ? "Back in a few seconds" : "Touch sensor to wake";
  oled.setFont(u8g2_font_6x12_tr);
  oled.drawStr((128 - oled.getStrWidth(title)) / 2, 51, title);
  oled.setFont(u8g2_font_5x8_tr);
  oled.drawStr((128 - oled.getStrWidth(sub)) / 2, 63, sub);
}

static void drawPower() {
  uint32_t now = millis();
  oled.clearBuffer();
  if (pwAction >= 0) { drawPowerAction(now); oledShow(); return; }
  float fill = 0;  // how full the framed item is
  if (pwHoldStart) fill = min(1.0f, (now - pwHoldStart) / (powerConfirmS * 1000.0f));
  else if (pwEmptyAt) {
    float t = (now - pwEmptyAt) / float(PW_EMPTY_MS);
    if (t >= 1) pwEmptyAt = 0; else fill = pwEmptyFrom * (1 - easeStandard(t));
  }
  oled.setFont(u8g2_font_6x12_tr);
  oled.drawStr(1, 10, "Power");
  oled.drawHLine(0, 13, 128);
  char r[24];
  if (pwHoldStart) snprintf(r, sizeof r, "%s in %d", pwSel == PW_CANCEL ? "Close" : PW_LABEL[pwSel],
                            (int)ceilf(powerConfirmS * (1 - fill) - 0.001f));
  else strlcpy(r, "tap=next hold=OK", sizeof r);
  oled.setFont(u8g2_font_5x8_tr);
  oled.drawStr(127 - oled.getStrWidth(r), 9, r);
  // Opening: the items rise 12 px into place. Moving: the frame slides from the old cell to the new one.
  int dy = lroundf(12 * (1 - easeStandard((now - pwOpenAt) / float(PW_OPEN_MS))));
  float m = easeStandard((now - pwMoveAt) / float(PW_MOVE_MS));
  int x0, y0, x1, y1;
  pwCell(pwFrom, x0, y0);
  pwCell(pwSel, x1, y1);
  int fx = lroundf(x0 + (x1 - x0) * m) + 1, fy = lroundf(y0 + (y1 - y0) * m) + dy;
  int fw = 62, fh = 22;
  int w = lroundf(fw * fill);
  if (w >= 7) oled.drawRBox(fx, fy, w, fh, 3);
  else if (w > 0) oled.drawBox(fx, fy + 3, w, fh - 6);
  oled.drawRFrame(fx, fy, fw, fh, 3);
  // Icons and labels in XOR, so the filled part shows them inverted.
  oled.setDrawColor(2);
  oled.setFontMode(1);
  oled.setBitmapMode(1);
  oled.setFont(u8g2_font_6x10_tr);
  for (int i = 0; i < PW_N; i++) {
    int x, y;
    pwCell(i, x, y);
    oled.drawXBMP(x + 6, y + dy + 7, 8, 8, PW_ICON[i]);
    oled.drawStr(x + 18, y + dy + 15, PW_LABEL[i]);
  }
  oled.setDrawColor(1);
  oled.setFontMode(0);
  oled.setBitmapMode(0);
  oledShow();
}

static void powerRun(int a) {
  Serial.printf("[power] run %s\n", PW_LABEL[a]);
  Serial0.printf("[power] run %s\n", PW_LABEL[a]);
  Serial.flush(); Serial0.flush();
  if (a == PW_RESTART) { delay(50); ESP.restart(); }
  oledPower(1);
  rgbLedWrite(PIN_RGB_LED, 0, 0, 0);
  if (a == PW_OFF) {
    while (digitalRead(PIN_BOOT) == LOW) delay(10);  // a press now would wake it at once
    rtc_gpio_pullup_en(GPIO_NUM_0);
    rtc_gpio_pulldown_dis(GPIO_NUM_0);
    esp_sleep_enable_ext0_wakeup(GPIO_NUM_0, 0);  // BOOT pulls GPIO0 low
    esp_deep_sleep_start();                         // does not return: waking is a fresh start
  }
  // Suspend: light sleep in 150 ms steps; after each, one light reading. Two in a row far from the room
  // level (the same rule as a touch) wake it; so does BOOT. Wi-Fi is off meanwhile.
  float base = lightAvg > 0 ? lightAvg : analogRead(PIN_LIGHT);
  // A DHT11 read may have just started (line held low). Left low through the sleep, the sensor then
  // answers nothing for ~20 s after waking, which raised "sensor fault". Let the line go first.
  pinMode(PIN_DHT, INPUT_PULLUP);
  dhtPending = false;
  suspended = true;
  esp_wifi_stop();
  gpio_wakeup_enable(GPIO_NUM_0, GPIO_INTR_LOW_LEVEL);
  esp_sleep_enable_gpio_wakeup();
  int n = 0;
  bool byBoot = false;
  for (;;) {
    esp_sleep_enable_timer_wakeup(150 * 1000);
    esp_light_sleep_start();
    if (esp_sleep_get_wakeup_cause() == ESP_SLEEP_WAKEUP_GPIO) { byBoot = true; break; }
    int raw = analogRead(PIN_LIGHT);
    if (fabsf(raw - base) > max(base * 0.5f, 250.0f)) { if (++n >= 2) break; }
    else { n = 0; base = base * 0.97f + raw * 0.03f; }
    vTaskDelay(1);  // let the idle tasks run (watchdog)
  }
  esp_sleep_disable_wakeup_source(ESP_SLEEP_WAKEUP_ALL);
  gpio_wakeup_disable(GPIO_NUM_0);
  esp_wifi_start();
  esp_wifi_connect();
  resumeAt = millis() | 1;
  lastSensor = millis();  // next DHT11 read 2 s from now: it needs that long between reads
  suspended = false;
  Serial.printf("[power] resumed by %s\n", byBoot ? "BOOT" : "light");
  Serial0.printf("[power] resumed by %s\n", byBoot ? "BOOT" : "light");
  Guard g;
  lightAvg = base;
  lightMute = !byBoot;  // the waking finger is still on the sensor
  bootIgnore = byBoot;
  holdBeganAt = 0;
  uiMode = UI_PAGES;
  pageAt = millis();
  oledPower(0);
  wakeSrc = "suspend";
  wakeScreen();
  uiDirty = true;
}

// ---- Google Home control -----------------------------------------------------------------------------
// Two taps on the Google Home page: the same list with a frame on one device. One tap moves the frame
// (sliding, the list scrolls when it has more than four), two taps switch the framed device, holding goes
// back to the page. Switching goes through the phone app (state "cmd", the app
// answers {done}); meanwhile a dot circles where the switch is, and the title says what happened.
#define GH_MOVE_MS 300
#define GH_OPEN_MS 250
static int8_t ghSel = 0, ghFrom = 0, ghPend = -1;
static uint32_t ghOpenAt = 0, ghMoveAt = 0, ghResultAt = 0;
static float ghScrollFrom = 0, ghScrollTo = 0;

static float ghScrollFor(int sel) { return max(0, min(sel - 3, (int)ghomeCount - 4)) * 12.0f; }

static void ghomeOpen() {
  uint32_t now = millis();
  uiMode = UI_GHOME;
  ghSel = ghFrom = 0;
  ghScrollFrom = ghScrollTo = 0;
  ghOpenAt = ghInputAt = now;
  ghMoveAt = now - GH_MOVE_MS;
  ghPend = -1;
  uiEvt("gopen");
  uiDirty = true;
}

static void ghomeClose() {
  uiEvt("gclose");
  holdNeedRelease = true;
  uiMode = UI_PAGES;
  page = PAGE_GHOME;
  pageAt = millis();
  uiDirty = true;
}

static float ghScrollNow(uint32_t now) {
  float e = easeStandard((now - ghMoveAt) / float(GH_MOVE_MS));
  return ghScrollFrom + (ghScrollTo - ghScrollFrom) * e;
}

static void ghomeTap() {
  ghInputAt = millis();
  if (!ghomeCount) return;
  uint32_t now = millis();
  ghScrollFrom = ghScrollNow(now);
  ghFrom = ghSel;
  ghSel = (ghSel + 1) % ghomeCount;
  ghScrollTo = ghScrollFor(ghSel);
  ghMoveAt = ghInputAt = now;
}

static void ghomeToggle() {
  ghInputAt = millis();
  if (ghSel >= ghomeCount || cmdWaiting || !ghome[ghSel].online) return;
  bool on = !ghome[ghSel].on;
  strlcpy(cmdLine1, on ? "Turning on" : "Turning off", sizeof(cmdLine1));
  strlcpy(cmdDevId, ghome[ghSel].id, sizeof(cmdDevId));
  cmdDevOn = on;
  cmdSeq++;
  cmdAt = millis();
  cmdWaiting = true;  // the app picks it up from /api/state and reports with {done}
  cmdStatus = CS_PENDING;
  ghPend = ghSel;
  lightQuietUntil = millis() + CMD_TIMEOUT_MS + 3000;  // shortened when the app answers
  uiEvt("gtoggle %d %d", ghSel, on);
}

static void drawGhome() {
  uint32_t now = millis();
  if (ghSel >= ghomeCount) ghSel = ghFrom = max(0, ghomeCount - 1);
  oled.clearBuffer();
  // Title: what the last switch did, for 2 s after it finished; "Google Home" otherwise.
  const char *title = "Google Home";
  if (ghPend >= 0) {
    if (cmdWaiting) title = cmdDevOn ? "Turning on..." : "Turning off...";
    else {
      if (!ghResultAt) ghResultAt = now;
      if (now - ghResultAt < 2000) title = cmdStatus == CS_DONE ? (cmdDevOn ? "Turned on" : "Turned off") : cmdLine1;
      else { ghPend = -1; ghResultAt = 0; }
    }
  }
  drawHeader(title);
  if (!ghomeCount) {
    oled.setFont(u8g2_font_6x12_tr);
    oled.drawStr((128 - oled.getStrWidth("Updating list...")) / 2, 40, "Updating list...");
    oledShow();
    return;
  }
  float scroll = ghScrollNow(now);
  float m = easeStandard((now - ghMoveAt) / float(GH_MOVE_MS));
  oled.setClipWindow(0, 14, 128, 64);
  oled.setFont(u8g2_font_6x12_tf);
  for (int i = 0; i < ghomeCount; i++) {
    int top = 15 + i * 12 - lroundf(scroll);
    if (top < 3 || top > 64) continue;
    char s[24], lb[24];
    snprintf(s, sizeof(s), "%.17s", ghLabel(i, lb, sizeof(lb)));
    oled.drawStr(3, top + 11, s);
    if (i == ghPend && cmdWaiting) {  // waiting for the phone: a dot going round
      float a = now / 150.0f;
      oled.drawCircle(116, top + 6, 3);
      oled.drawDisc(116 + lroundf(3 * cosf(a)), top + 6 + lroundf(3 * sinf(a)), 1);
    } else if (!ghome[i].online) oled.drawStr(110, top + 11, "--");
    else drawSwitch(109, top + 3, ghome[i].on);
  }
  // The frame: slides between rows; on opening it grows out from the middle.
  int fy = lroundf(15 + (ghFrom + (ghSel - ghFrom) * m) * 12 - scroll);
  float g = easeStandard((now - ghOpenAt) / float(GH_OPEN_MS));
  int fw = max(8, (int)lroundf(128 * g));
  oled.drawRFrame((128 - fw) / 2, fy, fw, 14, 3);
  oled.setMaxClipWindow();
  oledShow();
}

static void drawMenu() {
  char v[16];
  if (uiMode == UI_POWER) { drawPower(); return; }
  if (uiMode == UI_GHOME) { drawGhome(); return; }
  if (uiMode == UI_DEVASK || uiMode == UI_DEV) { drawDev(); return; }
  if (uiMode == UI_QR) { drawMatterCode(); return; }
  oled.clearBuffer();
  if (uiMode == UI_EDIT) {
    // The value large, the presets as dots (the current one filled), and what each gesture does.
    const MenuItem &m = MENU[menuIndex];
    oled.setFont(u8g2_font_6x12_tr);
    oled.drawStr(1, 10, m.name);
    oled.drawHLine(0, 13, 128);
    menuValueText(menuIndex, v, sizeof(v));
    oled.setFont(u8g2_font_logisoso18_tf);
    oled.drawStr((128 - oled.getStrWidth(v)) / 2, 38, v);
    int k = presetPos(menuIndex, menuGet(menuIndex)), gap = min(12, 120 / max(1, (int)m.np));
    int x0 = (128 - gap * (m.np - 1)) / 2;
    for (int j = 0; j < m.np; j++) {
      if (j == k) oled.drawDisc(x0 + j * gap, 46, 2);
      else oled.drawPixel(x0 + j * gap, 46);
    }
    drawHint("1x next  2x save  hold back");
  } else {
    // Three rows, the selected one inverted; a scroll bar on the right; position top right.
    oled.setFont(u8g2_font_6x12_tr);
    oled.drawStr(1, 10, "Settings");
    snprintf(v, sizeof(v), "%d/%d", menuIndex + 1, MENU_N);
    oled.drawStr(127 - oled.getStrWidth(v), 10, v);
    oled.drawHLine(0, 13, 128);
    const int ROWS = 3;
    int first = constrain(menuIndex - 1, 0, max(0, MENU_N - ROWS));
    for (int r = 0; r < ROWS && first + r < MENU_N; r++) {
      int i = first + r, top = 15 + 13 * r;
      if (i == menuIndex) { oled.drawRBox(0, top, 123, 13, 2); oled.setDrawColor(0); }
      oled.drawStr(3, top + 10, MENU[i].name);
      if (MENU[i].kind == K_BOOL) drawSwitch(105, top + 3, menuGet(i));
      else if (MENU[i].kind == K_NUM) { menuValueText(i, v, sizeof(v)); oled.drawStr(120 - oled.getStrWidth(v), top + 10, v); }
      else if (MENU[i].kind == K_QR) oled.drawStr(114, top + 10, ">");
      oled.setDrawColor(1);
    }
    int th = max(4, 38 * ROWS / MENU_N), ty = 15 + (38 - th) * menuIndex / max(1, MENU_N - 1);
    oled.drawVLine(126, 15, 38);
    oled.drawBox(125, ty, 3, th);
    drawHint("1x next  2x open  hold exit");
  }
  oledShow();
}

// Brightness for a light reading: straight lines between the calibration points, flat beyond the ends.
static uint8_t calBrightness(float light) {
  if (calCount == 0) return manualBright;
  if (light <= cal[0].light) return cal[0].b;
  for (int i = 1; i < calCount; i++) {
    if (light <= cal[i].light) {
      float f = (light - cal[i - 1].light) / float(cal[i].light - cal[i - 1].light);
      return (uint8_t)lroundf(cal[i - 1].b + f * (cal[i].b - cal[i - 1].b));
    }
  }
  return cal[calCount - 1].b;
}

static void saveCal() { prefs.putBytes("cal", cal, calCount * sizeof(CalPoint)); }

// Adds a point at the current light level. A point at nearly the same light level is replaced.
static bool calAdd(uint8_t b) {
  uint16_t light = (uint16_t)lroundf(max(lightAvg, 0.0f));
  for (int i = 0; i < calCount; i++)
    if (abs((int)cal[i].light - (int)light) <= 40) { cal[i].b = b; saveCal(); return true; }
  if (calCount >= 20) return false;
  int i = calCount++;
  while (i > 0 && cal[i - 1].light > light) { cal[i] = cal[i - 1]; i--; }
  cal[i] = {light, b};
  saveCal();
  return true;
}

static void updateAlert(uint8_t bit, bool cond, const char *type, float value) {
  bool was = activeAlerts & bit;
  if (cond == was) return;
  if (cond) activeAlerts |= bit; else activeAlerts &= ~bit;
  if (cond) { wakeSrc = "alert"; strlcpy(wakeDetail, type, sizeof(wakeDetail)); wakeScreen(); }
  addEvent(type, cond, value);
}

static void readSensor() {
  float h = NAN, t = NAN;
  bool ok = dhtFinish(t, h);
  Guard g;
  if (!ok) {
    if (++sensorFails == 5) updateAlert(A_SENSOR, true, "sensor_fault", 0);
    return;
  }
  sensorFails = 0;
  updateAlert(A_SENSOR, false, "sensor_fault", 0);
  temperature = t;
  humidity = h;
  sensorReadAt = millis();
  // 1 °C / 2 % hysteresis so a value sitting on the limit does not flood the event log.
  bool en = thr.enabled;
  updateAlert(A_TEMP_HIGH, en && (activeAlerts & A_TEMP_HIGH ? t > thr.tempHigh - 1 : t > thr.tempHigh), "temp_high", t);
  updateAlert(A_TEMP_LOW, en && (activeAlerts & A_TEMP_LOW ? t < thr.tempLow + 1 : t < thr.tempLow), "temp_low", t);
  updateAlert(A_HUM_HIGH, en && (activeAlerts & A_HUM_HIGH ? h > thr.humHigh - 2 : h > thr.humHigh), "hum_high", h);
  updateAlert(A_HUM_LOW, en && (activeAlerts & A_HUM_LOW ? h < thr.humLow + 2 : h < thr.humLow), "hum_low", h);
}

// ---------- camera link ----------
// The hub keeps at most one upstream MJPEG connection to the camera and fans frames out
// to up to three phone clients. Two frame buffers: the reader side never blocks the camera.

static const size_t FRAME_MAX = 120 * 1024;
struct FrameBuf {
  uint8_t *data = nullptr;
  size_t len = 0;
  int readers = 0;
};
static FrameBuf frames[2];
static int published = -1;     // index of the newest complete frame
static uint32_t frameSeq = 0;  // increments with every published frame
static int subscribers = 0;
static TaskHandle_t upstreamTask = nullptr;

// Sends a GET to the camera and reads the status line and headers. On success the body follows;
// *length is its Content-Length (or -1 if not given) and *chunked tells if it uses chunked encoding.
static bool camRequest(WiFiClient &c, const char *path, uint16_t port = 80, int *length = nullptr, bool *chunked = nullptr) {
  if (!c.connect(CAM_HOST, port, 1500)) return false;
  c.printf("GET %s HTTP/1.1\r\nHost: %s\r\nX-Sentinel-Key: %s\r\nConnection: close\r\n\r\n", path, CAM_HOST, SENTINEL_CAM_KEY);
  String status = c.readStringUntil('\n');
  if (!status.startsWith("HTTP/1.1 200")) return false;
  if (length) *length = -1;
  if (chunked) *chunked = false;
  while (c.connected() || c.available()) {
    String l = c.readStringUntil('\n');
    if (l == "\r" || l.length() == 0) break;
    l.toLowerCase();
    if (length && l.startsWith("content-length:")) *length = l.substring(15).toInt();
    if (chunked && l.startsWith("transfer-encoding:") && l.indexOf("chunked") > 0) *chunked = true;
  }
  return true;
}

// Small JSON request to the camera. Reads exactly the body the headers announce, so it returns as soon
// as the answer is complete instead of waiting for the camera to close the socket (it keeps it open).
static String camGet(const char *path) {
  WiFiClient c;
  c.setTimeout(2000);  // milliseconds
  int length;
  bool chunked;
  if (!camRequest(c, path, 80, &length, &chunked)) return String();
  String body;
  if (chunked) {
    while (true) {
      int n = strtol(c.readStringUntil('\n').c_str(), nullptr, 16);
      if (n <= 0 || n > 4096) break;
      char buf[256];
      while (n > 0) {
        size_t got = c.readBytes(buf, min(n, (int)sizeof(buf)));
        if (!got) return String();
        body.concat(buf, got);
        n -= got;
      }
      c.readStringUntil('\n');  // CRLF after each chunk
    }
  } else if (length >= 0 && length <= 4096) {
    char buf[256];
    while (length > 0) {
      size_t got = c.readBytes(buf, min(length, (int)sizeof(buf)));
      if (!got) return String();
      body.concat(buf, got);
      length -= got;
    }
  } else {
    body = c.readString();
  }
  c.stop();
  int s = body.indexOf('{'), e = body.lastIndexOf('}');
  return (s >= 0 && e > s) ? body.substring(s, e + 1) : String();
}

static void upstreamLoop(void *) {
  WiFiClient c;
  c.setTimeout(3000);  // milliseconds
  while (true) {
    { Guard g; if (subscribers == 0) break; }
    if (!c.connected() && !camRequest(c, "/stream", 81)) {  // the camera streams on its own port
      c.stop();
      vTaskDelay(pdMS_TO_TICKS(1000));
      continue;
    }
    // part: "--sentinelframe\r\nContent-Type: image/jpeg\r\nContent-Length: N\r\n\r\n<N bytes>"
    size_t len = 0;
    while (c.connected()) {
      String l = c.readStringUntil('\n');
      if (l.startsWith("Content-Length:")) len = l.substring(15).toInt();
      else if (l == "\r" && len) break;
      if (!l.length() && !c.connected()) break;
    }
    if (!len || len > FRAME_MAX) { c.stop(); continue; }
    int slot;
    { Guard g; slot = (published == 0) ? 1 : 0; if (frames[slot].readers) slot = -1; }
    if (slot < 0) {  // both buffers busy: read and drop this frame
      uint8_t tmp[512];
      size_t left = len;
      while (left && c.connected()) { int n = c.read(tmp, min(left, sizeof(tmp))); if (n > 0) left -= n; else vTaskDelay(1); }
      continue;
    }
    size_t got = 0;
    uint32_t start = millis();
    while (got < len && c.connected() && millis() - start < 3000) {
      int n = c.read(frames[slot].data + got, len - got);
      if (n > 0) got += n; else vTaskDelay(1);
    }
    if (got != len) { c.stop(); continue; }
    Guard g;
    frames[slot].len = len;
    published = slot;
    frameSeq++;
  }
  c.stop();
  {
    // Scoped: vTaskDelete never returns, so a Guard in function scope would never be released.
    Guard g;
    upstreamTask = nullptr;
  }
  vTaskDelete(nullptr);
}

// ---------- OLED ----------


static int pageCount() { return ghomeCount ? 5 : 4; }  // main, weather, PM2.5, network, Google Home

// Page change: the old page slides out to the left as the new one comes in from the right
// (the standard easing curve, 300 ms). lastFrame is what the panel shows now.
static uint8_t lastFrame[1024], slideFrom[1024];
static uint32_t slideAt = 0;
static bool sliding = false;
static const uint16_t SLIDE_MS = 300;
static float easeStandard(float x);

// Next OLED page: a short press of BOOT, the app, or the auto-rotate timer.
static void nextPage() {
  Guard g;
  if (screenOn && uiMode == UI_PAGES && fadeDir == 0) { memcpy(slideFrom, lastFrame, sizeof(lastFrame)); slideAt = millis(); sliding = true; }
  page = (page + 1) % pageCount();
  pageAt = millis();
  uiDirty = true;
}

// 8x8 status icons (XBM, bit 0 = left pixel).
static const uint8_t IC_WIFI[] = {0x3C, 0x42, 0x99, 0x24, 0x00, 0x18, 0x18, 0x00};
static const uint8_t IC_CAM[] = {0x00, 0x1C, 0xFF, 0x99, 0xA5, 0x99, 0xFF, 0x00};
static const uint8_t IC_CLOUD[] = {0x00, 0x18, 0x64, 0x82, 0x81, 0x81, 0x7E, 0x00};
static const uint8_t IC_ALERT[] = {0x18, 0x24, 0x5A, 0x5A, 0x81, 0x99, 0xFF, 0x00};

// Pages in the bar under the header (0 = no bar); set while a page is drawn.
static int hdrPages = 0;

// Title on the left, status icons on the right (alert, cloud link, camera, Wi-Fi; a crossed Wi-Fi when
// the home network is down), a line under it, and on the pages a thicker piece of that line marking
// which page this is.
static void drawHeader(const char *title) {
  oled.setFont(u8g2_font_6x12_tr);
  oled.drawStr(1, 10, title);
  int x = 120;
  oled.drawXBMP(x, 2, 8, 8, IC_WIFI);
  if (WiFi.status() != WL_CONNECTED) oled.drawLine(x, 9, x + 7, 2);
  x -= 10;
  if (camOnline) { oled.drawXBMP(x, 2, 8, 8, IC_CAM); x -= 10; }
  if (cloudUp) { oled.drawXBMP(x, 2, 8, 8, IC_CLOUD); x -= 10; }
  if (activeAlerts) oled.drawXBMP(x, 2, 8, 8, IC_ALERT);
  oled.drawHLine(0, 13, 128);
  if (hdrPages > 1) {
    int w = 128 / hdrPages;
    oled.drawBox(page * w, 12, w, 2);
  }
}

// ---------- main page and always-on display content, drawable in parts ----------
enum { M_HEAD = 1, M_LABELS = 2, M_T = 4, M_H = 8, M_CLOCK = 16 };

// How far the seconds are shown, 0..1 (eased), and whether that is still moving.
static float secShown() {
  float p = min(1.0f, (millis() - secAnimAt) / (float)SEC_ANIM_MS);
  float e = easeStandard(p);
  return showSeconds ? e : 1 - e;
}
static bool secAnimating() { return millis() - secAnimAt < SEC_ANIM_MS; }

// Turns the seconds on/off; reversing mid-way continues from where the animation is.
static void setSeconds(bool on) {
  if (on == showSeconds) return;
  float v = secShown();  // current amount shown
  showSeconds = on;
  float want = on ? v : 1 - v, lo = 0, hi = 1;  // find p with easeStandard(p) = want
  for (int i = 0; i < 16; i++) { float m = (lo + hi) / 2; if (easeStandard(m) < want) lo = m; else hi = m; }
  secAnimAt = millis() - (uint32_t)(lo * SEC_ANIM_MS);
}

// Open Iconic weather glyph for a WMO weather code: @ cloud, A sun+cloud, B moon, C rain, E sun.
static char wxGlyph(int c, bool day) {
  if (c <= 1) return day ? 'E' : 'B';
  if (c == 2) return day ? 'A' : 'B';
  if (c == 3 || c == 45 || c == 48 || (c >= 71 && c <= 77) || c == 85 || c == 86) return '@';
  return 'C';
}

static bool wxFresh() { return !isnan(wxTemp) && wxAt && millis() - wxAt < 3 * 3600000UL; }

static const char *wxShortName(int c) {
  if (c <= 1) return "Clear";
  if (c == 2) return "Partly cloudy";
  if (c == 3) return "Cloudy";
  if (c == 45 || c == 48) return "Fog";
  if (c >= 51 && c <= 57) return "Drizzle";
  if (c >= 61 && c <= 67) return "Rain";
  if ((c >= 71 && c <= 77) || c == 85 || c == 86) return "Snow";
  if (c >= 80 && c <= 82) return "Showers";
  if (c >= 95) return "Thunderstorm";
  return "";
}

static void drawHeader(const char *title);

// Weather page: now (big icon, temperature, condition, today's high/low, humidity) and the forecast
// in 3, 6, 9 and 12 hours (icon, temperature, humidity) in four columns.
// US AQI <-> PM2.5 (µg/m³, 24 h), EPA breakpoints as revised in 2024.
static const float AQ_C[] = {0, 9.0f, 35.4f, 55.4f, 125.4f, 225.4f, 325.4f};
static const int AQ_I[] = {0, 50, 100, 150, 200, 300, 500};
// US AQI category 0..5, and the words for it on the hub's screen.
static int aqLevel(int aqi) { return aqi <= 50 ? 0 : aqi <= 100 ? 1 : aqi <= 150 ? 2 : aqi <= 200 ? 3 : aqi <= 300 ? 4 : 5; }
static const char *const AQ_NAME[6] = {"Good", "Moderate", "Unhealthy", "Unhealthy", "Very unhealthy", "Hazardous"};
static const char *const AQ_SHORT[6] = {"Good", "Moderate", "Sensitive", "Unhealthy", "Very bad", "Hazardous"};
static const char *const AQ_ADVICE[6] = {"Air is clean", "OK for most", "for sensitive", "Wear a mask", "Stay indoors", "Stay indoors"};

// PM2.5 page: the number large on the left, the level and what to do on the right, the US AQI scale
// (six equal parts, one per level, like AirVisual) with a marker and filled up to the reading, and the
// source and age at the bottom.
static void drawAirPage() {
  drawHeader("US AQI");
  char s[24];
  if (!aqFresh()) {
    oled.setFont(u8g2_font_6x12_tr);
    const char *t = wxOn ? "Waiting for data" : "Weather is off";
    oled.drawStr((128 - oled.getStrWidth(t)) / 2, 38, t);
    oled.setFont(u8g2_font_5x8_tr);
    t = wxOn ? "Needs the internet" : "Turn it on in the app";
    oled.drawStr((128 - oled.getStrWidth(t)) / 2, 52, t);
    return;
  }
  int aqi = aqAqi, lv = aqLevel(max(aqi, 0));
  if (aqi >= 0) snprintf(s, sizeof(s), "%d", aqi); else strlcpy(s, "--", sizeof(s));
  oled.setFont(u8g2_font_logisoso22_tn);
  oled.drawStr(0, 41, s);
  // level: the largest font that fits right of the number
  int left = oled.getStrWidth(s) + 6;
  const char *name = AQ_NAME[lv];
  const uint8_t *fonts[3] = {u8g2_font_7x13B_tr, u8g2_font_6x12_tr, u8g2_font_5x8_tr};
  for (int f = 0; f < 3; f++) { oled.setFont(fonts[f]); if (oled.getStrWidth(name) <= 128 - left || f == 2) break; }
  oled.drawStr(128 - oled.getStrWidth(name), 28, name);
  oled.setFont(u8g2_font_5x8_tr);
  oled.drawStr(128 - oled.getStrWidth(AQ_ADVICE[lv]), 39, AQ_ADVICE[lv]);
  // scale: 6 parts of 20 px with 1 px gaps, x 1..126
  const int bx = 1, bw = 20, gap = 1, by = 48, bh = 5;
  int pos;  // marker x
  {
    int k = min(lv, 5);
    int lo = k == 0 ? 0 : AQ_I[k] + 1, hi = AQ_I[k + 1];
    float f = constrain((aqi - lo) / float(max(hi - lo, 1)), 0.0f, 1.0f);
    pos = bx + k * (bw + gap) + lroundf(f * (bw - 1));
  }
  for (int k = 0; k < 6; k++) {
    int x = bx + k * (bw + gap);
    oled.drawFrame(x, by, bw, bh);
    int fill = min(bw, max(0, pos - x + 1));
    if (fill > 0) oled.drawBox(x, by, fill, bh);
  }
  oled.drawTriangle(pos - 3, by - 5, pos + 3, by - 5, pos, by - 2);  // marker above the scale
  // bottom: source + age, PM2.5
  uint32_t mins = (millis() - aqAt) / 60000;
  const char *src = !strcmp(aqSource, "iqair") ? "IQAir" : !strcmp(aqSource, "openaq") ? "OpenAQ" : "Open-Meteo";
  if (mins < 1) snprintf(s, sizeof(s), "%s now", src); else snprintf(s, sizeof(s), "%s %lum ago", src, (unsigned long)mins);
  oled.drawStr(0, 63, s);
  snprintf(s, sizeof(s), "PM2.5 %.0f", aqPm25);
  oled.drawStr(128 - oled.getStrWidth(s), 63, s);
}

static void drawWeatherPage() {
  bool ascii = true;
  for (const char *c = wxPlace; *c; c++) if ((uint8_t)*c > 126) ascii = false;
  char s[24], pm[16] = "";
  if (aqFresh() && aqAqi >= 0) snprintf(pm, sizeof(pm), "AQI %d", aqAqi);
  char title[48];
  strlcpy(title, wxPlace[0] && ascii ? wxPlace : "Weather", sizeof(title));
  oled.setFont(u8g2_font_6x12_tr);
  int pw = pm[0] ? oled.getStrWidth(pm) : 0;
  while (pm[0] && strlen(title) > 1 && oled.getStrWidth(title) > 128 - pw - 8) title[strlen(title) - 1] = 0;
  drawHeader(title);
  if (pm[0]) {  // outdoor US AQI in place of the status letters
    oled.setDrawColor(0);
    oled.drawBox(128 - pw - 6, 0, pw + 6, 11);
    oled.setDrawColor(1);
    oled.drawStr(127 - pw, 10, pm);
  }
  if (!wxOn || !wxFresh()) {
    oled.setFont(u8g2_font_6x12_tr);
    const char *m = !wxOn ? "Weather is off" : WiFi.status() == WL_CONNECTED ? "Getting weather..." : "No internet";
    oled.drawStr((128 - oled.getStrWidth(m)) / 2, 40, m);
    return;
  }
  // now
  oled.setFont(u8g2_font_open_iconic_weather_2x_t);
  oled.drawGlyph(0, 34, wxGlyph(wxCode, wxDay));
  oled.setFont(u8g2_font_logisoso16_tf);
  snprintf(s, sizeof(s), "%.0f\xB0", wxTemp);
  oled.drawStr(20, 34, s);
  int x = 22 + oled.getStrWidth(s) + 4;
  oled.setFont(u8g2_font_5x8_tf);
  oled.drawStr(x, 24, wxShortName(wxCode));
  s[0] = 0;
  if (!isnan(wxHi)) snprintf(s, sizeof(s), "%.0f\xB0/%.0f\xB0 ", wxHi, wxLo);
  if (!isnan(wxRh)) snprintf(s + strlen(s), sizeof(s) - strlen(s), "%.0f%%", wxRh);
  oled.drawStr(x, 33, s);
  for (int xx = 0; xx < 128; xx += 2) oled.drawPixel(xx, 37);  // dotted divider
  // forecast columns
  time_t now = time(nullptr);
  int base = now > 1700000000 && wxHourStart ? (int)((now - wxHourStart) / 3600) : 0;
  for (int c = 0; c < 4; c++) {
    int hrs = 3 * (c + 1), k = base + hrs, cx = c * 32;
    oled.setFont(u8g2_font_5x8_tf);
    snprintf(s, sizeof(s), "+%dh", hrs);
    oled.drawStr(cx + (32 - oled.getStrWidth(s)) / 2, 46, s);
    if (k < 0 || k >= wxHN || isnan(wxHTemp[k])) { oled.drawStr(cx + 11, 56, "--"); continue; }
    snprintf(s, sizeof(s), "%.0f\xB0", wxHTemp[k]);
    int w = 9 + oled.getStrWidth(s), x0 = cx + (32 - w) / 2;
    oled.drawStr(x0 + 9, 56, s);
    snprintf(s, sizeof(s), "%d%%", wxHRh[k]);
    oled.drawStr(cx + (32 - oled.getStrWidth(s)) / 2, 64, s);
    oled.setFont(u8g2_font_open_iconic_weather_1x_t);
    oled.drawGlyph(x0, 56, wxGlyph(wxHCode[k], wxHDay[k]));
  }
}

// Main page: clock in the middle, temperature bottom-left, weather bottom-middle, humidity bottom-right.
static void mainContent(uint8_t parts) {
  char s[16];
  if (parts & M_HEAD) {
    if (aqFresh() && aqAqi >= 0) {  // outdoor US AQI and its level in place of the name
      char t[16];
      snprintf(t, sizeof(t), "AQI %d", aqAqi);
      drawHeader(t);
      oled.setFont(u8g2_font_6x12_tr);
      int x = oled.getStrWidth(t) + 5;
      oled.setFont(u8g2_font_5x8_tr);
      const char *lv = AQ_SHORT[aqLevel(aqAqi)];
      if (x + oled.getStrWidth(lv) <= 88) oled.drawStr(x, 9, lv);
    } else drawHeader("Smart Sentinel");
  }
  if (parts & M_CLOCK) {
    // HH:MM slides left as ":SS" slides in from the right and dissolves in (and back out).
    char hm[8] = "--:--", sec[6] = ":--";
    time_t t = time(nullptr);
    if (t > 1700000000) {
      struct tm tm;
      localtime_r(&t, &tm);
      snprintf(hm, sizeof(hm), "%02d:%02d", tm.tm_hour, tm.tm_min);
      snprintf(sec, sizeof(sec), ":%02d", tm.tm_sec);
    }
    oled.setFont(u8g2_font_logisoso22_tn);
    float v = secShown();
    int wHM = oled.getStrWidth(hm), wS = oled.getStrWidth(":00");
    float x0 = (128 - wHM) / 2.0f, x1 = (128 - wHM - wS) / 2.0f;
    int x = lroundf(x0 + (x1 - x0) * v);
    oled.drawStr(x, 40, hm);
    if (v > 0.02f) {
      int sx = x + wHM + lroundf((1 - v) * 12);
      oled.drawStr(sx, 40, sec);
      if (v < 0.98f) {
        int L = lroundf(v * 16);
        uint8_t *b = oled.getBufferPtr();
        for (int y = 16; y < 42; y++)
          for (int xx = max(sx, 0); xx < min(sx + wS + 2, 128); xx++)
            if (BAYER[y & 3][xx & 3] >= L) b[(y >> 3) * 128 + xx] &= ~(1 << (y & 7));
      }
    }
  }
  oled.setFont(u8g2_font_6x12_tf);
  int pctW = oled.getStrWidth("%"), degW = oled.getUTF8Width("\xC2\xB0""C");
  oled.setFont(u8g2_font_logisoso16_tf);
  int tW = 0;
  if (isnan(temperature)) strcpy(s, "--.-"); else snprintf(s, sizeof(s), "%.1f", temperature);
  tW = oled.getStrWidth(s);
  if (parts & M_T) oled.drawStr(0, 63, s);
  if (isnan(humidity)) strcpy(s, "--"); else snprintf(s, sizeof(s), "%.0f", humidity);
  int hW = oled.getStrWidth(s);
  if (parts & M_H) oled.drawStr(127 - pctW - 1 - hW, 63, s);
  if (parts & M_LABELS) {
    oled.setFont(u8g2_font_6x12_tf);
    oled.drawUTF8(tW + 2, 55, "\xC2\xB0""C");
    oled.drawStr(127 - pctW, 55, "%");
    if (wxOn && wxFresh()) {
      snprintf(s, sizeof(s), "%.0f\xB0", wxTemp);
      int w = 9 + oled.getStrWidth(s), x = 64 - w / 2 + 3;
      oled.drawStr(x + 9, 62, s);
      oled.setFont(u8g2_font_open_iconic_weather_1x_t);
      oled.drawGlyph(x, 61, wxGlyph(wxCode, wxDay));
    }
  }
  (void)degW;
}

enum { P_TIME = 1, P_LINES = 2, P_TH = 4, P_T_NUM = 8, P_H_NUM = 16 };

// Always-on display: only the chosen items, small, moved a few pixels every minute against burn-in.
// P_T_NUM / P_H_NUM draw just the number inside the temperature/humidity line (for the morph).
static void aodContent(uint8_t parts) {
  char big[8] = "", lines[2][24];
  int n = 0;
  if (aodItems & AOD_TIME) {
    time_t t = time(nullptr);
    if (t > 1700000000) { struct tm tm; localtime_r(&t, &tm); snprintf(big, sizeof(big), "%02d:%02d", tm.tm_hour, tm.tm_min); }
  }
  bool th = (aodItems & (AOD_TEMP | AOD_HUM)) && !isnan(temperature);
  if ((aodItems & AOD_ALERTS) && activeAlerts) {
    const char *a = (activeAlerts & A_TEMP_HIGH) ? "Temp high" : (activeAlerts & A_TEMP_LOW) ? "Temp low" :
                    (activeAlerts & A_HUM_HIGH) ? "Humidity high" : (activeAlerts & A_HUM_LOW) ? "Humidity low" :
                    (activeAlerts & A_SENSOR) ? "Sensor fault" : "Camera offline";
    snprintf(lines[n++], 24, "! %s", a);
  }
  if (aodItems & AOD_STATUS)
    snprintf(lines[n++], 24, "%s %s", WiFi.status() == WL_CONNECTED ? "WiFi" : "----", camOnline ? "Cam" : "---");
  int h = (big[0] ? 24 : 0) + (th ? 12 : 0) + n * 12;
  uint32_t minute = millis() / 60000;
  int dx = (int)(minute % 5) * 2 - 4, dy = (int)((minute / 5) % 5) * 2 - 4;
  int y = (64 - h) / 2 + dy;
  if (big[0]) {
    if (parts & P_TIME) { oled.setFont(u8g2_font_logisoso20_tn); oled.drawStr((128 - oled.getStrWidth(big)) / 2 + dx, y + 21, big); }
    y += 24;
  }
  oled.setFont(u8g2_font_6x12_tf);
  if (th) {
    // the line in pieces, so each number's place is known: "26.7°C  51%"
    char tn[8] = "", hn[8] = "";
    const char *pieces[4];
    int k = 0;
    if (aodItems & AOD_TEMP) { snprintf(tn, sizeof(tn), "%.1f", temperature); pieces[k++] = tn; pieces[k++] = "\xB0""C"; }
    if (aodItems & AOD_HUM) {
      snprintf(hn, sizeof(hn), "%.0f", humidity);
      if (k) pieces[k - 1] = "\xB0""C  ";
      pieces[k++] = hn;
      pieces[k++] = (aodItems & AOD_TEMP) ? "%" : "% RH";
    }
    int w = 0;
    for (int i = 0; i < k; i++) w += oled.getStrWidth(pieces[i]);
    int x = (128 - w) / 2 + dx;
    y += 12;
    for (int i = 0; i < k; i++) {
      bool isT = pieces[i] == tn, isH = pieces[i] == hn;
      if ((parts & P_TH) || (isT && (parts & P_T_NUM)) || (isH && (parts & P_H_NUM))) oled.drawStr(x, y - 2, pieces[i]);
      x += oled.getStrWidth(pieces[i]);
    }
  }
  if (parts & P_LINES) {
    for (int i = 0; i < n; i++) {
      y += 12;
      oled.drawStr((128 - oled.getStrWidth(lines[i])) / 2 + dx, y - 2, lines[i]);
    }
  }
}

static void drawAod() {
  oled.clearBuffer();
  aodContent(P_TIME | P_LINES | P_TH);
  oledShow();
}

// ---------- main page <-> always-on display morph ----------
// The clock, temperature and humidity shrink and glide into their places on the AOD while the
// header and labels dissolve (ordered dither, the panel is 1-bit), the AOD's other items dissolve in
// and the contrast falls to the AOD level. Waking plays it backwards. Easing: Material 3 "standard"
// cubic-bezier(0.2, 0, 0, 1): quick start, long gentle settle. The I2C bus runs at 800 kHz meanwhile for ~50 frames a second.
static const uint16_t MORPH_MS = 650;
static uint32_t morphStart = 0;
static float morphT = 0;     // 0 = main page, 1 = AOD
static uint8_t layOut[1024], layAod[1024], layTH[1024];
static Sprite sprT, sprH, sprC;
static Box dstT, dstH;
static bool hasDstT, hasDstH, hasDstC;
static Box dstC;

static float easeStandard(float x) {
  if (x <= 0) return 0;
  if (x >= 1) return 1;
  float lo = 0, hi = 1, t = x;
  for (int i = 0; i < 14; i++) {  // solve bezier x(t) = x
    t = (lo + hi) / 2;
    float bx = 0.6f * (1 - t) * (1 - t) * t + t * t * t;
    if (bx < x) lo = t; else hi = t;
  }
  return 3 * (1 - t) * t * t + t * t * t;
}

static float ramp(float t, float a, float b) { return t <= a ? 0 : t >= b ? 1 : (t - a) / (b - a); }

static inline bool bufPixel(const uint8_t *b, int x, int y) { return b[(y >> 3) * 128 + x] & (1 << (y & 7)); }

// Bounding box of what is drawn in the buffer; false when empty.
static bool bufBounds(const uint8_t *b, int &x0, int &y0, int &x1, int &y1) {
  x0 = 128; y0 = 64; x1 = -1; y1 = -1;
  for (int y = 0; y < 64; y++)
    for (int x = 0; x < 128; x++)
      if (bufPixel(b, x, y)) { x0 = min(x0, x); y0 = min(y0, y); x1 = max(x1, x); y1 = max(y1, y); }
  return x1 >= 0;
}

static void captureSprite(Sprite &sp) {
  const uint8_t *b = oled.getBufferPtr();
  int x0, y0, x1, y1;
  if (!bufBounds(b, x0, y0, x1, y1)) { sp.w = 0; return; }
  sp.x = x0; sp.y = y0; sp.w = min(x1 - x0 + 1, 100); sp.h = min(y1 - y0 + 1, 28);
  for (int y = 0; y < sp.h; y++)
    for (int x = 0; x < sp.w; x++) sp.px[y * sp.w + x] = bufPixel(b, x0 + x, y0 + y);
}

static bool captureBox(Box &bx) {
  int x0, y0, x1, y1;
  if (!bufBounds(oled.getBufferPtr(), x0, y0, x1, y1)) return false;
  bx = {(float)x0, (float)y0, (float)(x1 - x0 + 1), (float)(y1 - y0 + 1)};
  return true;
}

static void morphPrepare() {
  uint8_t *b = oled.getBufferPtr();
  oled.clearBuffer(); mainContent(M_HEAD | M_LABELS); memcpy(layOut, b, 1024);
  oled.clearBuffer(); aodContent(P_LINES); memcpy(layAod, b, 1024);
  oled.clearBuffer(); aodContent(P_TH | P_TIME); memcpy(layTH, b, 1024);
  oled.clearBuffer(); mainContent(M_CLOCK); captureSprite(sprC);
  oled.clearBuffer(); aodContent(P_TIME); hasDstC = captureBox(dstC);
  oled.clearBuffer(); mainContent(M_T); captureSprite(sprT);
  oled.clearBuffer(); mainContent(M_H); captureSprite(sprH);
  oled.clearBuffer(); aodContent(P_T_NUM); hasDstT = captureBox(dstT);
  oled.clearBuffer(); aodContent(P_H_NUM); hasDstH = captureBox(dstH);
}

static void blendLayer(uint8_t *out, const uint8_t *lay, float level) {
  int L = (int)lroundf(level * 16);
  if (L <= 0) return;
  uint8_t mask[4];
  for (int xm = 0; xm < 4; xm++) {
    mask[xm] = 0;
    for (int bit = 0; bit < 8; bit++) if (BAYER[bit & 3][xm] < L) mask[xm] |= 1 << bit;
  }
  for (int i = 0; i < 1024; i++) out[i] |= lay[i] & mask[i & 3];
}

// Draws a captured number scaled into box d (area sampling, so thin strokes survive shrinking).
static void drawSprite(uint8_t *out, const Sprite &sp, const Box &d, float level) {
  int L = (int)lroundf(level * 16);
  if (sp.w == 0 || L <= 0 || d.w < 1 || d.h < 1) return;
  int X0 = (int)floorf(d.x), Y0 = (int)floorf(d.y), W = (int)ceilf(d.w), H = (int)ceilf(d.h);
  for (int y = 0; y < H; y++) {
    int py = Y0 + y;
    if (py < 0 || py > 63) continue;
    int sy0 = y * sp.h / H, sy1 = max(sy0 + 1, (y + 1) * sp.h / H);
    for (int x = 0; x < W; x++) {
      int px = X0 + x;
      if (px < 0 || px > 127 || BAYER[py & 3][px & 3] >= L) continue;
      int sx0 = x * sp.w / W, sx1 = max(sx0 + 1, (x + 1) * sp.w / W), on = 0, all = 0;
      for (int sy = sy0; sy < sy1 && sy < sp.h; sy++)
        for (int sx = sx0; sx < sx1 && sx < sp.w; sx++) { on += sp.px[sy * sp.w + sx]; all++; }
      if (all && on * 10 >= all * 4) out[(py >> 3) * 128 + px] |= 1 << (py & 7);
    }
  }
}

static Box lerpBox(const Sprite &a, const Box &b, float t) {
  return {a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.w + (b.w - a.w) * t, a.h + (b.h - a.h) * t};
}

static void morphFrame(float t) {
  uint8_t *out = oled.getBufferPtr();
  memset(out, 0, 1024);
  blendLayer(out, layOut, 1 - ramp(t, 0, 0.45f));
  blendLayer(out, layAod, ramp(t, 0.35f, 0.85f));
  float thIn = ramp(t, 0.82f, 1);
  blendLayer(out, layTH, thIn);
  for (int k = 0; k < 3; k++) {
    const Sprite &sp = k == 2 ? sprC : k ? sprH : sprT;
    bool has = k == 2 ? hasDstC : k ? hasDstH : hasDstT;
    Box dst = k == 2 ? dstC : k ? dstH : dstT;
    if (!has) dst = {sp.x + sp.w * 0.35f, sp.y + sp.h * 0.35f, sp.w * 0.3f, sp.h * 0.3f};  // not on the AOD: shrink away
    drawSprite(out, sp, lerpBox(sp, dst, t), has ? 1 - thIn : 1 - ramp(t, 0.3f, 0.9f));
  }
  oledShow();
}

static bool canMorph() {
  return oledOk && uiMode == UI_PAGES && page == 0 && !pairingActive() && staConfigured &&
         !(activeAlerts && (millis() / 1000) % 10 < 3);
}

static void morphBegin(int8_t dir) {
  if (morphDir == -dir) {  // reverse mid-way, from where it is now
    morphStart = millis() - (uint32_t)((1 - (millis() - morphStart) / (float)MORPH_MS) * MORPH_MS);
  } else {
    morphPrepare();
    morphStart = millis();
  }
  morphDir = dir;
  oled.setBusClock(800000);
}

// From the AOD back to the main page, or reversing a main -> AOD morph in progress.
static bool morphWake() {
  if (morphDir == -1) { morphBegin(1); screenWakeAt = millis(); return true; }
  if (morphDir == 1) return true;
  if (!screenOn && aodActive && canMorph()) {
    screenOn = true;
    aodActive = false;
    wokeFromOffAt = millis();
    morphBegin(1);
    return true;
  }
  return false;
}

// Main page -> AOD, when the AOD is what comes next.
static bool morphSleep() {
  if (morphDir == -1) return true;
  if (aodEnabled && (aodForce || aodAllowedNow()) && canMorph()) { morphBegin(-1); return true; }
  return false;
}

// One morph step; called from loop() every ~15 ms while morphing.
static void morphStep() {
  float p = (millis() - morphStart) / (float)MORPH_MS;
  float e = easeStandard(min(p, 1.0f));
  morphT = morphDir < 0 ? e : 1 - e;
  morphFrame(morphT);
  if (p < 1) return;
  if (morphDir < 0) {  // arrived at the AOD
    screenOn = false;
    aodForced = aodForce;
    aodForce = false;
    aodActive = true;
    aodAt = millis();
    curBright = 0;
    oledContrast(0);
  }
  morphDir = 0;

}

// Moves the whole picture by up to one pixel (a different direction every 2 minutes), but only as far
// as the picture has empty space on that side, so nothing is ever cut off at the edges.
static void burnInShift() {
  if (!pixelShift) return;
  static const int8_t ORBIT[8][2] = {{0, 0}, {1, 0}, {1, 1}, {0, 1}, {-1, 1}, {-1, 0}, {-1, -1}, {0, -1}};
  const int8_t *o = ORBIT[(millis() / 120000UL) % 8];
  uint8_t *b = oled.getBufferPtr();  // 8 rows of 128 bytes, each byte 8 pixels tall, bit 0 on top
  int minX = 128, maxX = -1, minY = 64, maxY = -1;
  for (int p = 0; p < 8; p++)
    for (int x = 0; x < 128; x++) {
      uint8_t v = b[p * 128 + x];
      if (!v) continue;
      minX = min(minX, x); maxX = max(maxX, x);
      minY = min(minY, p * 8 + __builtin_ctz(v));
      maxY = max(maxY, p * 8 + 31 - __builtin_clz((uint32_t)v));
    }
  if (maxX < 0) return;
  int dx = constrain((int)o[0], -minX, 127 - maxX), dy = constrain((int)o[1], -minY, 63 - maxY);
  if (dx)
    for (int p = 0; p < 8; p++) {
      uint8_t *r = b + p * 128;
      if (dx > 0) { memmove(r + dx, r, 128 - dx); memset(r, 0, dx); }
      else { memmove(r, r - dx, 128 + dx); memset(r + 128 + dx, 0, -dx); }
    }
  if (dy)
    for (int x = 0; x < 128; x++) {
      uint64_t c = 0;
      for (int p = 0; p < 8; p++) c |= (uint64_t)b[p * 128 + x] << (8 * p);
      c = dy > 0 ? c << dy : c >> -dy;
      for (int p = 0; p < 8; p++) b[p * 128 + x] = c >> (8 * p);
    }
}

// The Matter setup code: a QR code for the Google Home app's camera, and the 11-digit code to type.
static uint8_t qrMods[33 * 33];
static int qrSize = 0;
static void qrKeep(esp_qrcode_handle_t q) {
  qrSize = min(esp_qrcode_get_size(q), 33);
  for (int y = 0; y < qrSize; y++)
    for (int x = 0; x < qrSize; x++) qrMods[y * qrSize + x] = esp_qrcode_get_module(q, x, y);
}

static void drawMatterCode() {
  oled.clearBuffer();
  oled.setFont(u8g2_font_6x12_tr);
  if (!matterUp) {
    drawHeader("Google Home");
    oled.drawStr(0, 32, staConfigured ? "Matter not running" : "Set up Wi-Fi first");
    oledShow();
    return;
  }
  if (Matter.isDeviceCommissioned()) {
    drawHeader("Google Home");
    oled.drawStr(0, 30, "Connected");
    oled.setFont(u8g2_font_5x8_tr);
    oled.drawStr(0, 44, "To set up again: remove it");
    oled.drawStr(0, 54, "in Google Home or the app");
    oledShow();
    return;
  }
  // QR on a lit square (scanners want dark modules on a light background), quiet zone included
  String url = Matter.getOnboardingQRCodeUrl();
  int at = url.indexOf("data=");
  String payload = at >= 0 ? url.substring(at + 5) : url;
  payload.replace("%3A", ":");
  esp_qrcode_config_t cfg = {};
  cfg.display_func = qrKeep;
  cfg.max_qrcode_version = 4;
  cfg.qrcode_ecc_level = ESP_QRCODE_ECC_LOW;
  qrSize = 0;
  esp_qrcode_generate(&cfg, payload.c_str());
  int scale = qrSize && qrSize * 2 <= 56 ? 2 : 1;
  oled.drawBox(0, 0, 64, 64);
  oled.setDrawColor(0);
  int off = (64 - qrSize * scale) / 2;
  for (int y = 0; y < qrSize; y++)
    for (int x = 0; x < qrSize; x++)
      if (qrMods[y * qrSize + x]) oled.drawBox(off + x * scale, off + y * scale, scale, scale);
  oled.setDrawColor(1);
  String code = Matter.getManualPairingCode();  // 11 digits, shown as 4-3-4
  oled.setFont(u8g2_font_5x8_tr);
  oled.drawStr(68, 9, "Google Home");
  oled.drawStr(68, 19, "app: Add >");
  oled.drawStr(68, 29, "Matter device");
  oled.drawStr(68, 42, "or type:");
  oled.setFont(u8g2_font_6x12_tr);
  oled.drawStr(68, 53, code.substring(0, 4).c_str());
  oled.drawStr(68, 64, (code.substring(4, 7) + "-" + code.substring(7)).c_str());
  oledShow();
}

// Shows the code and, if the commissioning window timed out (15 min after start), opens it again.
static void matterShowCode() {
  uiMode = UI_QR;
  uiDirty = true;
  if (!matterUp || Matter.isDeviceCommissioned()) return;
  chip::DeviceLayer::PlatformMgr().LockChipStack();
  auto &cwm = chip::Server::GetInstance().GetCommissioningWindowManager();
  if (!cwm.IsCommissioningWindowOpen())
    cwm.OpenBasicCommissioningWindow(chip::System::Clock::Seconds32(15 * 60), chip::CommissioningWindowAdvertisement::kAllSupported);
  chip::DeviceLayer::PlatformMgr().UnlockChipStack();
}

// Leaves every Matter home (fabric) but keeps Wi-Fi and settings; matterLoop then restarts the hub.
// Matter.decommission() is not used because it erases the whole NVS partition.
static volatile bool mtResetReq = false;
static void matterLeaveAll() {
  if (!matterUp) return;
  chip::DeviceLayer::PlatformMgr().LockChipStack();
  auto &table = chip::Server::GetInstance().GetFabricTable();
  chip::FabricIndex idx[CHIP_CONFIG_MAX_FABRICS];
  int n = 0;
  for (const auto &fi : table)
    if (n < CHIP_CONFIG_MAX_FABRICS) idx[n++] = fi.GetFabricIndex();
  for (int i = 0; i < n; i++) table.Delete(idx[i]);
  chip::DeviceLayer::PlatformMgr().UnlockChipStack();
  Serial.printf("[matter] left %d fabric(s)\n", n);
}

static void drawOled() {
  if (!oledOk) return;
  Guard g;
  if (morphDir) return;  // the morph draws its own frames
  if (pairingActive() || !staConfigured) { wakeSrc = pairingActive() ? "pairing" : "setup"; wakeScreen(); }  // codes and setup info are always shown
  if (!screenOn) {
    if (aodActive) drawAod();
    return;
  }
  if (uiMode != UI_PAGES && !pairingActive() && staConfigured) { drawMenu(); return; }
  oled.clearBuffer();
  if (pairingActive()) {
    drawHeader("Pair phone");
    oled.setFont(u8g2_font_logisoso22_tn);
    oled.drawStr(10, 46, pairCode);
    oled.setFont(u8g2_font_5x8_tr);
    char s[32];
    snprintf(s, sizeof(s), "Enter in app  %lus", (unsigned long)((pairUntil - millis()) / 1000));
    oled.drawStr(0, 62, s);
  } else if (!staConfigured) {
    drawHeader("Setup");
    oled.setFont(u8g2_font_5x8_tr);
    oled.drawStr(0, 24, "Join Wi-Fi:");
    oled.drawStr(0, 34, apSsid);
    oled.drawStr(0, 44, "Password:");
    oled.drawStr(0, 54, SENTINEL_AP_PASS);
    oled.drawStr(0, 64, "Open http://192.168.4.1");
  } else if (activeAlerts && (millis() / 1000) % 10 < 3) {  // alert summary 3 s out of every 10
    drawHeader("ALERT");
    oled.setFont(u8g2_font_7x13B_tr);
    int y = 28;
    if (activeAlerts & A_TEMP_HIGH) { oled.drawStr(0, y, "Temperature high"); y += 13; }
    if (activeAlerts & A_TEMP_LOW) { oled.drawStr(0, y, "Temperature low"); y += 13; }
    if (activeAlerts & A_HUM_HIGH) { oled.drawStr(0, y, "Humidity high"); y += 13; }
    if (activeAlerts & A_HUM_LOW) { oled.drawStr(0, y, "Humidity low"); y += 13; }
    if (activeAlerts & A_SENSOR) { oled.drawStr(0, y, "Sensor fault"); y += 13; }
    if ((activeAlerts & A_CAMERA) && y < 64) oled.drawStr(0, y, "Camera offline");
  } else {
    if (pageSeconds && millis() - pageAt > pageSeconds * 1000UL) nextPage();
    if (page >= pageCount()) page = 0;  // the Google Home page went away
    hdrPages = pageCount();
    char s[40];
    switch (page) {
      case 0:
        mainContent(M_HEAD | M_LABELS | M_T | M_H | M_CLOCK);
        break;
      case 1:
        drawWeatherPage();
        break;
      case 2:
        drawAirPage();
        break;
      case 3: {
        drawHeader("Network");
        oled.setFont(u8g2_font_5x8_tr);
        if (WiFi.status() == WL_CONNECTED) {
          snprintf(s, sizeof(s), "%.20s %ddBm", staSsid, WiFi.RSSI());
          oled.drawStr(0, 24, s);
          oled.drawStr(0, 34, WiFi.localIP().toString().c_str());
          oled.drawStr(0, 44, "sentinel.local");
        } else {
          snprintf(s, sizeof(s), "Connecting %.16s", staSsid);
          oled.drawStr(0, 24, s);
        }
        oled.drawStr(0, 54, apSsid);
        oled.drawStr(0, 64, "Hold BOOT: pair phone");
        break;
      }
      default: {
        drawHeader("Google Home");
        oled.setFont(u8g2_font_6x12_tf);
        for (int i = 0; i < ghomeCount && i < 4; i++) {
          char lb[24];
          snprintf(s, sizeof(s), "%.17s", ghLabel(i, lb, sizeof(lb)));
          oled.drawStr(0, 26 + i * 12, s);
          if (!ghome[i].online) oled.drawStr(112, 26 + i * 12, "--");
          else drawSwitch(112, 18 + i * 12, ghome[i].on);
        }
      }
    }
  }
  hdrPages = 0;
  burnInShift();
  if (sliding) {
    float p = (millis() - slideAt) / (float)SLIDE_MS;
    if (p >= 1) sliding = false;
    else {
      int sh = lroundf(easeStandard(p) * 128);
      uint8_t *b = oled.getBufferPtr(), row[128];
      for (int pg = 0; pg < 8; pg++) {
        memcpy(row, b + pg * 128, 128);
        for (int x = 0; x < 128; x++) b[pg * 128 + x] = x < 128 - sh ? slideFrom[pg * 128 + x + sh] : row[x - (128 - sh)];
      }
    }
  }
  memcpy(lastFrame, oled.getBufferPtr(), sizeof(lastFrame));
  oledShow();
}

// ---------- HTTP API ----------

static uint32_t badAuthWindow = 0, lockedUntil = 0;
static int badAuthCount = 0;

// True when the request carries a paired phone's token. No lockout counting: for optional extras only.
static bool hasToken(httpd_req_t *req) {
  char h[80];
  if (httpd_req_get_hdr_value_str(req, "Authorization", h, sizeof(h)) != ESP_OK || strncmp(h, "Bearer ", 7)) return false;
  Guard g;
  if ((int32_t)(lockedUntil - millis()) > 0) return false;
  for (auto &t : tokens) if (t.length() && t == (h + 7)) return true;
  return false;
}

static bool authorized(httpd_req_t *req) {
  char h[80];
  {
    Guard g;
    if ((int32_t)(lockedUntil - millis()) > 0) {
      httpd_resp_set_status(req, "429 Too Many Requests");
      httpd_resp_set_type(req, "application/json");
      httpd_resp_sendstr(req, "{\"error\":\"locked\"}");
      return false;
    }
  }
  if (httpd_req_get_hdr_value_str(req, "Authorization", h, sizeof(h)) == ESP_OK && !strncmp(h, "Bearer ", 7)) {
    Guard g;
    for (auto &t : tokens) if (t.length() && t == (h + 7)) return true;
  }
  {
    // More than 20 bad tokens in a minute: refuse everything for 60 s.
    Guard g;
    if (millis() - badAuthWindow > 60000) { badAuthWindow = millis(); badAuthCount = 0; }
    if (++badAuthCount > 20) { lockedUntil = millis() + 60000; badAuthCount = 0; addEvent("auth_lock", true, 20); }
  }
  httpd_resp_set_status(req, "401 Unauthorized");
  httpd_resp_set_type(req, "application/json");
  httpd_resp_sendstr(req, "{\"error\":\"unauthorized\"}");
  return false;
}

// True for clients on the hub's own access point (a phone joined to SmartSentinel-XXXX).
static bool fromAp(httpd_req_t *req) {
  int fd = httpd_req_to_sockfd(req);
  struct sockaddr_in6 addr;
  socklen_t len = sizeof(addr);
  if (getpeername(fd, (struct sockaddr *)&addr, &len) != 0) return false;
  uint32_t ip = addr.sin6_family == AF_INET6 ? addr.sin6_addr.un.u32_addr[3] : ((struct sockaddr_in *)&addr)->sin_addr.s_addr;
  return (ip & 0x00FFFFFF) == (uint32_t(AP_IP) & 0x00FFFFFF);
}

static uint32_t peerIp(httpd_req_t *req) {
  int fd = httpd_req_to_sockfd(req);
  struct sockaddr_in6 addr;
  socklen_t len = sizeof(addr);
  if (getpeername(fd, (struct sockaddr *)&addr, &len) != 0) return 0;
  return addr.sin6_family == AF_INET6 ? addr.sin6_addr.un.u32_addr[3] : ((struct sockaddr_in *)&addr)->sin_addr.s_addr;
}

// RFC 1918 addresses only: a request forwarded from the internet keeps its public source address.
static bool fromLan(httpd_req_t *req) {
  uint32_t ip = peerIp(req);  // network byte order: first octet in the low byte
  uint8_t a = ip & 0xFF, b = (ip >> 8) & 0xFF;
  return a == 10 || (a == 172 && b >= 16 && b <= 31) || (a == 192 && b == 168);
}

static esp_err_t sendJson(httpd_req_t *req, JsonDocument &doc, const char *status = "200 OK") {
  size_t n = measureJson(doc);
  char *out = (char *)heap_caps_malloc(n + 1, MALLOC_CAP_SPIRAM | MALLOC_CAP_8BIT);  // PSRAM, see psJson
  if (!out) { httpd_resp_send_err(req, HTTPD_500_INTERNAL_SERVER_ERROR, nullptr); return ESP_FAIL; }
  serializeJson(doc, out, n + 1);
  httpd_resp_set_status(req, status);
  httpd_resp_set_type(req, "application/json");
  esp_err_t r = httpd_resp_send(req, out, n);
  free(out);
  return r;
}

static esp_err_t sendError(httpd_req_t *req, const char *status, const char *msg) {
  JsonDocument d(&psJson);
  d["error"] = msg;
  return sendJson(req, d, status);
}

static bool readBody(httpd_req_t *req, JsonDocument &doc) {
  if (req->content_len == 0 || req->content_len > 2048) return false;
  String body;
  body.reserve(req->content_len);
  char buf[256];
  size_t left = req->content_len;
  while (left) {
    int n = httpd_req_recv(req, buf, min(left, sizeof(buf)));
    if (n <= 0) return false;
    body.concat(buf, n);
    left -= n;
  }
  return !deserializeJson(doc, body);
}

// Random per start-up: event ids restart at 1 after a reboot, so the app needs this to tell old from new.
static uint32_t bootId = 0;

static void fillState(JsonDocument &d) {
  Guard g;
  d["fw"] = FW_VERSION;
  if (!bootId) bootId = esp_random() | 1;  // first call is well after Wi-Fi start, so the RNG has entropy
  d["boot"] = bootId;
  d["uptime"] = millis() / 1000;
  if (SENTINEL_CLOUD_HOST[0]) d["cloudHost"] = SENTINEL_CLOUD_HOST;  // the app reaches the hub through it when away
  time_t now = time(nullptr);
  if (now > 1700000000) d["time"] = (uint32_t)now;
  JsonObject s = d["sensor"].to<JsonObject>();
  if (!isnan(temperature)) { s["temperature"] = round(temperature * 10) / 10; s["humidity"] = round(humidity); }
  s["age"] = sensorReadAt ? (millis() - sensorReadAt) / 1000 : -1;
  s["ok"] = !(activeAlerts & A_SENSOR) && !isnan(temperature);
  JsonArray outs = d["outputs"].to<JsonArray>();
  for (auto &o : outputs) {
    JsonObject j = outs.add<JsonObject>();
    j["id"] = o.id;
    j["name"] = o.name;
    j["on"] = o.on;
    if (o.pin < 0) { char c[8]; snprintf(c, sizeof(c), "#%02X%02X%02X", o.r, o.g, o.b); j["color"] = c; }
    else j["gpio"] = o.pin;
  }
  JsonObject cam = d["camera"].to<JsonObject>();
  cam["online"] = camOnline;
  JsonDocument ci(&psJson);
  if (!deserializeJson(ci, camInfo)) { cam["res"] = ci["res"]; cam["sensor"] = ci["sensor"]; cam["light"] = ci["light"]; cam["vflip"] = ci["vflip"]; cam["hmirror"] = ci["hmirror"]; cam["quality"] = ci["quality"]; }
  JsonArray al = d["alerts"].to<JsonArray>();
  if (activeAlerts & A_TEMP_HIGH) al.add("temp_high");
  if (activeAlerts & A_TEMP_LOW) al.add("temp_low");
  if (activeAlerts & A_HUM_HIGH) al.add("hum_high");
  if (activeAlerts & A_HUM_LOW) al.add("hum_low");
  if (activeAlerts & A_SENSOR) al.add("sensor_fault");
  if (activeAlerts & A_CAMERA) al.add("camera_offline");
  JsonObject t = d["thresholds"].to<JsonObject>();
  t["enabled"] = thr.enabled; t["tempHigh"] = thr.tempHigh; t["tempLow"] = thr.tempLow; t["humHigh"] = thr.humHigh; t["humLow"] = thr.humLow; t["light"] = thr.light;
  JsonArray gh = d["ghome"].to<JsonArray>();
  for (int i = 0; i < ghomeCount; i++) {
    JsonObject o = gh.add<JsonObject>();
    o["id"] = ghome[i].id; o["alias"] = ghome[i].alias;
  }
  if (cmdWaiting) {  // a device switch for the app to run
    JsonObject c = d["cmd"].to<JsonObject>();
    c["seq"] = cmdSeq; c["id"] = cmdDevId; c["on"] = cmdDevOn;
  }
  JsonObject disp = d["display"].to<JsonObject>();
  disp["pageSeconds"] = pageSeconds; disp["page"] = page;
  disp["on"] = screenOn; disp["sleepSeconds"] = sleepSeconds; disp["wakeMm"] = wakeMm; disp["handOffSeconds"] = handOffSeconds; disp["seconds"] = showSeconds; disp["wakeToMain"] = wakeToMain; disp["pixelShift"] = pixelShift;
  disp["powerHold"] = powerHoldS; disp["powerConfirm"] = powerConfirmS; disp["powerTofMm"] = powerTofMm;
  disp["tofFrom"] = tofFrom; disp["tofTo"] = tofTo; disp["loopMs"] = max(loopMaxShown, loopMaxMs);
  JsonArray wl = disp["wakeLog"].to<JsonArray>();
  for (int i = 0; i < wakeLogN; i++) { JsonObject e = wl.add<JsonObject>(); e["at"] = wakeLog[i].at; e["what"] = wakeLog[i].what; }
  disp["autoBrightness"] = autoBright; disp["brightness"] = manualBright; disp["current"] = curBright;
  disp["tap"] = tapEnabled; disp["aod"] = aodEnabled; disp["aodItems"] = aodItems; disp["aodActive"] = aodActive;
  disp["aodFrom"] = aodFrom; disp["aodTo"] = aodTo; disp["aodSeconds"] = aodSeconds;
  disp["light"] = (int)lroundf(max(lightAvg, 0.0f)); disp["tof"] = tofOk; disp["distance"] = tofMm;
  JsonArray ca = disp["cal"].to<JsonArray>();
  for (int i = 0; i < calCount; i++) { JsonObject p = ca.add<JsonObject>(); p["light"] = cal[i].light; p["b"] = cal[i].b; }
  JsonObject wx = d["weather"].to<JsonObject>();
  wx["on"] = wxOn; wx["auto"] = wxAuto; wx["place"] = wxPlace;
  if (!isnan(wxLat)) { wx["lat"] = wxLat; wx["lon"] = wxLon; }
  if (wxFresh()) {
    wx["temp"] = wxTemp; wx["code"] = wxCode; wx["day"] = wxDay; wx["age"] = (millis() - wxAt) / 1000;
    wx["rh"] = wxRh; wx["hi"] = wxHi; wx["lo"] = wxLo;
  }
  {
    JsonObject oa = d["openaq"].to<JsonObject>();
    oa["key"] = oaKey[0] != 0;
    if (oaErr[0]) oa["error"] = oaErr;
    if (oaSensor) { oa["sensor"] = oaSensor; oa["name"] = oaName; }
  }
  if (aqFresh()) {
    JsonObject a = d["air"].to<JsonObject>();
    a["pm25"] = aqPm25; a["aqi"] = aqAqi; a["age"] = (millis() - aqAt) / 1000;
    a["source"] = aqSource;
    if (aqCity[0]) { a["city"] = aqCity; a["state"] = aqState; a["country"] = aqCountry; }
    if (aqProvider[0]) a["provider"] = aqProvider;
  }
  {
    JsonObject iq = d["iqair"].to<JsonObject>();
    iq["key"] = iqKey[0] != 0;
    if (iqErr[0]) iq["error"] = iqErr;
    if (iqCity[0]) { iq["country"] = iqCountry; iq["state"] = iqState; iq["city"] = iqCity; }
  }
  JsonObject mt = d["matter"].to<JsonObject>();
  mt["running"] = matterUp;
  if (matterUp) {
    bool c = Matter.isDeviceCommissioned();
    mt["commissioned"] = c;
    mt["online"] = Matter.isOnline();
    if (!c) { mt["code"] = Matter.getManualPairingCode(); mt["qr"] = Matter.getOnboardingQRCodeUrl(); }
  }
  d["historyPoints"] = histCount;
  JsonObject w = d["wifi"].to<JsonObject>();
  w["ssid"] = staSsid;
  w["connected"] = WiFi.status() == WL_CONNECTED;
  w["rssi"] = WiFi.RSSI();
  w["ip"] = WiFi.localIP().toString();
  w["ap"] = apSsid;
  d["lastEvent"] = nextEventId - 1;
}

static esp_err_t infoHandler(httpd_req_t *req) {
  JsonDocument d(&psJson);
  d["name"] = "Smart Sentinel";
  d["fw"] = FW_VERSION;
  d["mac"] = WiFi.macAddress();
  d["configured"] = staConfigured;
  d["tls"] = SENTINEL_TLS_SHA256;
  d["sensorOk"] = sensorReadAt && millis() - sensorReadAt < 10000;  // health only, no readings
  // Diagnostics only for a paired phone: they hint when someone is at the desk.
  if (hasToken(req)) {
    d["pairing"] = pairingActive();
    d["loopMs"] = max(loopMaxShown, loopMaxMs);
    { char b[48]; snprintf(b, sizeof b, "held %lu ms by %s, wait %lu ms", (unsigned long)lockMaxMs, lockMaxTask, (unsigned long)lockWaitMaxMs); d["lock"] = b; }
    { JsonArray u = d["ui"].to<JsonArray>(); for (int i = 0; i < uiLogN; i++) u.add(uiLog[i]); }
    d["uptime"] = millis() / 1000;
    d["heap"] = ESP.getFreeHeap();
  }
  d["cloud"] = !SENTINEL_CLOUD_HOST[0] ? "off" : cloudUp ? "up" : "down";
  d["matter"] = matterUp ? (Matter.isDeviceCommissioned() ? "home" : "ready") : crashRun >= 3 ? "safe_mode" : "off";
  return sendJson(req, d);
}

static esp_err_t pairHandler(httpd_req_t *req) {
  if (!fromLan(req)) return sendError(req, "403 Forbidden", "pair_at_home");
  JsonDocument in(&psJson);
  if (!readBody(req, in)) return sendError(req, "400 Bad Request", "bad_json");
  Guard g;
  if (!pairingActive()) return sendError(req, "403 Forbidden", "not_pairing");
  if (strcmp(in["code"] | "", pairCode) != 0) {
    if (++pairFails >= 5) pairCode[0] = 0;  // five wrong guesses end the pairing window
    return sendError(req, "403 Forbidden", "wrong_code");
  }
  // Replace the oldest token slot (slot order is rotated so 4 phones can stay paired).
  for (int i = 3; i > 0; i--) tokens[i] = tokens[i - 1];
  tokens[0] = newToken();
  saveTokens();
  pairCode[0] = 0;
  JsonDocument d(&psJson);
  d["token"] = tokens[0];
  d["mac"] = WiFi.macAddress();
  d["tls"] = SENTINEL_TLS_SHA256;
  addEvent("paired", true, 0);
  return sendJson(req, d);
}

static esp_err_t stateHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  JsonDocument d(&psJson);
  fillState(d);
  return sendJson(req, d);
}

static esp_err_t outputHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  JsonDocument in(&psJson);
  if (!readBody(req, in)) return sendError(req, "400 Bad Request", "bad_json");
  const char *id = in["id"] | "";
  if (!strcmp(id, "cam_light")) {
    String r = camGet(in["on"].as<bool>() ? "/control?light=1" : "/control?light=0");
    if (!r.length()) return sendError(req, "502 Bad Gateway", "camera_offline");
    Guard g;
    strlcpy(camInfo, r.c_str(), sizeof(camInfo));
  } else {
    Guard g;
    Output *o = findOutput(id);
    if (!o) return sendError(req, "404 Not Found", "unknown_output");
    if (!in["on"].isNull()) o->on = in["on"];
    const char *color = in["color"] | "";
    if (o->pin < 0 && strlen(color) == 7 && color[0] == '#') {
      uint32_t v = strtoul(color + 1, nullptr, 16);
      o->r = v >> 16; o->g = v >> 8; o->b = v;
    }
    applyOutput(*o);
    saveOutputs();
  }
  JsonDocument d(&psJson);
  fillState(d);
  return sendJson(req, d);
}

static esp_err_t thresholdsHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  JsonDocument in(&psJson);
  if (!readBody(req, in)) return sendError(req, "400 Bad Request", "bad_json");
  {
    Guard g;
    thr.enabled = in["enabled"] | thr.enabled;
    thr.light = in["light"] | thr.light;
    thr.tempHigh = constrain(in["tempHigh"] | thr.tempHigh, -10.0f, 60.0f);
    thr.tempLow = constrain(in["tempLow"] | thr.tempLow, -10.0f, 60.0f);
    thr.humHigh = constrain(in["humHigh"] | thr.humHigh, 0.0f, 100.0f);
    thr.humLow = constrain(in["humLow"] | thr.humLow, 0.0f, 100.0f);
    saveThresholds();
  }
  JsonDocument d(&psJson);
  fillState(d);
  return sendJson(req, d);
}

static esp_err_t eventsHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  char q[32], v[12];
  uint32_t since = 0;
  if (httpd_req_get_url_query_str(req, q, sizeof(q)) == ESP_OK && httpd_query_key_value(q, "since", v, sizeof(v)) == ESP_OK) since = strtoul(v, nullptr, 10);
  JsonDocument d(&psJson);
  JsonArray a = d["events"].to<JsonArray>();
  Guard g;
  uint32_t first = nextEventId > 32 ? nextEventId - 32 : 1;
  for (uint32_t id = max(first, since + 1); id < nextEventId; id++) {
    Event &e = events[(id - 1) % 32];
    JsonObject j = a.add<JsonObject>();
    j["id"] = e.id; j["type"] = e.type; j["active"] = e.active; j["value"] = round(e.value * 10) / 10;
    j["ago"] = millis() / 1000 - e.uptime;
    if (e.epoch) j["time"] = (uint32_t)e.epoch;
  }
  return sendJson(req, d);
}

// The phone forwards what it reads from Google Home; the hub only shows it on the OLED.
static esp_err_t ghomeHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  JsonDocument in(&psJson);
  if (!readBody(req, in)) return sendError(req, "400 Bad Request", "bad_json");
  if (!ghome) return sendError(req, "503 Service Unavailable", "no_memory");
  Guard g;
  if (in["devices"].is<JsonArray>()) {
    ghomeCount = 0;
    for (JsonObject o : in["devices"].as<JsonArray>()) {
      if (ghomeCount >= GH_MAX) break;
      GHomeDevice &x = ghome[ghomeCount++];
      strlcpy(x.id, o["id"] | "", sizeof(x.id));
      strlcpy(x.name, o["name"] | "?", sizeof(x.name));
      strlcpy(x.kind, o["kind"] | "", sizeof(x.kind));
      x.on = o["on"] | false;
      x.online = o["online"] | true;
      char key[12];
      aliasKey(x.id, key);
      x.alias[0] = 0;
      if (x.id[0] && aliasPrefs.isKey(key)) aliasPrefs.getString(key, x.alias, sizeof(x.alias));
    }
    ghomeAt = millis();
  }
  // {alias: {id, name}}: the name the hub shows and listens for; an empty name goes back to Google Home's.
  if (in["alias"].is<JsonObject>()) {
    const char *id = in["alias"]["id"] | "";
    char name[24] = "";
    int k = 0;
    for (const char *c = in["alias"]["name"] | ""; *c && k < (int)sizeof(name) - 1; c++)
      if (*c >= 32 && *c <= 126) name[k++] = *c;  // Latin letters only: the OLED font has no others
    name[k] = 0;
    while (k && name[k - 1] == ' ') name[--k] = 0;
    char key[12];
    aliasKey(id, key);
    if (name[0]) aliasPrefs.putString(key, name); else aliasPrefs.remove(key);
    for (int i = 0; i < ghomeCount; i++) if (!strcmp(ghome[i].id, id)) strlcpy(ghome[i].alias, name, sizeof(ghome[i].alias));
  }
  // {done: seq, ok}: the app switched a Google Home device for the hub's screen.
  if (!in["done"].isNull() && cmdWaiting && in["done"].as<uint32_t>() == cmdSeq) {
    cmdWaiting = false;
    bool ok = in["ok"] | false;
    cmdStatus = ok ? CS_DONE : CS_FAILED;
    if (!ok) strlcpy(cmdLine1, "Couldn't switch", sizeof(cmdLine1));
    cmdDoneAt = millis();
    uiDirty = true;
    for (int i = 0; i < ghomeCount; i++) if (ok && !strcmp(ghome[i].id, cmdDevId)) ghome[i].on = cmdDevOn;
    // A lamp may change a moment after Google Home says it is done.
    lightQuietUntil = millis() + 3000;
  }
  JsonDocument d(&psJson);
  d["ok"] = true;
  return sendJson(req, d);
}

static esp_err_t cameraControlHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  char q[96];
  String path = "/control";
  if (httpd_req_get_url_query_str(req, q, sizeof(q)) == ESP_OK) path += String("?") + q;
  String r = camGet(path.c_str());
  if (!r.length()) return sendError(req, "502 Bad Gateway", "camera_offline");
  { Guard g; strlcpy(camInfo, r.c_str(), sizeof(camInfo)); }
  httpd_resp_set_type(req, "application/json");
  return httpd_resp_sendstr(req, r.c_str());
}

static esp_err_t snapshotHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  // Prefer the frame the live stream already has; otherwise ask the camera for one.
  int slot = -1;
  {
    Guard g;
    if (published >= 0 && upstreamTask) { slot = published; frames[slot].readers++; }
  }
  if (slot >= 0) {
    httpd_resp_set_type(req, "image/jpeg");
    esp_err_t r = httpd_resp_send(req, (const char *)frames[slot].data, frames[slot].len);
    Guard g;
    frames[slot].readers--;
    return r;
  }
  WiFiClient c;
  c.setTimeout(3000);  // milliseconds
  if (!camRequest(c, "/capture")) return sendError(req, "502 Bad Gateway", "camera_offline");
  httpd_resp_set_type(req, "image/jpeg");
  uint8_t buf[1024];
  uint32_t start = millis();
  while ((c.connected() || c.available()) && millis() - start < 4000) {
    int n = c.read(buf, sizeof(buf));
    if (n > 0) { if (httpd_resp_send_chunk(req, (const char *)buf, n) != ESP_OK) break; }
    else vTaskDelay(1);
  }
  return httpd_resp_send_chunk(req, nullptr, 0);
}

// Each phone stream runs in its own task so the API stays responsive while video flows.
static void streamClientTask(void *arg) {
  httpd_req_t *req = (httpd_req_t *)arg;
  static const char *SEP = "\r\n--sentinelframe\r\n";
  httpd_resp_set_type(req, "multipart/x-mixed-replace;boundary=sentinelframe");
  uint32_t seen = 0, idleSince = millis();
  bool ok = true;
  while (ok) {
    int slot = -1;
    {
      Guard g;
      if (frameSeq != seen && published >= 0) { slot = published; seen = frameSeq; frames[slot].readers++; }
    }
    if (slot < 0) {
      if (millis() - idleSince > 8000) break;  // camera stopped delivering
      vTaskDelay(pdMS_TO_TICKS(10));
      continue;
    }
    idleSince = millis();
    char hdr[80];
    int n = snprintf(hdr, sizeof(hdr), "Content-Type: image/jpeg\r\nContent-Length: %u\r\n\r\n", (unsigned)frames[slot].len);
    ok = httpd_resp_send_chunk(req, SEP, strlen(SEP)) == ESP_OK && httpd_resp_send_chunk(req, hdr, n) == ESP_OK &&
         httpd_resp_send_chunk(req, (const char *)frames[slot].data, frames[slot].len) == ESP_OK;
    Guard g;
    frames[slot].readers--;
  }
  {
    Guard g;
    subscribers--;
  }
  httpd_req_async_handler_complete(req);
  vTaskDelete(nullptr);
}

static esp_err_t streamHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  {
    Guard g;
    if (!camOnline) return sendError(req, "502 Bad Gateway", "camera_offline");
    if (subscribers >= 3) return sendError(req, "503 Service Unavailable", "too_many_viewers");
    subscribers++;
    if (!upstreamTask) xTaskCreatePinnedToCore(upstreamLoop, "cam_up", 6144, nullptr, 5, &upstreamTask, 0);
  }
  httpd_req_t *copy = nullptr;
  if (httpd_req_async_handler_begin(req, &copy) != ESP_OK ||
      xTaskCreatePinnedToCore(streamClientTask, "cam_out", 4096, copy, 5, nullptr, 0) != pdPASS) {
    Guard g;
    subscribers--;
    if (copy) httpd_req_async_handler_complete(copy);
    return ESP_FAIL;
  }
  return ESP_OK;
}

// ----- the panel for the app -----
// GET /api/oled: one frame (also through the cloud relay, which carries image/* as base64).
static esp_err_t oledHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  uint8_t f[MIRROR_LEN];
  mirrorCopy(f);
  httpd_resp_set_type(req, "image/x-sentinel-oled");
  httpd_resp_set_hdr(req, "Cache-Control", "no-store");
  return httpd_resp_send(req, (const char *)f, sizeof(f));
}

// GET /api/oled/stream: frames back to back (MIRROR_LEN bytes each) whenever the panel changes, at most
// every 15 ms (as often as the fades change the contrast), and the same frame again every 2 s so a
// closed connection is noticed.
static volatile int oledViewers = 0;
static void oledStreamTask(void *arg) {
  httpd_req_t *req = (httpd_req_t *)arg;
  httpd_resp_set_type(req, "application/octet-stream");
  httpd_resp_set_hdr(req, "Cache-Control", "no-store");
  uint8_t *f = (uint8_t *)ps_malloc(MIRROR_LEN);
  uint32_t seen = 0, sentAt = 0;
  bool first = true;
  while (f) {
    if (first || mirrorSeq != seen || millis() - sentAt > 2000) {
      seen = mirrorCopy(f);
      sentAt = millis();
      first = false;
      if (httpd_resp_send_chunk(req, (const char *)f, MIRROR_LEN) != ESP_OK) break;
    }
    vTaskDelay(pdMS_TO_TICKS(5));  // the panel redraws at most every 20 ms, so no frame is skipped
  }
  free(f);
  {
    Guard g;
    oledViewers--;
  }
  httpd_req_async_handler_complete(req);
  vTaskDeleteWithCaps(nullptr);
}

static esp_err_t oledStreamHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  {
    Guard g;
    if (oledViewers >= 3) return sendError(req, "503 Service Unavailable", "too_many_viewers");
    oledViewers++;
  }
  httpd_req_t *copy = nullptr;
  if (httpd_req_async_handler_begin(req, &copy) != ESP_OK ||
      // Stack in PSRAM: internal RAM is short, and this task only copies memory and
      // writes to the socket (no flash access, which a PSRAM stack would not allow).
      xTaskCreatePinnedToCoreWithCaps(oledStreamTask, "oled_out", 4096, copy, 4, nullptr, 0, MALLOC_CAP_SPIRAM) != pdPASS) {
    Guard g;
    oledViewers--;
    if (copy) httpd_req_async_handler_complete(copy);
    return ESP_FAIL;
  }
  return ESP_OK;
}

// ----- home Wi-Fi setup -----

static void saveWifi(const char *ssid, const char *pass) {
  prefs.putString("ssid", ssid);
  prefs.putString("pass", pass);
}

static const char SETUP_PAGE[] PROGMEM = R"HTML(<!doctype html><html><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><title>Smart Sentinel setup</title>
<style>body{font-family:system-ui,sans-serif;max-width:420px;margin:32px auto;padding:0 16px}
input,select,button{width:100%;box-sizing:border-box;font-size:16px;padding:12px;margin:6px 0 14px;border-radius:12px;border:1px solid #888}
button{background:#3d5f8f;color:#fff;border:0}</style></head><body>
<h2>Smart Sentinel</h2><p>เชื่อม Wi-Fi บ้าน / Connect to home Wi-Fi</p>
<form method="post" action="/setup"><label>Wi-Fi</label><select name="ssid" id="s"></select>
<label>Password / รหัสผ่าน</label><input name="pass" type="password" autocomplete="off">
<button>Save / บันทึก</button></form>
<script>fetch('/setup/scan').then(r=>r.json()).then(l=>{s.innerHTML=l.map(n=>`<option>${n.replace(/</g,'&lt;')}</option>`).join('')})</script>
</body></html>)HTML";

// The Wi-Fi setup pages answer only before the first setup, or for two minutes after BOOT is held
// (the pairing window). Otherwise a page in the phone's browser could re-point the hub to another network.
static bool setupOpen(httpd_req_t *req) {
  if (!fromAp(req)) { sendError(req, "403 Forbidden", "join_hub_wifi_first"); return false; }
  if (!staConfigured || pairingActive()) return true;
  sendError(req, "403 Forbidden", "hold_boot_first");
  return false;
}

static esp_err_t setupPageHandler(httpd_req_t *req) {
  if (!setupOpen(req)) return ESP_OK;
  httpd_resp_set_type(req, "text/html");
  return httpd_resp_send(req, SETUP_PAGE, HTTPD_RESP_USE_STRLEN);
}

static esp_err_t setupScanHandler(httpd_req_t *req) {
  if (!setupOpen(req)) return ESP_OK;
  int n = WiFi.scanNetworks();
  JsonDocument d(&psJson);
  JsonArray a = d.to<JsonArray>();
  for (int i = 0; i < n; i++) if (WiFi.SSID(i).length() && !WiFi.SSID(i).startsWith("SmartSentinel-")) a.add(WiFi.SSID(i));
  WiFi.scanDelete();
  return sendJson(req, d);
}

static void urlDecode(char *s) {
  char *o = s;
  for (; *s; s++, o++) {
    if (*s == '+') *o = ' ';
    else if (*s == '%' && s[1] && s[2]) { char h[3] = {s[1], s[2], 0}; *o = strtol(h, nullptr, 16); s += 2; }
    else *o = *s;
  }
  *o = 0;
}

static esp_err_t setupPostHandler(httpd_req_t *req) {
  if (!setupOpen(req)) return ESP_OK;
  char body[256] = {0}, ssid[100] = {0}, pass[200] = {0};
  int n = httpd_req_recv(req, body, min((size_t)req->content_len, sizeof(body) - 1));
  if (n <= 0) return sendError(req, "400 Bad Request", "empty");
  httpd_query_key_value(body, "ssid", ssid, sizeof(ssid));
  httpd_query_key_value(body, "pass", pass, sizeof(pass));
  urlDecode(ssid);
  urlDecode(pass);
  if (!ssid[0]) return sendError(req, "400 Bad Request", "no_ssid");
  saveWifi(ssid, pass);
  httpd_resp_set_type(req, "text/html");
  httpd_resp_sendstr(req, "<meta charset=utf-8><p>Saved. The hub restarts and joins the network. / บันทึกแล้ว กำลังรีสตาร์ต</p>");
  delay(500);
  ESP.restart();
  return ESP_OK;
}

// POST /api/display: any of
//   pageSeconds 0..300 (0 = BOOT or the app only), next: true (next page now),
//   sleepSeconds 0..3600 (0 = never), wakeMm 20..1000 (ToF wake distance),
//   tofFrom/tofTo (minutes of the day the distance sensor may wake the screen, equal = all day),
//   wakeToMain (waking shows the main page), seconds (clock seconds), weather (on/off), wxAuto (place from the public IP),
//   wxLat + wxLon + wxPlace (chosen place, turns wxAuto off), wxRefresh: true,
//   handOffSeconds 0..30 (hand held in front of the ToF turns the screen off, 0 = never), screen: true/false,
//   autoBrightness, brightness 1..255 (manual), preview 1..255 or -1 (calibration slider, 20 s),
//   calAdd 1..255 (point at the current light level), calDelete index, calClear: true,
//   aodFrom/aodTo (minutes of the day, equal = all day), aodSeconds (AOD off after, 0 = stays),
//   tap (light-sensor gestures), aod (always-on display), aodItems (1 time, 2 temp, 4 humidity, 8 alerts, 16 status)
//   pixelShift (burn-in guard), matterCode: true (QR on the screen), matterReset: true (leave Google Home)
static esp_err_t displayHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  JsonDocument in(&psJson);
  if (!readBody(req, in)) return sendError(req, "400 Bad Request", "bad_json");
  if (!in["pageSeconds"].isNull()) {
    Guard g;
    pageSeconds = constrain(in["pageSeconds"].as<int>(), 0, 300);
    prefs.putUShort("page_s", pageSeconds);
    pageAt = millis();
  }
  if (in["next"] | false) { nextPage(); Guard g; wakeSrc = "app"; wakeScreen(); }
  // The app's Tap button. The app times the gesture itself with the light sensor's rules (a press under
  // 0.7 s is a tap, taps under 0.35 s apart count together, 0.7 s and longer is a hold that repeats every
  // 0.5 s) and sends the result, so Wi-Fi delays cannot change it: {tap: 1..7} or {hold: "start"|"repeat"}.
  bool gesture = false;
  if (!in["tap"].isNull()) { Guard g; wakeSrc = "app"; onTaps(constrain(in["tap"].as<int>(), 1, 7)); gesture = true; }
  if (!in["hold"].isNull()) {
    Guard g;
    const char *h = in["hold"] | "";
    if (!strcmp(h, "end")) appHoldAt = 0;  // the app's button was let go
    else { wakeSrc = "app"; appHoldAt = millis() | 1; onHold(strcmp(h, "repeat") != 0); }
    gesture = true;
  }
  if (gesture && in.size() == 1) {  // a gesture alone gets a short reply: the app does not need the state
    JsonDocument d(&psJson);
    d["ok"] = true;
    return sendJson(req, d);
  }
  {
    Guard g;
    if (!in["powerHold"].isNull()) { powerHoldS = constrain(in["powerHold"].as<int>(), 1, 10); prefs.putUChar("pw_hold", powerHoldS); }
    if (!in["powerTofMm"].isNull()) { powerTofMm = constrain(in["powerTofMm"].as<int>(), 50, 500); prefs.putUShort("pw_tof", powerTofMm); }
    if (!in["powerConfirm"].isNull()) { powerConfirmS = constrain(in["powerConfirm"].as<int>(), 1, 10); prefs.putUChar("pw_conf", powerConfirmS); }
    if (!in["sleepSeconds"].isNull()) { sleepSeconds = constrain(in["sleepSeconds"].as<int>(), 0, 3600); prefs.putUShort("sleep_s", sleepSeconds); screenWakeAt = millis(); }
    if (!in["tofFrom"].isNull()) { tofFrom = constrain(in["tofFrom"].as<int>(), 0, 1439); prefs.putUShort("tof_from", tofFrom); }
    if (!in["tofTo"].isNull()) { tofTo = constrain(in["tofTo"].as<int>(), 0, 1439); prefs.putUShort("tof_to", tofTo); }
    if (!in["wakeToMain"].isNull()) { wakeToMain = in["wakeToMain"].as<bool>(); prefs.putBool("wake_main", wakeToMain); }
    if (!in["pixelShift"].isNull()) { pixelShift = in["pixelShift"].as<bool>(); prefs.putBool("shift", pixelShift); }
    if (in["matterCode"] == true) { wakeSrc = "app"; wakeScreen(); matterShowCode(); }
    if (in["matterReset"] == true) mtResetReq = true;  // done in matterLoop, outside this lock
    if (!in["seconds"].isNull()) { setSeconds(in["seconds"].as<bool>()); prefs.putBool("secs", showSeconds); }
    if (!in["weather"].isNull()) { wxOn = in["weather"].as<bool>(); prefs.putBool("wx_on", wxOn); wxRefresh = true; }
    if (!in["wxAuto"].isNull()) { wxAuto = in["wxAuto"].as<bool>(); prefs.putBool("wx_auto", wxAuto); wxRefresh = true; }
    if (!in["wxLat"].isNull() && !in["wxLon"].isNull()) {
      wxLat = constrain(in["wxLat"].as<float>(), -90.0f, 90.0f);
      wxLon = constrain(in["wxLon"].as<float>(), -180.0f, 180.0f);
      strlcpy(wxPlace, in["wxPlace"] | "", sizeof(wxPlace));
      wxAuto = false;
      prefs.putBool("wx_auto", false); prefs.putFloat("wx_lat", wxLat); prefs.putFloat("wx_lon", wxLon); prefs.putString("wx_place", wxPlace);
      wxTemp = NAN; wxRefresh = true;
    }
    if (in["wxRefresh"] | false) wxRefresh = true;
    if (!in["iqairKey"].isNull()) {  // "" removes it
      const char *k = in["iqairKey"] | "";
      size_t n = 0;
      for (const char *c = k; *c && n < sizeof(iqKey) - 1; c++) if (isalnum((uint8_t)*c) || *c == '-') iqKey[n++] = *c;
      iqKey[n] = 0;
      prefs.putString("iq_key", iqKey);
      iqErr[0] = 0;
      iqRefresh = true;
    }
    if (!in["iqCity"].isNull()) {  // "" goes back to the nearest city
      strlcpy(iqCity, in["iqCity"] | "", sizeof(iqCity));
      strlcpy(iqState, iqCity[0] ? (in["iqState"] | "") : "", sizeof(iqState));
      strlcpy(iqCountry, iqCity[0] ? (in["iqCountry"] | "") : "", sizeof(iqCountry));
      prefs.putString("iq_co", iqCountry); prefs.putString("iq_st", iqState); prefs.putString("iq_ci", iqCity);
      iqErr[0] = 0;
      iqRefresh = true;
    }
    if (!in["openaqKey"].isNull()) {  // "" removes it
      const char *k = in["openaqKey"] | "";
      size_t n = 0;
      for (const char *c = k; *c && n < sizeof(oaKey) - 1; c++) if (isalnum((uint8_t)*c) || *c == '-' || *c == '_') oaKey[n++] = *c;
      oaKey[n] = 0;
      prefs.putString("oa_key", oaKey);
      oaErr[0] = 0;
      iqRefresh = true;
    }
    if (!in["oaSensor"].isNull()) {  // 0 = the nearest station
      oaSensor = max(0L, (long)(in["oaSensor"] | 0));
      strlcpy(oaName, oaSensor ? (in["oaName"] | "") : "", sizeof(oaName));
      strlcpy(oaProvider, oaSensor ? (in["oaProvider"] | "") : "", sizeof(oaProvider));
      prefs.putInt("oa_sen", oaSensor); prefs.putString("oa_name", oaName); prefs.putString("oa_prov", oaProvider);
      oaErr[0] = 0;
      iqRefresh = true;
    }
    if (!in["handOffSeconds"].isNull()) { handOffSeconds = constrain(in["handOffSeconds"].as<int>(), 0, 30); prefs.putUChar("hand_s", handOffSeconds); }
    if (!in["wakeMm"].isNull()) { wakeMm = constrain(in["wakeMm"].as<int>(), 20, 1000); prefs.putUShort("wake_mm", wakeMm); }
    if (!in["autoBrightness"].isNull()) { autoBright = in["autoBrightness"].as<bool>(); prefs.putBool("auto_b", autoBright); }
    if (!in["brightness"].isNull()) { manualBright = constrain(in["brightness"].as<int>(), 1, 255); prefs.putUChar("man_b", manualBright); }
    if (!in["screen"].isNull()) { if (in["screen"].as<bool>()) { wakeSrc = "app"; wakeScreen(); } else sleepScreen(); }
    if (!in["tap"].isNull()) { tapEnabled = in["tap"].as<bool>(); prefs.putBool("tap", tapEnabled); }
    if (!in["aodFrom"].isNull()) { aodFrom = constrain(in["aodFrom"].as<int>(), 0, 1439); prefs.putUShort("aod_from", aodFrom); }
    if (!in["aodTo"].isNull()) { aodTo = constrain(in["aodTo"].as<int>(), 0, 1439); prefs.putUShort("aod_to", aodTo); }
    if (!in["aodSeconds"].isNull()) { aodSeconds = constrain(in["aodSeconds"].as<int>(), 0, 3600); prefs.putUShort("aod_s", aodSeconds); aodAt = millis(); }
    if (!in["aodItems"].isNull()) { aodItems = in["aodItems"].as<int>() & 0x1F; prefs.putUChar("aod_items", aodItems); }
    if (!in["aod"].isNull()) {
      aodEnabled = in["aod"].as<bool>();
      prefs.putBool("aod", aodEnabled);
      if (!screenOn && fadeDir == 0 && aodEnabled != aodActive) {  // apply now if the screen is already off
        aodActive = aodEnabled;
        if (oledOk) { if (aodActive) { oledContrast(0); oledPower(0); } else oledPower(1); }
      }
    }
    if (!in["preview"].isNull()) {
      int p = in["preview"].as<int>();
      previewBright = p < 0 ? -1 : constrain(p, 1, 255);
      previewUntil = millis() + 20000;
      if (previewBright >= 0) { wakeSrc = "app"; wakeScreen(); }
    }
    if (!in["calClear"].isNull() && in["calClear"].as<bool>()) { calCount = 0; saveCal(); }
    if (!in["calDelete"].isNull()) {
      int i = in["calDelete"].as<int>();
      if (i >= 0 && i < calCount) { for (; i < calCount - 1; i++) cal[i] = cal[i + 1]; calCount--; saveCal(); }
    }
  }
  if (!in["calAdd"].isNull()) {
    bool ok;
    { Guard g; ok = calAdd(constrain(in["calAdd"].as<int>(), 1, 255)); previewBright = -1; }
    if (!ok) return sendError(req, "409 Conflict", "cal_full");
  }
  JsonDocument d(&psJson);
  fillState(d);
  return sendJson(req, d);
}

// GET /api/history?hours=24 (1..168): {"interval":300,"points":[[unix, temp, hum, pm25, outTemp, outHum], ...]}
// Missing values are null. Sent in chunks; the points are copied first so the lock is held only briefly.
static esp_err_t historyHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  char q[32], v[8];
  int hours = 24;
  if (httpd_req_get_url_query_str(req, q, sizeof(q)) == ESP_OK && httpd_query_key_value(q, "hours", v, sizeof(v)) == ESP_OK)
    hours = constrain(atoi(v), 1, 168);
  uint32_t from = (uint32_t)time(nullptr) - hours * 3600UL;
  HistPoint *tmp = nullptr;
  int n = 0;
  {
    Guard g;
    if (hist && histCount && (tmp = (HistPoint *)ps_malloc(sizeof(HistPoint) * histCount)))
      for (int i = 0; i < histCount; i++) {
        const HistPoint &p = hist[(histHead + HIST_N - histCount + i) % HIST_N];
        if (p.t >= from) tmp[n++] = p;
      }
  }
  httpd_resp_set_type(req, "application/json");
  char buf[1100];
  int len = snprintf(buf, sizeof(buf), "{\"interval\":%lu,\"points\":[", (unsigned long)HIST_EVERY);
  auto num = [&](int16_t x, float scale) {
    len += x == H_NONE ? snprintf(buf + len, sizeof(buf) - len, "null") : snprintf(buf + len, sizeof(buf) - len, "%.1f", x / scale);
  };
  for (int i = 0; i < n; i++) {
    const HistPoint &p = tmp[i];
    len += snprintf(buf + len, sizeof(buf) - len, "%s[%lu,", i ? "," : "", (unsigned long)p.t);
    num(p.temp, 10); buf[len++] = ',';
    num(p.hum == 255 ? H_NONE : p.hum, 1); buf[len++] = ',';
    num(p.pm, 10); buf[len++] = ',';
    num(p.outT, 10); buf[len++] = ',';
    num(p.outH == 255 ? H_NONE : p.outH, 1); buf[len++] = ']';
    if (len > 900) { httpd_resp_send_chunk(req, buf, len); len = 0; }
  }
  len += snprintf(buf + len, sizeof(buf) - len, "]}");
  httpd_resp_send_chunk(req, buf, len);
  free(tmp);
  return httpd_resp_send_chunk(req, nullptr, 0);
}

static esp_err_t iqairListHandler(httpd_req_t *req);  // with the weather code below
static esp_err_t openaqListHandler(httpd_req_t *req);

static void startHttp() {
  httpd_config_t cfg = HTTPD_DEFAULT_CONFIG();
  cfg.max_uri_handlers = 24;
  // lwIP has 16 sockets in all (fixed in the core). Each server also uses two of its own (listening and
  // control), and the cloud link, weather and camera clients need theirs: 6 + 3 here leaves room.
  cfg.max_open_sockets = 6;
  cfg.lru_purge_enable = true;
  cfg.stack_size = 8192;
  cfg.recv_wait_timeout = 5;
  cfg.core_id = 0;  // network work on core 0; core 1 is for the screen and sensors
  cfg.send_wait_timeout = 5;
  if (httpd_start(&http, &cfg) != ESP_OK) {
    Serial.println("[http] start failed");
    return;
  }
  httpd_uri_t uris[] = {
    {.uri = "/", .method = HTTP_GET, .handler = setupPageHandler},
    {.uri = "/setup", .method = HTTP_POST, .handler = setupPostHandler},
    {.uri = "/setup/scan", .method = HTTP_GET, .handler = setupScanHandler},
    {.uri = "/api/info", .method = HTTP_GET, .handler = infoHandler},
    {.uri = "/api/pair", .method = HTTP_POST, .handler = pairHandler},
    {.uri = "/api/state", .method = HTTP_GET, .handler = stateHandler},
    {.uri = "/api/output", .method = HTTP_POST, .handler = outputHandler},
    {.uri = "/api/thresholds", .method = HTTP_POST, .handler = thresholdsHandler},
    {.uri = "/api/events", .method = HTTP_GET, .handler = eventsHandler},
    {.uri = "/api/ghome", .method = HTTP_POST, .handler = ghomeHandler},
    {.uri = "/api/display", .method = HTTP_POST, .handler = displayHandler},
    {.uri = "/api/camera/control", .method = HTTP_GET, .handler = cameraControlHandler},
    {.uri = "/api/camera/snapshot", .method = HTTP_GET, .handler = snapshotHandler},
    {.uri = "/api/camera/stream", .method = HTTP_GET, .handler = streamHandler},
    {.uri = "/api/history", .method = HTTP_GET, .handler = historyHandler},
    {.uri = "/api/oled", .method = HTTP_GET, .handler = oledHandler},
    {.uri = "/api/oled/stream", .method = HTTP_GET, .handler = oledStreamHandler},
    {.uri = "/api/iqair", .method = HTTP_GET, .handler = iqairListHandler},
    {.uri = "/api/openaq", .method = HTTP_GET, .handler = openaqListHandler},
  };
  for (auto &u : uris) httpd_register_uri_handler(http, &u);

  // HTTPS: the API only (no Wi-Fi setup pages). This is the port to forward on the router.
  httpd_ssl_config_t ssl = HTTPD_SSL_CONFIG_DEFAULT();
  ssl.httpd.max_uri_handlers = 20;
  ssl.httpd.max_open_sockets = 3;  // each TLS session costs ~40 KB (PSRAM); see the HTTP server for the socket count
  ssl.httpd.lru_purge_enable = true;
  ssl.httpd.ctrl_port = 32770;     // the HTTP server already uses the default control port
  ssl.httpd.recv_wait_timeout = 10;
  ssl.httpd.core_id = 0;  // TLS handshakes are heavy; keep them off the screen core
  ssl.httpd.send_wait_timeout = 10;
  ssl.servercert = (const uint8_t *)SENTINEL_TLS_CERT;
  ssl.servercert_len = sizeof(SENTINEL_TLS_CERT);
  ssl.prvtkey_pem = (const uint8_t *)SENTINEL_TLS_KEY;
  ssl.prvtkey_len = sizeof(SENTINEL_TLS_KEY);
  ssl.transport_mode = HTTPD_SSL_TRANSPORT_SECURE;
  ssl.port_secure = 443;
  if (httpd_ssl_start(&https, &ssl) != ESP_OK) {
    Serial.println("[https] start failed");
    return;
  }
  // No setup pages and no pairing here: this is the port forwarded from the internet, and a router that
  // rewrites the source address (NAT loopback) would make outside requests look like LAN ones.
  for (size_t i = 3; i < sizeof(uris) / sizeof(uris[0]); i++)
    if (uris[i].handler != pairHandler) httpd_register_uri_handler(https, &uris[i]);
  Serial.println("[https] listening on 443");
}

// ---------- serial console ----------
// status | i2c | camtest | pair | wifi <ssid> <password> | forget | out <id> <0|1> | reboot

// Serial commands come from the native USB port (Serial) or the UART0 pins (Serial0, a USB-serial adapter);
// the answer goes back the same way.
static Print *con = &Serial;
static void serialCommand(String line) {
  line.trim();
  if (line == "status") {
    JsonDocument d(&psJson);
    fillState(d);
    d["oled"] = oledOk;
    d["heap"] = ESP.getFreeHeap();
    d["psram"] = ESP.getPsramSize();
    d["subscribers"] = subscribers;
    d["frames"] = frameSeq;
    d["https"] = https != nullptr;
    serializeJson(d, *con);
    con->println();
  } else if (line == "i2c") {
    for (uint8_t a = 1; a < 127; a++) {
      Wire.beginTransmission(a);
      if (Wire.endTransmission() == 0) con->printf("[i2c] device at 0x%02X\n", a);
    }
    con->println("[i2c] scan done");
  } else if (line == "dht") {
    for (int i = 0; i < 5; i++) {
      float t, h;
      bool ok = dhtRead(t, h);
      if (ok) con->printf("[dht] ok %.1f C %.1f %%\n", t, h);
      else con->printf("[dht] fail at stage %d (1 = no reply: check wiring/power, 100 = checksum)\n", dhtStage);
      delay(2200);
    }
  } else if (line.startsWith("tof")) {
    // "tof [seconds]": live ToF distance and light reading (default 30 s).
    int secs = line.length() > 4 ? constrain(line.substring(4).toInt(), 1, 120) : 30;
    if (!tofOk) { con->println("[tof] NOT found"); return; }
    for (uint32_t end = millis() + secs * 1000UL; millis() < end;) {
      int mm; uint8_t st; uint16_t sig, amb;
      {
        Guard g;
        mm = tofDev.readRangeContinuousMillimeters();
        st = (tofDev.readReg(0x14) >> 3) & 0x0F; sig = tofDev.readReg16Bit(0x14 + 6); amb = tofDev.readReg16Bit(0x14 + 8);
      }
      // status 11 = valid; signal/ambient in MCPS (9.7 fixed point)
      con->printf("[tof] %d st=%u sig=%.2f amb=%.2f light=%d\n", st == 11 ? mm : 8190, st, sig / 128.0, amb / 128.0, lightRead());
      delay(100);
    }
    con->println("[tof] done");
  } else if (line == "pair") {
    startPairing();
  } else if (line.startsWith("wifi ")) {
    String rest = line.substring(5);
    int sp = rest.indexOf(' ');
    String ssid = sp < 0 ? rest : rest.substring(0, sp);
    String pass = sp < 0 ? "" : rest.substring(sp + 1);
    saveWifi(ssid.c_str(), pass.c_str());
    con->println("[wifi] saved, restarting");
    delay(200);
    ESP.restart();
  } else if (line == "forget") {
    prefs.remove("ssid");
    prefs.remove("pass");
    con->println("[wifi] forgotten, restarting");
    delay(200);
    ESP.restart();
  } else if (line.startsWith("out ")) {
    int sp = line.indexOf(' ', 4);
    Guard g;
    Output *o = findOutput(line.substring(4, sp).c_str());
    if (o) { o->on = line.substring(sp + 1).toInt(); applyOutput(*o); saveOutputs(); con->printf("[out] %s=%d\n", o->id, o->on); }
    else con->println("[out] unknown id");
  } else if (line == "camtest") {
    // Pull the camera stream for 5 s through the same path the phones use and report the frame rate.
    {
      Guard g;
      subscribers++;
      if (!upstreamTask) xTaskCreatePinnedToCore(upstreamLoop, "cam_up", 6144, nullptr, 5, &upstreamTask, 0);
    }
    uint32_t f0 = frameSeq, t0 = millis();
    delay(5000);
    uint32_t n = frameSeq - f0;
    size_t len = published >= 0 ? frames[published].len : 0;
    // A real JPEG starts with FF D8 and ends with FF D9; anything else means the stream was misparsed.
    const uint8_t *d = published >= 0 ? frames[published].data : nullptr;
    bool jpeg = d && len > 4 && d[0] == 0xFF && d[1] == 0xD8 && d[len - 2] == 0xFF && d[len - 1] == 0xD9;
    { Guard g; subscribers--; }
    con->printf("[camtest] %lu frames in %.1f s = %.1f fps, last frame %u bytes, jpeg %s\n", (unsigned long)n, (millis() - t0) / 1000.0, n * 1000.0 / (millis() - t0), (unsigned)len, jpeg ? "ok" : "BAD");
  } else if (line.startsWith("tap ")) {
    // "tap <n>": n taps, as from the app's Tap button (to test menus over the cable).
    Guard g;
    wakeSrc = "serial";
    onTaps(constrain(line.substring(4).toInt(), 1, 7));
    con->printf("[ui] tap %d, mode %d\n", (int)constrain(line.substring(4).toInt(), 1, 7), (int)uiMode);
  } else if (line.startsWith("hold ")) {
    // "hold <seconds>": a finger held that long, as from the app's Tap button.
    serialHoldUntil = millis() + (uint32_t)(constrain(line.substring(5).toFloat(), 0.1f, 30.0f) * 1000);
    serialHoldAt = 0;
    con->printf("[ui] hold until +%lu ms\n", (unsigned long)(serialHoldUntil - millis()));
  } else if (line == "page") {
    nextPage();
    con->printf("[oled] page %d\n", page);
  } else if (line == "reboot") {
    ESP.restart();
  } else if (line.length()) {
    con->println("commands: status | i2c | dht | tof [s] | camtest | page | tap <n> | hold <s> | pair | wifi <ssid> <password> | forget | out <id> <0|1> | reboot");
  }
}

// ---------- setup / loop ----------

// ---------- weather task ----------
// Every 15 minutes (or when the settings change): the place from ip-api.com when automatic, then the
// current weather from Open-Meteo. Runs in its own task so a slow network never stalls the screen.
static float pmFromAqi(int aqi) {
  for (int i = 1; i < 7; i++)
    if (aqi <= AQ_I[i]) {
      float lo = i == 1 ? 0 : AQ_C[i - 1] + 0.1f;
      int ilo = i == 1 ? 0 : AQ_I[i - 1] + 1;
      return lo + (aqi - ilo) * (AQ_C[i] - lo) / float(AQ_I[i] - ilo);
    }
  return AQ_C[6];
}

// Percent-encodes a name for an IQAir query (city names have spaces, some have accents).
static void urlEncode(const char *in, char *out, size_t cap) {
  static const char hex[] = "0123456789ABCDEF";
  size_t n = 0;
  for (const uint8_t *c = (const uint8_t *)in; *c && n + 4 < cap; c++) {
    if (isalnum(*c) || *c == '-' || *c == '_' || *c == '.' || *c == '~') out[n++] = *c;
    else { out[n++] = '%'; out[n++] = hex[*c >> 4]; out[n++] = hex[*c & 15]; }
  }
  out[n] = 0;
}

// One IQAir call: path + query (without the key). Fills j and returns the HTTP code; on failure err gets
// "bad_key", "limit", IQAir's own message or "http <code>".
static int iqGet(const char *pathQuery, JsonDocument &j, char *err, size_t errCap) {
  char key[sizeof(iqKey)];
  { Guard g; strlcpy(key, iqKey, sizeof(key)); }
  if (!key[0]) { strlcpy(err, "no_key", errCap); return -1; }
  String url = String("https://api.airvisual.com/v2/") + pathQuery + (strchr(pathQuery, '?') ? "&key=" : "?key=") + key;
  WiFiClientSecure tls;
  tls.setCACertBundle(crtBundleStart, crtBundleEnd - crtBundleStart);
  HTTPClient http;
  http.setTimeout(8000);
  int code = http.begin(tls, url) ? http.GET() : -1;
  bool parsed = code > 0 && !deserializeJson(j, http.getString());
  http.end();
  if (code == 200 && parsed && j["status"] == "success") { err[0] = 0; return 200; }
  const char *msg = parsed ? (j["data"]["message"] | "") : "";
  if (!strcmp(msg, "incorrect_api_key") || !strcmp(msg, "api_key_expired") || !strcmp(msg, "permission_denied")) strlcpy(err, "bad_key", errCap);
  else if (!strcmp(msg, "call_limit_reached") || !strcmp(msg, "too_many_requests") || code == 429) strlcpy(err, "limit", errCap);
  else if (msg[0]) strlcpy(err, msg, errCap);
  else snprintf(err, errCap, "http %d", code);
  return code > 0 ? code : -1;
}

// IQAir's data for the city the user picked, else for the nearest city to the weather place. Needs the
// user's key; failures keep the Open-Meteo values.
static void iqairFetch(float lat, float lon) {
  char q[220], co[40], st[48], ci[48];
  { Guard g; if (!iqKey[0]) return; strlcpy(co, iqCountry, sizeof(co)); strlcpy(st, iqState, sizeof(st)); strlcpy(ci, iqCity, sizeof(ci)); }
  if (ci[0]) {
    char eci[100], est[100], eco[80];
    urlEncode(ci, eci, sizeof(eci)); urlEncode(st, est, sizeof(est)); urlEncode(co, eco, sizeof(eco));
    snprintf(q, sizeof(q), "city?city=%s&state=%s&country=%s", eci, est, eco);
  } else {
    snprintf(q, sizeof(q), "nearest_city?lat=%.4f&lon=%.4f", lat, lon);
  }
  JsonDocument j(&psJson);
  char err[sizeof(iqErr)];
  int code = iqGet(q, j, err, sizeof(err));
  Guard g;
  if (code == 200 && !j["data"]["current"]["pollution"]["aqius"].isNull()) {
    JsonObject p = j["data"]["current"]["pollution"];
    aqAqi = p["aqius"] | -1;
    if (!strcmp(p["mainus"] | "", "p2") || isnan(aqPm25)) aqPm25 = pmFromAqi(aqAqi);
    aqAt = millis();
    strlcpy(aqSource, "iqair", sizeof(aqSource));
    aqProvider[0] = 0;
    strlcpy(aqCity, j["data"]["city"] | "", sizeof(aqCity));
    strlcpy(aqState, j["data"]["state"] | "", sizeof(aqState));
    strlcpy(aqCountry, j["data"]["country"] | "", sizeof(aqCountry));
    iqErr[0] = 0;
    Serial.printf("[iqair] %s AQI %d (%s)\n", aqCity, aqAqi, p["mainus"] | "?");
  } else {
    strlcpy(iqErr, code == 200 ? "no_data" : err, sizeof(iqErr));
    Serial.printf("[iqair] failed: %s\n", iqErr);
  }
}

// GET /api/iqair[?country=..[&state=..]]: IQAir's countries, states of a country or cities of a state,
// for the city picker in the app. {"items":[names]} or {"error":..}. Each list is one call of the plan's
// monthly allowance.
static esp_err_t iqairListHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  char qs[256] = "", co[100] = "", st[100] = "";
  if (httpd_req_get_url_query_str(req, qs, sizeof(qs)) == ESP_OK) {
    httpd_query_key_value(qs, "country", co, sizeof(co));
    httpd_query_key_value(qs, "state", st, sizeof(st));
  }
  // the app sends names already percent-encoded; keep only URL-safe characters so nothing else gets in
  for (char *v : {co, st}) for (char *c = v; *c; c++) if (!isalnum((uint8_t)*c) && !strchr("%-_.~+", *c)) *c = '_';
  char q[240];
  const char *field;
  if (!co[0]) { strlcpy(q, "countries", sizeof(q)); field = "country"; }
  else if (!st[0]) { snprintf(q, sizeof(q), "states?country=%s", co); field = "state"; }
  else { snprintf(q, sizeof(q), "cities?state=%s&country=%s", st, co); field = "city"; }
  JsonDocument j(&psJson);
  char err[sizeof(iqErr)];
  int code = iqGet(q, j, err, sizeof(err));
  JsonDocument out(&psJson);
  if (code == 200) {
    JsonArray items = out["items"].to<JsonArray>();
    for (JsonObject o : j["data"].as<JsonArray>()) if (!o[field].isNull()) items.add(o[field].as<const char *>());
  } else {
    out["error"] = err;
    if (!strcmp(err, "bad_key") || !strcmp(err, "limit")) { Guard g; strlcpy(iqErr, err, sizeof(iqErr)); }
  }
  String body;
  serializeJson(out, body);
  httpd_resp_set_type(req, "application/json");
  return httpd_resp_send(req, body.c_str(), body.length());
}

// ---- OpenAQ ----
// US AQI from a PM2.5 concentration (EPA 2024 breakpoints), the inverse of pmFromAqi().
static int aqiFromPm(float pm) {
  pm = floorf(max(pm, 0.0f) * 10) / 10;
  for (int i = 1; i < 7; i++)
    if (pm <= AQ_C[i]) {
      float lo = i == 1 ? 0 : AQ_C[i - 1] + 0.1f;
      int ilo = i == 1 ? 0 : AQ_I[i - 1] + 1;
      return lroundf(ilo + (pm - lo) * (AQ_I[i] - ilo) / (AQ_C[i] - lo));
    }
  return 500;
}

// Seconds since 1970 from an ISO 8601 UTC time ("2026-12-15T07:00:00Z"), 0 if it does not parse.
static uint32_t isoUtc(const char *t) {
  int y, mo, d, h, mi, se;
  if (!t || sscanf(t, "%d-%d-%dT%d:%d:%d", &y, &mo, &d, &h, &mi, &se) != 6) return 0;
  y -= mo <= 2;  // days from civil (H. Hinnant)
  int era = (y >= 0 ? y : y - 399) / 400, yoe = y - era * 400;
  int doy = (153 * (mo + (mo > 2 ? -3 : 9)) + 2) / 5 + d - 1, doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
  long days = era * 146097L + doe - 719468;
  return days * 86400UL + h * 3600UL + mi * 60UL + se;
}

// One OpenAQ v3 call with the key in the X-API-Key header. Same error names as iqGet().
static int oaGet(const char *pathQuery, JsonDocument &j, char *err, size_t errCap) {
  char key[sizeof(oaKey)];
  { Guard g; strlcpy(key, oaKey, sizeof(key)); }
  if (!key[0]) { strlcpy(err, "no_key", errCap); return -1; }
  WiFiClientSecure tls;
  tls.setCACertBundle(crtBundleStart, crtBundleEnd - crtBundleStart);
  HTTPClient http;
  http.setTimeout(10000);
  int code = -1;
  if (http.begin(tls, String("https://api.openaq.org/v3/") + pathQuery)) {
    http.addHeader("X-API-Key", key);
    code = http.GET();
  }
  bool parsed = code == 200 && !deserializeJson(j, http.getString());
  http.end();
  if (parsed) { err[0] = 0; return 200; }
  if (code == 401 || code == 403) strlcpy(err, "bad_key", errCap);
  else if (code == 429) strlcpy(err, "limit", errCap);
  else snprintf(err, errCap, "http %d", code);
  return code;
}

// The PM2.5 sensor of an OpenAQ location (parameter 2 is pm25), 0 if it has none.
static int32_t oaPmSensor(JsonObject loc) {
  for (JsonObject sn : loc["sensors"].as<JsonArray>()) if ((sn["parameter"]["id"] | 0) == 2) return sn["id"] | 0;
  return 0;
}

// PM2.5 from the chosen OpenAQ station, or the nearest one that reported in the last 3 hours (within
// 25 km of the weather place). True when it set the reading; else IQAir or Open-Meteo stays.
static bool openaqFetch(float lat, float lon) {
  int32_t sensor;
  char name[sizeof(oaName)];
  char q[160], err[sizeof(oaErr)], provider[sizeof(aqProvider)];
  { Guard g; if (!oaKey[0]) return false; sensor = oaSensor; strlcpy(name, oaName, sizeof(name)); strlcpy(provider, oaProvider, sizeof(provider)); }
  uint32_t now = time(nullptr);
  if (!sensor) {
    JsonDocument j(&psJson);
    snprintf(q, sizeof(q), "locations?coordinates=%.4f,%.4f&radius=25000&parameters_id=2&limit=20", lat, lon);
    if (oaGet(q, j, err, sizeof(err)) != 200) { Guard g; strlcpy(oaErr, err, sizeof(oaErr)); Serial.printf("[openaq] failed: %s\n", err); return false; }
    float best = 1e9;
    for (JsonObject loc : j["results"].as<JsonArray>()) {
      uint32_t last = isoUtc(loc["datetimeLast"]["utc"] | "");
      float dist = loc["distance"] | 1e9f;
      int32_t sid = oaPmSensor(loc);
      if (!sid || !last || now - last > 3 * 3600UL || dist >= best) continue;
      best = dist; sensor = sid;
      strlcpy(name, loc["name"] | "", sizeof(name));
      strlcpy(provider, loc["provider"]["name"] | "", sizeof(provider));
    }
    if (!sensor) { Guard g; strlcpy(oaErr, "no_station", sizeof(oaErr)); Serial.println("[openaq] no station nearby"); return false; }
  }
  JsonDocument j(&psJson);
  snprintf(q, sizeof(q), "sensors/%ld", (long)sensor);
  if (oaGet(q, j, err, sizeof(err)) != 200) { Guard g; strlcpy(oaErr, err, sizeof(oaErr)); Serial.printf("[openaq] failed: %s\n", err); return false; }
  JsonObject latest = j["results"][0]["latest"];
  uint32_t at = isoUtc(latest["datetime"]["utc"] | "");
  if (latest["value"].isNull() || !at || now - at > 3 * 3600UL) { Guard g; strlcpy(oaErr, "stale", sizeof(oaErr)); Serial.println("[openaq] no recent reading"); return false; }
  float pm = latest["value"] | 0.0f;
  Guard g;
  aqPm25 = pm;
  aqAqi = aqiFromPm(pm);
  aqAt = millis() - min(now - at, 3600UL) * 1000UL;  // the age the station's reading really has
  strlcpy(aqSource, "openaq", sizeof(aqSource));
  strlcpy(aqCity, name, sizeof(aqCity));
  aqState[0] = aqCountry[0] = 0;
  strlcpy(aqProvider, provider, sizeof(aqProvider));
  oaErr[0] = 0;
  Serial.printf("[openaq] PM2.5 %.1f AQI %d (%lus old)\n", pm, aqAqi, (unsigned long)(now - at));
  return true;
}

// GET /api/openaq: OpenAQ stations with PM2.5 within 25 km of the weather place, for the app's picker.
// {"items":[{"sensor":id,"name":..,"provider":..,"dist":m,"age":s}]} or {"error":..}.
static esp_err_t openaqListHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  float lat, lon;
  { Guard g; lat = wxLat; lon = wxLon; }
  if (isnan(lat)) { httpd_resp_set_type(req, "application/json"); return httpd_resp_sendstr(req, "{\"error\":\"no_place\"}"); }
  char q[160], err[sizeof(oaErr)];
  snprintf(q, sizeof(q), "locations?coordinates=%.4f,%.4f&radius=25000&parameters_id=2&limit=50", lat, lon);
  JsonDocument j(&psJson);
  JsonDocument out(&psJson);
  if (oaGet(q, j, err, sizeof(err)) == 200) {
    uint32_t now = time(nullptr);
    JsonArray items = out["items"].to<JsonArray>();
    for (JsonObject loc : j["results"].as<JsonArray>()) {
      int32_t sid = oaPmSensor(loc);
      if (!sid) continue;
      JsonObject o = items.add<JsonObject>();
      o["sensor"] = sid;
      o["name"] = loc["name"] | "";
      o["provider"] = loc["provider"]["name"] | "";
      o["dist"] = lroundf(loc["distance"] | 0.0f);
      uint32_t last = isoUtc(loc["datetimeLast"]["utc"] | "");
      o["age"] = last && now > last ? (long)(now - last) : -1;
    }
  } else {
    out["error"] = err;
  }
  String body;
  serializeJson(out, body);
  httpd_resp_set_type(req, "application/json");
  return httpd_resp_send(req, body.c_str(), body.length());
}

static void weatherTask(void *) {
  uint32_t last = 0;
  bool have = false;
  for (;;) {
    vTaskDelay(pdMS_TO_TICKS(1000));
    if (!wxOn || WiFi.status() != WL_CONNECTED) continue;
    bool due = wxRefresh || iqRefresh || !last || millis() - last > (have ? 20 * 60000UL : 60000UL);
    iqRefresh = false;
    if (!due) continue;
    wxRefresh = false;
    last = millis();
    float lat, lon;
    char place[48];
    bool autoPlace;
    { Guard g; lat = wxLat; lon = wxLon; strlcpy(place, wxPlace, sizeof(place)); autoPlace = wxAuto; }
    if (autoPlace) {
      HTTPClient http;
      http.setTimeout(6000);
      if (http.begin("http://ip-api.com/json/?fields=status,city,lat,lon") && http.GET() == 200) {
        JsonDocument j(&psJson);
        if (!deserializeJson(j, http.getString()) && j["status"] == "success") {
          lat = j["lat"]; lon = j["lon"];
          strlcpy(place, j["city"] | "", sizeof(place));
        }
      }
      http.end();
    }
    if (isnan(lat)) { Serial.println("[wx] no place"); have = false; continue; }
    WiFiClientSecure tls;
    tls.setCACertBundle(crtBundleStart, crtBundleEnd - crtBundleStart);
    HTTPClient http;
    http.setTimeout(8000);
    char url[420];
    snprintf(url, sizeof(url), "https://api.open-meteo.com/v1/forecast?latitude=%.4f&longitude=%.4f"
             "&current=temperature_2m,relative_humidity_2m,weather_code,is_day"
             "&hourly=temperature_2m,relative_humidity_2m,weather_code,is_day&forecast_hours=%d"
             "&daily=temperature_2m_max,temperature_2m_min&forecast_days=1&timeformat=unixtime&timezone=auto",
             lat, lon, WX_HOURS);
    int code = http.begin(tls, url) ? http.GET() : -1;
    if (code == 200) {
      JsonDocument j(&psJson);
      if (!deserializeJson(j, http.getString())) {
        Guard g;
        wxTemp = j["current"]["temperature_2m"] | NAN;
        wxCode = j["current"]["weather_code"] | -1;
        wxDay = (j["current"]["is_day"] | 1) == 1;
        wxRh = j["current"]["relative_humidity_2m"] | NAN;
        wxHi = j["daily"]["temperature_2m_max"][0] | NAN;
        wxLo = j["daily"]["temperature_2m_min"][0] | NAN;
        JsonObject h = j["hourly"];
        wxHourStart = h["time"][0] | 0;
        wxHN = min((int)h["time"].size(), WX_HOURS);
        for (int i = 0; i < wxHN; i++) {
          wxHTemp[i] = h["temperature_2m"][i] | NAN;
          wxHRh[i] = h["relative_humidity_2m"][i] | 0;
          wxHCode[i] = h["weather_code"][i] | -1;
          wxHDay[i] = (h["is_day"][i] | 1) == 1;
        }
        int32_t off = j["utc_offset_seconds"] | tzOffset;
        if (off != tzOffset && off > -50400 && off < 50400) {
          tzOffset = off;
          prefs.putInt("tzoff", off);
          applyTz(off);
          Serial.printf("[time] UTC offset %ld s from the weather location\n", (long)off);
        }
        wxAt = millis();
        if (autoPlace && wxAuto) { wxLat = lat; wxLon = lon; strlcpy(wxPlace, place, sizeof(wxPlace)); }
        have = true;
        Serial.printf("[wx] %s %.1fC code %d\n", place, wxTemp, wxCode);
      }
    } else {
      Serial.printf("[wx] HTTP %d\n", code);
      have = false;
    }
    http.end();
    if (!have) continue;
    // PM2.5 outside, same place
    snprintf(url, sizeof(url), "https://air-quality-api.open-meteo.com/v1/air-quality?latitude=%.4f&longitude=%.4f"
             "&current=pm2_5,us_aqi&timezone=auto", lat, lon);
    HTTPClient aq;
    aq.setTimeout(8000);
    code = aq.begin(tls, url) ? aq.GET() : -1;
    if (code == 200) {
      JsonDocument j(&psJson);
      if (!deserializeJson(j, aq.getString()) && !j["current"]["pm2_5"].isNull()) {
        Guard g;
        aqPm25 = j["current"]["pm2_5"] | NAN;
        aqAqi = j["current"]["us_aqi"] | -1;
        aqAt = millis();
        strlcpy(aqSource, "open-meteo", sizeof(aqSource));
        aqCity[0] = aqProvider[0] = 0;
        Serial.printf("[aq] PM2.5 %.1f AQI %d\n", aqPm25, aqAqi);
      }
    } else {
      Serial.printf("[aq] HTTP %d\n", code);
    }
    aq.end();
    if (!openaqFetch(lat, lon)) iqairFetch(lat, lon);
  }
}

// ---------- history (core 0) ----------
static const char *HIST_FILE = "/history.bin";
static const uint32_t HIST_MAGIC = 0x31545348;  // "HST1"

static void histLoad() {
  File f = FFat.open(HIST_FILE, "r");
  if (!f) return;
  uint32_t magic = 0, n = 0;
  f.read((uint8_t *)&magic, 4);
  f.read((uint8_t *)&n, 4);
  if (magic == HIST_MAGIC && n <= (uint32_t)HIST_N && f.read((uint8_t *)hist, n * sizeof(HistPoint)) == n * sizeof(HistPoint)) {
    Guard g;
    histCount = n;
    histHead = n % HIST_N;
  }
  f.close();
  Serial.printf("[hist] loaded %d points\n", histCount);
}

static void histSave() {
  HistPoint *tmp = (HistPoint *)ps_malloc(sizeof(HistPoint) * HIST_N);
  if (!tmp) return;
  uint32_t n;
  {
    Guard g;
    n = histCount;
    for (uint32_t i = 0; i < n; i++) tmp[i] = hist[(histHead + HIST_N - n + i) % HIST_N];  // oldest first
  }
  File f = FFat.open("/history.tmp", "w");
  if (f) {
    f.write((const uint8_t *)&HIST_MAGIC, 4);
    f.write((const uint8_t *)&n, 4);
    f.write((const uint8_t *)tmp, n * sizeof(HistPoint));
    f.close();
    FFat.remove(HIST_FILE);
    FFat.rename("/history.tmp", HIST_FILE);  // a power cut mid-write leaves the old file
  }
  free(tmp);
}

static void historyTask(void *) {
  bool fs = FFat.begin(true);  // the first time this formats the empty FAT partition (a few seconds)
  Serial.printf("[hist] FAT %s\n", fs ? "ok" : "failed");
  hist = (HistPoint *)ps_malloc(sizeof(HistPoint) * HIST_N);
  if (!hist) vTaskDelete(nullptr);
  if (fs) histLoad();
  uint32_t lastSave = millis();
  for (;;) {
    vTaskDelay(pdMS_TO_TICKS(1000));
    time_t now = time(nullptr);
    if (now > 1700000000) {
      uint32_t slot = now / HIST_EVERY * HIST_EVERY;
      Guard g;
      uint32_t last = histCount ? hist[(histHead + HIST_N - 1) % HIST_N].t : 0;
      bool deskOk = !isnan(temperature) && millis() - sensorReadAt < 60000;
      if (slot > last && now - slot < 60 && (deskOk || wxFresh() || aqFresh())) {
        HistPoint &p = hist[histHead];
        p.t = slot;
        p.temp = deskOk ? lroundf(temperature * 10) : H_NONE;
        p.hum = deskOk ? (uint8_t)lroundf(humidity) : 255;
        p.pm = aqFresh() ? lroundf(min(aqPm25, 3000.0f) * 10) : H_NONE;
        p.outT = wxFresh() ? lroundf(wxTemp * 10) : H_NONE;
        p.outH = wxFresh() && !isnan(wxRh) ? (uint8_t)lroundf(wxRh) : 255;
        histHead = (histHead + 1) % HIST_N;
        histCount = min(histCount + 1, HIST_N);
      }
    }
    if (fs && (histSaveNow || millis() - lastSave > 30 * 60000UL)) {
      histSaveNow = false;
      lastSave = millis();
      histSave();
    }
  }
}

// ---------- Matter ----------
// Endpoints: temperature, humidity, the screen (an on/off plug) and the RGB LED (a colour light).
// Setup code: random once, kept in NVS. Vendor/product IDs are the Matter test IDs (0xFFF1/0x8000),
// so Google Home needs them registered in a Google Home Developer Console project.
// Safe mode: three crash restarts in a row (each within 2 minutes of start) skip Matter, so a Matter
// problem can never keep the hub from joining Wi-Fi and taking an update.
static void matterStart() {
  esp_reset_reason_t why = esp_reset_reason();
  bool crash = why == ESP_RST_PANIC || why == ESP_RST_INT_WDT || why == ESP_RST_TASK_WDT || why == ESP_RST_WDT;
  crashRun = crash ? prefs.getUChar("crash_run", 0) + 1 : 0;
  prefs.putUChar("crash_run", crashRun);
  if (crashRun >= 3) { Serial.println("[matter] skipped: safe mode after repeated crashes"); return; }
  if (!staConfigured || !Matter.isNetworkSupported(MATTER_NETWORK_WIFI)) return;
  Matter.selectNetwork(MATTER_NETWORK_WIFI);
  uint32_t pass = prefs.getULong("mt_pass", 0);
  uint16_t disc = prefs.getUShort("mt_disc", 0xFFFF);
  static const uint32_t BAD[] = {0, 11111111, 22222222, 33333333, 44444444, 55555555, 66666666, 77777777, 88888888, 12345678, 87654321};
  for (bool bad = true; bad;) {
    bad = pass < 1 || pass > 99999998;
    for (uint32_t b : BAD) bad |= pass == b;
    if (bad) pass = 1 + esp_random() % 99999998;
  }
  if (disc > 0xFFF) disc = esp_random() & 0xFFF;
  prefs.putULong("mt_pass", pass);
  prefs.putUShort("mt_disc", disc);
  Matter.setSetupPasscode(pass);
  Matter.setSetupDiscriminator(disc);
  Matter.setVendorName("Smart Sentinel");
  Matter.setProductName("Smart Sentinel Hub");
  Matter.setSerialNumber(WiFi.macAddress().c_str());
  Matter.setSoftwareVersionString(FW_VERSION);
  Matter.setBLEMemoryReleaseEnabled(true);  // BLE is only needed until it is added to a home
  mtTemp.begin(isnan(temperature) ? 25.0 : temperature);
  mtHum.begin(isnan(humidity) ? 50.0 : humidity);
  mtScreen.begin(screenOn);
  mtScreen.onChange([](bool on) {
    mtScreenReq = on;  // the screen is driven from loop() only
    return true;
  });
  Output &led = outputs[0];
  mtLed.begin(led.on, espRgbColorToHsvColor({led.r, led.g, led.b}));
  mtLed.onChange([](bool on, espHsvColor_t hsv) {
    if (mtSyncing) return true;
    mtLedOn = on;
    mtLedHsv = hsv;
    mtLedReq = true;
    return true;
  });
  Matter.begin();
  matterUp = Matter.isStackStarted();
  Serial.printf("[matter] %s, %s, code %s\n", matterUp ? "running" : "failed",
                Matter.isDeviceCommissioned() ? "in a home" : "not set up", Matter.getManualPairingCode().c_str());
}

// loop(): carries out what Google Home asked and tells it what changed here.
static void matterLoop() {
  if (!matterUp) return;
  if (mtScreenReq >= 0) {
    bool on = mtScreenReq;
    mtScreenReq = -1;
    Guard g;
    bool isOn = screenOn && fadeDir != -1 && morphDir != -1;
    if (on && !isOn) { wakeSrc = "google"; wakeScreen(); }
    if (!on && isOn) sleepScreen();
  }
  if (mtLedReq) {
    mtLedReq = false;
    espRgbColor_t c = espHsvColorToRgbColor(mtLedHsv);
    Guard g;
    Output &o = outputs[0];
    o.on = mtLedOn;
    o.r = c.r; o.g = c.g; o.b = c.b;
    applyOutput(o);
    saveOutputs();
  }
  static uint32_t last = 0;
  if (millis() - last < 1000) return;
  last = millis();
  // Matter names the mDNS host after the MAC; sentinel.local is kept as a second (delegated) name.
  static uint32_t aliasIp = 0;
  uint32_t ip = WiFi.status() == WL_CONNECTED ? (uint32_t)WiFi.localIP() : 0;
  if (ip && ip != aliasIp) {
    mdns_ip_addr_t a = {};
    a.addr.type = ESP_IPADDR_TYPE_V4;
    a.addr.u_addr.ip4.addr = ip;
    esp_err_t e = aliasIp ? mdns_delegate_hostname_set_address("sentinel", &a) : mdns_delegate_hostname_add("sentinel", &a);
    if (e == ESP_OK) aliasIp = ip;
  }
  if (crashRun && millis() > 120000) { crashRun = 0; prefs.putUChar("crash_run", 0); }  // stable: clear the count
  bool screen, ledOn;
  espRgbColor_t ledRgb;
  float t, h;
  {
    Guard g;
    screen = screenOn && fadeDir != -1 && morphDir != -1;
    ledOn = outputs[0].on;
    ledRgb = {outputs[0].r, outputs[0].g, outputs[0].b};
    t = temperature; h = humidity;
  }
  if (mtScreen.getOnOff() != screen) mtScreen.setOnOff(screen);
  // Changes made in the app or through the cloud link: tell Matter, colour first (HSV round trips are off by a few).
  espRgbColor_t m = mtLed.getColorRGB();
  bool colorOff = abs(m.r - ledRgb.r) > 4 || abs(m.g - ledRgb.g) > 4 || abs(m.b - ledRgb.b) > 4;
  if (colorOff || mtLed.getOnOff() != ledOn) {
    mtSyncing = true;
    if (colorOff) mtLed.setColorRGB(ledRgb);
    if (mtLed.getOnOff() != ledOn) mtLed.setOnOff(ledOn);
    mtSyncing = false;
  }
  static float sentT = NAN, sentH = NAN;
  if (!isnan(t) && !(fabsf(t - sentT) < 0.05f)) { mtTemp.setTemperature(t); sentT = t; }
  if (!isnan(h) && !(fabsf(h - sentH) < 0.5f)) { mtHum.setHumidity(h); sentH = h; }
  if (mtResetReq) { mtResetReq = false; matterLeaveAll(); }
  // Removed from the last home: restart so the commissioning window opens again.
  static bool was = Matter.isDeviceCommissioned();
  bool now = Matter.isDeviceCommissioned();
  if (was && !now) { Serial.println("[matter] removed from home, restarting"); histSaveNow = true; delay(1500); ESP.restart(); }
  was = now;
}

// ---------- Google Home cloud link (core 0) ----------
// Keeps a WebSocket (wss) open to the Cloudflare Worker in cloud/. Google Home talks to the Worker; the
// Worker sends {"id":n,"cmd":{...}} here and gets {"id":n,"state":{...}} back. The hub also sends
// {"state":{...}} when something changes, and "ping" every 30 s so the Worker knows it is online.
// The connection is outgoing, so no port forwarding and no certificate on the hub are needed.
static void cloudFillState(JsonDocument &d) {
  Guard g;
  JsonObject s = d["state"].to<JsonObject>();
  s["fw"] = FW_VERSION;
  if (!isnan(temperature)) s["t"] = roundf(temperature * 10) / 10;
  if (!isnan(humidity)) s["h"] = roundf(humidity);
  if (wxFresh()) { s["ot"] = roundf(wxTemp * 10) / 10; if (!isnan(wxRh)) s["oh"] = roundf(wxRh); }
  if (aqFresh()) s["pm"] = roundf(aqPm25 * 10) / 10;
  s["screen"] = screenOn && fadeDir != -1 && morphDir != -1;
  JsonArray outs = s["outs"].to<JsonArray>();
  for (auto &o : outputs) {
    JsonObject x = outs.add<JsonObject>();
    x["id"] = o.id; x["name"] = o.name; x["on"] = o.on;
    if (o.pin < 0) x["rgb"] = ((uint32_t)o.r << 16) | (o.g << 8) | o.b;
  }
}

// Runs one command from Google Home. Returns an error code, or nullptr when it worked.
static const char *cloudRun(JsonVariantConst cmd) {
  if (!cmd["screen"].isNull()) {
    Guard g;
    if (cmd["screen"].as<bool>()) { wakeSrc = "google"; wakeScreen(); } else sleepScreen();
    return nullptr;
  }
  JsonVariantConst o = cmd["out"];
  if (!o.isNull()) {
    Guard g;
    Output *p = findOutput(o["id"] | "");
    if (!p) return "unknown_output";
    if (!o["on"].isNull()) p->on = o["on"];
    const char *color = o["color"] | "";
    if (p->pin < 0 && strlen(color) == 7 && color[0] == '#') {
      uint32_t v = strtoul(color + 1, nullptr, 16);
      p->r = v >> 16; p->g = v >> 8; p->b = v;
    }
    applyOutput(*p);
    saveOutputs();
    return nullptr;
  }
  return "unknown_command";
}

// ---------- Remote access through the cloud link ----------
// The app reaches the hub from anywhere through the Worker, with no port forwarding: the Worker sends
// {"id":n,"http":{"m":method,"p":path,"a":token,"b":body}} and the hub answers
// {"id":n,"http":{"s":status,"t":type,"b":json}} (or "b64" for a JPEG). The hub checks the token here,
// with the same lockout as the HTTP API, then calls its own API on 127.0.0.1, so every rule of the
// handlers still applies. Only these calls are allowed: never pairing (127.0.0.1 is not "LAN"
// anyway), the Wi-Fi setup pages or the camera and OLED streams.
static bool relayAllowed(const char *m, const char *p) {
  static const char *const gets[] = {"/api/info", "/api/state", "/api/events", "/api/history", "/api/camera/snapshot", "/api/camera/control", "/api/oled", "/api/iqair", "/api/openaq"};
  static const char *const posts[] = {"/api/output", "/api/thresholds", "/api/ghome", "/api/display"};
  size_t n = strcspn(p, "?");
  auto in = [&](const char *const *list, size_t count) {
    for (size_t i = 0; i < count; i++) if (strlen(list[i]) == n && !strncmp(p, list[i], n)) return true;
    return false;
  };
  if (!strcmp(m, "GET")) return in(gets, sizeof(gets) / sizeof(gets[0]));
  if (!strcmp(m, "POST")) return in(posts, sizeof(posts) / sizeof(posts[0]));
  return false;
}

// 0 when the token is one of the paired phones', else 401, or 429 while the API is locked.
static int relayAuth(const char *tok) {
  Guard g;
  if ((int32_t)(lockedUntil - millis()) > 0) return 429;
  if (tok[0]) for (auto &t : tokens) if (t.length() && t == tok) return 0;
  if (millis() - badAuthWindow > 60000) { badAuthWindow = millis(); badAuthCount = 0; }
  if (++badAuthCount > 20) { lockedUntil = millis() + 60000; badAuthCount = 0; addEvent("auth_lock", true, 20); }
  return 401;
}

// Collects a response body in PSRAM (a week of history is ~70 KB).
struct PsBuf : public Stream {  // HTTPClient::writeToStream wants a Stream; only writing is used
  int available() override { return 0; }
  int read() override { return -1; }
  int peek() override { return -1; }
  uint8_t *d = nullptr;
  size_t n = 0, cap = 0;
  bool full = false;
  size_t write(uint8_t c) override { return write(&c, 1); }
  size_t write(const uint8_t *s, size_t l) override {
    if (n + l > cap) {
      size_t nc = max(cap * 2, n + l + 4096);
      uint8_t *q = nc <= 256 * 1024 ? (uint8_t *)ps_realloc(d, nc) : nullptr;
      if (!q) { full = true; return 0; }
      d = q; cap = nc;
    }
    memcpy(d + n, s, l);
    n += l;
    return l;
  }
  ~PsBuf() { free(d); }
};

static String relayHttp(JsonVariantConst id, JsonVariantConst h) {
  const char *m = h["m"] | "GET", *p = h["p"] | "", *a = h["a"] | "", *b = h["b"] | "";
  JsonDocument out(&psJson);
  out["id"] = id;
  JsonObject r = out["http"].to<JsonObject>();
  auto fail = [&](int status, const char *err) {
    r["s"] = status;
    r["b"] = String("{\"error\":\"") + err + "\"}";
    String s;
    serializeJson(out, s);
    return s;
  };
  if (!relayAllowed(m, p)) return fail(403, "not_remote");
  if (int st = relayAuth(a)) return fail(st, st == 429 ? "locked" : "unauthorized");

  WiFiClient c;
  HTTPClient http;
  http.setTimeout(12000);
  if (!http.begin(c, "127.0.0.1", 80, p)) return fail(502, "relay");
  http.addHeader("Authorization", String("Bearer ") + a);
  const char *keys[] = {"Content-Type"};
  http.collectHeaders(keys, 1);
  int code;
  if (!strcmp(m, "POST")) {
    http.addHeader("Content-Type", "application/json");
    code = http.POST((uint8_t *)b, strlen(b));
  } else {
    code = http.GET();
  }
  if (code <= 0) { http.end(); return fail(502, "relay"); }
  String type = http.header("Content-Type");
  PsBuf body;
  http.writeToStream(&body);
  http.end();
  if (body.full) return fail(502, "too_large");

  r["s"] = code;
  r["t"] = type;
  String s;
  if (type.startsWith("image/")) {
    size_t need = 0;
    mbedtls_base64_encode(nullptr, 0, &need, body.d, body.n);
    char *enc = (char *)ps_malloc(need + 1);
    if (!enc) return fail(502, "memory");
    mbedtls_base64_encode((unsigned char *)enc, need, &need, body.d, body.n);
    enc[need] = 0;
    r["b64"] = (const char *)enc;
    serializeJson(out, s);
    free(enc);
  } else {
    if (body.n) r["b"] = serialized((const char *)body.d, body.n);
    else r["b"] = "{}";
    serializeJson(out, s);
  }
  return s;
}

static bool cloudSend(esp_transport_handle_t ws, const String &s) {
  return esp_transport_ws_send_raw(ws, (ws_transport_opcodes_t)(WS_TRANSPORT_OPCODES_TEXT | WS_TRANSPORT_OPCODES_FIN), s.c_str(), s.length(), 5000) >= 0;
}

static void cloudTask(void *) {
  static char buf[4096];  // requests from the Worker are small (POST bodies are at most 2 KB)
  uint32_t backoff = 5000;
  for (;;) {
    if (WiFi.status() != WL_CONNECTED || time(nullptr) < 1700000000) { vTaskDelay(pdMS_TO_TICKS(2000)); continue; }  // TLS needs the clock
    esp_transport_handle_t ssl = esp_transport_ssl_init();
    esp_transport_ssl_crt_bundle_attach(ssl, esp_crt_bundle_attach);
    esp_transport_handle_t ws = esp_transport_ws_init(ssl);
    esp_transport_ws_set_path(ws, "/hub");
    String hdr = String("Authorization: Bearer ") + SENTINEL_CLOUD_KEY + "\r\n";
    esp_transport_ws_set_headers(ws, hdr.c_str());
    if (esp_transport_connect(ws, SENTINEL_CLOUD_HOST, 443, 15000) >= 0) {
      Serial.println("[cloud] connected");
      cloudUp = true;
      backoff = 5000;
      String last;
      uint32_t stateAt = 0, pingAt = millis(), heardAt = millis();
      for (;;) {
        int n = esp_transport_read(ws, buf, sizeof(buf) - 1, 500);
        if (n < 0) break;
        if (n > 0) {
          heardAt = millis();
          ws_transport_opcodes_t op = esp_transport_ws_get_read_opcode(ws);
          if (op == WS_TRANSPORT_OPCODES_CLOSE) break;
          if (op == WS_TRANSPORT_OPCODES_TEXT && strncmp(buf, "pong", n)) {
            buf[n] = 0;
            JsonDocument in(&psJson);
            if (!deserializeJson(in, buf) && in["id"].is<int>() && in["http"].is<JsonObjectConst>()) {
              String s = relayHttp(in["id"], in["http"]);
              if (!cloudSend(ws, s)) break;
            } else if (in["id"].is<int>()) {
              const char *err = cloudRun(in["cmd"]);
              JsonDocument out(&psJson);
              out["id"] = in["id"];
              if (err) out["error"] = err;
              cloudFillState(out);
              String s;
              serializeJson(out, s);
              if (!cloudSend(ws, s)) break;
            }
          }
        }
        uint32_t now = millis();
        if (now - pingAt >= 30000) { pingAt = now; if (!cloudSend(ws, "ping")) break; }
        if (now - heardAt > 75000) { Serial.println("[cloud] no answer, reconnecting"); break; }
        if (now - stateAt >= 5000) {  // send the state when it changed, at most every 5 s
          stateAt = now;
          JsonDocument d(&psJson);
          cloudFillState(d);
          String s;
          serializeJson(d, s);
          if (s != last) { if (!cloudSend(ws, s)) break; last = s; }
        }
      }
      cloudUp = false;
      Serial.println("[cloud] disconnected");
    } else {
      Serial.println("[cloud] connect failed");
    }
    esp_transport_close(ws);
    esp_transport_destroy(ws);
    esp_transport_destroy(ssl);
    vTaskDelay(pdMS_TO_TICKS(backoff));
    backoff = min<uint32_t>(backoff * 2, 300000);
  }
}

// mbedTLS puts its 16 KB record buffers in internal RAM by default. Big blocks go to PSRAM instead,
// so the cloud link, HTTPS server and weather fetches leave internal RAM for Wi-Fi and Matter.
static void *tlsCalloc(size_t n, size_t size) {
  void *p = heap_caps_calloc(n, size, MALLOC_CAP_SPIRAM);  // every size: internal RAM is short
  if (!p) p = heap_caps_calloc(n, size, MALLOC_CAP_INTERNAL | MALLOC_CAP_8BIT);
  if (!p) p = heap_caps_calloc(n, size, MALLOC_CAP_DEFAULT);
  return p;
}
static void tlsFree(void *p) { heap_caps_free(p); }

// ---------- camera watch task (core 0) ----------
// Asks the camera for its status every 5 s. A slow or missing camera can take seconds to time out,
// so this runs beside the network stack on core 0 and never holds up the screen and sensors on core 1.
static void camWatchTask(void *) {
  for (;;) {
    vTaskDelay(pdMS_TO_TICKS(5000));
    String r = camGet("/status");
    // Frames still arriving also prove the camera is alive, even if one status request timed out.
    static uint32_t lastSeq = 0;
    bool streaming = frameSeq != lastSeq;
    lastSeq = frameSeq;
    bool online = r.length() > 0 || streaming;
    if (suspended || (resumeAt && millis() - resumeAt < 60000 && !online)) continue;
    {
      Guard g;
      if (online) strlcpy(camInfo, r.c_str(), sizeof(camInfo));
      if (online != camOnline) Serial.printf("[cam] %s\n", online ? "online" : "offline");
      camOnline = online;
    }
    // Only raise "camera offline" after the camera has been seen once, so a hub without a camera stays quiet.
    static bool everSeen = false;
    everSeen |= online;
    Guard g;
    if (everSeen) updateAlert(A_CAMERA, !online, "camera_offline", 0);
  }
}

void setup() {
  // Blocks of 1 KB and up come from PSRAM (the core's default is 4 KB): internal RAM is what Wi-Fi, TLS
  // handshakes and Matter run out of first. Drivers that
  // need internal or DMA memory ask for it explicitly, so they are not affected.
  heap_caps_malloc_extmem_enable(1024);
  Serial.begin(115200);
  Serial.setTxTimeoutMs(0);  // USB CDC: drop log output instead of blocking when no PC is reading
  Serial0.begin(115200);     // UART0 pins: a USB-serial adapter can send commands and read [ui]/[power] lines
  stateLock = xSemaphoreCreateRecursiveMutex();
  mbedtls_platform_set_calloc_free(tlsCalloc, tlsFree);  // before anything uses TLS
  delay(300);
  Serial.printf("\n[sentinel-hub] fw %s\n", FW_VERSION);

  prefs.begin("sentinel");
  ghome = (GHomeDevice *)ps_calloc(GH_MAX, sizeof(GHomeDevice));
  aliasPrefs.begin("alias");
  strlcpy(staSsid, prefs.getString("ssid", "").c_str(), sizeof(staSsid));
  strlcpy(staPass, prefs.getString("pass", "").c_str(), sizeof(staPass));
  staConfigured = staSsid[0] != 0;
  for (int i = 0; i < 4; i++) tokens[i] = prefs.getString((String("tok") + i).c_str(), "");
  thr.tempHigh = prefs.getFloat("t_hi", thr.tempHigh);
  thr.tempLow = prefs.getFloat("t_lo", thr.tempLow);
  thr.humHigh = prefs.getFloat("h_hi", thr.humHigh);
  thr.humLow = prefs.getFloat("h_lo", thr.humLow);
  thr.enabled = prefs.getBool("t_en", thr.enabled);
  thr.light = prefs.getBool("t_light", thr.light);
  pageSeconds = prefs.getUShort("page_s", pageSeconds);
  sleepSeconds = prefs.getUShort("sleep_s", sleepSeconds);
  powerHoldS = constrain(prefs.getUChar("pw_hold", powerHoldS), 1, 10);
  powerConfirmS = constrain(prefs.getUChar("pw_conf", powerConfirmS), 1, 10);
  powerTofMm = constrain(prefs.getUShort("pw_tof", powerTofMm), 50, 500);
  wakeMm = prefs.getUShort("wake_mm", wakeMm);
  handOffSeconds = prefs.getUChar("hand_s", handOffSeconds);
  showSeconds = prefs.getBool("secs", showSeconds);
  wakeToMain = prefs.getBool("wake_main", wakeToMain);
  pixelShift = prefs.getBool("shift", pixelShift);
  tofFrom = prefs.getUShort("tof_from", tofFrom);
  tofTo = prefs.getUShort("tof_to", tofTo);
  wxOn = prefs.getBool("wx_on", wxOn);
  strlcpy(iqKey, prefs.getString("iq_key", "").c_str(), sizeof(iqKey));
  strlcpy(iqCountry, prefs.getString("iq_co", "").c_str(), sizeof(iqCountry));
  strlcpy(iqState, prefs.getString("iq_st", "").c_str(), sizeof(iqState));
  strlcpy(iqCity, prefs.getString("iq_ci", "").c_str(), sizeof(iqCity));
  strlcpy(oaKey, prefs.getString("oa_key", "").c_str(), sizeof(oaKey));
  oaSensor = prefs.getInt("oa_sen", 0);
  strlcpy(oaName, prefs.getString("oa_name", "").c_str(), sizeof(oaName));
  strlcpy(oaProvider, prefs.getString("oa_prov", "").c_str(), sizeof(oaProvider));
  wxAuto = prefs.getBool("wx_auto", wxAuto);
  if (!wxAuto) {
    wxLat = prefs.getFloat("wx_lat", NAN); wxLon = prefs.getFloat("wx_lon", NAN);
    strlcpy(wxPlace, prefs.getString("wx_place", "").c_str(), sizeof(wxPlace));
  }
  autoBright = prefs.getBool("auto_b", autoBright);
  manualBright = prefs.getUChar("man_b", manualBright);
  tapEnabled = prefs.getBool("tap", tapEnabled);
  aodEnabled = prefs.getBool("aod", aodEnabled);
  aodItems = prefs.getUChar("aod_items", aodItems);
  aodFrom = prefs.getUShort("aod_from", aodFrom);
  aodTo = prefs.getUShort("aod_to", aodTo);
  aodSeconds = prefs.getUShort("aod_s", aodSeconds);
  calCount = min((int)(prefs.getBytesLength("cal") / sizeof(CalPoint)), 20);
  if (calCount) prefs.getBytes("cal", cal, calCount * sizeof(CalPoint));
  uint32_t rgb = prefs.getUInt("led_rgb", 0xFFFFFF);
  outputs[0].r = rgb >> 16; outputs[0].g = rgb >> 8; outputs[0].b = rgb;
  for (auto &o : outputs) {
    o.on = prefs.getBool((String("o_") + o.id).c_str(), false);
    if (o.pin >= 0) pinMode(o.pin, OUTPUT);
    applyOutput(o);
  }

  // Frame buffers: PSRAM when the module has it, otherwise internal RAM.
  for (auto &f : frames) f.data = (uint8_t *)(psramFound() ? ps_malloc(FRAME_MAX) : malloc(FRAME_MAX));

  rtc_gpio_deinit(GPIO_NUM_0);  // "Off" left GPIO0 as an RTC pin (wake-up source); make it a normal GPIO again
  pinMode(PIN_BOOT, INPUT_PULLUP);
  bootIgnore = esp_sleep_get_wakeup_cause() == ESP_SLEEP_WAKEUP_EXT0;  // BOOT turned the hub back on
  Wire.begin(PIN_SDA, PIN_SCL);
  Wire.beginTransmission(0x3C);
  oledOk = Wire.endTransmission() == 0;
  if (oledOk) {
    oled.setI2CAddress(0x3C << 1);
    oled.begin();
    oled.enableUTF8Print();
  }
  Serial.printf("[oled] %s\n", oledOk ? "found at 0x3C" : "not found");
  tofDev.setTimeout(100);
  tofOk = tofDev.init();
  if (tofOk) {
    tofDev.setSignalRateLimit(0.1);            // hands are weak reflectors
    tofDev.setMeasurementTimingBudget(66000);  // ~15 readings a second, steadier than the default
    tofDev.startContinuous(0);
  }
  Serial.printf("[tof] %s\n", tofOk ? "VL53L0X found at 0x29" : "not found");
  screenWakeAt = millis();
  pinMode(PIN_DHT, INPUT_PULLUP);
  analogSetPinAttenuation(PIN_LIGHT, ADC_11db);

  uint8_t mac[6];
  WiFi.macAddress(mac);
  snprintf(apSsid, sizeof(apSsid), "SmartSentinel-%02X%02X", mac[4], mac[5]);
  WiFi.mode(WIFI_AP_STA);
  WiFi.setSleep(false);
  WiFi.enableIPv6(true);  // Matter talks over IPv6
  WiFi.softAPConfig(AP_IP, AP_IP, AP_MASK);
  WiFi.softAP(apSsid, SENTINEL_AP_PASS, 1, 0, 4);
  Serial.printf("[ap] %s on %s\n", apSsid, AP_IP.toString().c_str());
  if (staConfigured) {
    WiFi.setAutoReconnect(true);
    WiFi.begin(staSsid, staPass);
    Serial.printf("[wifi] joining %s\n", staSsid);
  } else {
    Serial.println("[wifi] no home network yet: join the hub AP and open http://192.168.4.1, or type: wifi <ssid> <password>");
  }
  configTime(0, 0, "pool.ntp.org", "time.google.com");  // only works with internet
  tzOffset = prefs.getInt("tzoff", tzOffset);  // last offset learnt from the weather location (default UTC+7)
  applyTz(tzOffset);
  // Firmware updates over the home network (arduino-cli upload -p <hub ip>), password = SENTINEL_OTA_PASS.
  // The OTA port (3232) is never forwarded on the router, so this stays inside the LAN.
  ArduinoOTA.setHostname("smartsentinel");
  ArduinoOTA.setPassword(SENTINEL_OTA_PASS);  // its own secret: the camera board never holds it
  ArduinoOTA.onStart([] { histSaveNow = true; Guard g; wakeSrc = "ota"; wakeScreen(); oled.clearBuffer(); oled.setFont(u8g2_font_6x12_tr); oled.drawStr(16, 36, "Updating..."); oledShow(); });
  ArduinoOTA.begin();
  xTaskCreatePinnedToCore(weatherTask, "weather", 12288, nullptr, 1, nullptr, 0);
  xTaskCreatePinnedToCore(camWatchTask, "cam_watch", 6144, nullptr, 2, nullptr, 0);
  xTaskCreatePinnedToCore(historyTask, "history", 6144, nullptr, 1, nullptr, 0);
  if (SENTINEL_CLOUD_HOST[0]) xTaskCreatePinnedToCore(cloudTask, "cloud", 10240, nullptr, 2, nullptr, 0);
  oled.setBusClock(800000);  // a full frame in ~13 ms instead of ~25 ms

  MDNS.begin("sentinel");
  MDNS.addService("sentinel", "tcp", 80);
  MDNS.addServiceTxt("sentinel", "tcp", "fw", FW_VERSION);
  startHttp();
  matterStart();
  if (tokens[0].length() == 0) startPairing();  // never paired: show a code straight away
}

void loop() {
  static uint32_t lastOled = 0, bootDown = 0, lastWifiLog = 0;
  static bool wasConnected = false;
  uint32_t now = millis();
  static uint32_t lastPass = 0, loopWindow = 0;
  if (lastPass) loopMaxMs = max(loopMaxMs, now - lastPass);
  lastPass = now;
  if (now - loopWindow > 10000) { loopWindow = now; loopMaxShown = loopMaxMs; loopMaxMs = 0; }

  // DHT11 every 2 s: pull the line low now, read the answer 20 ms later (no 20 ms stall).
  if (!dhtPending && now - lastSensor > 2000) { lastSensor = now; dhtStart(); dhtPending = true; }
  else if (dhtPending && now - lastSensor >= 20) { dhtPending = false; readSensor(); }

  bool connected = WiFi.status() == WL_CONNECTED;
  if (connected != wasConnected) {
    wasConnected = connected;
    if (connected) Serial.printf("[wifi] connected %s ip %s ch %d\n", staSsid, WiFi.localIP().toString().c_str(), WiFi.channel());
    else Serial.println("[wifi] disconnected");
  }
  if (staConfigured && !connected && now - lastWifiLog > 30000) { lastWifiLog = now; WiFi.reconnect(); }

  // BOOT: a short press shows the next screen page; holding it for one second shows a pairing code.
  static bool bootLong = false;
  if (bootIgnore) { if (digitalRead(PIN_BOOT) == HIGH) bootIgnore = false; }
  else if (digitalRead(PIN_BOOT) == LOW) {
    if (!bootDown) { bootDown = now; bootLong = false; }
    else if (!bootLong && now - bootDown > 1000) { bootLong = true; if (!pairingActive()) startPairing(); }
  } else {
    if (bootDown && !bootLong && now - bootDown > 40) {  // 40 ms debounce
      Guard g;
      userPress();
    }
    bootDown = 0;
  }

  // The RGB LED doubles as an alert light while it is not switched on by the user.
  static bool alertLit = false;
  {
    Guard g;
    bool want = activeAlerts && thr.light && !outputs[0].on && (now / 500) % 2;
    if (want != alertLit) {
      alertLit = want;
      if (!outputs[0].on) rgbLedWrite(PIN_RGB_LED, want ? 40 : 0, 0, 0);
    }
  }

  // ToF: three strong readings in a row closer than wakeMm wake the screen (stray ones do not);
// a hand held there for handOffSeconds turns it off.
  static uint32_t lastTof = 0;
  static uint8_t nearCount = 0;
  if (tofOk && !morphDir && now - lastTof > 30) {
    lastTof = now;
    Guard g;
    Wire.setClock(400000);  // the distance sensor is a 400 kHz device; the OLED runs at 800 kHz
    if (tofDev.readReg(0x13) & 0x07) {  // a new reading is ready
      int mm = tofDev.readRangeContinuousMillimeters();
      uint8_t st = (tofDev.readReg(0x14) >> 3) & 0x0F;
      bool valid = !tofDev.timeoutOccurred() && st == 11 && mm < 8000;
      if (uiMode == UI_DEV) {
        tofRawMm = mm; tofSt = st;
        tofSig = tofDev.readReg16Bit(0x14 + 6) / 128.0f;
        tofAmb = tofDev.readReg16Bit(0x14 + 8) / 128.0f;
      }
      tofMm = valid ? mm : -1;
      // Weak echoes (signal under 0.5 MCPS) give phantom short ranges now and then with nothing there;
      // a hand 10 cm away returns several MCPS.
      float sig = valid ? tofDev.readReg16Bit(0x14 + 6) / 128.0f : 0;
      bool near = valid && mm < wakeMm && sig >= 0.5f;
      nearCount = near ? min(nearCount + 1, 10) : 0;
      // A hand that stays near (gaps under 0.3 s allowed) for handOffSeconds turns a screen that was
      // already on when it arrived off; it must then go away before the sensor can wake the screen again.
      // Readings drop out (no valid range) while a hand is very close, so only two valid far readings
      // in a row, or 0.4 s without a near one, end the streak.
      static uint32_t nearSince = 0, lastNear = 0;
      static bool handStartedOn = false, handLatch = false, streak = false;
      static uint8_t farCount = 0;
      farCount = valid && !near ? min(farCount + 1, 10) : 0;
      if (near) {
        if (!streak) { streak = true; nearSince = now; handStartedOn = screenOn && !screenAsleep(); }
        lastNear = now;
      } else if (farCount >= 2 || now - lastNear > 400) streak = false;  // was 1 s: felt like a hand stayed
      // The power menu's own distance: the same strong-echo rule, ended 0.4 s after the last near reading.
      {
        static uint32_t pwLastNear = 0;
        bool pn = valid && mm < powerTofMm && sig >= 0.5f;
        if (pn) { if (!pwNear) pwNearSince = now; pwNear = true; pwLastNear = now; }
        else if (now - pwLastNear > 400) pwNear = false;
      }
      if (streak && !tofNear) tofNearSince = now;
      tofNear = streak;
      if (handLatch) { if (!streak) handLatch = false; }
      else if (streak && handOffSeconds && handStartedOn && uiMode != UI_POWER && now - nearSince >= handOffSeconds * 1000UL) {
        handLatch = true;
        Serial.println("[tof] hand held: screen off");
        goAod();
      } else if (nearCount >= 3 && (screenOn || inHours(tofFrom, tofTo))) {
        wakeSrc = "tof";
        snprintf(wakeDetail, sizeof(wakeDetail), "%dmm sig%.1f", mm, sig);
        wakeScreen();
      }
    }
  }

  {
    Guard g;
    if (cmdWaiting && now - cmdAt > CMD_TIMEOUT_MS) {  // the app never picked up a device switch
      cmdWaiting = false;
      cmdStatus = CS_FAILED;
      strlcpy(cmdLine1, "Phone didn't answer", sizeof(cmdLine1));
      cmdDoneAt = now;
    }
  }

  // Light sensor five times a second; screen brightness (with the wake/sleep fade) every 15 ms.
  static uint32_t lastLight = 0, lastBright = 0;
  // Light-sensor gestures, sampled every 20 ms. A finger on the sensor makes the reading jump far
  // from the room level (lightAvg). Under 0.7 s it is a tap (taps under 0.35 s apart are counted together, up to 7);
  // longer is a hold. Readings while covered do not move lightAvg, and a change that lasts longer than
  // 3 s (room light switched; 60 s while editing a value) becomes the new room level.
  static bool covered = false, holdFired = false;
  static uint32_t coverStart = 0, holdRepeatAt = 0, lastRelease = 0;
  static uint8_t tapCount = 0;
  int lightNow = now - lastLight >= 20 ? lightRead() : -1;
  if (lightNow >= 0) {
    lastLight = now;
    int raw = lightNow;
    lightRaw = raw;
    Guard g;
    if (lightAvg < 0) lightAvg = raw;
    bool c = fabsf(raw - lightAvg) > max(lightAvg * 0.5f, 250.0f);
    if ((int32_t)(lightQuietUntil - now) > 0) {  // a switched lamp, not a finger
      if (c) { lightAvg = raw; }
      covered = false; holdFired = false; tapCount = 0; lightHeld = false;
    }
    else if (lightMute && c) { lightHeld = false; }  // the finger that woke the hub from suspend: not a gesture
    else {
    lightMute = false;
    // A hold must outlast the power menu's timings before it counts as a room-light change.
    uint32_t rebase = uiMode == UI_EDIT ? 60000 : max(3000UL, (max(powerHoldS, powerConfirmS) + 2) * 1000UL);
    if (c && !covered) { covered = true; coverStart = now; holdFired = false; }
    else if (!c && covered) {
      covered = false;
      uint32_t held = now - coverStart;
      if (tapEnabled && !holdFired && held >= 40 && held < 700) { tapCount++; lastRelease = now; }
    } else if (c && covered) {
      uint32_t held = now - coverStart;
      if (held > rebase) { covered = false; holdFired = false; lightAvg = raw; tapCount = 0; }
      else if (tapEnabled && !holdFired && held >= 700) { holdFired = true; tapCount = 0; holdRepeatAt = now; wakeSrc = "light-hold"; snprintf(wakeDetail, sizeof(wakeDetail), "raw%d avg%d", raw, (int)lightAvg); onHold(true); }
      else if (holdFired && now - holdRepeatAt >= 500) { holdRepeatAt = now; onHold(false); }
    }
    if (!covered) lightAvg = lightAvg * 0.97f + raw * 0.03f;
    if (tapCount && !covered && (tapCount >= 7 || now - lastRelease > 350)) { wakeSrc = "light"; snprintf(wakeDetail, sizeof(wakeDetail), "x%d avg%d", tapCount, (int)lightAvg); onTaps(min((int)tapCount, 7)); tapCount = 0; }
    lightHeld = covered && holdFired;
    }
  }
  if (serialHoldUntil) {  // a "hold" typed on the serial port: same messages as the app's held button
    uint32_t t = millis();
    if ((int32_t)(serialHoldUntil - t) <= 0) { serialHoldUntil = 0; appHoldAt = 0; Serial0.println("[ui] hold end"); }
    else if (!serialHoldAt || t - serialHoldAt >= 500) {
      Guard g;
      bool first = !serialHoldAt;
      serialHoldAt = t;
      appHoldAt = t | 1;
      if (first) wakeSrc = "serial";
      onHold(first);
    }
  }
  { Guard g; powerTick(now); }
  if (pwDo >= 0) { int a = pwDo; pwDo = -1; powerRun(a); }  // outside the lock: it may sleep
  if (now - lastBright >= 15) {
    lastBright = now;
    Guard g;
    if (previewBright >= 0 && (int32_t)(now - previewUntil) > 0) previewBright = -1;
    bool editingBright = uiMode == UI_EDIT && menuIndex == 1;
    uint8_t want = previewBright >= 0 ? previewBright : (autoBright && !editingBright) ? calBrightness(lightAvg) : manualBright;
    if (aodActive && ((aodSeconds && millis() - aodAt > aodSeconds * 1000UL) || !aodAllowedNow())) {
      aodActive = false;
      if (oledOk) oledPower(1);
    }
    if (morphDir) {
      uint8_t v = (uint8_t)lroundf(want * (1 - morphT));
      if (oledOk && v != curBright) { curBright = v; oledContrast(v); }
    } else if (fadeDir) {
      float t = min(1.0f, (millis() - fadeStart) / float(fadeDir > 0 ? FADE_IN_MS : FADE_OUT_MS));
      float e = fadeDir > 0 ? 1 - powf(1 - t, 3) : powf(1 - t, 3);  // ease-out cubic in, ease-in cubic out
      uint8_t v = (uint8_t)lroundf(want * e);
      if (oledOk && v != curBright) { curBright = v; oledContrast(v); }
      if (t >= 1) {
        if (fadeDir < 0) {
          screenOn = false;
          menuExit();
          aodForced = aodForce;
          aodForce = false;
          aodActive = aodEnabled && (aodForced || aodAllowedNow());
          aodAt = millis();
          if (oledOk) { if (aodActive) oledContrast(0); else oledPower(1); }
          curBright = 0;
        }
        fadeDir = 0;
      }
    } else if (screenOn && oledOk && abs((int)want - (int)curBright) >= 2) {
      curBright = want;
      oledContrast(want);
    }
    if (screenOn && sleepSeconds && previewBright < 0 && !pairingActive() && staConfigured && uiMode != UI_DEV &&
        (int32_t)(millis() - screenWakeAt) > (int32_t)(sleepSeconds * 1000UL)) sleepScreen();  // screenWakeAt can be newer than `now`
  }

  static uint32_t lastMorph = 0;
  if (morphDir && millis() - lastMorph >= 15) { lastMorph = millis(); Guard g; if (morphDir) morphStep(); }
  if (uiDirty || now - lastOled > (secAnimating() || sliding || uiMode == UI_POWER || uiMode == UI_GHOME ? 20u : 250u)) { uiDirty = false; lastOled = now; drawOled(); }

  if (crashRun && !matterUp && millis() > 120000) { crashRun = 0; prefs.putUChar("crash_run", 0); }
  matterLoop();
  ArduinoOTA.handle();
  if (Serial.available()) { con = &Serial; serialCommand(Serial.readStringUntil('\n')); }
  if (Serial0.available()) { con = &Serial0; serialCommand(Serial0.readStringUntil('\n')); con = &Serial; }
  delay(2);
}
