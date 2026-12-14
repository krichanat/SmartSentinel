# อธิบายโค้ด Smart Sentinel

แบ่งเป็น 3 ส่วน: เฟิร์มแวร์ตัวหลัก (ESP32-S3), เฟิร์มแวร์กล้อง (ESP32-CAM) และแอป Android

---

## 1. ตัวหลัก — `firmware/sentinel-hub/sentinel-hub.ino`

### โครงสร้างโดยรวม
งานแบ่งเป็น 2 ฝั่ง:
- **`loop()` บน core 1** ทำงานเป็นจังหวะ:
  - อ่านเซ็นเซอร์ทุก 2 วิ
  - เช็คกล้องทุก 5 วิ
  - วาดจอทุก 250 ms
  - ตรวจปุ่ม BOOT, ไฟแจ้งเตือน และคำสั่งจาก Serial
- **เว็บเซิร์ฟเวอร์ 2 ตัว** (`esp_http_server`) ทำงานใน task ของตัวเอง:
  - HTTP พอร์ต 80 ใช้ในบ้าน
  - HTTPS พอร์ต 443 ใช้ผ่าน port forward

ตัวแปรที่ทั้ง loop และเว็บเซิร์ฟเวอร์ใช้ร่วมกัน (อุณหภูมิ, เอาต์พุต, alert) ถูกป้องกันด้วย `Guard` ซึ่งเป็น mutex แบบล็อกตอนสร้างและปลดตอนออกจากบล็อก (RAII) จึงไม่มีจังหวะที่สองฝั่งอ่านเขียนชนกัน

### การเก็บค่า (`Preferences` = NVS)
- `saveOutputs()`, `saveThresholds()`, `saveTokens()`, `saveWifi()` เขียนค่าลง flash
- ไฟดับแล้วเปิดใหม่ เอาต์พุตกลับมาอยู่สถานะเดิม ค่าเกณฑ์แจ้งเตือนกับโทรศัพท์ที่จับคู่ไว้ยังอยู่

### เซ็นเซอร์และการแจ้งเตือน
- **`dhtRead()`**: อ่าน DHT11 ด้วยโค้ดของเราเอง ไม่ได้ใช้ไลบรารี Adafruit
  - เหตุผล: ไลบรารีนั้นปิด interrupt ไว้ตลอดการอ่าน แล้วจับเวลาด้วยการนับรอบ `digitalRead` ซึ่งใน esp32 core 4.x ช้าลง ทำให้ interrupt watchdog สั่งรีบูตตัวหลัก
  - โค้ดของเราเปิด interrupt ไว้ตลอด จับเวลาด้วย `esp_timer` และมี timeout ทุกขั้น
  - ถ้าโดน interrupt แทรกจนค่าเพี้ยน checksum จะไม่ผ่าน ค่านั้นจะถูกทิ้งแล้วอ่านใหม่รอบถัดไป
- **`readSensor()`**
  - อ่าน DHT11 ผ่าน `dhtRead()`
  - ถ้าอ่านพลาด 5 ครั้งติด จะยก alert `sensor_fault`
  - เทียบกับเกณฑ์แบบมี **hysteresis** 1 °C / 2 %: alert ขึ้นเมื่อเกินเกณฑ์ แต่จะหายก็ต่อเมื่อค่ากลับเข้ามาเลยเกณฑ์อีกนิด ค่าที่แกว่งอยู่ตรงขอบจึงไม่สร้าง event รัวๆ
- **`updateAlert(bit, cond, ...)`**
  - เก็บ alert ทั้งหมดใน `activeAlerts` (1 บิตต่อ 1 ประเภท)
  - เรียก `addEvent()` เฉพาะตอนสถานะ **เปลี่ยน** เท่านั้น
- **`addEvent()`**
  - เก็บลง ring buffer 32 ช่อง แต่ละช่องมี id ที่เพิ่มขึ้นเรื่อยๆ
  - แอปขอเฉพาะ event ใหม่ด้วย `/api/events?since=<id>`

### ลิงก์กล้อง (fan-out)
มือถือไม่ได้ต่อกล้องตรง ตัวหลักเป็นคนกลาง:
- **`camRequest()` / `camGet()`**
  - ต่อ HTTP ไปที่ `192.168.4.2` พร้อมส่ง header `X-Sentinel-Key` ที่มีเฉพาะสองบอร์ดนี้รู้
  - `camGet` อ่าน body ตาม Content-Length หรือ chunked แล้วจบทันที ไม่ต้องรอกล้องปิด socket (เปิด/ปิดไฟกล้องใช้เวลาประมาณ 0.25 วิ)
- **`loop()`**: เรียก `/status` ทุก 5 วิ ถ้าไม่ตอบจะยก alert `camera_offline`
  - จะยกก็ต่อเมื่อเคยเห็นกล้องมาแล้วอย่างน้อยครั้งเดียว ถ้าไม่มีกล้องตั้งแต่แรกก็ไม่เตือน
- **`upstreamLoop()`**
  - task ที่เปิด `/stream` ของกล้อง (พอร์ต 81) แค่ **สายเดียว**
  - อ่าน MJPEG ทีละเฟรมตาม `Content-Length`
  - เขียนลง **บัฟเฟอร์ 2 ช่องใน PSRAM**: เขียนช่องที่ไม่ใช่ `published` เสร็จแล้วค่อยสลับ `published` และเพิ่ม `frameSeq`
  - ถ้าทั้งสองช่องมีคนกำลังอ่านอยู่ จะทิ้งเฟรมนั้น กล้องจึงไม่ต้องรอใคร
  - ไม่มีคนดูเหลือแล้ว (`subscribers == 0`) task จะปิดตัวเอง
    - ต้องปล่อย `Guard` ก่อนเรียก `vTaskDelete` เพราะ `vTaskDelete` ไม่ return ถ้าไม่ปล่อยก่อน mutex จะค้างอยู่ตลอดไป และทั้งระบบจะ deadlock
