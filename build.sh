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
"$exe" :app:assembleDebug
printf 'APK: app/build/outputs/apk/debug/app-debug.apk\n'
