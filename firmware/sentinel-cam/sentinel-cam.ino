// Smart Sentinel — camera node (ESP32-CAM, AI-Thinker layout, OV3660 sensor)
//
// The camera never talks to the phone directly. It joins the hub's own Wi-Fi
// ("SmartSentinel-XXXX", WPA2) with a fixed address, and serves JPEG frames to the hub only.
// Every request must carry the shared key in the X-Sentinel-Key header.
//
//   GET  /status          JSON: sensor, resolution, quality, uptime, RSSI, light
//   GET  /capture         one JPEG frame
//   GET  /stream          MJPEG stream (multipart/x-mixed-replace, boundary "sentinelframe")
//   GET  /control?res=vga&quality=12&vflip=0&hmirror=0&light=0
//
// Board: "AI Thinker ESP32-CAM" (esp32:esp32:esp32cam).

#include <WiFi.h>
#include "esp_camera.h"
#include "esp_http_server.h"
#include "secrets.h"

static const char *FW_VERSION = "1.0.0";

// Hub link (the hub runs its access point on 192.168.4.1).
static const IPAddress CAM_IP(192, 168, 4, 2), HUB_IP(192, 168, 4, 1), NETMASK(255, 255, 255, 0);

// AI-Thinker ESP32-CAM camera pins.
#define PWDN_GPIO_NUM 32
#define RESET_GPIO_NUM -1
#define XCLK_GPIO_NUM 0
#define SIOD_GPIO_NUM 26
#define SIOC_GPIO_NUM 27
#define Y9_GPIO_NUM 35
#define Y8_GPIO_NUM 34
#define Y7_GPIO_NUM 39
#define Y6_GPIO_NUM 36
#define Y5_GPIO_NUM 21
#define Y4_GPIO_NUM 19
#define Y3_GPIO_NUM 18
#define Y2_GPIO_NUM 5
#define VSYNC_GPIO_NUM 25
#define HREF_GPIO_NUM 23
#define PCLK_GPIO_NUM 22
#define LIGHT_GPIO 4  // white "flash" LED on the AI-Thinker board

static httpd_handle_t server = nullptr;
static httpd_handle_t streamServer = nullptr;
static bool cameraOk = false;
static bool lightOn = false;
static char ssid[40];

#define PART_BOUNDARY "sentinelframe"
static const char *STREAM_TYPE = "multipart/x-mixed-replace;boundary=" PART_BOUNDARY;
static const char *STREAM_SEP = "\r\n--" PART_BOUNDARY "\r\n";
static const char *PART_HDR = "Content-Type: image/jpeg\r\nContent-Length: %u\r\n\r\n";

// ---------- camera ----------

static bool startCamera() {
  camera_config_t c = {};
  c.ledc_channel = LEDC_CHANNEL_0;
  c.ledc_timer = LEDC_TIMER_0;
  c.pin_d0 = Y2_GPIO_NUM; c.pin_d1 = Y3_GPIO_NUM; c.pin_d2 = Y4_GPIO_NUM; c.pin_d3 = Y5_GPIO_NUM;
  c.pin_d4 = Y6_GPIO_NUM; c.pin_d5 = Y7_GPIO_NUM; c.pin_d6 = Y8_GPIO_NUM; c.pin_d7 = Y9_GPIO_NUM;
  c.pin_xclk = XCLK_GPIO_NUM; c.pin_pclk = PCLK_GPIO_NUM; c.pin_vsync = VSYNC_GPIO_NUM; c.pin_href = HREF_GPIO_NUM;
  c.pin_sccb_sda = SIOD_GPIO_NUM; c.pin_sccb_scl = SIOC_GPIO_NUM;
  c.pin_pwdn = PWDN_GPIO_NUM; c.pin_reset = RESET_GPIO_NUM;
  c.xclk_freq_hz = 20000000;
  c.pixel_format = PIXFORMAT_JPEG;
  c.grab_mode = CAMERA_GRAB_LATEST;  // always hand out the newest frame, never a stale one
  if (psramFound()) {
    c.frame_size = FRAMESIZE_VGA;
    c.jpeg_quality = 12;
    c.fb_count = 2;
    c.fb_location = CAMERA_FB_IN_PSRAM;
  } else {
    c.frame_size = FRAMESIZE_QVGA;
    c.jpeg_quality = 14;
    c.fb_count = 1;
    c.fb_location = CAMERA_FB_IN_DRAM;
  }
  esp_err_t err = esp_camera_init(&c);
  if (err != ESP_OK) {
    Serial.printf("[cam] init failed 0x%x\n", err);
    return false;
  }
  sensor_t *s = esp_camera_sensor_get();
  Serial.printf("[cam] sensor PID 0x%x%s\n", s->id.PID, s->id.PID == OV3660_PID ? " (OV3660)" : "");
  if (s->id.PID == OV3660_PID) {
    // Espressif's own defaults for the OV3660 on this board: the image comes out upside down and dull.
    s->set_vflip(s, 1);
    s->set_brightness(s, 1);
    s->set_saturation(s, -2);
  }
  return true;
}

