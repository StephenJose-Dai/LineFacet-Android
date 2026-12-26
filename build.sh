#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
if command -v gradle >/dev/null; then exe=gradle; else
  mkdir -p .build-tools
  exe=.build-tools/gradle-8.9/bin/gradle
  if [[ ! -x "$exe" ]]; then
    url=https://services.gradle.org/distributions/gradle-8.9-bin.zip
    curl -fL "$url" -o .build-tools/gradle.zip
    expected=$(curl -fL "$url.sha256")
    echo "$expected  .build-tools/gradle.zip" | sha256sum -c -
    unzip -q -o .build-tools/gradle.zip -d .build-tools
  fi
fi
# Unsigned unless RELEASE_KEYSTORE_FILE and RELEASE_KEYSTORE_PASSWORD are set.
"$exe" :app:assembleRelease
printf 'APK: app/build/outputs/apk/<arm64|armv7|x64|x86|universal>/release/\n'
