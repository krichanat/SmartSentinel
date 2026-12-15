# Known Issues

> Status as of 15 Dec 2026. This document consolidates findings from the Gemini code review via Antigravity and an additional source-code review of the ZIP archive used for this release.
>
> **Important:** The Gemini findings below came from a review of changes between commits `0cfe4c8` and `b01196f` (US AQI on the display, IQAir city selection, and OpenAQ). They are not confirmation that every item is still present in the current build. The IPv6 item is an additional observation from reading the source in this ZIP; it has not been validated on hardware or through network testing.
>
> Do not treat this document as a substitute for release testing. When an item is fixed, update its status and record the relevant test before the next release.

## Review and address before the next release

| File / location | Finding | Suggested action | Status |
|---|---|---|---|
| `firmware/sentinel-hub/sentinel-hub.ino` — `peerIp()` / `fromLan()` / `fromAp()` | **Potential IPv6 address classification issue:** when the socket family is `AF_INET6`, `peerIp()` reads `sin6_addr.un.u32_addr[3]` and `fromLan()` / `fromAp()` then interpret those 32 bits as an IPv4 address, without first confirming that the address is IPv4-mapped IPv6. | Check `sin6_family` and accept IPv4-mapped IPv6 only when its prefix matches the proper format, or implement explicit IPv6 LAN rules. Do not interpret an arbitrary IPv6 address as IPv4 based on its last 32 bits. Test IPv4, IPv4-mapped IPv6, and ordinary IPv6 for both pairing and Wi-Fi setup paths. | **Found in source review; not fixed or tested** |
| `firmware/sentinel-hub/sentinel-hub.ino:3248`, `:3378`, `:2996` (Gemini report) | `/api/iqair` and `/api/openaq` perform outbound HTTPS requests inside an HTTP server handler (single thread, stack 8192). This may consume too much stack and block port 80 for around 10 seconds; cloud requests may approach or exceed the Worker's 15-second timeout. | Move network work to a separate task, or adjust stack only after measuring actual usage on hardware. Set explicit timeouts and return results safely to the handler. | From earlier report; **not re-verified against the current build** |
| `firmware/sentinel-hub/sentinel-hub.ino:3317-3323` (Gemini report) | `oaGet()` may return HTTP 200 when JSON parsing fails, causing the app to show an empty list instead of an error. | Return an appropriate non-200 error with a code such as `bad_json` when parsing fails. | From earlier report; **not re-verified against the current build** |
| `firmware/sentinel-hub/sentinel-hub.ino:3202-3208` (Gemini report) | `iqGet()` may return 200 even when IQAir responds with `status:"fail"`; a mapped error may be overwritten with `no_data`. | Return 200 only when `status == "success"` and preserve the upstream error code/message. | From earlier report; **not re-verified against the current build** |
| `firmware/sentinel-hub/sentinel-hub.ino:3361-3365` (Gemini report) | Negative or NaN PM2.5 values from OpenAQ (for example, -999) may be converted to AQI 0 (Good). | Reject non-finite and negative values; validate a reasonable range before conversion and fall back to the next data source. | From earlier report; **not re-verified against the current build** |
| `firmware/sentinel-hub/sentinel-hub.ino:3366` (Gemini report) | `aqAt` may cap data age at one hour even though data up to three hours old is accepted, resulting in inaccurate displayed age. | Use the same age limit as the accepted data window and store age in seconds separately from the timestamp. | From earlier report; **not re-verified against the current build** |
| `firmware/sentinel-hub/sentinel-hub.ino:3339`, `:3349`, `:3361`, `:3399` (Gemini report) | Unsigned `now - at` arithmetic may classify a station timestamp slightly ahead of the Hub clock as stale; the system may start before NTP synchronization. | Use signed time-difference calculations, check time/NTP readiness before using timestamps, and handle the not-yet-synchronized state. | From earlier report; **not re-verified against the current build** |
| `firmware/sentinel-hub/sentinel-hub.ino:3345-3354` (Gemini report) | OpenAQ station selection may use the station timestamp instead of the PM2.5 sensor timestamp and may not try the next station when the first is stale. | Evaluate the timestamp of the actual measurement and try backup candidates in order. | From earlier report; **not re-verified against the current build** |
| `firmware/sentinel-hub/sentinel-hub.ino:3384` (Gemini report) | `/v3/locations?limit=50` may read the entire JSON response into a `String` and parse it, increasing RAM use. | Use streaming/filter-based JSON parsing and limit the result count to what is needed. Measure heap usage on hardware. | From earlier report; **not re-verified against the current build** |

