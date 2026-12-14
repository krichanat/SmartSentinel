// Voice: wake word (Espressif ESP-SR WakeNet) and voice match on the MAX4466 microphone.
//
// The microphone and the light sensor share ADC1, which runs in continuous (DMA) mode for audio, so the
// light sensor is read from the same stream (voiceLight) instead of analogRead.
#pragma once
#include <Arduino.h>

static const int VOICE_MAX_SAMPLES = 300;  // voice match samples kept on the hub
static const int VOICE_SPOTS = 8;          // places in the room the app asks for (counted per place)
static const int VOICE_MIN_SAMPLES = 10;   // voice match turns on from this many samples

struct VoiceWord { const char *id; const char *label; };
extern const VoiceWord VOICE_WORDS[];
extern const int VOICE_WORD_N;

enum VoiceEvent : uint8_t {
  VE_NONE,
  VE_WAKE,      // wake word heard, voice match off (or not enough samples)
  VE_OWNER,     // wake word heard and the voice matched
  VE_STRANGER,  // wake word heard, someone else's voice
  VE_SAMPLE,    // enrolling: a sample was kept
  VE_RETRY,     // enrolling: heard the word but the recording was too short or quiet
  VE_LISTEN,    // after the wake word: listening for a command
  VE_COMMAND,   // a command was recognised: voiceCommand() says which
  VE_NOCMD,     // listened, but no command was recognised
};

struct VoiceCfg {
  bool on = false;       // listen for the wake word
  uint8_t word = 0;      // index in VOICE_WORDS
  uint8_t sens = 1;      // 0 fewer false wakes, 1 normal, 2 hears more
  bool match = false;    // voice match
  uint8_t strict = 1;    // 0 relaxed, 1 normal, 2 strict
  uint8_t boost = 1;     // digital gain: 1, 2, 4 or 8
  bool cmd = false;      // voice commands after the wake word (MultiNet7, English)
};

struct VoiceStatus {
  const char *model;     // "off", "loading", "downloading", "ready", "error"
  int progress;          // download percent
  bool adc;              // microphone stream running
  int rate;              // microphone samples per second, measured
  int samples;
  bool enrolling;
  int spot;
  uint16_t spotCount[VOICE_SPOTS];
  uint32_t lastAt;       // unix time of the last wake word (0 = none yet)
  int lastResult;        // VoiceEvent of the last wake word
  int lastConfidence;    // 0..100, 50 and up passes
  int noise;             // room level, 0..100 (same scale as voiceLevel)
  int rawMean, rawMin, rawMax;  // microphone ADC readings (0..4095) over the last 100 ms, for checking the wiring
  int lightRate;         // light sensor readings per second (should match the mic's)
  bool commands;         // the command model is loaded
  bool listening;        // listening for a command right now
};

void voiceBegin(int micPin, int lightPin);  // before any analogRead of the light pin
void voiceFsReady();                        // FFat is mounted: load samples and the wake word model
int voiceLight();                           // light sensor 0..4095; -1 stream not running (use analogRead), -2 no reading yet
bool voiceEnrolling();
void voiceTick();
void voiceBootDone();                        // call once Matter has started: the model loads after that
void voiceDiag(char *out, size_t n);         // one line about the ADC stream, for /api/info                           // from loop(): file writes the audio task may not do
int voiceSamples();
uint8_t voiceLevel();                       // microphone level 0..100 over the last ~100 ms
VoiceEvent voicePoll();                     // next event for the screen, VE_NONE when there is none
VoiceCfg voiceConfig();
void voiceConfigure(const VoiceCfg &c);     // saves, and loads another wake word if needed
void voiceEnroll(bool on, int spot);
// The commands MultiNet listens for after the wake word: English text (lower case), its phonemes in
// esp-sr's alphabet, and the id voiceCommand() returns for each (several phrases may share an id).
// Applied within a moment.
void voiceSetCommands(const char *const *phrases, const char *const *phonemes, const int16_t *ids, int n);
int voiceCommandList(char *out, size_t n);  // the phrases, one per line; returns how many
int voiceCommand();                         // id of the last command recognised, -1 none
const char *voiceHeard();                   // what MultiNet heard last
void voiceClear();                          // forget all voice match samples
void voiceStatus(VoiceStatus &s);
size_t voiceRecord(int16_t *out, size_t n); // the newest n microphone samples (16 kHz), for checking the mic
