#!/usr/bin/env python3
"""Two emulators, one USDT payment, on a throwaway local chain.

Each phone creates its own wallet. Phone B asks for money in a private chat,
phone A taps Pay on the card, and phone B checks the receipt. The chain is
anvil with Stable testnet's chain id, so the app signs exactly what it signs
for the real test network. Balances are read back from the chain itself.

If the emulators' virtual Bluetooth does not connect the phones, the payment
is made by address instead and result.json says so.
"""
import json
import os
import re
import sys
import time
import urllib.request

import phone
from phone import adb, clear_and_type, find, log, nodes, shot, tap, tap_label, type_into, wait_for

PKG = "com.s73va.x369.coins"
RPC = os.environ.get("X369_RPC", "http://127.0.0.1:8545")
ADDRESS = re.compile(r"^0x[0-9a-fA-F]{40}$")
WEI = 10 ** 18


def rpc(method, *params):
    body = json.dumps({"jsonrpc": "2.0", "id": 1, "method": method, "params": params}).encode()
    req = urllib.request.Request(RPC, body, {"Content-Type": "application/json"})
    with urllib.request.urlopen(req, timeout=10) as r:
        return json.load(r)["result"]


def balance(address):
    return int(rpc("eth_getBalance", address, "latest"), 16)


def hook(serial, cmd, **extras):
    """Runs one of bitchat's debug-build test commands and returns its result."""
    ident = f"{cmd}-{time.time_ns()}"
    args = ["shell", "am", "broadcast", "-n", f"{PKG}/com.bitchat.android.testhook.TestHookReceiver",
            "-a", "com.bitchat.droid.TEST_HOOK", "--es", "cmd", cmd, "--es", "id", ident]
    for key, value in extras.items():
        args += ["--es", key, value]
    adb(serial, *args)
    for _ in range(30):
        out = adb(serial, "shell", "run-as", PKG, "cat", f"cache/testhook/results/{ident}.json", check=False)
        if out.startswith("{"):
            return json.loads(out)
        time.sleep(1)
    return {"status": "timeout"}


def say(serial, text):
    """Types into whichever composer is on top and sends it."""
    boxes = [n for n in nodes(serial) if n["cls"] == "android.widget.EditText"]
    if not boxes:
        phone.dump_texts(serial, "no composer")
        raise RuntimeError(f"{serial}: no text field")
    tap(serial, boxes[-1])
    adb(serial, "shell", "input", "text", text.replace(" ", "%s"))
    time.sleep(1)
    sends = [n for n in nodes(serial) if "Send" in (n["text"], n["desc"])]
    if not sends:
        raise RuntimeError(f"{serial}: no send button")
    tap(serial, sends[-1])


def open_wallet(serial):
    say(serial, "/wallet")
    wait_for(serial, "x369 wallet", timeout=30, scrolls=0)


def create_wallet(serial, name):
    open_wallet(serial)
    shot(serial, f"{name}-wallet-setup")
    tap_label(serial, "Create wallet")
    wait_for(serial, "Copy address", timeout=60, scrolls=0)
    address = next(n["text"] for n in nodes(serial) if ADDRESS.match(n["text"]))
    shot(serial, f"{name}-wallet")
    return address


def close_sheet(serial):
    adb(serial, "shell", "input", "keyevent", "KEYCODE_BACK")
    time.sleep(1.5)


def connect_over_bluetooth(a, b):
    """True once each phone lists the other as a mesh peer."""
    hook(a, "set_nickname", name="alice")
    hook(b, "set_nickname", name="bob")
    ids = {s: hook(s, "whoami") for s in (a, b)}
    log(f"whoami: {ids}")
    end = time.time() + 150
    while time.time() < end:
        peers = [hook(s, "peers") for s in (a, b)]
        if all(re.search(r"alice|bob", json.dumps(p)) for p in peers):
            log(f"phones see each other: {peers}")
            return True
        time.sleep(10)
    log(f"no Bluetooth link between the emulators: {peers}")
    return False


def pay(serial, amount):
    clear_and_type(serial, "Amount (USDT)", amount)
    shot(serial, "phone-a-payment-filled")
    tap_label(serial, "Review payment")
    time.sleep(3)
    wait_for(serial, "Send now")
    shot(serial, "phone-a-review")
    tap_label(serial, "Send now")
    time.sleep(6)


def main():
    os.makedirs(phone.OUT, exist_ok=True)
    a, b = sys.argv[1], sys.argv[2]
    for s in (a, b):
        phone.use_tor(s, PKG, False)  # Tor cannot reach the chain on this computer.
        phone.get_through_onboarding(s)

    addr_a, addr_b = create_wallet(a, "phone-a"), create_wallet(b, "phone-b")
    if addr_a == addr_b:
        raise RuntimeError("both phones made the same wallet")
    rpc("anvil_setBalance", addr_a, hex(10 * WEI))
    rpc("anvil_setBalance", addr_b, hex(0))
    wait_for(a, "10.00 USDT", timeout=30, scrolls=0)
    shot(a, "phone-a-funded")
    close_sheet(a)
    close_sheet(b)

    in_chat = connect_over_bluetooth(a, b)
    if in_chat:
        say(b, "/m alice hi")
        time.sleep(5)
        say(a, "/m bob hello")
        time.sleep(5)
        open_wallet(b)
        tap_label(b, "Ask in chat")
        time.sleep(3)
        close_sheet(b)
        shot(b, "phone-b-asked")
        wait_for(a, "Pay", timeout=40, scrolls=0)
        shot(a, "phone-a-request-card")
        tap_label(a, "Pay", scrolls=0)
        wait_for(a, "x369 wallet", timeout=30, scrolls=0)
        pay(a, "2.50")
        shot(a, "phone-a-sent")
        close_sheet(a)
        shot(a, "phone-a-chat-after")
        wait_for(b, "Check", timeout=40, scrolls=0)
        shot(b, "phone-b-receipt-card")
        tap_label(b, "Check", scrolls=0)
        wait_for(b, "Confirmed: 2.50 USDT to you.", timeout=40, scrolls=0)
        shot(b, "phone-b-confirmed")
    else:
        open_wallet(a)
        type_into(a, "Their address", addr_b)
        pay(a, "2.50")
        shot(a, "phone-a-sent")
        open_wallet(b)
        wait_for(b, "2.50 USDT", timeout=30, scrolls=0)
        shot(b, "phone-b-received")

    got, left = balance(addr_b), balance(addr_a)
    result = {"paid_from_chat": in_chat, "phone_a": left / WEI, "phone_b": got / WEI}
    log(f"chain says {result}")
    with open(os.path.join(phone.OUT, "result.json"), "w") as f:
        json.dump(result, f, indent=2)
    if got != 25 * WEI // 10 or not 7 * WEI < left < 75 * WEI // 10:
        raise RuntimeError("unexpected balances")
    log("PASS")


if __name__ == "__main__":
    main()
