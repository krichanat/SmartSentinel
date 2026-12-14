// Voice: wake word and voice match. See voice.h.
//
// Audio path: MAX4466 -> GPIO5 -> ADC1 continuous mode (DMA). ADC1 converts the microphone and the light
// sensor (four times, see audioTask) in turn at 80 kHz, so each reading gets 16 kHz. The microphone samples have their DC level removed, are
// scaled to 16 bits, kept in a 2 s ring buffer, and fed to WakeNet 512 samples at a time.
//
// Wake word models are Espressif's (github.com/espressif/esp-sr, model/wakenet_model). The hub downloads the
// chosen one once, checks every file against the SHA-256 below, packs it the way esp-sr's pack_model.py does
// and keeps it in FFat. srmodel_load() reads models from memory, so no "model" partition is needed and the
// partition table stays the same (firmware updates keep working over Wi-Fi).
//
// Voice match: ESP-SR has no speaker check, so this is our own, made for one fixed phrase (the wake word).
// From the 1.8 s before each detection: MFCCs (12 coefficients, 25 ms frames every 10 ms) of the frames
// with speech in them, averaged over the first, middle and last third of the word, their spread, and the
// voice pitch. That is 50 numbers per sample. A new voice is compared with the owner's samples (each number
// scaled by how much it varies between the owner's own samples); the mean distance to the 5 closest
// samples is the score. The pass mark comes from the samples themselves: each one is scored against the
// others, and the 95th percentile of those scores, times 1.45/1.2/1.0 (relaxed/normal/strict), is the
// limit. Samples from many places in the room teach it how the room changes the voice.
#include "voice.h"
#include <algorithm>
#include <FFat.h>
#include <Preferences.h>
#include <HTTPClient.h>
#include <WiFiClientSecure.h>
#include <WiFi.h>
#include <SHA2Builder.h>
#include <esp_adc/adc_continuous.h>
#include <esp_heap_caps.h>
#include "esp_wn_iface.h"
#include "esp_wn_models.h"
#include "esp_mn_iface.h"
#include "esp_mn_models.h"
#include "esp_mn_speech_commands.h"
#include "model_path.h"
#include "dsps_fft2r.h"

// ---------- wake word models ----------
const VoiceWord VOICE_WORDS[] = {
  {"wn9_hiesp", "Hi ESP"},
  {"wn9_alexa", "Alexa"},
  {"wn9_jarvis_tts", "Jarvis"},
  {"wn9_computer_tts", "Computer"},
  {"wn9_sophia_tts", "Sophia"},
  {"wn9_heywillow_tts", "Hey Willow"},
  {"wn9_hijoy_tts", "Hi Joy"},
  {"wn9_mycroft_tts", "Mycroft"},
};
const int VOICE_WORD_N = sizeof(VOICE_WORDS) / sizeof(VOICE_WORDS[0]);

// esp-sr 2.6.2 (the version in this Arduino core), commit 7cbae15.
static const char *MODEL_URL = "https://raw.githubusercontent.com/espressif/esp-sr/7cbae1567e854f8e5f667a0bfdb35c4d772fe21a/model/";
static const char *const MODEL_FILES[3] = {"_MODEL_INFO_", "wn9_index", "wn9_data"};
struct ModelHash { uint32_t size[3]; const char *sha[3]; };
static const ModelHash MODEL_HASH[] = {
  {{34, 1152, 289796}, {"5fa834ea17d00c410bc407f0033b073d93944ad96586e0e437b71d5eb656aa59", "da36d558d0a378c0a7bdd8348a721b5898c2aa9aef27951f613cc71f7cb7c5cd", "2e9c1f0e7d6ecd8632baef7471896897478e49e49c1c54dcece635f54f456879"}},
  {{35, 1200, 289638}, {"a93580fe133549f8bb3806317a289d8802721ccfbde87431eff13120e3108a24", "c5557ca5d1ec6943540a6abbb3ea235a693f4637369f92e873ff566b73a61cfd", "232af46bf553dd832733bb12d0cd4b4027c5b134693870ca6d32a61718c3c7ac"}},
  {{170, 1200, 289638}, {"ee752fe7bd3eaa78b94e723a4782c2000014508848a53e31222ebe52be2d7970", "c5557ca5d1ec6943540a6abbb3ea235a693f4637369f92e873ff566b73a61cfd", "221e5d90fb5ce2d14e851f4c9affc0271c5b02e55a10deb671a4243d3ccdcc3f"}},
  {{40, 1200, 289638}, {"c65dbc4e2d97369d330ab1eed3467c6036b6772b637dd98127c94418c6564e9b", "c5557ca5d1ec6943540a6abbb3ea235a693f4637369f92e873ff566b73a61cfd", "4d62d9e39aaa1b10195a0b7efb1f59a98bfd1aca98445e4723b66fbd8c1c9da4"}},
  {{171, 1200, 289638}, {"c29156a2ffd89d1518a2ca9abeff1073d8db8adf14ba48ce543d226cdd6e102d", "b463a5051d01bddc1f5723cddc8f3d5f11a6c750106694ca4aa0c8fdc235032c", "14ac3771e6731b616cbe45e2a3a94a205162b8baf3f00f803d59e8f95e7ceb16"}},
  {{42, 1200, 289638}, {"defc60162df4583975f7033a3994206574a8f8376ea2d2d9efc42d92af8ffca6", "c5557ca5d1ec6943540a6abbb3ea235a693f4637369f92e873ff566b73a61cfd", "f3a661a2ba7d57ab96af8be01f1f3469e2da30bc1693b78fd5efd3114ea25977"}},
  {{38, 1200, 289638}, {"2bc021ade56df1be648923d4a17eae3bab219d87fbfa6e7c3bd02ec620bb2443", "b463a5051d01bddc1f5723cddc8f3d5f11a6c750106694ca4aa0c8fdc235032c", "ad7dbe072d350534fc0d1cbc53b6e61185f392f49d0f29d953d1671b376b8a6e"}},
  {{39, 1200, 289638}, {"b2ab0beaca3250d714ad0b55a8460b1d178788f9e9c2ad6050a9855991d799d5", "b463a5051d01bddc1f5723cddc8f3d5f11a6c750106694ca4aa0c8fdc235032c", "331b953d9d666a1649aa2dcbe8998bc30361a57350ba5de414da6d50def4f970"}},
};

// The command model: MultiNet7 English (2.75 MB). It takes commands as plain English text and turns them
// into sounds itself (grapheme-to-phoneme), so device names from the app work as they are.
static const int MODEL_CMD = VOICE_WORD_N;  // model index of MultiNet; 0..VOICE_WORD_N-1 are the wake words
static const char *CMD_MODEL = "mn7_en";

