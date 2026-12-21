#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
python3 -m unittest discover -s tests -v
python3 prepare.py
cd _centuryplay
chmod +x ./gradlew
./gradlew --no-daemon assemblePersonal testDebugUnitTest
cp app/build/outputs/apk/personal/app-personal.apk ../HomePod-Music-0.9.1.apk
echo "APK: HomePod-Music-0.9.1.apk"
