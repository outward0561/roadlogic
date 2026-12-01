#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 1 || ! -s "$1" ]]; then
    echo "Usage: bash tools/smoke-install-apk.sh <release.apk>" >&2
    exit 2
fi

adb install "$1"
adb shell am start -W -n dev.roadlogic.app/.MainActivity
adb shell uiautomator dump /data/local/tmp/roadlogic-smoke.xml
adb shell cat /data/local/tmp/roadlogic-smoke.xml | python3 -c '
import sys
from xml.etree import ElementTree as ET

root = ET.parse(sys.stdin).getroot()
assert any("Search destination" in node.get("text", "") for node in root.iter("node")), "Search control did not appear"
'
adb shell am force-stop dev.roadlogic.app