struct ModelDesc {
  const char *name, *dir;
  uint8_t nf;
  const char *files[4];
  uint32_t size[4];
  const char *sha[4];
};

static ModelDesc modelDesc(int m) {
  if (m == MODEL_CMD)
    return {CMD_MODEL, "multinet_model/mn7_en", 4, {"_MODEL_INFO_", "mn7_index", "mn7_data", "vocab"}, {158, 4656, 2739172, 7143},
            {"efdf47e45817535e42c24c5bd5816b3d9fc54113aa7a6943b0d183823830929c", "f7234d8a6c6cdf8df7bb49ae86a48e8ecf20c2cd8ebc8f97665389169d50c6d3",
             "f9d646f6301041d22de3dc3b1ae842ce9b314af6410b35814087d8042410a8e6", "a94f2dbc3b2783db2891763750aa028f2e1f583945b1696931529d80de61951c"}};
  ModelDesc d = {VOICE_WORDS[m].id, "wakenet_model", 3, {}, {}, {}};
  for (int i = 0; i < 3; i++) { d.files[i] = MODEL_FILES[i]; d.size[i] = MODEL_HASH[m].size[i]; d.sha[i] = MODEL_HASH[m].sha[i]; }
  return d;
}

// esp-sr's command list calls flite_g2p() to turn a command's text into phonemes when none are given.
// Its English dictionary is 595 KB, more than the app partition has left, so the phonemes come from the
// app instead (CMUdict, mapped the way esp-sr's tool/multinet_g2p.py does) and every command is added with
// them. This stub keeps the linker from pulling the library in; it is not called.
extern "C" char *flite_g2p(const char *graphemes, int map_phonemes) {
  (void)graphemes; (void)map_phonemes;
  return strdup("");
}

// ---------- state ----------
static const int SR = 16000;
static const int RING = SR * 2;               // 2 s of audio
static const int WIN = SR * 18 / 10;          // analysed at each wake word
static const int FRAME = 400, HOP = 160, NFFT = 512, NMEL = 26, NCEP = 12;
static const int NFRAMES = (WIN - FRAME) / HOP + 1;
static const int D = NCEP * 3 + NCEP + 2;     // embedding length (50)
static const char *SAMPLE_FILE = "/vsamp.bin";

static Preferences vp;
static VoiceCfg cfg;
static SemaphoreHandle_t lock = xSemaphoreCreateMutex();  // cfg, samples; made at start-up, so the voice API works even when voiceBegin() never runs (no mic)
static QueueHandle_t events;

static adc_continuous_handle_t adcH = nullptr;
static adc_channel_t micCh, lightCh;
static volatile bool adcOn = false;
static volatile int lightVal = -1;
static volatile uint8_t level = 0, noiseLevel = 0;
static volatile int rate = 0, lightRateV = 0;
static volatile int rawMeanV = 0, rawMinV = 0, rawMaxV = 0;
static volatile uint32_t chSeen[16];
static volatile int crossHz = 0, railPct = 0, stdRaw = 0;
static volatile int stage = 0;  // diagnostics: where the audio task is  // diagnostics: readings per channel field value

static int16_t *ring = nullptr;                // PSRAM
static volatile uint32_t ringPos = 0;          // samples written so far (wraps every 74 hours, harmless)

// models, owned by the audio task
static const esp_wn_iface_t *wn = nullptr;
static model_iface_data_t *wnData = nullptr;
static esp_mn_iface_t *mn = nullptr;
static model_iface_data_t *mnData = nullptr;
static uint8_t *modelBuf = nullptr;            // packed models the loaded ones point into
static volatile int wnWord = -1;
static volatile bool mnOn = false;             // the command model is loaded
static uint8_t *volatile pendingBuf = nullptr; // handed over by the loader
static volatile int pendingWord = -1;
static volatile bool pendingCmd = false;
static volatile bool releaseReq = false;      // the loader asks the audio task to free the models first

// commands (the sketch sets them; the audio task gives them to MultiNet)
static const int CMD_MAX = 48, CMD_LEN = 48;
static char *cmdText = nullptr;                // [CMD_MAX][CMD_LEN], PSRAM
static char *cmdPh = nullptr;                  // their phonemes, same layout
static int16_t cmdIds[CMD_MAX];
static int cmdN = 0;
static volatile bool cmdDirty = false;
static volatile bool listening = false;
static uint32_t listenPos = 0;
static volatile int lastCmd = -1;
static volatile float lastCmdProb = 0;
static char lastHeard[64] = "";
static const int LIGHT_REPEAT = 4;  // light readings after each microphone reading (see audioTask)
static volatile bool resetThreshold = false;

static volatile const char *modelState = "off";
static volatile int dlProgress = 0;
static int lastFailKey = -1;  // a failed download is not retried until the choice changes or the hub restarts
static volatile bool fsReady = false, loaderBusy = false;
static volatile bool bootDone = false;  // Matter has started: its start needs the internal RAM the loader uses

// voice match samples (PSRAM)
static float *emb = nullptr;                   // [VOICE_MAX_SAMPLES][D]
static uint8_t spotOf[VOICE_MAX_SAMPLES];
static int nSamples = 0;
static float mu[D], sd[D];
static float limit = 0;                        // score pass mark
static bool enrolling = false;
static int curSpot = 0;
static uint32_t enrollAt = 0;
static uint32_t lastAt = 0;
static int lastResult = VE_NONE, lastConf = 0;

// analysis buffers (PSRAM except the FFT work area)
static float *anaBuf = nullptr;                // WIN samples
static float *cep = nullptr;                   // [NFRAMES][NCEP]
static float *fEnergy = nullptr, *fPitch = nullptr;
static float *fftBuf = nullptr;               // NFFT complex
static float *hamming = nullptr;              // FRAME
// A kept sample waits here until voiceTick() (loop task) writes it: the audio task's stack is in PSRAM,
// and code on a PSRAM stack must not write to flash.
static float pendEmb[D];
static uint8_t pendSpot;
static volatile bool pendSave = false;
static uint16_t melLo[NMEL], melMid[NMEL], melHi[NMEL];

static void post(VoiceEvent e) { if (events) xQueueSend(events, &e, 0); }

// ---------- features ----------
static float hz2mel(float f) { return 2595.0f * log10f(1 + f / 700.0f); }
static float mel2hz(float m) { return 700.0f * (powf(10, m / 2595.0f) - 1); }

