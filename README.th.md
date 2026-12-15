# Smart Sentinel

[English](README.md) · **ไทย**

ระบบเฝ้าบ้านที่มี 2 บอร์ด:
- **ESP32-S3 (ตัวหลัก, hub)**: รันเซิร์ฟเวอร์ตลอดเวลา อ่าน DHT11 แสดงผลบนจอ OLED 1.3" คุมไฟ/เอาต์พุต และส่งต่อภาพกล้อง
- **ESP32-CAM (OV3660)**: ส่งภาพให้ตัวหลักเท่านั้น

แอป Android (Material 3 Expressive, ไทย/อังกฤษ, minSdk 33) ใช้ดู สั่งงาน และรับแจ้งเตือนได้ทั้งในบ้านและนอกบ้าน

| หน้าหลัก | กิจกรรม | ตั้งค่า | สีธีม |
|---|---|---|---|
| <img src="docs/screenshots/home.png" width="200"> | <img src="docs/screenshots/activity.png" width="200"> | <img src="docs/screenshots/settings.png" width="200"> | <img src="docs/screenshots/color-picker.png" width="200"> |

> **เพิ่งเริ่ม? ทำตาม [docs/INSTALL.md](docs/INSTALL.md)** คู่มือติดตั้งทีละขั้น ตั้งแต่ซื้อของ ต่อสาย แฟลช ลงแอป จนถึงเชื่อม Google Home เขียนให้มือใหม่ทำตามได้
>
> หน้านี้เป็นสรุปสั้นสำหรับคนที่เคยทำแล้ว

```
 โทรศัพท์ ──(นอกบ้าน: HTTPS)──► Cloudflare Worker ◄──(wss ขาออกจากตัวหลัก)── ESP32-S3
 โทรศัพท์ ──(นอกบ้าน: HTTPS พอร์ต 8443, ถ้าตั้ง port forward)──► router ──(port forward)──► ESP32-S3 :443
 โทรศัพท์ ──(ในบ้าน: HTTP :80 / mDNS sentinel.local)──────────────────► ESP32-S3 :80
                                       ESP32-S3 AP "SmartSentinel-XXXX" 192.168.4.1
                                                 │  (Wi-Fi ของตัวหลักเอง)
                                       ESP32-CAM 192.168.4.2 :80 (ใช้ X-Sentinel-Key)
```

---

## 1. ต่อสาย (ESP32-S3 DevKit)

| อุปกรณ์ | ขา | ต่อกับ S3 |
|---|---|---|
| OLED 1.3" SH1106 (I²C, 0x3C) | VCC / GND / SDA / SCL | 3V3 / GND / **GPIO8** / **GPIO9** |
| DHT11 (โมดูล 3 ขา) | + / − / DATA | 3V3 / GND / **GPIO4** |
| เอาต์พุต 2 (รีเลย์/LED ไม่ต่อก็ได้) | IN | **GPIO6** |
| ToF VL53L0X (I²C, 0x29) | VIN / GND / SDA / SCL / XSHUT | 3V3 / GND / **GPIO8** / **GPIO9** / **GPIO15** (XSHUT ไม่บังคับ) |
| เซ็นเซอร์แสง LDR | VCC / GND / OUT | **3V3** / GND / **GPIO7** |
| ไฟ RGB บนบอร์ด | | GPIO48 (มีบนบอร์ดอยู่แล้ว) |
| ปุ่ม BOOT | | GPIO0 (กดสั้น = เปลี่ยนหน้าจอ, กดค้าง 1 วิ = แสดงรหัสจับคู่) |

ไดอะแกรม: [docs/wiring-desk.png](docs/wiring-desk.png)

ESP32-CAM ไม่ต้องต่อสายกับ S3 แค่ใช้ไฟ 5V ที่จ่ายได้อย่างน้อย 1A (ถ้าไฟไม่พอ กล้องจะรีบูตเอง)

## 2. แฟลชเฟิร์มแวร์

ทำครั้งแรกครั้งเดียว: สร้างรหัสผ่าน AP, คีย์กล้อง, ใบรับรอง HTTPS, รหัส OTA และคีย์เชื่อมคลาวด์ (เก็บใน `firmware/*/secrets.h` ซึ่งไม่เข้า git)

```bash
tools/gen-secrets.sh
```

ไลบรารีที่ใช้: esp32 core 4.x, U8g2, ArduinoJson 7, VL53L0X (Pololu) บอร์ดต้องเป็น ESP32-S3 **N16R8**