- **`streamHandler()` + `streamClientTask()`**
  - ทุกคนที่ดูได้ task ของตัวเอง ใช้ `httpd_req_async_handler_begin` เพื่อไม่ให้บล็อกเว็บเซิร์ฟเวอร์
  - เมื่อ `frameSeq` เปลี่ยน จะส่งเฟรมล่าสุดออกไป
  - ดูพร้อมกันได้สูงสุด 3 คน
- **คำสั่ง `camtest`**: ดึงภาพ 5 วิผ่านทางเดียวกับที่มือถือใช้ แล้วบอก fps (วัดได้ประมาณ 20 fps ที่ VGA)

### ความปลอดภัย
- **การจับคู่**
  - กด BOOT ค้าง 1 วิ จะได้รหัส 6 หลักจาก `esp_random()` ใช้ได้ 2 นาที
  - `/api/pair` ตรวจรหัส แล้วออก token สุ่ม 32 ตัว (เก็บได้ 4 เครื่อง)
- **`fromLan()`**: ดูไอพีต้นทาง (`peerIp()`) ว่าเป็นเครือข่ายภายใน (10/8, 172.16/12, 192.168/16) ถ้ามาจากอินเทอร์เน็ตจะได้ `pair_at_home` จึงจับคู่จากนอกบ้านไม่ได้
- **`authorized()`**
  - ตรวจ header `Authorization: Bearer <token>`
  - ผิดเกิน 20 ครั้งใน 1 นาที จะล็อกทุกคำขอ 60 วิ (ตอบ 429) และสร้าง event `auth_lock`
- **HTTPS**
  - `httpd_ssl_start()` ใช้ใบรับรอง EC P-256 ที่ `tools/gen-secrets.sh` สร้างไว้
  - ค่า SHA-256 ของใบรับรองส่งไปใน `/api/info` และตอนจับคู่ (`"tls"`) ให้แอป pin ไว้
  - หน้า setup Wi-Fi อยู่บน HTTP และใช้ได้เฉพาะคนที่ต่อ AP ของตัวหลัก (`fromAp()`)

### จอ OLED (`drawOled()`)
- วนหน้าอัตโนมัติ: อุณหภูมิ/ความชื้น → อุปกรณ์ → เครือข่าย → Google Home
- หน้าที่สำคัญกว่าจะแทรกขึ้นมาก่อน:
  - รหัสจับคู่ ตอนกำลังจับคู่
  - ชื่อและรหัส Wi-Fi สำหรับตั้งค่า ตอนยังไม่ได้ตั้ง Wi-Fi บ้าน
  - หน้า alert แบบกะพริบ ตอนมี alert
- ไฟ RGB บนบอร์ดกะพริบแดงตอนมี alert (ถ้าผู้ใช้ไม่ได้เปิดไฟเองอยู่)

### อากาศนอกบ้าน, ประวัติ, กันจอเบิร์น
- `weatherTask` ดึงพยากรณ์แล้วดึง PM2.5/AQI จาก Open-Meteo Air Quality ตามพิกัดเดียวกัน (`aqPm25`, `aqAqi`)
- `historyTask` (core 0): ทุกช่อง 5 นาทีเก็บ `HistPoint` (เวลา, อุณหภูมิ, ความชื้น, PM2.5, อุณหภูมิ/ความชื้นนอกบ้าน) ลงวงแหวน 2016 จุดใน PSRAM แล้วเซฟ `/history.bin` บน FFat ทุก 30 นาที (เขียน `.tmp` แล้ว rename กันไฟล์พัง)
- `GET /api/history?hours=1..168` ส่ง JSON แบบ chunked: `{"interval":300,"points":[[t,temp,hum,pm,outT,outH],...]}`
- `burnInShift()`: เลื่อนบัฟเฟอร์ U8g2 ตามวง 8 ตำแหน่ง ±1 พิกเซลทุก 2 นาที โดยดูกรอบของพิกเซลที่ติดก่อน เลยเลื่อนได้เฉพาะด้านที่มีที่ว่าง

### Matter (Google Home)
- `matterStart()`: สร้างรหัสตั้งค่า (passcode + discriminator) แบบสุ่มเก็บใน NVS แล้วเปิด endpoint 4 ตัว: `MatterTemperatureSensor`, `MatterHumiditySensor`, `MatterOnOffPlugin` (จอ), `MatterColorLight` (ไฟ RGB)
- callback ของ Matter แค่ตั้ง flag (`mtScreenReq`, `mtLedReq`) แล้ว `matterLoop()` ใน loop หลักทำงานจริงภายใต้ล็อก เลยไม่มีการแย่งล็อกข้ามเธรด
- `matterLoop()` ทุก 1 วิ: ส่งอุณหภูมิ/ความชื้นที่เปลี่ยนเกิน 0.05°/0.5% ให้ Matter, ซิงก์สถานะจอและไฟ, คงชื่อ `sentinel.local` ไว้ด้วย `mdns_delegate_hostname_add` (Matter เปลี่ยนชื่อ host เป็น MAC)
- `matterLeaveAll()`: ลบทุก fabric จาก `FabricTable` ไม่ใช้ `Matter.decommission()` เพราะมันล้างพาร์ทิชัน NVS ทั้งก้อน (Wi-Fi และการตั้งค่าจะหายด้วย) พอไม่มี fabric แล้วตัวหลักจะรีสตาร์ตเพื่อเปิดหน้าต่างรับการเพิ่มใหม่
- `crash_run` ใน NVS นับรีเซ็ตจากแครช ถ้าครบ 3 ข้าม Matter (safe mode) และล้างค่าเมื่อทำงานได้ 2 นาที
- `drawMatterCode()`: วาด QR ด้วย `esp_qrcode_generate` บนสี่เหลี่ยมสว่าง (สแกนเนอร์ต้องการโมดูลดำบนพื้นขาว) พร้อมรหัส 11 หลัก