static void featuresInit() {
  for (int i = 0; i < FRAME; i++) hamming[i] = 0.54f - 0.46f * cosf(2 * PI * i / (FRAME - 1));
  float lo = hz2mel(80), hi = hz2mel(7600);
  uint16_t bin[NMEL + 2];
  for (int i = 0; i < NMEL + 2; i++) bin[i] = (uint16_t)floorf((NFFT + 1) * mel2hz(lo + (hi - lo) * i / (NMEL + 1)) / SR);
  for (int m = 0; m < NMEL; m++) { melLo[m] = bin[m]; melMid[m] = bin[m + 1]; melHi[m] = bin[m + 2]; }
  dsps_fft2r_init_fc32(nullptr, NFFT);
}

// MFCC, log energy and pitch of one frame starting at x.
static void frameFeatures(const float *x, float *c, float &energy, float &pitch) {
  float e = 0;
  for (int i = 0; i < FRAME; i++) e += x[i] * x[i];
  energy = 10 * log10f(e / FRAME + 1e-3f);
  for (int i = 0; i < NFFT; i++) {
    float v = i < FRAME ? (x[i] - (i ? 0.97f * x[i - 1] : 0)) * hamming[i] : 0;
    fftBuf[2 * i] = v; fftBuf[2 * i + 1] = 0;
  }
  dsps_fft2r_fc32(fftBuf, NFFT);
  dsps_bit_rev_fc32(fftBuf, NFFT);
  float lm[NMEL];
  for (int m = 0; m < NMEL; m++) {
    float s = 0;
    for (int k = melLo[m]; k <= melHi[m]; k++) {
      float w = k <= melMid[m] ? (k - melLo[m]) / float(max(1, melMid[m] - melLo[m]))
                               : (melHi[m] - k) / float(max(1, melHi[m] - melMid[m]));
      if (w <= 0) continue;
      s += w * (fftBuf[2 * k] * fftBuf[2 * k] + fftBuf[2 * k + 1] * fftBuf[2 * k + 1]);
    }
    lm[m] = logf(s + 1.0f);
  }
  for (int i = 0; i < NCEP; i++) {
    float s = 0;
    for (int m = 0; m < NMEL; m++) s += lm[m] * cosf(PI * (i + 1) * (m + 0.5f) / NMEL);
    c[i] = s;
  }
  // Pitch: strongest normalised autocorrelation between 70 and 400 Hz.
  pitch = 0;
  float best = 0; int bestLag = 0;
  for (int lag = SR / 400; lag <= SR / 70; lag++) {
    float s = 0, a = 0, b = 0;
    for (int i = 0; i + lag < FRAME; i++) { s += x[i] * x[i + lag]; a += x[i] * x[i]; b += x[i + lag] * x[i + lag]; }
    float r = s / sqrtf(a * b + 1e-6f);
    if (r > best) { best = r; bestLag = lag; }
  }
  if (best > 0.5f && bestLag) pitch = (float)SR / bestLag;
}

// The embedding of the speech in the last WIN samples. False when there is too little speech.
static bool analyse(float *out) {
  uint32_t end = ringPos;
  for (int i = 0; i < WIN; i++) anaBuf[i] = ring[(end - WIN + i) % RING];
  float maxE = -200;
  for (int f = 0; f < NFRAMES; f++) {
    frameFeatures(anaBuf + f * HOP, cep + f * NCEP, fEnergy[f], fPitch[f]);
    maxE = max(maxE, fEnergy[f]);
  }
  // Speech frames: within 30 dB of the loudest and well above the quietest fifth (the room).
  float sorted[NFRAMES];
  memcpy(sorted, fEnergy, sizeof(sorted));
  std::sort(sorted, sorted + NFRAMES);
  float floorE = sorted[NFRAMES / 5];
  float thr = max(maxE - 30, floorE + 10);
  int first = -1, last = -1, voiced = 0;
  for (int f = 0; f < NFRAMES; f++) if (fEnergy[f] >= thr) { if (first < 0) first = f; last = f; voiced++; }
  if (voiced < 20 || maxE - floorE < 15) return false;  // under 0.2 s of speech, or too quiet for the room
  float sum[3][NCEP] = {}, all[NCEP] = {}, sq[NCEP] = {};
  int cnt[3] = {}, n = 0;
  float pitches[NFRAMES]; int np = 0;
  int span = last - first + 1;
  for (int f = first; f <= last; f++) {
    if (fEnergy[f] < thr) continue;
    int part = min(2, (f - first) * 3 / span);
    for (int i = 0; i < NCEP; i++) { float v = cep[f * NCEP + i]; sum[part][i] += v; all[i] += v; sq[i] += v * v; }
    cnt[part]++; n++;
    if (fPitch[f] > 0) pitches[np++] = fPitch[f];
  }
  int k = 0;
  for (int p = 0; p < 3; p++) for (int i = 0; i < NCEP; i++) out[k++] = cnt[p] ? sum[p][i] / cnt[p] : all[i] / n;
  for (int i = 0; i < NCEP; i++) { float m = all[i] / n; out[k++] = sqrtf(max(0.0f, sq[i] / n - m * m)); }
  if (np >= 5) {
    std::sort(pitches, pitches + np);
    out[k++] = logf(pitches[np / 2]);
    out[k++] = logf(pitches[np * 9 / 10] / pitches[np / 10]);
  } else { out[k++] = logf(150); out[k++] = 0; }
  return true;
}

// ---------- voice match ----------
static float dist(const float *a, const float *b) {
  float s = 0;
  for (int i = 0; i < D; i++) { float d = (a[i] - b[i]) / sd[i]; s += d * d; }
  return sqrtf(s / D);
}

// Mean distance from x to its k closest samples, skipping sample `skip`.
static float score(const float *x, int skip) {
  const int K = 5;
  float best[K];
  int nb = 0;
  for (int i = 0; i < nSamples; i++) {
    if (i == skip) continue;
    float d = dist(x, emb + i * D);
    if (nb < K) { best[nb++] = d; std::sort(best, best + nb); }
    else if (d < best[K - 1]) { best[K - 1] = d; std::sort(best, best + K); }
  }
  if (!nb) return 1e9;
  float s = 0;
  for (int i = 0; i < nb; i++) s += best[i];
  return s / nb;
}