หน้า [Releases](https://github.com/krichanat/SmartSentinel/releases) มีแค่ไฟล์แอป เพราะเฟิร์มแวร์ที่คอมไพล์แล้วมีรหัสลับของบ้านนั้นฝังอยู่ ทุกคนต้องคอมไพล์เอง และห้ามแชร์ไฟล์ .bin

```bash
A=arduino-cli
$A compile -b "esp32:esp32:esp32s3:CDCOnBoot=cdc,USBMode=hwcdc,PSRAM=opi,FlashSize=16M,PartitionScheme=app3M_fat9M_16MB" --output-dir firmware/sentinel-hub/build firmware/sentinel-hub
$A upload  -b "esp32:esp32:esp32s3:CDCOnBoot=cdc,USBMode=hwcdc,PSRAM=opi,FlashSize=16M,PartitionScheme=app3M_fat9M_16MB" -p /dev/ttyACM0 --input-dir firmware/sentinel-hub/build firmware/sentinel-hub
```

```bash
$A compile -b esp32:esp32:esp32cam --output-dir firmware/sentinel-cam/build firmware/sentinel-cam
$A upload  -b esp32:esp32:esp32cam -p /dev/ttyUSB0 --input-dir firmware/sentinel-cam/build firmware/sentinel-cam
```

คำสั่งใน Serial Monitor ของตัวหลัก (115200): `status`, `i2c`, `camtest`, `pair`, `wifi <ssid> <password>`, `forget`, `out <id> <0|1>`, `reboot`

## 3. ตั้ง Wi-Fi บ้านให้ตัวหลัก

เลือกทางใดทางหนึ่ง:
1. ให้โทรศัพท์ต่อ Wi-Fi ของตัวหลัก (ชื่อ SSID และรหัสผ่านขึ้นบนจอ OLED ตอนยังไม่ได้ตั้งค่า) แล้วเปิด `http://192.168.4.1` เลือก Wi-Fi บ้าน ใส่รหัส แล้วกดบันทึก
2. หรือพิมพ์ใน Serial Monitor: `wifi ชื่อWiFi รหัสผ่าน`

ตัวหลักเปิด AP ของตัวเองไว้ตลอด เพราะกล้องต้องใช้ ถ้าเน็ตหรือ router ล่ม แอปยังต่อผ่าน AP นี้ได้

## 4. จับคู่แอปกับตัวหลัก

1. โทรศัพท์ต้องอยู่ในเครือข่ายบ้านเดียวกับตัวหลัก หรือต่อ Wi-Fi ของตัวหลักโดยตรง (การจับคู่จากนอกบ้านจะถูกปฏิเสธ)
2. กดปุ่ม BOOT บนตัวหลักค้าง 1 วินาที จอจะขึ้นรหัส 6 หลัก (ใช้ได้ 2 นาที)
3. ในแอปกด **จับคู่ตัวหลัก** แล้วใส่รหัส
4. แอปจะได้ token และจำลายนิ้วมือ (SHA-256) ของใบรับรอง HTTPS ไว้ ใช้ตรวจตอนต่อจากนอกบ้าน

## 5. เข้าจากนอกบ้าน

**แบบง่าย: ผ่าน Cloudflare Worker** ถ้าตัวหลักเชื่อม Worker ใน `cloud/` ไว้แล้ว (ตั้ง `SENTINEL_CLOUD_HOST`) ไม่ต้องตั้งอะไรที่ router เลย ใช้ได้แม้บ้านเป็น NAT สองชั้นหรือ CGNAT
- ตัวหลักเปิด WebSocket ขาออกไปที่ Worker ค้างไว้อยู่แล้ว แอปเรียก `https://<worker>/api/...` แล้ว Worker ส่งต่อผ่านท่อนั้น
- แอปรู้ที่อยู่ Worker เองจากตัวหลัก (ต้องเปิดแอปตอนอยู่บ้านสักครั้งหลังอัปเดต)
- ส่งต่อเฉพาะคำสั่งดูค่าและสั่งงาน ไม่ส่งต่อการจับคู่ หน้าตั้ง Wi-Fi และสตรีมกล้อง (ผ่านคลาวด์กล้องเป็นภาพนิ่งทุก 1 วินาที)
- ตัวหลักเป็นคนตรวจ token เอง และ Worker บล็อกไอพีที่ใส่ token ผิด 10 ครั้งใน 10 นาทีไว้ 15 นาที

**แบบ port forward** (ทางเลือก) — ตั้งที่ router เอง

ทำที่หน้าตั้งค่าของ router (ชื่อเมนูในแต่ละยี่ห้ออาจต่างกันเล็กน้อย):

1. **จองไอพีให้ตัวหลัก**: เมนู *DHCP / Static IP* เลือกอุปกรณ์ที่มีไอพีเดียวกับที่แอปบอกใน ตั้งค่า → ตัวหลัก (หรือดู MAC จากคำสั่ง `status`) แล้วล็อกไอพีไว้ เช่น 192.168.1.50
2. **Port forwarding / Virtual server**: พอร์ตภายนอก `8443` (TCP) ไปที่ไอพีนั้น พอร์ตภายใน `443`
   - **ห้าม forward พอร์ต 80** เพราะเป็น HTTP ที่ไม่เข้ารหัส ใช้ได้แค่ในบ้าน
3. **DDNS**: ถ้าไอพีบ้านเปลี่ยนบ่อย ให้สมัคร DDNS (เช่น No-IP, DuckDNS หรือ DDNS ที่ router มีให้) จะได้ชื่อเช่น `myhome.ddns.net`
4. **เช็ค CGNAT**: เทียบ WAN IP ในหน้า router กับไอพีที่เว็บ "what is my ip" บอก ถ้าไม่ตรง หรือ WAN IP ขึ้นต้นด้วย `100.64`–`100.127` แปลว่าเป็น CGNAT ซึ่ง port forward จะใช้ไม่ได้ ต้องโทรขอ public IP จากผู้ให้บริการเน็ต
5. ในแอป ไปที่ **ตั้งค่า → ที่อยู่นอกบ้าน** ใส่ `myhome.ddns.net:8443`

แอปจะลองต่อตามลำดับ: ที่อยู่ในบ้าน → mDNS → Wi-Fi ของตัวหลัก → ที่อยู่นอกบ้าน (HTTPS) → Cloudflare Worker ตอนอยู่นอกบ้านแอปจะลองหาทางที่ใกล้กว่าทุก 1 นาที กลับถึงบ้านจึงสลับไปใช้เน็ตบ้านเอง

ระบบป้องกันฝั่งตัวหลัก:
- ใช้ token ยาว
- ถ้าใส่ token ผิดเกิน 20 ครั้งใน 1 นาที จะล็อก 60 วินาที และแจ้งเตือน "บล็อกการล็อกอินผิดซ้ำๆ" มาที่แอป
- จับคู่ได้เฉพาะจาก LAN ผ่าน HTTP (พอร์ต HTTPS ที่ forward ออกเน็ตไม่มีการจับคู่)
- หน้าตั้ง Wi-Fi เปิดเฉพาะก่อนตั้งครั้งแรก หรือ 2 นาทีหลังกด BOOT ค้าง
- OTA ใช้รหัสของตัวเอง (`SENTINEL_OTA_PASS`) กล้องไม่รู้รหัสนี้
- ใช้ HTTPS ที่แอป pin ใบรับรองไว้

## 6. Google Home

มี 3 ทาง เลือกใช้ทางไหนก็ได้ หรือใช้หลายทางพร้อมกัน:

| ทาง | ทำอะไรได้ | ต้องมี |
|---|---|---|
| Matter | ตัวหลักเข้า Google Home โดยตรง | ฮับ Google Home (Nest Mini/Audio/Hub, Google TV, Nest Wifi Pro) |
| Cloud-to-cloud | Google Home สั่งตัวหลักผ่าน Cloudflare Worker (`cloud/`) และมี Report State ให้ค่าขึ้นสด | บัญชี Cloudflare (ฟรี) กับโปรเจกต์ใน Google Home Developer Console |
| แอป → Google Home | แอปเราแสดงและเปิด/ปิดไฟ ปลั๊ก สวิตช์ที่อยู่ใน Google Home | SDK ของ Google Home APIs กับ OAuth client แบบ Android และบัญชีต้องเป็น test user |

ขั้นตอนละเอียดทีละคลิกของแต่ละทางอยู่ใน [docs/INSTALL.md ข้อ 10](docs/INSTALL.md#10-เชื่อม-google-home)

**สรุปทางแอป → Google Home:**
1. รัน `tools/get-home-sdk.sh` เพื่อโหลด SDK มาไว้ที่ `android/third_party/home-sdk` (ต้องทำก่อนบิลด์แอปทุกครั้งที่ clone ใหม่ การโหลดถือว่ายอมรับเงื่อนไขของ Google Home Developers)
2. ใน Google Cloud → Google Auth Platform:
   - ตั้ง Audience เป็น External แบบ Testing
   - เพิ่มบัญชีตัวเองเป็น test user
   - สร้าง OAuth client แบบ **Android** ใส่ package `com.smartsentinel` กับ SHA-1 ของ keystore ที่ใช้เซ็นแอป
3. ในแอป: หน้า Google Home → กด **เชื่อม Google Home** → เลือกบัญชีกับบ้าน

ระหว่างที่แอปยังไม่ผ่านการยืนยันของ Google จะเชื่อมได้เฉพาะ test user (ไม่เกิน 100 คน)

## 7. เอกสารอื่น

คู่มือใช้งานทั้งหมด (ฟังก์ชัน วิธีใช้ และทุกหน้า): [docs/USER-GUIDE.md](docs/USER-GUIDE.md)

คู่มือติดตั้งทีละขั้น: [docs/INSTALL.md](docs/INSTALL.md)

ดูคำอธิบายโค้ดทั้งหมดได้ใน [docs/CODE.md](docs/CODE.md)

## สัญญาอนุญาต

[MIT](LICENSE)

## ทำร่วมกับ Claude และ Gemini

โปรเจกต์นี้ทำร่วมกับ [Claude](https://claude.ai) (Claude Opus 5.5) ของ Anthropic ผ่าน Claude Code และ [Gemini](https://gemini.google.com) (Gemini 4 Carbon) ของ Google ผ่าน [Antigravity](https://antigravity.google)
