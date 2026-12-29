#!/usr/bin/env bash
# Prints the phone app's access key for the Worker.
#
# The key is worked out from the signing password that already lives in this repository's
# secrets, so nobody ever has to make it up, type it or paste it anywhere. The build puts
# the key inside the app; the Worker's deploy stores only its hash. Both get the same
# answer because both run this script.
#
# To lock out a lost phone: raise the number in app-key-version.txt, then run
# "Deploy the Worker" and "Build the app" again. The old key stops working.
set -euo pipefail
: "${SIGNING_PASSWORD:?SIGNING_PASSWORD is not set}"
here="$(cd "$(dirname "$0")/.." && pwd)"
version="$(tr -dc '0-9' < "$here/app-key-version.txt")"
printf 'one-peace-app-key-v%s' "$version" | openssl dgst -sha256 -hmac "$SIGNING_PASSWORD" -r | cut -d' ' -f1
