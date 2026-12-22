#!/usr/bin/env python3
"""One emulator against the real public test networks, with Tor on as shipped.

Restores a well-known published test phrase, so nothing here is secret, and
checks that every network answers and that Monero and Zcash finish scanning.
"""
import os
import sys
import time

import phone
from coins import PKG, open_wallet
from phone import adb, log, nodes, shot, tap_label, wait_for

PHRASE = "legal winner thank year wave sausage worth useful legal winner thank yellow"
# Worked out from the phrase by separate Python code, not by the app.
USDT_ADDRESS = "0x58A57ed9d8d624cBD12e2C467D34787555bB1b25"
XMR_ADDRESS = "53q9z5bawCX9HP3MDVVHrkLyVhpFRhouMCr1uVhqGkAsRMYS2KQTZruDiBZ42JNcvdeexfmMZeQRQPL1tPLUoWDbKbKuht9"


def wait_for_balance(serial, code, timeout):
    """Waits until a balance is shown and nothing is reported as unreachable or syncing."""
    end = time.time() + timeout
    while time.time() < end:
        texts = [n["text"] for n in nodes(serial)]
        shown = [t for t in texts if t.endswith(f" {code}") and t[0].isdigit()]
        pending = [t for t in texts if "Can't reach" in t or "Syncing" in t or "Opening" in t]
        log(f"{code}: {shown or 'no balance yet'} {pending}")
        if shown and not pending:
            return shown[0]
        time.sleep(10)
    phone.dump_texts(serial, code)
    shot(serial, f"live-{code}-timeout")
    raise RuntimeError(f"{code} did not finish syncing")


def app_log(serial, words, lines=60):
    """The app's own recent log lines that mention any of these words."""
    pid = adb(serial, "shell", "pidof", PKG, check=False).strip()
    out = adb(serial, "logcat", "-d", f"--pid={pid}", check=False).splitlines()
    for line in [x for x in out if any(w in x.lower() for w in words)][-lines:]:
        log(line[:400])


def main():
    os.makedirs(phone.OUT, exist_ok=True)
    s = sys.argv[1]
    phone.step_no = 50
    adb(s, "shell", "pm", "clear", PKG)
    for p in ("ACCESS_FINE_LOCATION", "ACCESS_COARSE_LOCATION", "ACCESS_BACKGROUND_LOCATION",
              "BLUETOOTH_SCAN", "BLUETOOTH_CONNECT", "BLUETOOTH_ADVERTISE", "POST_NOTIFICATIONS"):
        adb(s, "shell", "pm", "grant", PKG, f"android.permission.{p}", check=False)
    phone.use_tor(s, PKG, True)
    phone.get_through_onboarding(s)
    open_wallet(s)
    tap_label(s, "I already have a recovery phrase")
    tap_label(s, "Recovery phrase")
    for word in PHRASE.split():  # A slow emulator drops keys from one long "input text".
        adb(s, "shell", "input", "text", word + "%s")
    for _ in range(20):
        if any(PHRASE in n["text"] for n in nodes(s)):
            break
        time.sleep(3)
    tap_label(s, "Restore")
    wait_for(s, USDT_ADDRESS, timeout=60, scrolls=0)
    failed = []
    for code, timeout, address in (("USDT", 180, USDT_ADDRESS), ("ZEC", 1200, None), ("XMR", 900, XMR_ADDRESS)):
        tap_label(s, code, scrolls=0)
        try:
            log(f"{code} live balance: {wait_for_balance(s, code, timeout)}")
            if address:
                wait_for(s, address, timeout=10, scrolls=0)
            else:
                log(f"{code} address: {[n['text'] for n in nodes(s) if n['text'].startswith('utest1')]}")
        except RuntimeError as e:
            log(f"FAILED {e}")
            failed.append(code)
            if code == "ZEC":
                app_log(s, ("zcash", "twig", "lightwallet", "processor", "tor", "grpc"))
        shot(s, f"live-{code}")
    if "ZEC" in failed:
        phone.use_tor(s, PKG, False)
        phone.get_through_onboarding(s)
        open_wallet(s)
        tap_label(s, "ZEC", scrolls=0)
        try:
            log(f"ZEC without Tor: {wait_for_balance(s, 'ZEC', 600)}")
        except RuntimeError as e:
            log(f"FAILED without Tor too: {e}")
            app_log(s, ("zcash", "twig", "lightwallet", "processor", "tor", "grpc"))
        shot(s, "live-ZEC-no-tor")
    if failed:
        raise RuntimeError(f"not working live: {failed}")
    log("PASS")


if __name__ == "__main__":
    main()