// Scaling and the pass mark, after the samples changed. Caller holds `lock`.
static void retrain() {
  limit = 0;
  if (nSamples < 2) return;
  for (int i = 0; i < D; i++) {
    double s = 0, q = 0;
    for (int j = 0; j < nSamples; j++) { float v = emb[j * D + i]; s += v; q += v * v; }
    mu[i] = s / nSamples;
    sd[i] = max(1e-3f, (float)sqrt(max(0.0, q / nSamples - mu[i] * mu[i])));
  }
  float *loo = (float *)ps_malloc(sizeof(float) * nSamples);
  if (!loo) return;
  for (int j = 0; j < nSamples; j++) loo[j] = score(emb + j * D, j);
  std::sort(loo, loo + nSamples);
  limit = loo[min(nSamples - 1, nSamples * 95 / 100)];
  free(loo);
}

static float strictFactor() { return cfg.strict == 0 ? 1.45f : cfg.strict == 2 ? 1.0f : 1.2f; }

static void loadSamples() {
  File f = FFat.open(SAMPLE_FILE, "r");
  if (!f) return;
  uint8_t h[4];
  if (f.read(h, 4) != 4 || memcmp(h, "VS1", 3) || h[3] != D) { f.close(); FFat.remove(SAMPLE_FILE); return; }
  xSemaphoreTake(lock, portMAX_DELAY);
  nSamples = 0;
  while (nSamples < VOICE_MAX_SAMPLES) {
    uint8_t s;
    if (f.read(&s, 1) != 1) break;
    if (f.read((uint8_t *)(emb + nSamples * D), sizeof(float) * D) != sizeof(float) * D) break;
    spotOf[nSamples++] = s < VOICE_SPOTS ? s : 0;
  }
  retrain();
  xSemaphoreGive(lock);
  f.close();
  Serial.printf("[voice] %d samples\n", nSamples);
}

static void appendSample(const float *e, uint8_t spot) {
  bool fresh = !FFat.exists(SAMPLE_FILE);
  File f = FFat.open(SAMPLE_FILE, "a");
  if (!f) return;
  if (fresh) { uint8_t h[4] = {'V', 'S', '1', (uint8_t)D}; f.write(h, 4); }
  f.write(&spot, 1);
  f.write((const uint8_t *)e, sizeof(float) * D);
  f.close();
}

// ---------- wake word ----------
static VoiceEvent onWake() {
  static float e[D];
  bool ok = analyse(e);
  xSemaphoreTake(lock, portMAX_DELAY);
  VoiceEvent ev;
  int conf = 0;
  if (enrolling) {
    enrollAt = millis();
    if (!ok) ev = VE_RETRY;
    else if (nSamples >= VOICE_MAX_SAMPLES) ev = VE_SAMPLE;
    else {
      memcpy(emb + nSamples * D, e, sizeof(e));
      spotOf[nSamples] = curSpot;
      nSamples++;
      memcpy(pendEmb, e, sizeof(e));
      pendSpot = curSpot;
      pendSave = true;
      retrain();
      ev = VE_SAMPLE;
    }
  } else if (cfg.match && nSamples >= VOICE_MIN_SAMPLES && limit > 0) {
    float pass = limit * strictFactor();
    float s = ok ? score(e, -1) : 1e9;
    conf = (int)constrain(lroundf(100 * (1.5f - s / pass)), 0L, 100L);
    ev = ok && s <= pass ? VE_OWNER : VE_STRANGER;
    Serial.printf("[voice] score %.3f pass %.3f -> %s\n", s, pass, ev == VE_OWNER ? "owner" : "stranger");
  } else ev = VE_WAKE;
  lastAt = time(nullptr) > 1700000000 ? (uint32_t)time(nullptr) : 0;
  lastResult = ev;
  lastConf = conf;
  xSemaphoreGive(lock);
  post(ev);
  return ev;
}

static void applyThreshold() {
  if (!wnData) return;
  wn->reset_det_threshold(wnData);
  float base = wn->get_det_threshold(wnData, 1);
  float d = cfg.sens == 0 ? 0.04f : cfg.sens == 2 ? -0.04f : 0;
  wn->set_det_threshold(wnData, constrain(base + d, 0.4f, 0.99f), 1);
}

// Frees the models (audio task only).
static void releaseModels() {
  listening = false;
  if (mnData) { esp_mn_commands_free(); mn->destroy(mnData); mnData = nullptr; }
  if (wnData) { wn->destroy(wnData); wnData = nullptr; }
  if (modelBuf) { free(modelBuf); modelBuf = nullptr; }
  wnWord = -1;
  mnOn = false;
}

// MultiNet gets the commands the sketch set (audio task only: MultiNet is not shared).
static void applyCommands() {
  if (!mnData) return;
  xSemaphoreTake(lock, portMAX_DELAY);
  esp_mn_commands_clear();
  for (int i = 0; i < cmdN; i++) esp_mn_commands_phoneme_add(cmdIds[i], cmdText + i * CMD_LEN, cmdPh + i * CMD_LEN);
  xSemaphoreGive(lock);
  esp_mn_error_t *err = esp_mn_commands_update();
  if (err && err->num) for (int i = 0; i < err->num; i++) Serial.printf("[voice] command not accepted: %s\n", err->phrases[i]->string);
  Serial.printf("[voice] %d commands\n", cmdN);
}

// Swap in the models the loader finished. Runs on the audio task, the only user of WakeNet and MultiNet.
static void takeModel() {
  uint8_t *buf = pendingBuf;
  int word = pendingWord;
  bool wantCmd = pendingCmd;
  pendingBuf = nullptr;
  releaseModels();
  srmodel_load(buf);
  const char *name = VOICE_WORDS[word].id;
  wn = esp_wn_handle_from_name(name);
  // WakeNet and MultiNet make many small allocations, which would all land in internal RAM (only blocks
  // of 4 KB and up go to PSRAM by default). Send them to PSRAM while the models are created.
  heap_caps_malloc_extmem_enable(16);
  if (wn) wnData = wn->create(name, DET_MODE_95);
  if (wnData && wantCmd) {
    mn = esp_mn_handle_from_name((char *)CMD_MODEL);
    if (mn) mnData = mn->create(CMD_MODEL, 6000);  // listens up to 6 s for a command
    if (mnData) esp_mn_commands_alloc(mn, mnData);
  }
  heap_caps_malloc_extmem_enable(1024);  // back to the hub's setting (see setup())
  modelBuf = buf;
  if (!wnData) { modelState = "error"; Serial.println("[voice] WakeNet create failed"); return; }
  wnWord = word;
  mnOn = mnData != nullptr;
  if (mnOn) applyCommands();
  applyThreshold();
  modelState = wantCmd && !mnOn ? "error" : "ready";
  Serial.printf("[voice] %s%s ready, heap %u\n", name, mnOn ? " + commands" : "", (unsigned)heap_caps_get_free_size(MALLOC_CAP_INTERNAL));
}