### UI บนจอ OLED
- ภาพจอให้แอป: ทุกที่ที่ส่งภาพหรือเปลี่ยนความสว่าง/เปิดปิดจอเรียก `oledShow()`, `oledContrast()`, `oledPower()` แทน U8g2 ตรงๆ ซึ่งก็อปบัฟเฟอร์ 1024 ไบต์ไว้ใน `mirror` พร้อม contrast, power และเลข `mirrorSeq` (ใช้ `portMUX` เพราะเรียกได้จากหลาย task)
  - `GET /api/oled`: เฟรมเดียว 1032 ไบต์ (`OL`, power, contrast, seq 4 ไบต์, บัฟเฟอร์) content type `image/x-sentinel-oled` เพื่อให้ relay ผ่านคลาวด์ส่งเป็น base64
  - `GET /api/oled/stream`: task แยก (`oledStreamTask`) ส่งเฟรมต่อกันทุกครั้งที่ `mirrorSeq` เปลี่ยน เช็กทุก 15 ms และส่งซ้ำทุก 2 วิ เพื่อรู้ว่าแอปปิดไปแล้ว ดูพร้อมกันได้ 3 เครื่อง
  - แอป: `OledFrame` แปลงไบต์, `HubRepository.oledFrames()` ใช้ stream ในบ้านและ poll 0.5 วิ ผ่านคลาวด์, `OledMirror` วาดเป็น Bitmap 128×64 ขยายแบบ nearest neighbor ขนาด 29.42×14.70 มม. ตาม xdpi/ydpi ของจอ
- `drawHeader()`: ชื่อหน้าซ้าย ไอคอน XBM 8×8 ขวา (`IC_WIFI`, `IC_CAM`, `IC_CLOUD`, `IC_ALERT`) เส้นใต้หัว และถ้า `hdrPages > 1` จะวาดช่วงหนาบอกหน้าปัจจุบัน
- เปลี่ยนหน้าแบบเลื่อน: `drawOled()` เก็บภาพล่าสุดที่ส่งจอไว้ใน `lastFrame` พอ `nextPage()` ถูกเรียกจะคัดลอกไป `slideFrom` แล้ว 300 ms ต่อจากนั้นประกอบภาพทีละคอลัมน์ (บัฟเฟอร์ U8g2 เป็น 8 แถว × 128 ไบต์ ไบต์ละ 8 พิกเซลแนวตั้ง จึงเลื่อนแนวนอนได้ด้วยการย้ายไบต์) ระยะเลื่อน = `easeStandard(p) × 128` ระหว่างนี้ loop วาดทุก 20 ms
- เมนู: `MENU[]` มี `ItemId` แยกจากลำดับ เลยเรียงใหม่ได้โดยไม่ต้องแก้ `menuGet/menuSet/menuSave` ค่าตัวเลขมี `presets` ตรงกับแอป `nextPreset()` หาค่าถัดไป (ค่าที่ไม่อยู่ในรายการข้ามไปตัวที่มากกว่าตัวแรก) กดค้างในหน้าปรับค่าคืนค่า `editBefore`
- `drawSwitch()` วาดสวิตช์ 15×8 ด้วยสีวาดปัจจุบัน ใช้ได้ทั้งในแถวปกติและแถวที่กลับสี; `drawHint()` เขียนคำแนะนำท่าแตะด้านล่าง

### เสียง — `voice.cpp` / `voice.h`
แยกเป็นไฟล์ของตัวเอง (`.cpp` คอมไพล์แยก ไม่โดนตัวสร้าง prototype ของ Arduino) `.ino` ใช้แค่ฟังก์ชันใน `voice.h`

- **ไมค์ + เซนเซอร์แสง:** ADC1 ใช้ continuous mode (DMA) กับ oneshot (`analogRead`) พร้อมกันไม่ได้ เลยตั้ง pattern 2 ช่อง (GPIO5 ไมค์, GPIO7 แสง) ที่ 32 kHz ได้ช่องละ 16 kHz
  - `audioTask` (core 1, stack อยู่ใน PSRAM) แยกค่าตาม `type2.channel`
  - ค่าแสงเฉลี่ยทุก 320 ตัวอย่าง (20 ms) แล้ว `voiceLight()` ส่งให้ `lightRead()` ใน `.ino` แทน `analogRead`
  - เสียง: ลบ DC ด้วย high-pass หนึ่งขั้น คูณ 16 × boost เป็น int16 เก็บใน ring 2 วิ (PSRAM) แล้วป้อน WakeNet ทีละ 512 ตัวอย่าง
  - ระดับเสียงคิดทุก 100 ms เป็น dBFS แล้วแปลงเป็น 0..100; "เสียงห้อง" คือค่าต่ำสุดในทุก 5 วิ
