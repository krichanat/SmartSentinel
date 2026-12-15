# ปัญหาที่รู้แล้ว (Known issues)

> รายงานจาก Gemini (ตรวจโค้ดอัตโนมัติผ่าน Antigravity) วันที่ 15 ธ.ค. 2026 ตรวจเฉพาะงานตั้งแต่ commit `0cfe4c8` ถึง `b01196f` (US AQI บนจอ, IQAir เลือกเมือง, OpenAQ)
> ทุกข้อยังไม่ได้แก้ และยังไม่ได้ลองบนบอร์ดจริง ไม่มีข้อไหนเป็นช่องโหว่ด้านความปลอดภัย บิลด์ทั้งเฟิร์มแวร์ แอป และ Worker ผ่านหมด

## ควรแก้

| ไฟล์:บรรทัด | ปัญหา | วิธีแก้ที่แนะนำ |
|---|---|---|
| `firmware/sentinel-hub/sentinel-hub.ino:3248`, `:3378`, `:2996` | `/api/iqair` กับ `/api/openaq` ยิง HTTPS ออกใน httpd handler (thread เดียว stack 8192) เสี่ยง stack ล้น และบล็อกพอร์ต 80 ได้นานราว 10 วิ ถ้าเรียกผ่านคลาวด์อาจเกิน timeout 15 วิของ Worker | ย้ายไปทำใน task แยก หรืออย่างน้อยเพิ่ม stack เป็น 12288 แล้ววัดบนบอร์ดจริง |
| `sentinel-hub.ino:3317-3323` | `oaGet()` คืน 200 แม้ parse JSON ไม่ผ่าน ทำให้แอปเห็นรายการว่างแทน error | ถ้า parse ไม่ผ่านให้คืนค่าที่ไม่ใช่ 200 พร้อม `bad_json` |
| `sentinel-hub.ino:3202-3208` | `iqGet()` คืน 200 แม้ IQAir ตอบ `status:"fail"` และ error ที่แปลไว้แล้วถูกเขียนทับเป็น `no_data` | คืน 200 เฉพาะตอน `status=="success"` |
| `sentinel-hub.ino:3361-3365` | ค่า PM2.5 ติดลบหรือ NaN จาก OpenAQ (เช่น -999) กลายเป็น AQI 0 "Good" | ไม่รับค่าที่ `< 0`, `> 1000` หรือ NaN แล้ว fallback ไปแหล่งถัดไป |
| `sentinel-hub.ino:3366` | `aqAt` จำกัดอายุไว้ที่ 1 ชม. ทั้งที่รับค่าเก่าได้ถึง 3 ชม. อายุที่แสดงเลยผิด และนับว่ายังสดได้นานเกือบ 5 ชม. | ใช้ 3 ชม. และเก็บอายุเป็นวินาทีแยกไว้ |
| `sentinel-hub.ino:3339`, `:3349`, `:3361`, `:3399` | `now - at` เป็นแบบ unsigned ถ้านาฬิกาสถานีเร็วกว่าตัวหลักแค่ 1 วิ ค่าใหม่จะถูกตัดเป็น stale และไม่ได้รอ NTP ก่อนเริ่ม | คิดผลต่างแบบ signed และข้าม OpenAQ ถ้ายังไม่ได้เวลาจาก NTP |
| `sentinel-hub.ino:3345-3354` | เลือกสถานีอัตโนมัติโดยดูเวลาของทั้งสถานี ไม่ใช่ของเซนเซอร์ PM2.5 ถ้าเจอ stale ก็ไม่ลองสถานีถัดไป | เก็บผู้สมัครไว้หลายสถานีแล้ววนลองทีละสถานี |
| `sentinel-hub.ino:3384` | `/v3/locations?limit=50` ถูกอ่านเป็น String ก้อนเดียวแล้ว parse ทั้งหมด | ใช้ stream กับ `DeserializationOption::Filter` และลด limit |
| `android/.../WeatherSettings.kt:121-129` | แถว "คีย์ OpenAQ" แสดงข้อความของ IQAir เช่น "ตัวหลักใช้ค่าจาก IQAir…" | แยก string ของ OpenAQ |
| `WeatherSettings.kt:230-235` | error ใน `StationDialog` (OpenAQ) ใช้ข้อความของ IQAir | แยก string ของ OpenAQ |

## เล็กน้อย

- `WeatherSettings.kt:207`, `:400`: พอหมุนจอ รายการในไดอะล็อกจะโหลดใหม่ ฝั่ง IQAir เสียโควตาทุกครั้งที่หมุน
- `WeatherSettings.kt:242-258`: แถวที่มี radio ยังไม่ได้ใส่ `selectable(role = RadioButton)` สำหรับ TalkBack
- `strings.xml` `page_air` ยังเป็น "หน้า PM2.5" แต่หัวจอ OLED เปลี่ยนเป็น US AQI แล้ว
- `HomeScreen.kt:300`: การ์ด PM2.5 เขียนว่า "จาก Open-Meteo" ตายตัว ไม่ว่าค่าจริงจะมาจากแหล่งไหน
- ข้อความ `iqair_*` ยังบอกว่า "ใช้ Open-Meteo แทน" ทั้งที่อาจกำลังใช้ OpenAQ อยู่
- ถ้าไม่มีค่า AQI แอปจะขึ้น "US AQI -1"
- buffer สำหรับ encode ชื่อเมืองที่เป็น UTF-8 เล็กไป (`sentinel-hub.ino:3217`)
- `isoUtc` ไม่สนใจ timezone offset
- `/api/iqair` ที่เรียกผ่านคลาวด์ไม่มี rate limit (ต้องมี token ที่ถูกต้องอยู่แล้วถึงจะเรียกได้)
- `docs/USER-GUIDE.md` ข้อ 6 และ `docs/CODE.md:77` ยังไม่พูดถึง OpenAQ