// ---------- audio ----------
static void audioTask(void *) {
  uint8_t *raw = (uint8_t *)ps_malloc(1024);
  int16_t *chunk = (int16_t *)ps_malloc(1024 * sizeof(int16_t));
  int cn = 0, chunkSize = 512;
  float dc = -1, sumSq = 0;
  int levelN = 0, rateN = 0, lightRateN = 0;
  uint32_t rawSum = 0, rawLo = 4095, rawHi = 0;
  uint32_t lightAcc = 0, lightN = 0, rateAt = millis(), refractory = 0;
  uint8_t quietMin = 100; uint32_t quietAt = millis();
  for (;;) {
    if (releaseReq) { releaseModels(); releaseReq = false; }
    if (pendingBuf) { takeModel(); if (wnData) chunkSize = min(1024, wn->get_samp_chunksize(wnData)); cn = 0; }
    if (cmdDirty) { cmdDirty = false; applyCommands(); }
    if (resetThreshold) { resetThreshold = false; applyThreshold(); }
    uint32_t got = 0;
    stage = 1;
    if (adc_continuous_read(adcH, raw, 1024, &got, 100) != ESP_OK) continue;
    float gain = 16.0f * cfg.boost;
    for (uint32_t i = 0; i + SOC_ADC_DIGI_RESULT_BYTES <= got; i += SOC_ADC_DIGI_RESULT_BYTES) {
      adc_digi_output_data_t *p = (adc_digi_output_data_t *)&raw[i];
      uint32_t ch = p->type2.channel, v = p->type2.data;
      chSeen[ch & 15]++;
      if (ch == (uint32_t)lightCh) {
        // The pattern is mic, then light four times. The light sensor module has a high output
        // impedance, so a reading right after the microphone's is pulled towards it; each further reading
        // gets closer to the true value, and only the last one is used.
        static uint8_t nth = 0;
        if (++nth < LIGHT_REPEAT) continue;
        nth = 0;
        lightRateN++;
        lightAcc += v;
        if (++lightN >= 320) { lightVal = lightAcc / lightN; lightAcc = lightN = 0; }  // 20 ms average
        continue;
      }
      if (ch != (uint32_t)micCh) continue;
      rawSum += v; rawLo = min(rawLo, v); rawHi = max(rawHi, v);
      { static bool above = false; static uint32_t crosses = 0, rails = 0, cnt = 0; static double sq = 0, sm = 0;
        bool a = v > (uint32_t)rawMeanV; if (a != above) { above = a; crosses++; }
        if (v < 100 || v > 3995) rails++;
        sq += (double)v * v; sm += v;
        if (++cnt >= 16000) { crossHz = crosses / 2; railPct = rails * 100 / cnt; stdRaw = (int)sqrt(sq / cnt - (sm / cnt) * (sm / cnt)); crosses = rails = cnt = 0; sq = sm = 0; } }
      if (dc < 0) dc = v;
      dc += (v - dc) * 0.0005f;  // ~0.1 s high-pass
      float y = (v - dc) * gain;
      int16_t s = (int16_t)constrain(lroundf(y), -32768L, 32767L);
      ring[ringPos % RING] = s;
      ringPos++;
      rateN++;
      sumSq += y * y;
      if (++levelN >= 1600) {  // 100 ms
        float db = 10 * log10f(sumSq / levelN / (32768.0f * 32768.0f) + 1e-10f);  // dBFS
        uint8_t l = (uint8_t)constrain(lroundf((db + 80) * 100 / 70), 0L, 100L);   // -80..-10 dBFS -> 0..100
        level = l;
        quietMin = min(quietMin, l);
        if (millis() - quietAt > 5000) { noiseLevel = quietMin; quietMin = 100; quietAt = millis(); }
        rawMeanV = rawSum / levelN; rawMinV = rawLo; rawMaxV = rawHi;
        rawSum = 0; rawLo = 4095; rawHi = 0;
        sumSq = 0; levelN = 0;
      }
      if (!wnData) continue;
      chunk[cn++] = s;
      if (cn >= chunkSize) {
        cn = 0;
        bool listen = (cfg.on || enrolling) && !listening;
        stage = 2;
        bool hit = listen && wn->detect(wnData, chunk) == WAKENET_DETECTED;
        stage = 3;
        if (hit && millis() > refractory) {
          refractory = millis() + 1500;
          stage = 4;
          VoiceEvent ev = onWake();
          stage = 5;
          // After the wake word, MultiNet listens for a command. It reads from the ring buffer, starting
          // right after the wake word, so nothing said while onWake() worked is missed.
          if (mnData && cfg.cmd && !enrolling && (ev == VE_WAKE || ev == VE_OWNER)) {
            mn->clean(mnData);
            listenPos = ringPos;
            listening = true;
            post(VE_LISTEN);
          }
        }
      }
    }
    if (listening) {
      static int16_t *mnChunk = (int16_t *)ps_malloc(1024 * sizeof(int16_t));  // PSRAM: internal RAM is short
      int n = min(1024, mn->get_samp_chunksize(mnData));
      while (listening && ringPos - listenPos >= (uint32_t)n) {
        if (ringPos - listenPos > (uint32_t)RING) listenPos = ringPos - RING / 2;  // fell behind: skip ahead
        for (int k = 0; k < n; k++) mnChunk[k] = ring[(listenPos + k) % RING];
        listenPos += n;
        stage = 6;
        esp_mn_state_t r = mn->detect(mnData, mnChunk);
        stage = 7;
        if (r == ESP_MN_STATE_DETECTED) {
          esp_mn_results_t *res = mn->get_results(mnData);
          lastCmd = res->num > 0 ? res->command_id[0] : -1;
          lastCmdProb = res->num > 0 ? res->prob[0] : 0;
          strlcpy(lastHeard, res->string, sizeof(lastHeard));
          listening = false;
          Serial.printf("[voice] command %d (%.2f) \"%s\"\n", lastCmd, lastCmdProb, res->string);
          post(lastCmd >= 0 ? VE_COMMAND : VE_NOCMD);
        } else if (r == ESP_MN_STATE_TIMEOUT) {
          listening = false;
          lastCmd = -1;
          post(VE_NOCMD);
        }
      }
    }
    if (millis() - rateAt >= 1000) {
      uint32_t dt = millis() - rateAt;
      rate = rateN * 1000 / dt; lightRateV = lightRateN * 1000 / dt;
      rateN = lightRateN = 0; rateAt = millis();
    }
    if (enrolling && millis() - enrollAt > 300000) enrolling = false;  // 5 minutes without a sample
  }
}