- **โมเดลคำปลุก:** ใช้ WakeNet9 ของ Espressif (esp-sr 2.6.2 ที่อยู่ใน Arduino core)
  - `loaderTask` ดาวน์โหลด 3 ไฟล์จาก GitHub ของ esp-sr (commit ตายตัว) แล้วเช็ก SHA-256 ทุกไฟล์กับค่าใน `MODEL_HASH`
  - แพ็กแบบเดียวกับ `pack_model.py` แล้วเก็บใน FFat เป็น `/wnN.bin`
  - `srmodel_load()` อ่านโมเดลจาก RAM ได้ เลยไม่ต้องมีพาร์ทิชัน "model" และยังอัปเดต OTA ได้เหมือนเดิม
  - สลับโมเดลใน `audioTask` เท่านั้น (`takeModel()`) เพราะเป็น task เดียวที่เรียก WakeNet
  - ความไวคือ `set_det_threshold` = ค่าจากโมเดล ±0.04
- **Voice Match** (ESP-SR ไม่มี เลยเขียนเอง แบบผูกกับคำปลุกคำเดียว)
  - `analyse()` ใช้เสียง 1.8 วิ ก่อนตอนตรวจเจอ เฟรม 25 ms ทุก 10 ms: FFT 512 (esp-dsp) → mel 26 ช่อง → MFCC 12 ค่า และ pitch จาก autocorrelation
  - เฟรมที่มีเสียงพูดคือเฟรมที่ไม่เกิน 30 dB ใต้เฟรมดังสุด และสูงกว่าเสียงห้องอย่างน้อย 10 dB ถ้ามีไม่ถึง 20 เฟรมถือว่าสั้นหรือเบาไป
  - embedding 50 ค่า: MFCC เฉลี่ยในช่วงต้น กลาง ท้ายของคำ (36), ส่วนเบี่ยงเบน (12), log ของ pitch กลาง และช่วง pitch (2)
  - เทียบ: หารแต่ละค่าด้วยส่วนเบี่ยงเบนในตัวอย่างของเจ้าของ แล้วเอาระยะเฉลี่ยถึง 5 ตัวอย่างที่ใกล้สุด
  - เกณฑ์ผ่าน (`retrain()`): ให้ตัวอย่างแต่ละตัวเทียบกับตัวอื่น (leave-one-out) เอาเปอร์เซ็นไทล์ที่ 95 แล้วคูณ 1.45/1.2/1.0 ตามความเข้มงวด
  - ความตรงกันในแอป = 100 × (1.5 − คะแนน/เกณฑ์) ได้ 50 = พอดีเกณฑ์
  - ตัวอย่างเก็บใน `/vsamp.bin`: หัว 4 ไบต์ แล้วต่อกันตัวละ 1 + 200 ไบต์ (จุดในห้อง + float 50 ค่า) สูงสุด 300 ตัว
  - การเขียนไฟล์ทำใน `voiceTick()` จาก loop เพราะ task ที่ stack อยู่ใน PSRAM ห้ามเขียนแฟลช
- **จอ:** `.ino` อ่าน `voicePoll()` ใน loop
  - `VU_HEARD`: `drawVoiceHeard()` วาดวงแหวน 3 วงเริ่มห่างกัน 140 ms ขยายด้วย `easeStandard` แล้วผลขยายจาก 0 ใน 250 ms
  - `VU_ENROLL`: `drawVoiceEnroll()`
  - ตอนจออยู่ใน AOD จะปิด `aodActive` ก่อนเรียก `wakeScreen()` เพื่อไม่ให้เล่นอนิเมชัน morph ทับ และ `canMorph()` ไม่ทำงานระหว่างหน้าเสียง
- **API:** `GET/POST /api/voice` (`fillVoice()` ใช้ทั้งที่นี่และใน `/api/state`) และ `GET /api/voice/rec` (WAV สำหรับเช็กไมค์ HTTP ในบ้านเท่านั้น)
- **หน่วยความจำ:** buffer ทั้งหมดและ stack ของ `audioTask` อยู่ใน PSRAM เพราะ RAM ในชิปเหลือน้อย (Matter + TLS) DMA ของ ADC ต้องอยู่ใน RAM ในชิป 6 KB

