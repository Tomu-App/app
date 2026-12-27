#!/usr/bin/env bash
# Fails unless signed/tomu-$VERSION.apk is signed with the certificate in assetlinks.json and asks for no permission
# beyond the expected ones. Writes its hash to GITHUB_OUTPUT. Runs in apps/android.
set -e
apk="signed/tomu-$VERSION.apk"
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)
want=$(jq -r '.[0].target.sha256_cert_fingerprints[0]' ../web/static/.well-known/assetlinks.json | tr -d ':' | tr 'A-F' 'a-f')
got=$("$tools/apksigner" verify --print-certs "$apk" | sed -n 's/.*certificate SHA-256 digest: //p' | sort -u)
[ "$got" = "$want" ] || { echo "APK signed with $got, assetlinks.json names $want" >&2; exit 1; }
# Every uses-permission line has to be readable: one in another form must not pass unseen.
lines=$("$tools/aapt2" dump permissions "$apk" | grep '^uses-permission')
perms=$(echo "$lines" | sed -nE "s/^uses-permission(-sdk-[0-9]+)?: name='([^']*)'.*/\2/p")
[ "$(echo "$lines" | wc -l)" = "$(echo "$perms" | wc -l)" ] || { echo "unreadable permission line in: $lines" >&2; exit 1; }
echo "$perms" | grep -qx android.permission.INTERNET
extra=$(echo "$perms" | grep -vxE 'android\.permission\.(INTERNET|ACCESS_NETWORK_STATE)|foo\.tomu\.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION' || true)
[ -z "$extra" ] || { echo "unexpected permissions: $extra" >&2; exit 1; }
echo "sha256=$(sha256sum "$apk" | cut -d ' ' -f 1)" >> "$GITHUB_OUTPUT"