// ---------- model download ----------
static bool sha256Is(const uint8_t *d, size_t n, const char *hex) {
  SHA256Builder h;
  h.begin();
  h.add(d, n);
  h.calculate();
  return h.toString().equalsIgnoreCase(hex);
}

static bool fetch(const char *url, uint8_t *dst, size_t want, size_t &doneTotal, size_t total) {
  WiFiClientSecure tls;
  tls.setInsecure();  // the SHA-256 check below is what makes the file trusted
  HTTPClient http;
  http.setTimeout(15000);
  if (!http.begin(tls, url)) return false;
  int code = http.GET();
  if (code != 200 || http.getSize() != (int)want) { Serial.printf("[voice] %s: HTTP %d size %d\n", url, code, http.getSize()); http.end(); return false; }
  WiFiClient *s = http.getStreamPtr();
  size_t got = 0;
  uint32_t idle = millis();
  while (got < want && millis() - idle < 15000) {
    int a = s->available();
    if (a <= 0) { if (!http.connected()) break; delay(5); continue; }
    int r = s->read(dst + got, min((size_t)a, want - got));
    if (r > 0) { got += r; idle = millis(); dlProgress = (doneTotal + got) * 100 / total; }
  }
  http.end();
  doneTotal += got;
  return got == want;
}

// Model files on FFat use esp-sr's pack_model.py format: a count of models, then for each model its name,
// its file count and (name, offset, length) for each file; the offsets count from the start of the pack.
static const uint32_t PACK_NAME = 32;

static void modelPath(int m, char *path) {
  if (m == MODEL_CMD) strcpy(path, "/mn7en.bin"); else snprintf(path, 16, "/wn%d.bin", m);
}

static size_t packLen(const ModelDesc &d) {
  size_t n = 4 + PACK_NAME + 4 + d.nf * (PACK_NAME + 8);
  for (int i = 0; i < d.nf; i++) n += d.size[i];
  return n;
}

// Downloads one model straight into a pack (no second copy: MultiNet alone is 2.75 MB).
static uint8_t *downloadModel(int m, size_t &len) {
  ModelDesc d = modelDesc(m);
  len = packLen(d);
  uint8_t *b = (uint8_t *)ps_calloc(1, len);
  if (!b) return nullptr;
  uint8_t *p = b;
  auto u32 = [&](uint32_t v) { memcpy(p, &v, 4); p += 4; };
  auto str = [&](const char *s) { strncpy((char *)p, s, PACK_NAME); p += PACK_NAME; };
  u32(1);
  str(d.name);
  u32(d.nf);
  uint32_t at = 4 + PACK_NAME + 4 + d.nf * (PACK_NAME + 8);
  uint8_t *data[4];
  for (int i = 0; i < d.nf; i++) { str(d.files[i]); u32(at); u32(d.size[i]); data[i] = b + at; at += d.size[i]; }
  size_t total = len, done = 0;
  bool ok = true;
  dlProgress = 0;
  for (int i = 0; i < d.nf && ok; i++) {
    char url[220];
    snprintf(url, sizeof(url), "%s%s/%s", MODEL_URL, m == MODEL_CMD ? d.dir : (String(d.dir) + "/" + d.name).c_str(), d.files[i]);
    ok = fetch(url, data[i], d.size[i], done, total) && sha256Is(data[i], d.size[i], d.sha[i]);
    if (!ok) Serial.printf("[voice] download or check failed: %s %s\n", d.name, d.files[i]);
  }
  if (!ok) { free(b); return nullptr; }
  return b;
}

struct PackHead { uint32_t nf; char name[PACK_NAME]; char fname[4][PACK_NAME]; uint32_t off[4], len[4]; };

static bool readHead(File &f, PackHead &h, const ModelDesc &d) {
  uint32_t count;
  if (f.size() != packLen(d) || f.read((uint8_t *)&count, 4) != 4 || count != 1) return false;
  if (f.read((uint8_t *)h.name, PACK_NAME) != PACK_NAME || strncmp(h.name, d.name, PACK_NAME)) return false;
  if (f.read((uint8_t *)&h.nf, 4) != 4 || h.nf != d.nf) return false;
  for (uint32_t i = 0; i < h.nf; i++) {
    if (f.read((uint8_t *)h.fname[i], PACK_NAME) != PACK_NAME || f.read((uint8_t *)&h.off[i], 4) != 4 || f.read((uint8_t *)&h.len[i], 4) != 4) return false;
    if (h.len[i] != d.size[i] || h.off[i] + h.len[i] > f.size()) return false;
  }
  return true;
}

// Reads the saved models into one pack, so srmodel_load() sees all of them (WakeNet and MultiNet look
// their model up by name in that one list). A file that does not read back right is deleted, and *bad says
// which, so it is downloaded again.
static uint8_t *loadModels(const int *ms, int n, int *bad) {
  File f[2];
  PackHead h[2];
  size_t header = 4, data = 0;
  *bad = -1;
  for (int k = 0; k < n; k++) {
    char path[16];
    modelPath(ms[k], path);
    f[k] = FFat.open(path, "r");
    if (!f[k] || !readHead(f[k], h[k], modelDesc(ms[k]))) {
      for (int j = 0; j <= k; j++) if (f[j]) f[j].close();
      FFat.remove(path);
      *bad = ms[k];
      return nullptr;
    }
    header += PACK_NAME + 4 + h[k].nf * (PACK_NAME + 8);
    for (uint32_t i = 0; i < h[k].nf; i++) data += h[k].len[i];
  }
  uint8_t *b = (uint8_t *)ps_malloc(header + data);
  if (!b) { for (int k = 0; k < n; k++) f[k].close(); return nullptr; }
  uint8_t *p = b;
  auto u32 = [&](uint32_t v) { memcpy(p, &v, 4); p += 4; };
  u32(n);
  uint32_t at = header;
  for (int k = 0; k < n; k++) {
    memcpy(p, h[k].name, PACK_NAME); p += PACK_NAME;
    u32(h[k].nf);
    for (uint32_t i = 0; i < h[k].nf; i++) { memcpy(p, h[k].fname[i], PACK_NAME); p += PACK_NAME; u32(at); u32(h[k].len[i]); at += h[k].len[i]; }
  }
  bool ok = true;
  at = header;
  for (int k = 0; k < n; k++) {
    for (uint32_t i = 0; i < h[k].nf && ok; i++) {
      ok = f[k].seek(h[k].off[i]) && f[k].read(b + at, h[k].len[i]) == h[k].len[i];
      at += h[k].len[i];
    }
    f[k].close();
  }
  if (!ok) { free(b); return nullptr; }
  return b;
}