### Google Home แบบคลาวด์ (`cloudTask`, core 0) และ `cloud/src/index.js`
- `cloudTask` ใช้ `esp_transport_ssl` + `esp_transport_ws` ของ ESP-IDF เปิด wss ไปที่ `SENTINEL_CLOUD_HOST/hub` พร้อม `Authorization: Bearer SENTINEL_CLOUD_KEY` ตรวจใบรับรองด้วย certificate bundle
- ส่ง `{"state":{...}}` ทุกครั้งที่ค่าเปลี่ยน (เช็กทุก 5 วิ), ส่ง `ping` ทุก 30 วิ, ถ้าไม่ได้ยินอะไรเกิน 75 วิจะต่อใหม่
- รับ `{"id":n,"cmd":{"screen":true}}` หรือ `{"cmd":{"out":{"id":"led","on":true,"color":"#00ff00"}}}` → `cloudRun()` ทำงานใต้ล็อกเดียวกับ HTTP แล้วตอบ `{"id":n,"state":{...}}`
- `tlsCalloc/tlsFree`: ตั้งด้วย `mbedtls_platform_set_calloc_free` ให้บล็อกตั้งแต่ 2 KB ของ mbedTLS ไปอยู่ PSRAM แรมภายในเลยพอสำหรับ Wi-Fi + Matter + TLS หลายตัวพร้อมกัน
- `matterLoop` ส่งสีไฟให้ Matter ด้วย และตั้ง `mtSyncing` ไว้ตอนอัปเดตเอง เพราะ `onChange` ของ Matter ทำงานกับการอัปเดตของเราเองด้วย ไม่งั้นสีจะเด้งกลับ
- Worker: ทุก request ส่งต่อไปที่ Durable Object ตัวเดียว (`Hub`) ที่ถือ WebSocket, token (เก็บเป็น SHA-256) และสถานะล่าสุด (`serializeAttachment`) ใช้ Hibernation API กับ auto-response `ping`→`pong` เลยไม่ต้องตื่นทุก 30 วิ
- **เข้าจากนอกบ้านผ่าน Worker (`relay()` ใน Worker, `relayHttp()` ในตัวหลัก)**
  - แอปเรียก `https://<worker>/api/...` พร้อม `Authorization: Bearer <token ของแอป>`
  - Worker เช็กว่าเป็น method + path ที่อนุญาต (`RELAY`), body ไม่เกิน 2 KB, ไอพีไม่ถูกบล็อก แล้วส่ง `{"id":n,"http":{"m","p","a","b"}}` ผ่าน WebSocket
  - ตัวหลัก `relayAllowed()` เช็กรายการเดียวกันซ้ำ, `relayAuth()` ตรวจ token ด้วยตัวนับล็อกเดียวกับ `authorized()` แล้วเรียก API ของตัวเองที่ `127.0.0.1:80` ด้วย `HTTPClient` กฎทุกอย่างของ handler เลยยังอยู่ครบ
  - คำตอบเก็บใน `PsBuf` (PSRAM, สูงสุด 256 KB) ถ้าเป็นรูป JPEG เข้ารหัส base64 (`mbedtls_base64_encode`) ใส่ `b64`, ถ้าเป็น JSON ใส่ `b` ตรงๆ ด้วย `serialized()`
  - Worker นับ 401 ต่อไอพี (`ban:<ip>` ใน storage) ผิด 10 ครั้งใน 10 นาทีบล็อก 15 นาที
  - `/api/state` มี `cloudHost` แอปเก็บไว้ใช้เป็นทางสุดท้าย
- OAuth: `/oauth/authorize` รับเฉพาะ redirect ของ Google, ใส่รหัสผิด 10 ครั้งล็อก 15 นาที; `/oauth/token` ออก access token 1 ชั่วโมงกับ refresh token; DISCONNECT ลบ token ทั้งหมด

### เครือข่าย
- `WIFI_AP_STA`: เปิด AP ของตัวเอง (192.168.4.1) และต่อ Wi-Fi บ้านไปพร้อมกัน
- mDNS ชื่อ `sentinel.local` และประกาศ service `_sentinel._tcp` ให้แอปค้นหาเจอเอง
- ถ้า Wi-Fi บ้านหลุด จะลอง reconnect ทุก 30 วิ

---

## 2. กล้อง — `firmware/sentinel-cam/sentinel-cam.ino`

- **`startCamera()`**: ตั้งค่า OV3660 ขาตาม AI-Thinker, ใช้ PSRAM 2 เฟรม, `CAMERA_GRAB_LATEST` (ให้ได้ภาพล่าสุดเสมอ), VGA คุณภาพ 12, กลับภาพแนวตั้ง
- **`findHub()` / `connectHub()`**
  - สแกนหา SSID `SmartSentinel-*` ที่สัญญาณแรงสุด แล้วต่อด้วยไอพีคงที่ 192.168.4.2
  - หลุดนานเกิน 15 วิ จะสแกนใหม่
- **เว็บเซิร์ฟเวอร์ 2 ตัว**
  - พอร์ต 80: `/status`, `/capture` และ `/control?res=&quality=&vflip=&hmirror=&light=`
  - พอร์ต 81: `/stream` (แบบเดียวกับตัวอย่าง CameraWebServer ของ Espressif)
  - ที่ต้องแยกเพราะ handler ของ stream วนค้างตลอดเวลาที่มีคนดู ถ้าอยู่เซิร์ฟเวอร์เดียวกัน `/status` จะตอบไม่ได้
  - stream เขียนลง socket ตรงๆ ด้วย `httpd_send` ไม่ใช้ chunked ตัวหลักจึงแยกเฟรมได้ง่าย
  - ทุก endpoint ต้องมี `X-Sentinel-Key` ถูกต้อง (`authorized()`) คนอื่นที่แอบต่อ AP มาจึงดูภาพไม่ได้

---

## 3. แอป Android — `android/app/src/main/java/com/smartsentinel/`

### ชั้นข้อมูล (`data/`)
- **`Models.kt`**
  - data class ที่ตรงกับ JSON ของตัวหลัก: `HubState`, `HubInfo`, `PairResponse`, `HubEvent` ฯลฯ
  - `Link`: สถานะการเชื่อมต่อ (NotPaired, Connecting, Online, Offline, Unauthorized, Demo)
  - `Route`: ต่อผ่านทางไหน (บ้าน / Wi-Fi ตัวหลัก / นอกบ้าน / คลาวด์)
