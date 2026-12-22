#!/usr/bin/env python3
"""Walks the setup of an AI test with no AI, so that a broken setup costs nothing."""
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "x369-e2e"))
import coins  # noqa: E402
import phone  # noqa: E402

A = "emulator-5554"
shots = 0


def look():
    """The same screenshot a tester takes."""
    global shots
    shots += 1
    out = subprocess.run(["./phone", "shot", f"{shots:02d}"], capture_output=True, text=True, timeout=200)
    print(out.stdout[-3000:], out.stderr[-1000:], flush=True)
    if out.returncode or "button" not in out.stdout:
        raise RuntimeError("a tester could not see the screen")


def main():
    phone.OUT = f"results/{os.environ['PERSONA']}"
    look()
    phone.get_through_onboarding(A)
    look()
    coins.open_wallet(A)
    phone.tap_label(A, "Create wallet")
    phone.wait_for(A, "Copy address", timeout=60, scrolls=0)
    look()
    phone.wait_for(A, "25.00 USDT", timeout=90, scrolls=0)
    look()
    for code in ("ZEC", "XMR"):
        phone.tap_label(A, code, scrolls=0)
        time.sleep(60)
        look()
    coins.close_sheet(A)
    coins.say(A, "/m bob hi")
    phone.wait_for(A, "Pay", timeout=90, scrolls=0)
    look()
    coins.open_wallet(A)
    phone.tap_label(A, "Ask in chat")
    time.sleep(3)
    coins.close_sheet(A)
    phone.wait_for(A, "Check", timeout=90, scrolls=0)
    look()
    refused = subprocess.run(["./phone", "tap", "1;id", "2"], capture_output=True, text=True)
    if refused.returncode == 0:
        raise RuntimeError("the phone command accepted a bad argument")
    print("SMOKE PASS", flush=True)


if __name__ == "__main__":
    main()