// ---------- HTTP ----------

static bool authorized(httpd_req_t *req) {
  char key[64];
  if (httpd_req_get_hdr_value_str(req, "X-Sentinel-Key", key, sizeof(key)) == ESP_OK && strcmp(key, SENTINEL_CAM_KEY) == 0) return true;
  httpd_resp_set_status(req, "401 Unauthorized");
  httpd_resp_sendstr(req, "unauthorized");
  return false;
}

static const char *frameSizeName(framesize_t f) {
  switch (f) {
    case FRAMESIZE_QVGA: return "qvga";
    case FRAMESIZE_VGA: return "vga";
    case FRAMESIZE_SVGA: return "svga";
    case FRAMESIZE_XGA: return "xga";
    case FRAMESIZE_HD: return "hd";
    default: return "other";
  }
}

static esp_err_t statusHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  char json[320];
  sensor_t *s = cameraOk ? esp_camera_sensor_get() : nullptr;
  snprintf(json, sizeof(json),
           "{\"fw\":\"%s\",\"camera\":%s,\"sensor\":\"%s\",\"res\":\"%s\",\"quality\":%d,\"vflip\":%d,\"hmirror\":%d,"
           "\"light\":%s,\"psram\":%s,\"uptime\":%lu,\"rssi\":%d,\"heap\":%u}",
           FW_VERSION, cameraOk ? "true" : "false",
           s ? (s->id.PID == OV3660_PID ? "OV3660" : s->id.PID == OV2640_PID ? "OV2640" : "unknown") : "none",
           s ? frameSizeName(s->status.framesize) : "none", s ? s->status.quality : 0,
           s ? s->status.vflip : 0, s ? s->status.hmirror : 0, lightOn ? "true" : "false",
           psramFound() ? "true" : "false", millis() / 1000, WiFi.RSSI(), ESP.getFreeHeap());
  httpd_resp_set_type(req, "application/json");
  return httpd_resp_sendstr(req, json);
}

static esp_err_t captureHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  camera_fb_t *fb = cameraOk ? esp_camera_fb_get() : nullptr;
  if (!fb) {
    httpd_resp_send_500(req);
    return ESP_FAIL;
  }
  httpd_resp_set_type(req, "image/jpeg");
  esp_err_t r = httpd_resp_send(req, (const char *)fb->buf, fb->len);
  esp_camera_fb_return(fb);
  return r;
}

static esp_err_t streamHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  if (!cameraOk) {
    httpd_resp_send_500(req);
    return ESP_FAIL;
  }
  // Raw multipart, written straight to the socket: httpd_resp_send_chunk would wrap every piece in
  // HTTP chunked framing, which the hub would then have to undo. This link only ever talks to the hub.
  static const char *HEAD = "HTTP/1.1 200 OK\r\nContent-Type: multipart/x-mixed-replace;boundary=" PART_BOUNDARY "\r\nConnection: close\r\n\r\n";
  if (httpd_send(req, HEAD, strlen(HEAD)) < 0) return ESP_FAIL;
  char hdr[80];
  esp_err_t r = ESP_OK;
  auto sendAll = [&](const char *p, size_t n) {
    while (n) {
      int w = httpd_send(req, p, n);
      if (w <= 0) return false;
      p += w;
      n -= w;
    }
    return true;
  };
  while (r == ESP_OK) {
    camera_fb_t *fb = esp_camera_fb_get();
    if (!fb) { r = ESP_FAIL; break; }
    size_t n = snprintf(hdr, sizeof(hdr), PART_HDR, fb->len);
    bool ok = sendAll(STREAM_SEP, strlen(STREAM_SEP)) && sendAll(hdr, n) && sendAll((const char *)fb->buf, fb->len);
    esp_camera_fb_return(fb);
    if (!ok) r = ESP_FAIL;
  }
  return r;  // the hub closed the connection
}

static framesize_t parseRes(const char *v) {
  if (!strcmp(v, "qvga")) return FRAMESIZE_QVGA;
  if (!strcmp(v, "svga")) return FRAMESIZE_SVGA;
  if (!strcmp(v, "xga")) return FRAMESIZE_XGA;
  if (!strcmp(v, "hd")) return FRAMESIZE_HD;
  return FRAMESIZE_VGA;
}

