#!/usr/bin/env bash
set -euo pipefail

if [[ $# != 1 || ! -s "$1" ]]; then
    echo "Usage: bash tools/smoke-install-apk.sh <release.apk>" >&2
    exit 2
fi

adb install "$1"
adb shell am start -W -n dev.roadlogic.app/.MainActivity
python3 - <<'PY'
import re
import subprocess
import time
from xml.etree import ElementTree as ET


def shell(*args, **options):
    return subprocess.run(["adb", "shell", *args], text=True, capture_output=True, timeout=15, **options)


def wait_for(label, timeout=25):
    deadline = time.monotonic() + timeout
    texts = []
    while time.monotonic() < deadline:
        try:
            dump = shell("uiautomator", "dump", "/data/local/tmp/roadlogic-smoke.xml")
            if "dumped to" not in dump.stdout:
                continue
            xml = shell("cat", "/data/local/tmp/roadlogic-smoke.xml", check=True).stdout
            nodes = list(ET.fromstring(xml).iter("node"))
            texts = [node.get("text", "") for node in nodes]
            for node in nodes:
                if label in node.get("text", ""):
                    return node
        except (ET.ParseError, subprocess.TimeoutExpired):
            pass
        time.sleep(1)
    raise AssertionError(f"Did not see {label!r}. Visible text: {texts}")


def tap(label):
    left, top, right, bottom = map(int, re.findall(r"\d+", wait_for(label).get("bounds", "")))
    shell("input", "tap", str((left + right) // 2), str((top + bottom) // 2), check=True)


tap("Search destination")
wait_for("Destination")
shell("input", "text", "B11BB", check=True)
tap("B1 1BB")
tap("Choose a different starting place")
wait_for("Search starting place")
shell("input", "text", "B24QA", check=True)
tap("B2 4QA")
wait_for("Show route details", timeout=105)
print("The signed APK resolved two UK postcodes and displayed a Valhalla route preview.")
PY
adb shell am force-stop dev.roadlogic.app