// Loading is split by where it may run. Internal RAM is short once Matter has started, so the download
// task has its stack in PSRAM, and such a task must not touch flash. File reads and writes therefore run
// in voiceTick() (the main loop): it reads the saved models, or starts a download and saves what comes back.
static uint8_t *volatile dlBuf = nullptr;  // a finished download, for voiceTick to save
static volatile size_t dlLen = 0;
static volatile int dlModel = -1;
static volatile bool dlFailed = false;

static void downloadTask(void *arg) {
  int m = (int)(intptr_t)arg;
  while (WiFi.status() != WL_CONNECTED) delay(1000);
  uint8_t *b = nullptr;
  size_t len = 0;
  for (int tries = 0; tries < 3 && !b; tries++) { b = downloadModel(m, len); if (!b) delay(5000); }
  if (b) { dlModel = m; dlLen = len; dlBuf = b; } else dlFailed = true;
  vTaskDeleteWithCaps(nullptr);
}

// Called from voiceTick only.
static void ensureModel() {
  if (dlBuf) {  // a download finished: save it; the next call loads it
    uint8_t *b = dlBuf;
    char path[16];
    modelPath(dlModel, path);
    File f = FFat.open(path, "w");
    bool ok = f && f.write(b, dlLen) == dlLen;
    if (f) f.close();
    if (!ok) { FFat.remove(path); modelState = "error"; Serial.println("[voice] could not save the model (FFat full?)"); }
    free(b);
    dlBuf = nullptr;
    loaderBusy = false;
    return;
  }
  if (dlFailed) { dlFailed = false; loaderBusy = false; modelState = "error"; return; }
  if (!fsReady || !bootDone || loaderBusy || pendingBuf || releaseReq || !(cfg.on || enrolling)) return;
  int word = cfg.word;
  bool wantCmd = cfg.cmd && cfg.on;
  if (wnData && wnWord == word && mnOn == wantCmd) return;
  int key = word * 2 + wantCmd;
  if (key == lastFailKey) return;
  if (wnData || modelBuf) { releaseReq = true; return; }  // PSRAM has no room for two copies: free the old ones first
  int ms[2] = {word, MODEL_CMD};
  int n = wantCmd ? 2 : 1;
  for (int k = 0; k < n; k++) {
    char path[16];
    modelPath(ms[k], path);
    if (FFat.exists(path)) continue;
    modelState = "downloading";
    loaderBusy = true;
    if (xTaskCreatePinnedToCoreWithCaps(downloadTask, "voice_dl", 8192, (void *)(intptr_t)ms[k], 1, nullptr, 0, MALLOC_CAP_SPIRAM) != pdPASS) {
      loaderBusy = false;
      modelState = "error";
      lastFailKey = key;
    }
    return;
  }
  modelState = "loading";
  int bad;
  uint8_t *b = loadModels(ms, n, &bad);
  if (!b) { if (bad < 0) { modelState = "error"; lastFailKey = key; } return; }  // a bad file is downloaded again
  pendingWord = word;
  pendingCmd = wantCmd;
  pendingBuf = b;  // the audio task takes it (takeModel) and sets modelState
}

// ---------- public ----------
void voiceBegin(int micPin, int lightPin) {
  events = xQueueCreate(4, sizeof(VoiceEvent));
  vp.begin("voice");
  cfg.on = vp.getBool("on", false);
  cfg.word = min((int)vp.getUChar("word", 0), VOICE_WORD_N - 1);
  cfg.sens = min(vp.getUChar("sens", 1), (uint8_t)2);
  cfg.match = vp.getBool("match", false);
  cfg.strict = min(vp.getUChar("strict", 1), (uint8_t)2);
  cfg.boost = vp.getUChar("boost", 1);
  cfg.cmd = vp.getBool("cmd", false);
  if (cfg.boost != 1 && cfg.boost != 2 && cfg.boost != 4 && cfg.boost != 8) cfg.boost = 1;

  ring = (int16_t *)ps_calloc(RING, sizeof(int16_t));
  emb = (float *)ps_calloc(VOICE_MAX_SAMPLES * D, sizeof(float));
  anaBuf = (float *)ps_malloc(sizeof(float) * WIN);
  cep = (float *)ps_malloc(sizeof(float) * NFRAMES * NCEP);
  fEnergy = (float *)ps_malloc(sizeof(float) * NFRAMES);
  fPitch = (float *)ps_malloc(sizeof(float) * NFRAMES);
  fftBuf = (float *)heap_caps_aligned_alloc(16, sizeof(float) * NFFT * 2, MALLOC_CAP_SPIRAM);
  hamming = (float *)ps_malloc(sizeof(float) * FRAME);
  cmdText = (char *)ps_calloc(CMD_MAX, CMD_LEN);
  cmdPh = (char *)ps_calloc(CMD_MAX, CMD_LEN);
  if (!ring || !emb || !anaBuf || !cep || !fEnergy || !fPitch || !fftBuf || !hamming || !cmdText) { Serial.println("[voice] no PSRAM"); return; }
  featuresInit();

  adc_unit_t u1, u2;
  if (adc_continuous_io_to_channel(micPin, &u1, &micCh) != ESP_OK || adc_continuous_io_to_channel(lightPin, &u2, &lightCh) != ESP_OK ||
      u1 != ADC_UNIT_1 || u2 != ADC_UNIT_1) { Serial.println("[voice] pins are not on ADC1"); return; }
  adc_continuous_handle_cfg_t hc = {};
  hc.max_store_buf_size = 6144;  // 48 ms; DMA memory has to be internal RAM
  hc.conv_frame_size = 1024;
  if (adc_continuous_new_handle(&hc, &adcH) != ESP_OK) { Serial.println("[voice] ADC handle failed"); return; }
  adc_digi_pattern_config_t pat[1 + LIGHT_REPEAT] = {};
  pat[0].atten = ADC_ATTEN_DB_12; pat[0].channel = micCh; pat[0].unit = ADC_UNIT_1; pat[0].bit_width = SOC_ADC_DIGI_MAX_BITWIDTH;
  pat[1] = pat[0]; pat[1].channel = lightCh;
  for (int i = 2; i <= LIGHT_REPEAT; i++) pat[i] = pat[1];
  adc_continuous_config_t cc = {};
  cc.pattern_num = 1 + LIGHT_REPEAT;
  cc.adc_pattern = pat;
  cc.sample_freq_hz = SR * (1 + LIGHT_REPEAT);  // 80 kHz, under the S3's 83.3 kHz limit
  cc.conv_mode = ADC_CONV_SINGLE_UNIT_1;
  cc.format = ADC_DIGI_OUTPUT_FORMAT_TYPE2;
  if (adc_continuous_config(adcH, &cc) != ESP_OK || adc_continuous_start(adcH) != ESP_OK) { Serial.println("[voice] ADC start failed"); return; }
  adcOn = true;
  // 16 KB: MultiNet's grapheme-to-phoneme step (when commands change) needs more than detection does.
  xTaskCreatePinnedToCoreWithCaps(audioTask, "audio", 16384, nullptr, 3, nullptr, 1, MALLOC_CAP_SPIRAM);
  Serial.printf("[voice] mic on GPIO%d, light on GPIO%d, %s\n", micPin, lightPin, cfg.on ? "wake word on" : "wake word off");
}