static esp_err_t controlHandler(httpd_req_t *req) {
  if (!authorized(req)) return ESP_OK;
  char q[128], v[16];
  sensor_t *s = cameraOk ? esp_camera_sensor_get() : nullptr;
  if (httpd_req_get_url_query_str(req, q, sizeof(q)) == ESP_OK) {
    if (s && httpd_query_key_value(q, "res", v, sizeof(v)) == ESP_OK) s->set_framesize(s, parseRes(v));
    if (s && httpd_query_key_value(q, "quality", v, sizeof(v)) == ESP_OK) s->set_quality(s, constrain(atoi(v), 8, 40));
    if (s && httpd_query_key_value(q, "vflip", v, sizeof(v)) == ESP_OK) s->set_vflip(s, atoi(v) ? 1 : 0);
    if (s && httpd_query_key_value(q, "hmirror", v, sizeof(v)) == ESP_OK) s->set_hmirror(s, atoi(v) ? 1 : 0);
    if (httpd_query_key_value(q, "light", v, sizeof(v)) == ESP_OK) {
      lightOn = atoi(v) != 0;
      digitalWrite(LIGHT_GPIO, lightOn);
    }
  }
  return statusHandler(req);
}

static void startServer() {
  httpd_config_t cfg = HTTPD_DEFAULT_CONFIG();
  cfg.server_port = 80;
  cfg.max_open_sockets = 4;
  cfg.lru_purge_enable = true;
  if (httpd_start(&server, &cfg) != ESP_OK) {
    Serial.println("[http] start failed");
    return;
  }
  httpd_uri_t uris[] = {
    {.uri = "/status", .method = HTTP_GET, .handler = statusHandler},
    {.uri = "/capture", .method = HTTP_GET, .handler = captureHandler},
    {.uri = "/control", .method = HTTP_GET, .handler = controlHandler},
  };
  for (auto &u : uris) httpd_register_uri_handler(server, &u);

  // The stream handler never returns while someone watches, and one httpd serves one request at a time,
  // so the stream gets its own server on port 81 (as in Espressif's CameraWebServer example).
  // That keeps /status, /capture and /control answering during a stream.
  cfg.server_port = 81;
  cfg.ctrl_port = 32769;
  cfg.max_open_sockets = 2;
  if (httpd_start(&streamServer, &cfg) != ESP_OK) {
    Serial.println("[http] stream server start failed");
    return;
  }
  httpd_uri_t stream = {.uri = "/stream", .method = HTTP_GET, .handler = streamHandler};
  httpd_register_uri_handler(streamServer, &stream);
}

// ---------- Wi-Fi ----------

// The hub's SSID is "SmartSentinel-" + the last 4 hex digits of its MAC, so the camera scans for it.
static bool findHub() {
  int n = WiFi.scanNetworks();
  int best = -1;
  for (int i = 0; i < n; i++) {
    if (WiFi.SSID(i).startsWith("SmartSentinel-") && (best < 0 || WiFi.RSSI(i) > WiFi.RSSI(best))) best = i;
  }
  if (best >= 0) strlcpy(ssid, WiFi.SSID(best).c_str(), sizeof(ssid));
  WiFi.scanDelete();
  return best >= 0;
}

static void connectHub() {
  while (true) {
    if (findHub()) {
      Serial.printf("[wifi] joining %s\n", ssid);
      WiFi.config(CAM_IP, HUB_IP, NETMASK);
      WiFi.begin(ssid, SENTINEL_AP_PASS);
      for (int i = 0; i < 40 && WiFi.status() != WL_CONNECTED; i++) delay(250);
      if (WiFi.status() == WL_CONNECTED) {
        Serial.printf("[wifi] connected, ip %s rssi %d\n", WiFi.localIP().toString().c_str(), WiFi.RSSI());
        return;
      }
      WiFi.disconnect();
    } else {
      Serial.println("[wifi] hub not found, retrying");
    }
    delay(3000);
  }
}

void setup() {
  Serial.begin(115200);
  pinMode(LIGHT_GPIO, OUTPUT);
  digitalWrite(LIGHT_GPIO, LOW);
  Serial.printf("\n[sentinel-cam] fw %s, psram %s\n", FW_VERSION, psramFound() ? "yes" : "no");
  cameraOk = startCamera();
  WiFi.mode(WIFI_STA);
  WiFi.setSleep(false);  // modem sleep adds 100+ ms latency per frame
  WiFi.setAutoReconnect(true);
  connectHub();
  startServer();
}

void loop() {
  // The hub's AP follows the home router's channel; if it moves, the link drops. Rejoin from scratch.
  static uint32_t lostAt = 0;
  if (WiFi.status() != WL_CONNECTED) {
    if (!lostAt) lostAt = millis();
    if (millis() - lostAt > 15000) {
      Serial.println("[wifi] link lost, rescanning");
      WiFi.disconnect();
      connectHub();
      lostAt = 0;
    }
  } else {
    lostAt = 0;
  }
  static uint32_t last = 0;
  if (millis() - last > 30000) {
    last = millis();
    Serial.printf("[cam] ok=%d rssi=%d heap=%u\n", cameraOk, WiFi.RSSI(), ESP.getFreeHeap());
  }
  delay(200);
}
