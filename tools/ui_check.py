#!/usr/bin/env python3
"""Drives the app in an emulator and prints small screenshots into the log as base64.

Used by .github/workflows/ui-check.yml. Needs adb on PATH, a booted emulator, and a
debuggable build (assembleRelease -PuiTest) so files can be placed with run-as.
"""
import base64
import io
import json
import re
import subprocess
import sys
import time

PKG = "io.github.mockturtlesoup.rewereader"
APK = sys.argv[1]
BOOK = sys.argv[2]


def adb(*args, check=False, capture=True, input_bytes=None):
    r = subprocess.run(["adb", *args], capture_output=capture, input=input_bytes)
    if check and r.returncode != 0:
        print("adb failed:", args, r.stderr, file=sys.stderr)
    return r.stdout if capture else None


def sh(cmd):
    return adb("shell", cmd).decode("utf-8", "replace")


def size():
    m = re.findall(r"(\d+)x(\d+)", sh("wm size"))
    w, h = map(int, m[-1])
    return w, h


def shot(name):
    from PIL import Image
    png = adb("exec-out", "screencap", "-p")
    img = Image.open(io.BytesIO(png)).convert("L")
    w, h = img.size
    img = img.resize((420, int(h * 420 / w)))
    buf = io.BytesIO()
    img.save(buf, "PNG", optimize=True)
    data = base64.b64encode(buf.getvalue()).decode()
    print(f"SHOT-BEGIN {name}")
    for i in range(0, len(data), 3000):
        print(data[i:i + 3000])
    print(f"SHOT-END {name}")
    sys.stdout.flush()


def tap(x, y, pause=2.0):
    sh(f"input tap {int(x)} {int(y)}")
    time.sleep(pause)


def long_press(x, y, pause=3.0):
    sh(f"input swipe {int(x)} {int(y)} {int(x)} {int(y)} 1200")
    time.sleep(pause)


def find_text(text):
    sh("uiautomator dump /sdcard/ui.xml")
    xml = sh("cat /sdcard/ui.xml")
    for m in re.finditer(r'text="([^"]*)"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', xml):
        if text in m.group(1):
            x1, y1, x2, y2 = map(int, m.groups()[1:])
            return (x1 + x2) / 2, (y1 + y2) / 2
    return None


def runas_write(path, data: bytes):
    adb("shell", f"run-as {PKG} sh -c 'cat > {path}'", input_bytes=data)


def setup(eink: bool):
    sh(f"am force-stop {PKG}")
    sh(f"run-as {PKG} mkdir -p files/books shared_prefs")
    with open(BOOK, "rb") as f:
        runas_write("files/books/test1.epub", f.read())
    entry = {
        "id": "test1", "title": "Test book", "author": "", "format": "epub", "fileName": "test1.epub",
        "coverFile": "", "language": "de", "addedAt": 1, "lastOpened": 2, "progress": 0.0,
        "chapter": 0, "offset": 0, "bookmarks": [], "sizeBytes": 1,
    }
    runas_write("files/library.json", json.dumps([entry]).encode())
    prefs = f"""<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map><string name="einkMode">{"ON" if eink else "OFF"}</string></map>"""
    runas_write("shared_prefs/settings.xml", prefs.encode())


def crash_check():
    log = adb("logcat", "-d", "-b", "crash").decode("utf-8", "replace")
    if log.strip():
        print("CRASH LOG:\n" + log[-6000:])


def run_pass(label, eink):
    print(f"=== pass {label}")
    setup(eink)
    sh(f"am start -n {PKG}/.MainActivity")
    time.sleep(6)
    shot(f"{label}-library")
    w, h = size()
    pos = find_text("Test book")
    print("book at", pos)
    tap(*(pos or (w * 0.2, h * 0.25)), pause=10)
    shot(f"{label}-reader-first")
    tap(w * 0.92, h * 0.5)
    tap(w * 0.92, h * 0.5, pause=3)
    shot(f"{label}-reader-page3")
    # Tap a word: the middle of a text line in the right third, so a miss turns forward, not back.
    tap(w * 0.75, h * 0.35, pause=3)
    shot(f"{label}-word-popup")
    tap(w * 0.5, h * 0.985)  # closes the popup if one is open
    shot(f"{label}-after-close")
    if find_text("Table of Contents") is None:
        tap(w * 0.5, h * 0.985, pause=3)  # centre zone, footer: controls
    shot(f"{label}-controls")
    toc = find_text("Table of Contents")
    print("toc at", toc)
    if toc:
        tap(*toc, pause=3)
        shot(f"{label}-toc")
        sh("input keyevent KEYCODE_BACK")
        time.sleep(2)
    long_press(w * 0.4, h * 0.45, pause=8)
    shot(f"{label}-sentence-popup")
    tap(w * 0.5, h * 0.98)
    sh("input keyevent KEYCODE_PAGE_DOWN")
    time.sleep(2)
    crash_check()


def main():
    print(adb("install", "-r", APK).decode())
    sh(f"am start -n {PKG}/.MainActivity")
    time.sleep(5)
    adb("logcat", "-c")
    run_pass("phone", eink=False)
    # Boox Page screen: 1264 x 1680 at 300 dpi.
    sh("wm size 1264x1680")
    sh("wm density 300")
    time.sleep(3)
    run_pass("boox", eink=True)
    print(adb("logcat", "-d", "-s", "Translation:*", "AndroidRuntime:E").decode("utf-8", "replace")[-4000:])


if __name__ == "__main__":
    main()
