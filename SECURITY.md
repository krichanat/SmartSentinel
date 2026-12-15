# Security

## Reporting a problem

Please do not open a public issue for a security problem. Use GitHub's **Report a vulnerability** button on the **Security** tab of this repository (private vulnerability reporting) and describe what you found and how to reproduce it.

## What is in scope

- Hub firmware (`firmware/sentinel-hub`): pairing, tokens, the HTTP/HTTPS API, OTA, the Wi-Fi setup page
- Camera firmware (`firmware/sentinel-cam`)
- Android app (`android`): certificate pinning, token storage, routing between home, remote and cloud
- Cloudflare Worker (`cloud`): OAuth account linking, the relay to the hub, rate limits

## Keep your own install safe

- Never share `firmware/*/secrets.h`, a compiled firmware `.bin`, `cloud/.homegraph-key.pem` or your Worker secrets.
- Never forward port 80 or 3232 on your router. Only the HTTPS port (443) is meant to be forwarded, and the cloud Worker needs no forwarding at all.
- If you think a secret leaked, see the last section of [docs/INSTALL.en.md](docs/INSTALL.en.md#14-security-read-this).
