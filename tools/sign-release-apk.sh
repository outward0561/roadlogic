#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 2 ]]; then
    echo "Usage: bash tools/sign-release-apk.sh <unsigned.apk> <release-directory>" >&2
    exit 2
fi

sdk=${ANDROID_SDK_ROOT:-${ANDROID_HOME:?Set ANDROID_HOME to the Android SDK directory}}
build_tools="$sdk/build-tools/36.0.0"
key_store=${ROADLOGIC_RELEASE_KEYSTORE:?Set the path to the release PKCS12 keystore}
pass_file=${ROADLOGIC_RELEASE_PASSWORD_FILE:?Set the path to the keystore password file}
key_alias=${ROADLOGIC_RELEASE_KEY_ALIAS:-roadlogic-release}
source_apk=$1
output_dir=$2

test -s "$source_apk"
badging=$("$build_tools/aapt" dump badging "$source_apk")
version=$(sed -nE "s/^package:.* versionName='([0-9]+\.[0-9]+\.[0-9]+)'.*/\1/p" <<<"$badging")
if [[ -z "$version" || "$badging" != *"package: name='dev.roadlogic.app'"* || "$badging" == *application-debuggable* ]]; then
    echo "Expected a non-debuggable RoadLogic APK with a numeric release version." >&2
    exit 1
fi

"$build_tools/zipalign" -c -P 16 4 "$source_apk"
mkdir -p "$output_dir"
apk="RoadLogic-$version.apk"
"$build_tools/apksigner" sign --ks "$key_store" --ks-key-alias "$key_alias" \
    --ks-pass "file:$pass_file" --key-pass "file:$pass_file" \
    --out "$output_dir/$apk" "$source_apk"
"$build_tools/apksigner" verify --print-certs "$output_dir/$apk"
(
    cd "$output_dir"
    sha256sum "$apk" > "$apk.sha256"
)