- **`SentinelApi.kt`**
  - ไคลเอนต์ HTTP เบาๆ ด้วย `HttpURLConnection` ไม่ใช้ไลบรารีเพิ่ม
  - `stream()` แยก MJPEG ออกเป็นเฟรม `Bitmap` ใน `Flow`
  - **pin ใบรับรอง**: ถ้าเป็น `https` จะใช้ `pinnedFactory(pin)` เป็น `X509TrustManager` ที่คำนวณ SHA-256 ของใบรับรองจากเซิร์ฟเวอร์ แล้วเทียบกับค่าที่จำไว้ตอนจับคู่ ถ้าไม่ตรงจะตัดการเชื่อมต่อทันที **ก่อน** ส่ง token
  - hostname verifier ยอมทุกชื่อ เพราะชื่อเปลี่ยนได้ (DDNS/IP) ตัวยืนยันจริงคือลายนิ้วมือ
  - `publicTls = true` (ทางคลาวด์): ใช้การตรวจใบรับรองปกติของ Android เพราะ Worker มีใบรับรองสาธารณะ
- **`SettingsStore.kt`**: DataStore เก็บที่อยู่ในบ้าน, ที่อยู่นอกบ้าน, token, MAC, `tlsPin` และสวิตช์ต่างๆ
- **`HubDiscovery.kt`**: ใช้ `NsdManager` หา `_sentinel._tcp`
  - API 34 ขึ้นไปใช้ `registerServiceInfoCallback`
  - API 33 ใช้ `resolveService` (เพราะ minSdk 33)
- **`HubRepository.kt`** เป็นหัวใจของแอป:
  - `findRoute()` ลองต่อทีละทาง: ที่อยู่ในบ้าน → mDNS → 192.168.4.1 → `https://ที่อยู่นอกบ้าน` → `https://cloudHost` (ส่ง token ไปด้วยเพราะ Worker ไม่ส่งต่อถ้าไม่มี)
    - ถ้าอยู่ทางนอกบ้านหรือคลาวด์ จะเรียก `findRoute()` ใหม่ทุก 1 นาที กลับบ้านแล้วจึงสลับมาใช้ LAN
    - ทางคลาวด์ poll ทุก 3 วิ (เบื้องหลัง 15 วิ) และกล้องใช้ `snapshot()` ทุก 1 วิแทน MJPEG
    - ทุกทางต้องเจอ MAC ตรงกับที่จับคู่ไว้ จึงไม่ต่อผิดเครื่อง
  - `poll` ทุก 2 วิตอนเปิดแอปอยู่ และทุก 5 วิตอนอยู่เบื้องหลัง
  - `syncEvents()` ดึง event ใหม่แล้วส่งเป็นแจ้งเตือน
    - ใช้ `boot` (เลขสุ่มที่เปลี่ยนทุกครั้งที่ตัวหลักเปิดเครื่อง) ดูว่าตัวหลักรีบูตไปแล้วหรือยัง ถ้ารีบูต เลข event จะเริ่มนับ 1 ใหม่
    - แจ้งเตือน 1 อันต่อ 1 ประเภท alert ถ้ามีอันใหม่ประเภทเดิมจะทับอันเก่า
  - `pushHome()` ส่งสถานะ Google Home ไปให้จอ OLED (ส่งเฉพาะตอนมีการเปลี่ยนแปลง หรือทุก 60 วิ)
  - คำสั่ง (`setOutput`, `setThresholds`, `cameraControl`) คืนค่า `null` ถ้าสำเร็จ ถ้าไม่สำเร็จจะคืน error key ไปแสดงใน snackbar
  - โหมดตัวอย่าง (demo) สร้างข้อมูลปลอมให้ลองแอปได้โดยไม่ต้องมีบอร์ด

### หน้าใหม่
- **ที่มาของดีไซน์:**
  - สรุปคู่มือ Google ทุกหน้าที่ใช้อยู่ใน `docs/design/notes.md`
  - แบบที่เลือกใช้ (A ทั้ง 3 หัวข้อ) อยู่ใน `docs/design/moodboard.html`
- **โครงแอป** (`AppNav.kt`):
  - มี 3 แท็บ: หน้าหลัก, กิจกรรม, ตั้งค่า (แบบ Google Home)
  - กล้องกับอุปกรณ์เป็นหน้าที่เปิดจากการ์ด
- **การเปลี่ยนหน้า** ตามหน้า Applying transitions ของ M3:
  - สลับแท็บใช้ fade through
  - เข้าหน้าลึกใช้ forward/backward มาตรฐานของ Android (`HorizontalSharedAxisNavigationTransitions`) ไม่เด้ง
  - container transform ใช้จุดเดียวคือการ์ดกล้อง → ภาพสด (`components/Transitions.kt`) เพราะคู่มือให้ใช้กับ hero เท่านั้น
  - ถ้าเปิด "ปิดภาพเคลื่อนไหว" ในเครื่อง Compose จะข้าม animation ทั้งหมดเอง
- **หน้าแรก** (`home/HomeScreen.kt`) เรียงแบบหน้ารายละเอียดของ Pixel Weather:
  - `Hero`: อุณหภูมิตัวใหญ่ใช้ `displayLargeEmphasized` กับ tabular figures
  - `AlertCard`: การ์ดสี error container ขึ้นเฉพาะตอนมีปัญหา
  - `InsightCard`: ประโยคสรุปจาก `hourChange()`
  - การ์ดรายชั่วโมง
  - `MetricCard`: ความชื้นกับ PM2.5
  - `CameraCard`
  - การ์ดอุปกรณ์
  - **Grid:** `GridCells.Adaptive(360.dp)` ทำให้มือถือเป็นคอลัมน์เดียวตาม feed layout แบบ compact
  - **Item:** ทุกตัวมี `key` กับ `contentType`
