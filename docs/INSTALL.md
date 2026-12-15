# คู่มือติดตั้ง Smart Sentinel ทีละขั้น

[English](INSTALL.en.md) · **ไทย**

คู่มือนี้เขียนให้คนที่ไม่เคยทำมาก่อนทำตามได้ ทำทีละข้อตามลำดับ อย่าข้าม
ทุกข้อจะบอกว่า "ทำอะไร" และ "เห็นอะไรแปลว่าสำเร็จ"

> **คำศัพท์ในคู่มือนี้**
> - **ตัวหลัก (hub)** = บอร์ด ESP32-S3 ที่มีจอ เป็นสมองของระบบ
> - **กล้อง** = บอร์ด ESP32-CAM
> - **แอป** = แอป Smart Sentinel บนมือถือ Android
> - **เทอร์มินัล** = หน้าต่างพิมพ์คำสั่ง (Linux/macOS: Terminal, Windows: **Git Bash**)

## สารบัญ

| ขั้น | ทำอะไร | ต้องทำไหม |
|---|---|---|
| [1](#1-ซื้อของ) | ซื้อของ | ต้อง |
| [2](#2-ต่อสาย) | ต่อสาย | ต้อง |
| [3](#3-ลงโปรแกรมในคอม) | ลงโปรแกรมในคอม | ต้อง |
| [4](#4-โหลดโค้ดและสร้างรหัสลับ) | โหลดโค้ดและสร้างรหัสลับ | ต้อง |
| [5](#5-แฟลชตัวหลัก-esp32-s3) | แฟลชตัวหลัก | ต้อง |
| [6](#6-แฟลชกล้อง-esp32-cam) | แฟลชกล้อง | ถ้ามีกล้อง |
| [7](#7-ให้ตัวหลักต่อ-wi-fi-บ้าน) | ให้ตัวหลักต่อ Wi-Fi บ้าน | ต้อง |
| [8](#8-ลงแอปและจับคู่) | ลงแอปและจับคู่ | ต้อง |
| [9](#9-ดูจากนอกบ้าน) | ดูจากนอกบ้าน | ถ้าอยากใช้นอกบ้าน |
| [10](#10-เชื่อม-google-home) | เชื่อม Google Home | ถ้าอยากใช้ |
| [11](#11-ค่าฝุ่นจาก-iqair) | ค่าฝุ่นจาก IQAir | ไม่ต้องก็ได้ |
| [12](#12-อัปเดตเฟิร์มแวร์ภายหลัง) | อัปเดตเฟิร์มแวร์ภายหลัง | |
| [13](#13-แก้ปัญหา) | แก้ปัญหา | |
| [14](#14-เรื่องความปลอดภัยที่ต้องรู้) | เรื่องความปลอดภัยที่ต้องรู้ | อ่านด้วย |

ทำถึงขั้น 8 ก็ใช้ในบ้านได้ครบแล้ว ขั้น 9 กับ 10 เป็นของเสริม

---

## 1. ซื้อของ

| ของ | จำนวน | หมายเหตุ |
|---|---|---|
| **ESP32-S3 DevKitC-1 แบบ N16R8** (Flash 16 MB, PSRAM 8 MB) | 1 | ต้องเป็น **N16R8** เท่านั้น รุ่นอื่นเฟิร์มแวร์ใส่ไม่ลง ดูที่ตัวชิปเขียนว่า `N16R8` |
| จอ OLED 1.3" **SH1106** I²C (4 ขา: VCC GND SCL SDA) | 1 | จอ 0.96" (SSD1306) ใช้ไม่ได้ ต้อง SH1106 |
| DHT11 แบบโมดูล 3 ขา | 1 | วัดอุณหภูมิและความชื้น |
| VL53L0X โมดูลวัดระยะ | 1 | ไม่มีก็ได้ แต่จะโบกมือเปิดจอไม่ได้ |
| โมดูลวัดแสง LDR แบบมีขา AO (analog) | 1 | ไม่มีก็ได้ แต่จะไม่มีปรับแสงจออัตโนมัติและปุ่มแตะ |
| **ESP32-CAM (AI-Thinker)** | 1 | ไม่มีก็ได้ ถ้าไม่มีจะไม่มีกล้อง |
| ตัวแปลง USB-TTL (FT232 หรือ CP2102) | 1 | ใช้แฟลชกล้องเท่านั้น (บอร์ด ESP32-CAM-MB ที่เสียบใต้กล้องก็ใช้แทนได้) |
| สายจัมเปอร์ตัวเมีย-ตัวเมีย | ~20 เส้น | |
| สาย USB-C ที่**ส่งข้อมูลได้** | 1 | สายชาร์จอย่างเดียวจะไม่เห็นบอร์ดในคอม |
| อะแดปเตอร์ 5V 1A ขึ้นไป | 1–2 | ตัวหนึ่งเสียบตัวหลัก อีกตัวเสียบกล้อง |
| มือถือ Android 13 ขึ้นไป | 1 | |

## 2. ต่อสาย

**ถอดสาย USB ออกก่อนต่อสายทุกครั้ง**

| อุปกรณ์ | ขาของอุปกรณ์ | ต่อกับขาของ ESP32-S3 |
|---|---|---|
| จอ OLED | VCC | 3V3 |
| | GND | GND |
| | SDA | **GPIO 8** |
| | SCL | **GPIO 9** |
| DHT11 | + (หรือ VCC) | 3V3 |
| | − (หรือ GND) | GND |
| | DATA (หรือ S, OUT) | **GPIO 4** |
| VL53L0X | VIN | 3V3 |
| | GND | GND |
| | SDA | **GPIO 8** (ขาเดียวกับจอ) |
| | SCL | **GPIO 9** (ขาเดียวกับจอ) |
| | XSHUT | **GPIO 15** (ไม่ต่อก็ได้) |
| เซ็นเซอร์แสง | VCC | **3V3** (ห้ามต่อ 5V) |
| | GND | GND |
| | AO (หรือ OUT) | **GPIO 7** |
| เอาต์พุต 2 (รีเลย์/LED ไม่ต่อก็ได้) | IN | **GPIO 6** |

- จอกับ VL53L0X ใช้ขา SDA/SCL **ร่วมกัน** ต่อพ่วงกันได้เลย
- ไฟ RGB กับปุ่ม BOOT มีบนบอร์ดอยู่แล้ว ไม่ต้องต่อ
- **กล้องไม่ต้องต่อสายกับตัวหลัก** มันคุยกันผ่าน Wi-Fi เอง กล้องแค่ต้องการไฟ 5V
- รูปการต่อสาย: [wiring-desk.png](wiring-desk.png)

## 3. ลงโปรแกรมในคอม

ใช้ได้ทั้ง Windows, macOS และ Linux

### 3.1 Git (ใช้โหลดโค้ดและรันสคริปต์)
- **Windows:** โหลดจาก <https://git-scm.com/download/win> กด Next ไปเรื่อยๆ จะได้โปรแกรม **Git Bash** มาด้วย (มี openssl ในตัว)
- **macOS:** เปิด Terminal พิมพ์ `git --version` ถ้ายังไม่มี เครื่องจะเสนอให้ลงเอง
- **Ubuntu/Debian:** `sudo apt install git openssl python3`

### 3.2 Arduino IDE 2
1. โหลดจาก <https://www.arduino.cc/en/software> แล้วติดตั้ง
2. เปิดโปรแกรม ไปที่ **File → Preferences** (macOS: **Arduino IDE → Settings**)
3. ช่อง **Additional boards manager URLs** ใส่
   ```
   https://espressif.github.io/arduino-esp32/package_esp32_index.json
   ```
   กด OK
4. ไปที่ **Tools → Board → Boards Manager** พิมพ์ `esp32` เลือก **esp32 by Espressif Systems** เวอร์ชัน **4.0.0 ขึ้นไป** กด Install (โหลดนานหน่อย)
5. ไปที่ **Tools → Manage Libraries** แล้วติดตั้งทีละตัว:

   | พิมพ์ค้นว่า | เลือกตัวที่เขียนว่า |
   |---|---|
   | `U8g2` | U8g2 by oliver |
   | `ArduinoJson` | ArduinoJson by Benoit Blanchon (เวอร์ชัน 7) |
   | `VL53L0X` | VL53L0X by **Pololu** |

   DHT11 ไม่ต้องลงไลบรารี เพราะโค้ดมีตัวอ่านของตัวเอง

> **Linux:** ถ้าตอนอัปโหลดขึ้นว่า permission denied ให้รัน `sudo usermod -aG dialout $USER` แล้ว log out แล้ว log in ใหม่
> **Windows:** ถ้าเสียบแล้วไม่เห็นพอร์ต COM ให้ลงไดรเวอร์ CP210x หรือ CH340 ตามชิป USB บนบอร์ด

## 4. โหลดโค้ดและสร้างรหัสลับ

1. เปิดเทอร์มินัล (Windows: เปิด **Git Bash**) แล้วพิมพ์:
   ```bash
   git clone https://github.com/krichanat/SmartSentinel.git
   cd SmartSentinel
   ```
   หรือกดปุ่ม **Code → Download ZIP** บน GitHub แล้วแตกไฟล์ จากนั้นเปิดเทอร์มินัลในโฟลเดอร์นั้น
2. สร้างรหัสลับของบ้านคุณเอง:
   ```bash
   tools/gen-secrets.sh
   ```
   **สำเร็จ** เมื่อขึ้นว่า `wrote firmware/sentinel-hub/secrets.h` และ `wrote firmware/sentinel-cam/secrets.h`

สคริปต์นี้สุ่มรหัส Wi-Fi ของตัวหลัก คีย์กล้อง ใบรับรอง HTTPS รหัส OTA และคีย์เชื่อมคลาวด์ ให้ทุกบ้านไม่ซ้ำกัน
- **ห้ามส่งไฟล์ `secrets.h` ให้ใคร และห้ามอัปขึ้นเน็ต** (git ถูกตั้งให้ไม่เก็บไฟล์นี้อยู่แล้ว)
- รันครั้งเดียวพอ ถ้ารันใหม่จะได้รหัสใหม่ ต้องแฟลชใหม่ทั้งสองบอร์ดและจับคู่แอปใหม่

## 5. แฟลชตัวหลัก (ESP32-S3)

1. เสียบสาย USB เข้าช่องที่เขียนว่า **USB** บนบอร์ด (ถ้าไม่เห็นพอร์ต ลองช่อง **COM/UART**)
2. ใน Arduino IDE ไปที่ **File → Open** เลือกไฟล์ `firmware/sentinel-hub/sentinel-hub.ino`
3. ตั้งค่าในเมนู **Tools** ให้ตรงตามนี้**ทุกข้อ** (ผิดข้อเดียวอาจไม่บูต):

   | เมนู Tools | เลือก |
   |---|---|
   | Board | esp32 → **ESP32S3 Dev Module** |
   | Port | พอร์ตที่เพิ่งโผล่ตอนเสียบ (Windows: COMx, Linux: /dev/ttyACM0, macOS: /dev/cu.usbmodem…) |
   | USB CDC On Boot | **Enabled** |
   | USB Mode | **Hardware CDC and JTAG** |
   | PSRAM | **OPI PSRAM** |
   | Flash Size | **16MB (128Mb)** |
   | Partition Scheme | **16M Flash (3MB APP/9.9MB FATFS)** |

4. กดปุ่มลูกศร **Upload** (→) รอคอมไพล์ครั้งแรกนาน 3–10 นาที
5. **สำเร็จ** เมื่อด้านล่างขึ้น `Hard resetting via RTS pin...` แล้วจอ OLED ติด ขึ้นชื่อ Wi-Fi `SmartSentinel-XXXX` กับรหัสผ่าน

ถ้าอัปโหลดไม่ผ่าน: กดปุ่ม **BOOT** ค้างไว้ แล้วกด **RST** หนึ่งครั้ง ปล่อย BOOT แล้วกด Upload ใหม่

<details>
<summary>ใช้ arduino-cli แทน Arduino IDE (สำหรับคนชอบพิมพ์คำสั่ง)</summary>

```bash
HUB="esp32:esp32:esp32s3:CDCOnBoot=cdc,USBMode=hwcdc,PSRAM=opi,FlashSize=16M,PartitionScheme=app3M_fat9M_16MB"
arduino-cli compile -b "$HUB" --output-dir firmware/sentinel-hub/build firmware/sentinel-hub
arduino-cli upload  -b "$HUB" -p /dev/ttyACM0 --input-dir firmware/sentinel-hub/build firmware/sentinel-hub
```
</details>

## 6. แฟลชกล้อง (ESP32-CAM)

ESP32-CAM ไม่มีช่อง USB ต้องใช้ตัวแปลง USB-TTL (หรือบอร์ด ESP32-CAM-MB ที่เสียบใต้กล้อง ถ้าใช้ตัวนี้ข้ามข้อ 1–2 ได้เลย)

1. ต่อสาย:

   | USB-TTL | ESP32-CAM |
   |---|---|
   | 5V | 5V |
   | GND | GND |
   | TX | U0R |
   | RX | U0T |
   | | **IO0 ต่อกับ GND** (ต่อสายนี้เฉพาะตอนแฟลช) |

   ตั้งจัมเปอร์บนตัวแปลงเป็น **5V**
2. เสียบ USB-TTL เข้าคอม แล้วกดปุ่ม **RST** บนกล้องหนึ่งครั้ง
3. Arduino IDE → **File → Open** → `firmware/sentinel-cam/sentinel-cam.ino`
4. **Tools → Board** → esp32 → **AI Thinker ESP32-CAM** เลือก Port ของตัวแปลง
5. กด **Upload**
6. **สำเร็จ** เมื่อขึ้น `Hard resetting via RTS pin...` จากนั้น**ถอดสาย IO0–GND ออก** แล้วกด RST
7. ใช้ไฟ 5V อย่างน้อย 1A เลี้ยงกล้อง วางห่างตัวหลักได้ แต่ต้องอยู่ในระยะ Wi-Fi ของตัวหลัก

กล้องจะหา Wi-Fi `SmartSentinel-XXXX` ของตัวหลักแล้วต่อเอง ไม่ต้องตั้งอะไรเพิ่ม

## 7. ให้ตัวหลักต่อ Wi-Fi บ้าน

ตัวหลักต้องต่อ Wi-Fi บ้านเพื่อดึงเวลา สภาพอากาศ และให้มือถือในบ้านเห็น

1. ดูชื่อ Wi-Fi (`SmartSentinel-XXXX`) และรหัสผ่านบนจอ OLED
2. ในมือถือ ไปที่ **ตั้งค่า → Wi-Fi** ต่อเข้า `SmartSentinel-XXXX` ใส่รหัสตามจอ
   ถ้ามือถือเตือนว่า "ไม่มีอินเทอร์เน็ต" ให้กด**ใช้ต่อ/คงการเชื่อมต่อไว้**
3. เปิดเบราว์เซอร์ พิมพ์ `http://192.168.4.1`
4. เลือก Wi-Fi บ้าน ใส่รหัส กด **บันทึก**
5. **สำเร็จ** เมื่อหน้าจอ OLED เลิกแสดงหน้าตั้ง Wi-Fi และขึ้นนาฬิกากับอุณหภูมิ
6. ให้มือถือกลับไปต่อ Wi-Fi บ้านตามเดิม

- Wi-Fi บ้านต้องเป็น **2.4 GHz** (ESP32 ไม่รองรับ 5 GHz)
- **จะเปลี่ยน Wi-Fi บ้านทีหลัง:** กดปุ่ม BOOT ค้าง 1 วินาทีก่อน แล้วทำข้อ 2–4 ภายใน 2 นาที (หลังตั้งครั้งแรกแล้ว หน้าตั้งค่าจะเปิดเฉพาะช่วงนี้ กันคนอื่นมาแอบเปลี่ยน) หรือพิมพ์ `wifi ชื่อ รหัส` ใน Serial Monitor
- เวลาบนจอตั้งตามโซนเวลาของตำแหน่งที่บ้านเองอัตโนมัติ
- ตัวหลักเปิด Wi-Fi ของตัวเองไว้ตลอด เพราะกล้องต้องใช้ และถ้าเน็ตบ้านล่มแอปก็ยังต่อผ่านทางนี้ได้

## 8. ลงแอปและจับคู่

### 8.1 ลงแอป
**วิธีง่าย:** ในมือถือ เปิด [หน้า Releases](https://github.com/krichanat/SmartSentinel/releases) กดไฟล์ `SmartSentinel-….apk` ล่าสุด แล้วเปิดไฟล์
- ถ้ามือถือถามเรื่อง "ติดตั้งแอปที่ไม่รู้จัก" ให้กดอนุญาตเฉพาะเบราว์เซอร์นั้น
- ถ้า Play Protect เตือน ให้กด **ติดตั้งต่อไป** (เพราะแอปไม่ได้มาจาก Play Store)

**วิธีบิลด์เอง:** ดู [ข้อ 8.3](#83-บิลด์แอปเอง-ไม่บังคับ)

### 8.2 จับคู่
1. ให้มือถืออยู่ใน **Wi-Fi บ้านเดียวกับตัวหลัก** (หรือต่อ `SmartSentinel-XXXX` ตรงๆ ก็ได้) จับคู่จากนอกบ้านไม่ได้ เพื่อความปลอดภัย
2. เปิดแอป กด **จับคู่ตัวหลัก**
3. แอปจะหาตัวหลักเจอเอง เลือกตัวหลักของคุณ
4. ที่ตัวหลัก **กดปุ่ม BOOT ค้าง 1 วินาที** จอจะขึ้นเลข 6 หลัก (ใช้ได้ 2 นาที)
5. พิมพ์เลขนั้นในแอป
6. **สำเร็จ** เมื่อแอปเข้าหน้าหลักและเห็นอุณหภูมิห้อง
7. เมื่อแอปขอสิทธิ์แจ้งเตือน ให้กด **อนุญาต**

ไม่มีบอร์ดแต่อยากลองแอป: กด **ลองโหมดตัวอย่าง** ที่หน้าแรก

### 8.3 บิลด์แอปเอง (ไม่บังคับ)
ต้องทำถ้าจะใช้ "แอป → Google Home" (ข้อ 10.3) หรืออยากแก้โค้ด
1. ลง [Android Studio](https://developer.android.com/studio)
2. ในเทอร์มินัล ที่โฟลเดอร์ `SmartSentinel`:
   ```bash
   tools/get-home-sdk.sh
   ```
   คำสั่งนี้โหลด Google Home APIs SDK (Google ไม่ได้ปล่อยไว้ใน Maven) **ต้องทำก่อนบิลด์ ไม่งั้นบิลด์ไม่ผ่าน** การโหลดถือว่ายอมรับ [Terms of Service for Google Home Developers](https://developers.home.google.com/tos)
3. Android Studio → **Open** → เลือกโฟลเดอร์ `SmartSentinel/android` รอ Gradle sync เสร็จ
4. เสียบมือถือ (เปิด USB debugging) แล้วกด Run ▶ หรือบิลด์จากเทอร์มินัล:
   ```bash
   cd android && ./gradlew :app:assembleRelease
   ```
   ไฟล์จะอยู่ที่ `android/app/build/outputs/apk/release/app-release.apk`

## 9. ดูจากนอกบ้าน

เลือก**ทางใดทางหนึ่ง**:

| | ทาง A: Cloudflare Worker (แนะนำ) | ทาง B: Port forward |
|---|---|---|
| ต้องตั้ง router | ไม่ต้อง | ต้อง |
| ใช้ได้กับเน็ตบ้านแบบ CGNAT | ได้ | ไม่ได้ |
| กล้อง | ภาพนิ่งทุก 1 วินาที | วิดีโอสด |
| ค่าใช้จ่าย | ฟรี (Cloudflare free plan) | ฟรี |
| ใช้กับ Google Home แบบไม่มีลำโพง Nest ได้ด้วย | ได้ (ข้อ 10.2) | ไม่ได้ |

### ทาง A: Cloudflare Worker

**สิ่งที่ต้องมี:** บัญชี Cloudflare ฟรี ([dash.cloudflare.com/sign-up](https://dash.cloudflare.com/sign-up)) และ [Node.js LTS](https://nodejs.org)

1. เปิดเทอร์มินัลที่โฟลเดอร์ `SmartSentinel/cloud` แล้วพิมพ์:
   ```bash
   npm install
   npx wrangler login
   ```
   เบราว์เซอร์จะเปิดหน้า Cloudflare ให้ล็อกอินแล้วกด **Allow**
2. อัปโหลด Worker:
   ```bash
   npx wrangler deploy
   ```
   ครั้งแรก Cloudflare อาจให้ตั้งชื่อ subdomain ของ workers.dev ก่อน
   **สำเร็จ** เมื่อขึ้นที่อยู่แบบ `https://sentinel-gh.ชื่อของคุณ.workers.dev` **จดไว้** (ต่อไปเรียกว่า `<worker>`)
3. ใส่รหัสลับ 4 ตัวให้ Worker พิมพ์ทีละบรรทัด แต่ละคำสั่งจะถามค่า ให้วางค่าแล้วกด Enter:
   ```bash
   npx wrangler secret put HUB_KEY
   npx wrangler secret put LINK_CODE
   npx wrangler secret put CLIENT_ID
   npx wrangler secret put CLIENT_SECRET
   ```
   - **HUB_KEY:** เปิดไฟล์ `firmware/sentinel-hub/secrets.h` ด้วย Notepad/TextEdit คัดลอกค่าในเครื่องหมายคำพูดของบรรทัด `SENTINEL_CLOUD_KEY` (ไม่เอาเครื่องหมายคำพูด)
   - **LINK_CODE, CLIENT_ID, CLIENT_SECRET:** สุ่มเองด้วยคำสั่ง `openssl rand -hex 16` (รันใหม่ทุกตัว ได้ค่าไม่ซ้ำกัน) **จดทั้ง 3 ค่าไว้** จะใช้ในข้อ 10.2
4. แก้ `firmware/sentinel-hub/secrets.h` บรรทัด `SENTINEL_CLOUD_HOST` ใส่ชื่อ Worker **แบบไม่มี https://** เช่น
   ```c
   #define SENTINEL_CLOUD_HOST "sentinel-gh.ชื่อของคุณ.workers.dev"
   ```
5. แฟลชตัวหลักใหม่ (ทำข้อ 5 ซ้ำ)
6. เปิดแอปตอนอยู่ในบ้านหนึ่งครั้ง แอปจะจำที่อยู่ Worker เอง
7. **ทดสอบ:** ปิด Wi-Fi มือถือ ใช้เน็ตมือถือ เปิดแอป ถ้าเห็นค่าอุณหภูมิและขึ้นว่าเชื่อมผ่านคลาวด์ แปลว่าสำเร็จ

### ทาง B: Port forward ที่ router

1. **ล็อกไอพีให้ตัวหลัก:** เข้าหน้าตั้งค่า router (ส่วนใหญ่ `192.168.1.1` หรือ `192.168.0.1` ดูที่สติกเกอร์ใต้ router) หาเมนู *DHCP / Static IP / Address Reservation* ดูไอพีของตัวหลักในแอปที่ **ตั้งค่า → ตัวหลัก** (บรรทัดที่ขึ้นว่า `เฟิร์มแวร์ … · 192.168.x.x · …`) แล้วในรายการอุปกรณ์ของ router เลือกอุปกรณ์ที่มีไอพีนั้น กดจองไอพีไว้ (ถ้าอยากดู MAC ให้พิมพ์ `status` ใน Serial Monitor)
2. **Port forward:** เมนู *Port Forwarding / Virtual Server / NAT* เพิ่มรายการ:
   - พอร์ตภายนอก `8443` โปรโตคอล TCP
   - ไอพีภายใน = ไอพีของตัวหลักที่จองไว้
   - พอร์ตภายใน `443`
   - **ห้าม forward พอร์ต 80 เด็ดขาด** (พอร์ตนั้นไม่เข้ารหัส)
3. **เช็คว่าเป็น CGNAT ไหม:** ดู WAN IP ในหน้า router เทียบกับเว็บ <https://ifconfig.me>
   - ถ้าเลขไม่ตรงกัน หรือ WAN IP ขึ้นต้นด้วย `100.64`–`100.127` แปลว่าเป็น CGNAT วิธีนี้ใช้ไม่ได้ ให้ใช้ทาง A หรือโทรขอ public IP จากผู้ให้บริการเน็ต
4. **DDNS (ถ้าไอพีบ้านเปลี่ยนบ่อย):** สมัคร DDNS ฟรี เช่น DuckDNS หรือใช้ DDNS ที่ router มีให้ จะได้ชื่อ เช่น `myhome.duckdns.org`
5. ในแอป: **ตั้งค่า → การเชื่อมต่อ → ที่อยู่จากนอกบ้าน** ใส่ `myhome.duckdns.org:8443` (หรือ `ไอพีบ้าน:8443`)

แอปจะลองต่อตามลำดับเองทุกครั้ง: ที่อยู่ในบ้าน → `sentinel.local` → Wi-Fi ของตัวหลัก → ที่อยู่นอกบ้าน → Worker

## 10. เชื่อม Google Home

มี 3 แบบ เลือกแบบเดียวหรือหลายแบบก็ได้:

| แบบ | ได้อะไร | ต้องมีอะไร | ความยาก |
|---|---|---|---|
| [10.1 Matter](#101-matter) | ตัวหลักโผล่ใน Google Home เป็นอุปกรณ์ 4 ตัว | ลำโพง/จอ Nest, Google TV หรือ Nest Wifi Pro ในบ้าน | ง่าย |
| [10.2 Cloud-to-cloud](#102-cloud-to-cloud-ไม่ต้องมีลำโพง-nest) | Google Home สั่งตัวหลักได้ ค่าขึ้นสด | ทำทาง A ของข้อ 9 เสร็จแล้ว | ปานกลาง |
| [10.3 แอป → Google Home](#103-ให้แอปสั่งอุปกรณ์ใน-google-home) | แอปเราเปิดปิดไฟ ปลั๊ก สวิตช์ที่อยู่ใน Google Home ได้ | บิลด์แอปเอง (ข้อ 8.3) | ยาก |

### 10.1 Matter

ตัวหลักเป็นอุปกรณ์ Matter ผ่าน Wi-Fi Google Home จะเห็น: อุณหภูมิ, ความชื้น, จอของตัวหลัก (เปิด/ปิด) และไฟ RGB

1. เช็คว่ามีฮับ Google Home (ลำโพง/จอ Nest, Google TV หรือ Nest Wifi Pro) **อยู่ใน Wi-Fi เดียวกับตัวหลัก** ถ้าไม่มี Google Home จะไม่เก็บอุปกรณ์ Matter ไว้ ให้ใช้ 10.2 แทน
2. ลงทะเบียนอุปกรณ์ทดสอบ (ทำครั้งเดียว):
   1. เปิด <https://console.home.google.com> ล็อกอินด้วย**บัญชีเดียวกับที่ใช้ในแอป Google Home**
   2. กด **Create a project** ตั้งชื่ออะไรก็ได้
   3. กด **Add Matter integration** แล้วกด Next จนถึงหน้าข้อมูลอุปกรณ์
   4. ใส่ **Vendor ID** = `0xFFF1` และ **Product ID** = `0x8000` เลือกประเภทอุปกรณ์ แล้วกด **Save**
3. ในแอป Smart Sentinel: **ตั้งค่า → Google Home → เพิ่มลง Google Home**
   (ปุ่ม **เชื่อม Google Home** บนหน้าหลักเป็นของข้อ 10.3 คนละอย่างกัน)
4. ทำตามหน้าจอของ Google จนเสร็จ (เลือกบ้านและห้อง)
5. **สำเร็จ** เมื่อเห็นอุปกรณ์ 4 ตัวในแอป Google Home และสั่ง "Hey Google ปิดไฟ" ได้

ถ้าอยากลบ: เปิดอุปกรณ์ตัวใดก็ได้ในแอป Google Home → ตั้งค่า → **นำอุปกรณ์ออก** แล้วในแอปเราไปที่ Google Home → **รีเซ็ตการเชื่อม Google Home**

### 10.2 Cloud-to-cloud (ไม่ต้องมีลำโพง Nest)

**ต้องทำทาง A ของข้อ 9 เสร็จก่อน** และมีค่า `<worker>`, `LINK_CODE`, `CLIENT_ID`, `CLIENT_SECRET` ที่จดไว้

1. เปิด <https://console.home.google.com> ล็อกอินด้วยบัญชีเดียวกับแอป Google Home
2. **Create a project** (หรือใช้โปรเจกต์เดิมจาก 10.1)
3. กด **Add cloud-to-cloud integration**
4. กรอกข้อมูล:

   | ช่อง | ใส่ |
   |---|---|
   | Integration name | ชื่อที่อยากให้ขึ้นใน Google Home เช่น `Smart Sentinel` |
   | Device types | เลือก Sensor, Light, Outlet, Switch |
   | OAuth Client ID | ค่า `CLIENT_ID` |
   | Client secret | ค่า `CLIENT_SECRET` |
   | Authorization URL | `https://<worker>/oauth/authorize` |
   | Token URL | `https://<worker>/oauth/token` |
   | Cloud fulfillment URL | `https://<worker>/smarthome` |

   แทน `<worker>` ด้วยชื่อ Worker จริง เช่น `sentinel-gh.ชื่อของคุณ.workers.dev`
5. กด **Save** แล้วไปแท็บ **Test** → **Start testing** (ถ้ามี)
6. ในมือถือ เปิดแอป **Google Home** → กด **+** → **อุปกรณ์** → **ใช้งานร่วมกับ Google ได้ (Works with Google)** → ค้นหาชื่อที่ตั้งไว้ (จะมี `[test]` นำหน้า)
7. จะมีหน้า "Link Smart Sentinel" ขึ้นมา พิมพ์ค่า `LINK_CODE` แล้วกด Link
8. **สำเร็จ** เมื่อแอป Google Home ขึ้นอุปกรณ์: ภูมิอากาศโต๊ะ, อากาศนอกบ้าน, จอ, ไฟ RGB และเอาต์พุต

#### ให้ค่าขึ้นสดทันที (Report State, ไม่บังคับ)
ถ้าไม่ทำ Google Home ก็ใช้ได้ แต่ค่าอาจอัปเดตช้า
1. เปิด <https://console.cloud.google.com> เลือกโปรเจกต์เดียวกับข้อ 2 (ชื่อเดียวกัน)
2. **APIs & Services → Library** ค้นหา `HomeGraph API` กด **Enable**
3. **IAM & Admin → Service Accounts → Create service account** ตั้งชื่อ เช่น `homegraph` ไม่ต้องให้ role กด Done
4. ในเทอร์มินัล**ที่โฟลเดอร์ `SmartSentinel/cloud`** (ที่เดียวกับข้อ 9 ทาง A) สร้างกุญแจ:
   ```bash
   openssl req -x509 -nodes -newkey rsa:2048 -days 3650 -keyout .homegraph-key.pem -out homegraph-cert.pem -subj /CN=homegraph
   ```
   (git ตั้งไว้ให้ไม่เก็บสองไฟล์นี้)
5. กลับไปที่ service account ที่สร้าง → แท็บ **Keys → Add key → Upload existing key** เลือกไฟล์ `SmartSentinel/cloud/homegraph-cert.pem`
6. ใส่ให้ Worker (ยังอยู่ในโฟลเดอร์ `SmartSentinel/cloud`):
   ```bash
   npx wrangler secret put HG_KEY < .homegraph-key.pem
   npx wrangler secret put HG_EMAIL
   ```
   `HG_EMAIL` คืออีเมลของ service account (หน้าตาแบบ `homegraph@ชื่อโปรเจกต์.iam.gserviceaccount.com`)

### 10.3 ให้แอปสั่งอุปกรณ์ใน Google Home

แอปจะแสดงและเปิดปิดไฟ ปลั๊ก และสวิตช์ที่อยู่ใน Google Home ของคุณ (ยี่ห้ออะไรก็ได้)

**ต้องบิลด์แอปเอง (ข้อ 8.3)** เพราะ Google ผูกสิทธิ์ไว้กับกุญแจที่เซ็นแอป แอปจากหน้า Releases ใช้แบบนี้ไม่ได้

1. หา SHA-1 ของกุญแจที่เซ็นแอป (บิลด์ด้วยเครื่องตัวเองจะใช้ debug key):
   ```bash
   keytool -list -v -keystore ~/.android/debug.keystore -alias androiddebugkey -storepass android | grep SHA1
   ```
   (Windows: `~/.android` คือ `C:\Users\ชื่อคุณ\.android`)
2. เปิด <https://console.cloud.google.com> สร้างหรือเลือกโปรเจกต์
3. **Google Auth Platform → Branding** ใส่ชื่อแอปและอีเมลของคุณ กด Save
4. **Audience:** เลือก **External** ปล่อยไว้ที่ **Testing** แล้วกด **Add users** ใส่ Gmail ที่จะใช้ในแอป
5. **Clients → Create client → Android**
   - Package name: `com.smartsentinel`
   - SHA-1: ค่าจากข้อ 1
   - กด Create
6. ลงแอปที่บิลด์เอง เปิดหน้า Google Home ในแอป → **เชื่อม Google Home** → เลือกบัญชี → อนุญาต → เลือกบ้าน
7. **สำเร็จ** เมื่อเห็นรายการไฟ ปลั๊ก สวิตช์ และเปิดปิดได้

ตอนแอปยังเป็นโหมด Testing จะใช้ได้เฉพาะบัญชีที่เพิ่มในข้อ 4 (สูงสุด 100 บัญชี) คนอื่นจะเห็น "Access blocked"

## 11. ค่าฝุ่นจาก IQAir

ถ้าไม่ตั้ง ค่าฝุ่น PM2.5 จะมาจาก Open-Meteo ซึ่งใช้ได้เลยไม่ต้องสมัคร

ถ้าอยากได้ตัวเลขแบบ AirVisual:
1. สมัคร Community plan ฟรีที่ <https://dashboard.iqair.com>
2. ไปที่ **API → Create key** แล้วคัดลอกคีย์
3. ในแอป: **ตั้งค่า → หน้าจอตัวหลัก → สภาพอากาศ → คีย์ IQAir** แล้ววางคีย์
4. **สำเร็จ** เมื่อรายการ "อากาศข้างนอก" ขึ้นว่ามาจาก IQAir
5. ถ้าอยากเลือกเมืองหรือเขตเอง: **เมืองของ IQAir** → เลือกเมือง/เขต (เปิดมาที่จังหวัดปัจจุบัน กด ย้อนกลับ เพื่อเปลี่ยนจังหวัดหรือประเทศ) คีย์ฟรีของ IQAir เลือกสถานีไม่ได้

### ค่าของสถานีเดียว (OpenAQ, ฟรี)
แอป IQAir มักแสดงค่าของสถานีใกล้ตัว (เช่นเซ็นเซอร์ AirGradient) ซึ่งหลายสถานีส่งข้อมูลเข้า OpenAQ ด้วย ถ้าอยากได้ตัวเลขของสถานีนั้น:
1. สมัครฟรีที่ <https://explore.openaq.org/register> แล้วคัดลอก API key จากหน้าบัญชี
2. ในแอป: **ตั้งค่า → หน้าจอตัวหลัก → สภาพอากาศ → คีย์ OpenAQ** แล้ววางคีย์
3. **สถานีของ OpenAQ** → เลือกสถานีจากรายการ (เรียงตามระยะ บอกว่าส่งค่ามาล่าสุดเมื่อไหร่) หรือปล่อยเป็น "ใกล้ที่สุด"
4. **สำเร็จ** เมื่อ "อากาศข้างนอก" ขึ้นว่ามาจาก OpenAQ พร้อมชื่อสถานี

ถ้าสถานีไม่ได้ส่งค่ามาเกิน 3 ชั่วโมง ตัวหลักจะกลับไปใช้ IQAir หรือ Open-Meteo เอง

## 12. อัปเดตเฟิร์มแวร์ภายหลัง

ไม่ต้องเสียบสาย ถ้าคอมอยู่ใน Wi-Fi เดียวกับตัวหลัก:
1. Arduino IDE → **Tools → Port** จะมีพอร์ตเครือข่ายชื่อ `smartsentinel` เลือกอันนั้น
2. กด Upload ถ้าถามรหัสผ่าน ให้ใช้ค่า `SENTINEL_OTA_PASS` ในไฟล์ `firmware/sentinel-hub/secrets.h`

อัปเดตผ่านเน็ตจากนอกบ้านไม่ได้ (ตั้งใจให้เป็นแบบนั้นเพื่อความปลอดภัย)

## 13. แก้ปัญหา

| อาการ | ลองทำ |
|---|---|
| เสียบบอร์ดแล้วไม่เห็นพอร์ตในคอม | เปลี่ยนสาย USB (สายชาร์จอย่างเดียวใช้ไม่ได้) ลองอีกช่อง USB บนบอร์ด ลงไดรเวอร์ CP210x/CH340 |
| อัปโหลดค้างที่ `Connecting....` | กด BOOT ค้าง กด RST ปล่อย BOOT แล้วอัปโหลดใหม่ (กล้อง: เช็คว่า IO0 ต่อ GND) |
| คอมไพล์ขึ้น `secrets.h: No such file` | ยังไม่ได้รัน `tools/gen-secrets.sh` (ข้อ 4) |
| คอมไพล์ขึ้น `Sketch too big` | Partition Scheme ผิด ดูตารางข้อ 5 |
| จอดำ | เช็คสาย SDA=8, SCL=9 และต้องเป็นจอ SH1106 พิมพ์ `i2c` ใน Serial Monitor (115200) ต้องเห็น `0x3C` |
| ไม่มีค่าอุณหภูมิ / แอปเตือน "เซ็นเซอร์ไม่ตอบสนอง" | เช็คสาย DHT11 ที่ GPIO 4 พิมพ์ `dht` ใน Serial Monitor เพื่อทดสอบ DHT11 เก่าๆ อ่านพลาดเป็นช่วงๆ ได้ |
| ตัวหลักไม่ต่อ Wi-Fi บ้าน | Wi-Fi ต้องเป็น 2.4 GHz เช็ครหัส หรือพิมพ์ `wifi ชื่อWiFi รหัสผ่าน` ใน Serial Monitor |
| แอปหาตัวหลักไม่เจอ | มือถือต้องอยู่ Wi-Fi เดียวกัน ปิด VPN / Private DNS ชั่วคราว หรือต่อ `SmartSentinel-XXXX` ตรงๆ |
| จับคู่ไม่ผ่าน | รหัสหมดอายุใน 2 นาที กด BOOT ค้างใหม่ และต้องอยู่ในบ้าน |
| กล้องไม่ขึ้น | ไฟเลี้ยงกล้องต้อง 5V 1A ขึ้นไป ถอดสาย IO0–GND แล้วกด RST พิมพ์ `camtest` ใน Serial Monitor ของตัวหลัก |
| นอกบ้านใช้ไม่ได้ (ทาง A) | ต้องเปิดแอปในบ้านหนึ่งครั้งหลังตั้ง Worker เช็ค `SENTINEL_CLOUD_HOST` ไม่มี `https://` และ `HUB_KEY` ตรงกับ `SENTINEL_CLOUD_KEY` |
| นอกบ้านใช้ไม่ได้ (ทาง B) | เช็ค CGNAT (ข้อ 9 ทาง B ข้อ 3) และ forward ไปพอร์ต **443** ไม่ใช่ 80 |
| Google Home ไม่เจอ integration | ต้องล็อกอินบัญชีเดียวกันทั้ง Developer Console และแอป Google Home และกด Start testing แล้ว |
| Google Home ขึ้น "Couldn't update the setting" | Worker ยังไม่ได้ใส่ secret ครบ หรือตัวหลักออฟไลน์ |

คำสั่งใน Serial Monitor (Arduino IDE → Tools → Serial Monitor, ความเร็ว **115200**, line ending **Newline**):
`status`, `i2c`, `dht`, `tof`, `camtest`, `pair`, `page`, `wifi <ชื่อ> <รหัส>`, `forget`, `reboot`

## 14. เรื่องความปลอดภัยที่ต้องรู้

- **ห้ามแชร์ไฟล์ `secrets.h`, `cloud/.secrets.env`, `cloud/.homegraph-key.pem` และไฟล์ `.bin` ที่คอมไพล์เอง** เพราะมีรหัสลับของบ้านคุณฝังอยู่ ไฟล์พวกนี้ถูกกันไม่ให้เข้า git แล้ว
- หน้า Releases มีแค่ไฟล์แอป (.apk) ไม่มีเฟิร์มแวร์ เพราะเฟิร์มแวร์ต้องมีรหัสลับของแต่ละบ้าน ทุกคนต้องคอมไพล์เอง
- อย่า forward พอร์ต 80 หรือ 3232 (OTA) ออกเน็ต
- ถ้าเคยติดตั้งเวอร์ชันก่อนหน้า: รัน `tools/gen-secrets.sh` อีกครั้ง มันจะเติมแค่ `SENTINEL_OTA_PASS` ที่ยังไม่มี รหัสอื่นไม่เปลี่ยน
- ถ้าคิดว่ารหัสหลุด: รัน `tools/gen-secrets.sh` ใหม่หลังลบ `firmware/*/secrets.h` แฟลชใหม่ทั้งสองบอร์ด จับคู่แอปใหม่ และใส่ `HUB_KEY` ใหม่ให้ Worker

ต่อจากนี้ อ่านวิธีใช้งานทุกหน้าได้ที่ [USER-GUIDE.md](USER-GUIDE.md)
