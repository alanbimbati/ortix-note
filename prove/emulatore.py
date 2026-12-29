#!/usr/bin/env python3
"""Comandi per provare Ortix Note nell'emulatore indicato da ORTIX_SERIALE. Solo note finte."""
import os
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

SERIAL = os.environ.get("ORTIX_SERIALE", "emulator-5590")
ADB = os.path.expanduser("~/Android/Sdk/platform-tools/adb")
PKG = os.environ.get("ORTIX_PACCHETTO", "it.ortix.note")
DOCS = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "docs", "schermate")


def adb(*args, **kw):
    return subprocess.run([ADB, "-s", SERIAL, *args], capture_output=True, text=True, timeout=60, **kw).stdout


def sh(cmd):
    return adb("shell", cmd)


def nodes():
    for _ in range(6):
        out = sh("uiautomator dump /data/local/tmp/ui.xml >/dev/null 2>&1; cat /data/local/tmp/ui.xml; rm -f /data/local/tmp/ui.xml")
        if out.startswith("<?xml"):
            break
        time.sleep(0.4)
    else:
        raise RuntimeError("Interfaccia non leggibile")
    found = []
    for n in ET.fromstring(out).iter("node"):
        t = n.get("text") or n.get("content-desc")
        if t or n.get("class", "").endswith(("CheckBox", "EditText")):
            found.append((t, n.get("resource-id").split("/")[-1], [int(v) for v in re.findall(r"\d+", n.get("bounds"))], n.get("checked") == "true"))
    return found


def texts():
    return [n[0] for n in nodes()]


def find(what, index=0):
    """`what` è un testo, l'inizio di un testo seguito da «*», oppure «#id»."""
    ok = (lambda n: n[1] == what[1:]) if what.startswith("#") else (lambda n: n[0].startswith(what[:-1])) if what.endswith("*") else (lambda n: n[0].lower() == what.lower())
    found = [n for n in nodes() if ok(n)]
    if len(found) <= index:
        raise LookupError(f"Non trovo «{what}» in {texts()}")
    return found[index]


def wait(what, seconds=12):
    end = time.time() + seconds
    while True:
        try:
            return find(what)
        except LookupError:
            if time.time() > end:
                raise
            time.sleep(0.4)


def tap(what, index=0, hold=0):
    wait(what)
    x1, y1, x2, y2 = find(what, index)[2]
    x, y = (x1 + x2) // 2, (y1 + y2) // 2
    sh(f"input swipe {x} {y} {x} {y} {hold}" if hold else f"input tap {x} {y}")
    time.sleep(0.7)


def write(text):
    for i, line in enumerate(text.split("\n")):
        if i:
            sh("input keyevent 66")
        if line:
            sh("input text '" + line.replace(" ", "%s") + "'")
    time.sleep(0.3)


def back():
    sh("input keyevent 4")
    time.sleep(0.8)


def start():
    sh(f"am start -W -n {PKG}/com.omgodse.notally.activities.MainActivity")
    time.sleep(0.8)


def stop():
    sh(f"am force-stop {PKG}")


def shot(name):
    os.makedirs(DOCS, exist_ok=True)
    with open(os.path.join(DOCS, name + ".png"), "wb") as f:
        subprocess.run([ADB, "-s", SERIAL, "exec-out", "screencap", "-p"], stdout=f, check=True, timeout=30)


def crashes():
    return adb("logcat", "-d", "-b", "crash").strip()


if __name__ == "__main__":
    exec(sys.stdin.read())
