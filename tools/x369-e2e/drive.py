#!/usr/bin/env python3
"""Drive two Android emulators through an x369 sandbox payment.

Phone A and phone B each open a GBP test account in the x369 wallet. Phone A
adds test money and pays phone B. The script then checks both balances on the
sandbox server itself, and saves a screenshot after every step.

Sandbox only: the server is a throwaway in-memory backend started by the
workflow, and the API key is random per run.
"""
import json
import os
import re
import subprocess
import sys
import time
import urllib.request
import xml.etree.ElementTree as ET

PKG = "com.s73va.x369"
OUT = os.environ.get("E2E_OUT", "e2e-out")
KEY = os.environ["X369_API_KEY"]
API = os.environ.get("X369_API", "http://127.0.0.1:8080")
UUID = re.compile(r"^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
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


def open_wallet(serial):
    field = find(nodes(serial), "Type a message…")
    if field:
        tap(serial, field)
    adb(serial, "shell", "input", "text", "/wallet")
    time.sleep(1)
    tap_label(serial, "Send", scrolls=0)
    wait_for(serial, "x369 wallet", timeout=30, scrolls=0)
    shot(serial, "wallet-open")


def set_up_account(serial, phone):
    open_wallet(serial)
    ns = nodes(serial)
    if find(ns, "API key"):
        clear_and_type(serial, "Server address", "http://10.0.2.2:8080")
        type_into(serial, "API key", KEY)
        tap_label(serial, "Save")
    tap_label(serial, "GBP account")
    wait_for(serial, "Account ID", timeout=30)
    shot(serial, f"{phone}-account-open")
    return account_id(serial)


def account_id(serial):
    for _ in range(3):
        ns = nodes(serial)
        for n in ns:
            if UUID.match(n["text"]):
                return n["text"]
        scroll(serial, up=False)
    dump_texts(serial, "no account id")
    raise RuntimeError(f"{serial}: account ID not shown")


def api(path):
    req = urllib.request.Request(API + path, headers={"Authorization": f"Bearer {KEY}"})
    with urllib.request.urlopen(req, timeout=10) as r:
        body = json.load(r)
    return body.get("account", body)


def main():
    os.makedirs(OUT, exist_ok=True)
    a, b = sys.argv[1], sys.argv[2]
    for s in (a, b):
        get_through_onboarding(s)
        shot(s, "chat")

    acct_a = set_up_account(a, "phone-a")
    acct_b = set_up_account(b, "phone-b")
    log(f"phone A account {acct_a}, phone B account {acct_b}")

    clear_and_type(a, "Test money (GBP)", "100")
    tap_label(a, "Add")
    time.sleep(3)
    shot(a, "phone-a-funded")

    type_into(a, "Their account ID", acct_b)
    type_into(a, "Amount (GBP)", "25.50")
    type_into(a, "Note (optional)", "lunch")
    shot(a, "phone-a-payment-filled")
    tap_label(a, "Review payment")
    shot(a, "phone-a-review")
    tap_label(a, "Send", scrolls=2)
    time.sleep(3)
    shot(a, "phone-a-sent")

    # Scrolling down from the top drags the sheet closed, so reopen it if needed.
    if not find(nodes(b), "x369 wallet"):
        open_wallet(b)
    tap_label(b, "Refresh")
    time.sleep(3)
    shot(b, "phone-b-received")
    tap_label(b, "History")
    shot(b, "phone-b-history")

    bal_a = api(f"/v1/accounts/{acct_a}")["balance"]
    bal_b = api(f"/v1/accounts/{acct_b}")["balance"]
    log(f"server balances: phone A {bal_a}, phone B {bal_b}")
    summary = {"phoneA": {"account": acct_a, "balance": bal_a},
               "phoneB": {"account": acct_b, "balance": bal_b}}
    with open(os.path.join(OUT, "result.json"), "w") as f:
        json.dump(summary, f, indent=2)
    if bal_a != "74.50" or bal_b != "25.50":
        raise RuntimeError(f"unexpected balances {summary}")
    log("PASS: phone A paid phone B 25.50 GBP in the sandbox")


if __name__ == "__main__":
    main()
