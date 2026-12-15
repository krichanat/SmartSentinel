#!/usr/bin/env bash
# Downloads the Google Home APIs SDK for Android into android/third_party/home-sdk (a local Maven repo).
# The SDK is not on Google Maven; by downloading it you agree to the Terms of Service for Google Home Developers.
set -euo pipefail
V=${1:-1_12_0}
cd "$(dirname "$0")/../android"
tmp=$(mktemp -d)
url="https://storage.googleapis.com/home_sdk_android/home.android.sdk_$V.zip"
curl -sfL -o "$tmp/sdk.zip" "$url"
want=$(curl -sf "https://storage.googleapis.com/storage/v1/b/home_sdk_android/o/home.android.sdk_$V.zip?fields=md5Hash" | python3 -c "import json,sys,base64;print(base64.b64decode(json.load(sys.stdin)['md5Hash']).hex())")
[ "$(python3 -c "import hashlib,sys;print(hashlib.md5(open(sys.argv[1],'rb').read()).hexdigest())" "$tmp/sdk.zip")" = "$want" ] || { echo "checksum mismatch"; exit 1; }
rm -rf third_party/home-sdk && mkdir -p third_party/home-sdk
unzip -q "$tmp/sdk.zip" -d third_party/home-sdk
rm -rf "$tmp"
echo "Home APIs SDK $V in android/third_party/home-sdk"
