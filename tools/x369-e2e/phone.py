"""Drives an Android emulator through adb and uiautomator."""
import os
import re
import subprocess
import time
import xml.etree.ElementTree as ET

OUT = os.environ.get("E2E_OUT", "e2e-out")
step_no = 0


def log(msg):
    print(f"[e2e] {msg}", flush=True)


def adb(serial, *args, check=True):
    res = subprocess.run(["adb", "-s", serial, *args], capture_output=True, text=True, timeout=120)
    if check and res.returncode != 0:
        raise RuntimeError(f"adb {' '.join(args)} failed: {res.stderr.strip()}")
    return res.stdout


def shot(serial, name):
    global step_no
    step_no += 1
    path = os.path.join(OUT, f"{step_no:02d}-{name}.png")
    with open(path, "wb") as f:
        f.write(subprocess.run(["adb", "-s", serial, "exec-out", "screencap", "-p"],
                               capture_output=True, timeout=60).stdout)
    log(f"screenshot {path}")


def nodes(serial):
    for _ in range(5):
        adb(serial, "shell", "uiautomator", "dump", "/sdcard/ui.xml", check=False)
        raw = adb(serial, "exec-out", "cat", "/sdcard/ui.xml", check=False)
        if raw.strip().startswith("<?xml"):
            break
        time.sleep(1)
    else:
        return []
    out = []
    for n in ET.fromstring(raw).iter("node"):
        m = re.findall(r"\d+", n.get("bounds", ""))
        if len(m) != 4:
            continue
        x1, y1, x2, y2 = map(int, m)
        out.append({
            "text": n.get("text", ""),
            "desc": n.get("content-desc", ""),
            "cls": n.get("class", ""),
            "x": (x1 + x2) // 2,
            "y": (y1 + y2) // 2,
            "h": y2 - y1,
        })
    return out


def use_tor(serial, package, on):
    """Sets the app's Tor switch (debug builds only) and restarts it."""
    adb(serial, "shell", "am", "force-stop", package)
    path = "shared_prefs/bitchat_settings.xml"
    raw = adb(serial, "shell", "run-as", package, "cat", path, check=False)
    prefs = ET.fromstring(raw) if raw.strip().startswith("<?xml") else ET.Element("map")
    for old in prefs.findall("string[@name='tor_mode']"):
        prefs.remove(old)
    ET.SubElement(prefs, "string", name="tor_mode").text = "ON" if on else "OFF"
    subprocess.run(["adb", "-s", serial, "shell", f"run-as {package} sh -c 'mkdir -p shared_prefs; cat > {path}'"],
                   input=ET.tostring(prefs, encoding="unicode"), text=True, check=True, timeout=60)
    adb(serial, "shell", "monkey", "-p", package, "-c", "android.intent.category.LAUNCHER", "1")
    time.sleep(10)


def dump_texts(serial, label):
    texts = [n["text"] or n["desc"] for n in nodes(serial) if n["text"] or n["desc"]]
    log(f"{label} screen on {serial}: {texts[:60]}")


def find(ns, label, exact=True):
    for n in ns:
        for value in (n["text"], n["desc"]):
            if value and (value == label if exact else label in value):
                return n
    return None


def tap(serial, n):
    adb(serial, "shell", "input", "tap", str(n["x"]), str(n["y"]))
    time.sleep(1.2)


def scroll(serial, up=True):
    w, h = screen_size(serial)
    a, b = (int(h * 0.75), int(h * 0.35)) if up else (int(h * 0.35), int(h * 0.75))
    # Swipe along the sheet's left margin so the drag never lands in a text field.
    x = str(max(12, w // 60))
    adb(serial, "shell", "input", "swipe", x, str(a), x, str(b), "400")
    time.sleep(1)


_sizes = {}


def screen_size(serial):
    if serial not in _sizes:
        m = re.search(r"(\d+)x(\d+)", adb(serial, "shell", "wm", "size"))
        _sizes[serial] = (int(m.group(1)), int(m.group(2)))
    return _sizes[serial]


def wait_for(serial, label, timeout=60, exact=True, scrolls=4):
    end = time.time() + timeout
    while time.time() < end:
        ns = nodes(serial)
        n = find(ns, label, exact)
        if n:
            return n
        if find(ns, "Wait") and find(ns, "Close app"):
            log(f"{serial}: dismissing a not-responding dialog")
            tap(serial, find(ns, "Wait"))
            continue
        for _ in range(scrolls):
            scroll(serial)
            n = find(nodes(serial), label, exact)
            if n:
                return n
        time.sleep(2)
    dump_texts(serial, f"missing '{label}'")
    shot(serial, "missing")
    raise RuntimeError(f"'{label}' not found on {serial}")


def tap_label(serial, label, **kw):
    tap(serial, wait_for(serial, label, **kw))


def type_into(serial, label, value):
    tap_label(serial, label)
    adb(serial, "shell", "input", "keyevent", "KEYCODE_MOVE_END")
    adb(serial, "shell", "input", "text", value.replace(" ", "%s"))
    time.sleep(0.8)
    if not any(value in n["text"] for n in nodes(serial)):
        dump_texts(serial, f"typed '{label}' but value not shown")


def clear_and_type(serial, label, value):
    tap_label(serial, label)
    adb(serial, "shell", "input", "keyevent", "KEYCODE_MOVE_END")
    for _ in range(4):
        adb(serial, "shell", "input", "keyevent", *(["KEYCODE_DEL"] * 15))
    adb(serial, "shell", "input", "text", value.replace(" ", "%s"))
    time.sleep(0.8)


ONBOARDING_BUTTONS = [
    "Wait",  # "System UI isn't responding" while two emulators share a runner
    "Grant Permissions", "Skip", "Skip for Now", "Continue",
    "Allow", "While using the app", "Allow all the time", "Only this time", "OK",
]


def get_through_onboarding(serial):
    end = time.time() + 420
    seen = set()
    while time.time() < end:
        ns = nodes(serial)
        if find(ns, "Type a message…") or find(ns, "Send"):
            log(f"{serial}: chat screen reached")
            return
        pressed = False
        for label in ONBOARDING_BUTTONS:
            n = find(ns, label)
            if n:
                if label not in seen:
                    shot(serial, "onboarding")
                    seen.add(label)
                log(f"{serial}: onboarding, pressing '{label}'")
                tap(serial, n)
                pressed = True
                break
        if not pressed:
            time.sleep(3)
    dump_texts(serial, "stuck onboarding")
    shot(serial, "stuck-onboarding")
    raise RuntimeError(f"{serial}: did not reach the chat screen")