- **ชิ้นส่วนแสดงค่า** (`history/Readings.kt`):
  - `HourlyRow`: แถวรายชั่วโมงแบบ Pixel Weather
    - ใช้ `reverseLayout` ให้ "ตอนนี้" อยู่ท้ายแถวและเห็นก่อน
    - ค่านอกช่วงปกติเป็นสีแดงคู่กับไอคอน
  - `DailyRanges`: แถวรายวันแบบพยากรณ์ 10 วัน มีแถบต่ำสุดถึงสูงสุดวาดด้วย Canvas
  - `StatusLine`: ไอคอนคู่กับข้อความเสมอ ไม่ใช้สีอย่างเดียว
  - `tabular()`: เปิด font feature `tnum` ให้ตัวเลขไม่ขยับ
- **ข้อมูล** (`history/Metric.kt`):
  - `buckets()`: รวมจุดทุก 5 นาทีเป็นรายชั่วโมงหรือรายวันตามเขตเวลาในเครื่อง
  - `hourChange()`: ส่วนต่างของค่าในชั่วโมงล่าสุด
  - `level()`: บอกว่าค่าปกติ สูง หรือต่ำ
- **หน้ารายละเอียด** (`history/HistoryScreen.kt`):
  - สลับ 24 ชม./7 วันด้วย connected button group (`ToggleButton` + `ButtonGroupDefaults.connected*ButtonShapes()`) แทน segmented button ที่ M3 เลิกแนะนำแล้ว
  - เอา Vico ออกจากโปรเจกต์ เพราะไม่ใช้กราฟเส้นแล้ว
- **ความลื่น:**
  - **Model:** ทุกคลาสใน `data/Models.kt` มี `@Immutable` ให้ Compose เทียบค่าด้วย `equals()` แล้วข้ามส่วนที่ไม่เปลี่ยน
  - **กล้อง:** `SentinelApi.stream()` ถอดรหัสภาพลง Bitmap 3 ใบที่ใช้วนซ้ำ (`inBitmap`) แทนการสร้างใหม่ทุกเฟรม
  - **Baseline Profile:** โมดูล `:baselineprofile` (`BaselineProfileGenerator`) ใช้สร้าง profile ส่วน `HomeScrollBenchmark` วัดเวลาต่อเฟรมแบบมีและไม่มี profile ทั้งสองต้องต่อมือถือจริงผ่าน adb
- `ghome/GoogleHomeScreen.kt`: ปุ่มเพิ่มเรียก `Matter.getCommissioningClient(context).commissionDevice()` พร้อม `setOnboardingPayload` (จาก QR ที่ตัวหลักส่งมา) แล้วเปิดหน้าของ Play services ด้วย `StartIntentSenderForResult`, ปุ่มรีเซ็ตมี `AlertDialog` ยืนยัน
- `settings/WeatherSettings.kt`: "ใช้ตำแหน่งของโทรศัพท์" ใช้ `LocationManager.getCurrentLocation` (ตำแหน่งคร่าวๆ) แล้วตั้งชื่อด้วย `Geocoder` แบบ listener (API 33)

### Google Home (`ghome/GoogleHomeBridge.kt`)
- อินเทอร์เฟซ `status` / `devices` / `setOn` / `attach` / `connect`
- `SdkHomeBridge.kt` ตัวจริง ใช้ Google Home APIs 1.12:
  - `Home.getClient` กับ `FactoryRegistry` ที่ลงทะเบียนเฉพาะ trait `OnOff` และชนิดอุปกรณ์ที่ใช้ (ไฟ ปลั๊ก สวิตช์ แอร์ เซ็นเซอร์)
  - `hasPermissions()` → สถานะ READY / NEEDS_PERMISSION / ERROR
  - `devices()` + `rooms()` + `types()` ของแต่ละเครื่อง → `HomeDevice` (ชื่อ ห้อง ชนิด เปิด/ปิด ออนไลน์)
  - `setOn` เรียก `OnOff.on()` / `off()` ของเครื่องนั้น
  - `MainActivity` เรียก `attach` ตอน onCreate เพื่อให้เปิดหน้ายินยอมของ Google ได้ ปุ่ม "เชื่อม Google Home" เรียก `requestPermissions(FORCE_LAUNCH)`
- `DemoHomeBridge` ใช้ในโหมดเดโม

### แจ้งเตือนและเบื้องหลัง
- **`notify/AlertNotifier.kt`**: ช่องแจ้งเตือน "alerts" (สำคัญ) กับ "monitor" (เงียบ สำหรับ service)
- **`service/MonitorService.kt`**: foreground service ประเภท `connectedDevice` ทำงานต่อหลังปิดแอป ถ้าเปิด "เฝ้าดูเบื้องหลัง" ไว้

### หน้าจอ (`ui/`) — Material 3 Expressive ทั้งหมด
- **`theme/Theme.kt`**: `MaterialExpressiveTheme` + dynamic color + `MotionScheme.expressive()` อนิเมชันทั้งหมดมาจาก motion scheme ของ M3 ไม่ได้เขียนเอง
- **`AppNav.kt`**: เลือกแถบนำทางตาม window size class
  - จอกว้างน้อยกว่า 600dp: `ShortNavigationBar` ด้านล่าง
  - กว้างแต่เตี้ยกว่า 480dp (มือถือแนวนอน): `ShortNavigationBar` แบบไอคอนอยู่ข้างชื่อ
  - กว้างและสูงพอ (แท็บเล็ต): `WideNavigationRail` ทางซ้าย
  - มี `SnackbarHostState` ตัวเดียวทั้งแอป (`LocalSnackbar`) แสดง error จากคำสั่ง