## App and UI findings from the earlier report

The following items are from the earlier Gemini report. Line numbers may have changed since that review.

| File / location | Finding | Suggested action | Status |
|---|---|---|---|
| `android/.../WeatherSettings.kt:121-129` | The OpenAQ API-key row may display IQAir explanatory text. | Add a separate OpenAQ string resource. | Earlier report; not re-verified against current build |
| `WeatherSettings.kt:230-235` | The OpenAQ `StationDialog` error may use IQAir text. | Add separate OpenAQ error text. | Earlier report; not re-verified against current build |
| `WeatherSettings.kt:207`, `:400` | Rotating the device may reload dialog entries and consume IQAir quota again. | Retain result state across configuration changes or use a ViewModel/cache. | Earlier report; not re-verified against current build |
| `WeatherSettings.kt:242-258` | Radio rows may lack `selectable(role = RadioButton)` semantics for TalkBack. | Add the appropriate semantics and test with TalkBack. | Earlier report; not re-verified against current build |
| `strings.xml` (`page_air`) | The page label may still say “PM2.5 page” although the OLED heading now uses US AQI. | Align the wording across the UI and translations. | Earlier report; not re-verified against current build |
| `HomeScreen.kt:300` | The PM2.5 card may hard-code “from Open-Meteo” even when the value comes from another source. | Display the source from the actual measurement metadata. | Earlier report; not re-verified against current build |
| `iqair_*` strings | Fallback text may say Open-Meteo even when OpenAQ is being used. | Make the text reflect the actual fallback source. | Earlier report; not re-verified against current build |
| AQI screen | When no AQI value is available, the app may display `US AQI -1`. | Show an unavailable-data state instead of a numeric sentinel. | Earlier report; not re-verified against current build |
| `firmware/sentinel-hub/sentinel-hub.ino:3217` | The buffer used to encode UTF-8 city names may be too small. | Size the buffer by UTF-8 byte length and handle long names safely. | Earlier report; not re-verified against current build |
| `isoUtc` | Time conversion may ignore timezone offsets. | Parse timezone offsets correctly or normalize timestamps to UTC before calculations. | Earlier report; not re-verified against current build |
| `/api/iqair` through the cloud | The earlier report noted no endpoint-specific rate limit (a valid token is still required). | Consider per-token/device rate limiting and result caching to avoid excessive upstream API calls. | Earlier report; not re-verified against current build |
| `docs/USER-GUIDE.md` section 6 and `docs/CODE.md:77` | The documentation may not mention OpenAQ yet. | Update the user guide and code walkthrough to match the current feature set. | Earlier report; not re-verified against current build |

## Review scope and limitations

- The Gemini items are static code-review findings for the commit range stated above. They do not establish that every issue exists in the latest release.
- The additional IPv6 concern was identified by reading `peerIp()` and its use in `fromLan()` / `fromAp()` in the ZIP source. No network test was performed, and exploitability has not been confirmed.
- Reviewing the ZIP cannot establish that Git history is free of secrets that may have been committed and later deleted. Inspect repository history separately.
- Source review is not a penetration test, hardware validation, or security certification.
- For security concerns, please use the private reporting process in [SECURITY.md](SECURITY.md) rather than publicly posting details that could help someone attack other systems.