void voiceBootDone() { bootDone = true; }

void voiceFsReady() {
  if (!emb) return;
  loadSamples();
  fsReady = true;
}

int voiceLight() { return !adcOn ? -1 : lightVal < 0 ? -2 : lightVal; }
bool voiceEnrolling() { return enrolling; }

void voiceDiag(char *out, size_t n) {
  int k = snprintf(out, n, "stage %d model %s word %d on %d fs %d boot %d busy %d ch:", stage, (const char *)modelState, wnWord, cfg.on, fsReady, bootDone, loaderBusy);
  for (int i = 0; i < 16; i++) if (chSeen[i]) k += snprintf(out + k, n - k, " %d=%lu", i, (unsigned long)chSeen[i]);
  snprintf(out + k, n - k, " raw %d %d-%d sd %d cross %dHz rails %d%% light %d rate %d/%d", rawMeanV, rawMinV, rawMaxV, stdRaw, crossHz, railPct, lightVal, rate, lightRateV);
}

void voiceTick() {
  static uint32_t checkAt = 0;
  if (dlBuf || millis() - checkAt > 1000) { checkAt = millis(); ensureModel(); }  // starts (or retries) the model load
  if (!pendSave) return;
  float e[D];
  memcpy(e, pendEmb, sizeof(e));
  uint8_t spot = pendSpot;
  pendSave = false;
  appendSample(e, spot);
}
int voiceSamples() { return nSamples; }
uint8_t voiceLevel() { return level; }

VoiceEvent voicePoll() {
  VoiceEvent e = VE_NONE;
  if (events) xQueueReceive(events, &e, 0);
  return e;
}

VoiceCfg voiceConfig() { return cfg; }

void voiceConfigure(const VoiceCfg &c) {
  xSemaphoreTake(lock, portMAX_DELAY);
  bool sens = c.sens != cfg.sens;
  cfg = c;
  cfg.word = min((int)cfg.word, VOICE_WORD_N - 1);
  xSemaphoreGive(lock);
  vp.putBool("on", cfg.on); vp.putUChar("word", cfg.word); vp.putUChar("sens", cfg.sens);
  vp.putBool("cmd", cfg.cmd);
  vp.putBool("match", cfg.match); vp.putUChar("strict", cfg.strict); vp.putUChar("boost", cfg.boost);
  if (sens) resetThreshold = true;
  if (!cfg.on && !enrolling) modelState = wnData ? "ready" : "off";
  // voiceTick() loads the model for the new word within a second
}

void voiceSetCommands(const char *const *phrases, const char *const *phonemes, const int16_t *ids, int n) {
  if (!cmdText || !cmdPh) return;
  xSemaphoreTake(lock, portMAX_DELAY);
  bool same = n == cmdN;
  for (int i = 0; i < n && same; i++)
    same = ids[i] == cmdIds[i] && !strncmp(phrases[i], cmdText + i * CMD_LEN, CMD_LEN - 1) && !strncmp(phonemes[i], cmdPh + i * CMD_LEN, CMD_LEN - 1);
  if (!same) {
    cmdN = min(n, CMD_MAX);
    for (int i = 0; i < cmdN; i++) { strlcpy(cmdText + i * CMD_LEN, phrases[i], CMD_LEN); strlcpy(cmdPh + i * CMD_LEN, phonemes[i], CMD_LEN); cmdIds[i] = ids[i]; }
  }
  xSemaphoreGive(lock);
  if (!same) cmdDirty = true;
}

int voiceCommand() { return lastCmd; }

int voiceCommandList(char *out, size_t n) {  // the phrases, one per line
  xSemaphoreTake(lock, portMAX_DELAY);
  size_t k = 0;
  out[0] = 0;
  for (int i = 0; i < cmdN && k + 2 < n; i++) k += snprintf(out + k, n - k, "%s\n", cmdText + i * CMD_LEN);
  int c = cmdN;
  xSemaphoreGive(lock);
  return c;
}
const char *voiceHeard() { return lastHeard; }

void voiceEnroll(bool on, int spot) {
  enrolling = on;
  curSpot = constrain(spot, 0, VOICE_SPOTS - 1);
  enrollAt = millis();
}

void voiceClear() {
  xSemaphoreTake(lock, portMAX_DELAY);
  nSamples = 0;
  limit = 0;
  pendSave = false;
  FFat.remove(SAMPLE_FILE);
  xSemaphoreGive(lock);
}

void voiceStatus(VoiceStatus &s) {
  s.model = (const char *)modelState;
  if (!cfg.on && !enrolling && !wnData && !loaderBusy) s.model = "off";
  s.progress = dlProgress;
  s.adc = adcOn;
  s.rate = rate;
  xSemaphoreTake(lock, portMAX_DELAY);
  s.samples = nSamples;
  memset(s.spotCount, 0, sizeof(s.spotCount));
  for (int i = 0; i < nSamples; i++) s.spotCount[spotOf[i]]++;
  s.lastAt = lastAt;
  s.lastResult = lastResult;
  s.lastConfidence = lastConf;
  xSemaphoreGive(lock);
  s.enrolling = enrolling;
  s.spot = curSpot;
  s.noise = noiseLevel;
  s.commands = mnOn;
  s.listening = listening;
  s.rawMean = rawMeanV; s.rawMin = rawMinV; s.rawMax = rawMaxV; s.lightRate = lightRateV;
}

size_t voiceRecord(int16_t *out, size_t n) {
  if (!ring) return 0;
  n = min(n, (size_t)RING);
  uint32_t end = ringPos;
  for (size_t i = 0; i < n; i++) out[i] = ring[(end - n + i) % RING];
  return n;
}