- **`components/Common.kt`**: `AppScaffold` (มี `LargeFlexibleTopAppBar` ที่ยุบตอนเลื่อน), `LinkChip`, `SectionHeader`
- **`home/HomeScreen.kt`**: การ์ดในกริดแบบปรับตามความกว้าง (คอลัมน์ละ 320dp) มีสถานะ, อุณหภูมิ, ภาพกล้อง (snapshot ทุก 5 วิ), อุปกรณ์ และ Google Home
- **`camera/CameraScreen.kt`**:
  - `SupportingPaneScaffold`: แท็บเล็ตเห็นตั้งค่าข้างภาพ มือถือเห็นตั้งค่าใต้ภาพ
  - `HorizontalFloatingToolbar` สำหรับถ่ายรูป เปิดไฟ กลับภาพ
  - `ToggleButton` แบบ connected สำหรับเลือกความละเอียด
- **`devices/`**: `SegmentedListItem` + สวิตช์ และตัวเลือกสีไฟ RGB ด้วย `FilledIconToggleButton`
- **`alerts/AlertsScreen.kt`**: `RangeSlider` ตั้งช่วงอุณหภูมิ/ความชื้น และประวัติ event
- **`settings/`**: จับคู่, ที่อยู่ในบ้าน/นอกบ้าน, แจ้งเตือน, ภาษา (`LocaleManager` ของ API 33) และหน้า `PairScreen`
- **`settings/HubDisplayScreen.kt`**: หน้า "จอของตัวหลัก", `AodScreen` และ `HubWeatherScreen` (route `HubDisplayRoute`, `AodRoute`, `HubWeatherRoute`)
  - ทำตาม Android settings guidelines: ภาพประกอบด้านบน (`OledPreview` วาดด้วย Text ตัวอักษร monospace สีขาวบนดำ สัดส่วน 2:1 เท่าจอ), `MainSwitch` (สวิตช์หลักทั้งแถว `toggleable` role Switch), กลุ่มมีหัวข้อ, `Footer` ใต้เส้นแบ่ง
  - `ChoiceDialog`: radio dialog ของ Android แตะแล้วเลือกและปิดทันที ตัวเลือกอยู่ใน `SLEEP_CHOICES`, `HAND_CHOICES`, `PAGE_CHOICES`, `AOD_OFF_CHOICES` ถ้าค่าปัจจุบันไม่อยู่ในรายการ (ตั้งจากที่อื่น) จะใส่เพิ่มให้เห็น
  - `WakeSheet`: ModalBottomSheet วาดแถบระยะด้วย `Canvas` (ระยะที่ตั้ง = สี primary, ค่าที่วัดได้ = เส้น tertiary) ค่าอัปเดตตามรอบ poll ของแอป (2 วิ)
  - ขั้นสูง: `advanced` เก็บใน `rememberSaveable` กางในหน้าเดิม
  - `HubScreenSettings.kt` เหลือแค่ตัวช่วยที่ใช้ร่วมกัน: `HubItem`, `HubToggle` (icon เป็น null ได้, ปิดได้ด้วย `enabled`), `HoursDialog`, `CalibrationSheet`
  - สวิตช์ "หน้าจอ" แค่บอกว่าจอติดอยู่ไหม (`d.on`) แถวตั้งค่าไม่ผูกกับมันแล้ว ตั้งค่าได้แม้จอดับ มีแค่แถวของเซนเซอร์ระยะที่ปิดเมื่อไม่มีเซนเซอร์ (`d.tof`)
- **`settings/VoiceScreen.kt`**: หน้า "เสียง" (`VoiceRoute`) และหน้าเก็บตัวอย่าง (`VoiceEnrollRoute`)
  - ใช้ชิ้นส่วนเดียวกับหน้าจอ (`PreviewCard` + `HubPanel` จอสด, `MainSwitch`, `ChoiceDialog`, `HubItem`/`HubToggle`, `Footer`)
  - `vm.voiceLive()` → `HubRepository.voiceLive()` poll `GET /api/voice` ทุก 300 ms ในบ้าน (1 วิ ผ่านคลาวด์) ขณะที่หน้าจอเก็บ flow อยู่ แล้วอัปเดต `state.voice` ด้วย
  - แถบระดับไมค์ / ความคืบหน้าดาวน์โหลด / วงตัวอย่าง ใช้ `LinearProgressIndicator`, `LinearWavyProgressIndicator`, `CircularWavyProgressIndicator` ขยับด้วย `ProgressIndicatorDefaults.ProgressAnimationSpec` ของ M3
  - หน้าเก็บตัวอย่าง: `DisposableEffect` ส่ง `enroll:true` ตอนเปิดและ `enroll:false` ตอนออก, เปลี่ยนจุดส่ง `spot`, ถ้าฮับหยุดเอง (ครบ 5 นาทีไม่มีตัวอย่าง) แอปสั่งเริ่มใหม่ จุด 8 จุดอยู่ใน `SPOTS` เป้าจุดละ ⌈300/8⌉ = 38
- **`Labels.kt`**: แปลง event type เป็นข้อความไทย/อังกฤษ
- ข้อความทั้งหมดอยู่ใน `res/values/strings.xml` (EN) และ `res/values-th/strings.xml` (TH)
