#!/usr/bin/env python3
"""Plays everything around the tester's phone: Bob's phone, and the USDT chain.

- Gives the tester's wallet 25 USDT once its address has been on the screen.
- Bob answers private messages, asks for 2.50 USDT once, and pays USDT requests.
Bob's money comes straight from the local chain: his phone only does the chat.
"""
import glob
import json
import os
import re
import sys
import threading
import time
import xml.etree.ElementTree as ET

sys.path.insert(0, os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "x369-e2e"))
import coins  # noqa: E402
from phone import adb  # noqa: E402

BOB = "0x90F79bf6EB2c4f870365E785982E1f101E93b906"
ASK = re.compile(r"ethereum:(0x[0-9a-fA-F]{40})@2201(?:\?value=(\d+))?")
RECEIPT = re.compile(r"stablescan\.xyz/tx/0x[0-9a-fA-F]{64}")


def log(message):
    print(f"[nearby] {message}", flush=True)


def wallet_on_screen(results):
    """The tester's own address: shown as text, not typed into a field, and not Bob's."""
    for path in sorted(glob.glob(os.path.join(results, "*", "*.xml"))):
        try:
            nodes = list(ET.parse(path).iter("node"))
        except (OSError, ET.ParseError):  # still being written
            continue
        if not any(n.get("text") == "Copy address" for n in nodes):
            continue
        for n in nodes:
            text = n.get("text", "")
            if coins.ADDRESS.match(text) and "EditText" not in n.get("class", "") and text.lower() != BOB.lower():
                return text
    return None


def fund(results):
    while True:
        address = wallet_on_screen(results)
        if address:
            time.sleep(20)
            coins.rpc("anvil_setBalance", address, hex(25 * coins.WEI))
            log("tester funded")
            return
        time.sleep(3)


def hook(serial, cmd, seconds, **extras):
    """Like coins.hook, for commands that wait on the phone for up to `seconds`."""
    ident = f"{cmd}-{time.time_ns()}"
    args = ["shell", "am", "broadcast", "-n", f"{coins.PKG}/com.bitchat.android.testhook.TestHookReceiver",
            "-a", "com.bitchat.droid.TEST_HOOK", "--es", "cmd", cmd, "--es", "id", ident,
            "--el", "timeout_ms", str(seconds * 1000)]
    for key, value in extras.items():
        args += ["--es", key, f"'{value}'"]  # adb hands this to the phone's shell
    adb(serial, *args)
    end = time.time() + seconds + 20
    while time.time() < end:
        out = adb(serial, "shell", "run-as", coins.PKG, "cat", f"cache/testhook/results/{ident}.json", check=False)
        if out.startswith("{"):
            return json.loads(out)
        time.sleep(1)
    return {"status": "timeout"}


def bob(serial):
    hook(serial, "set_nickname", 5, name="bob")
    asked = False
    while True:
        try:
            got = hook(serial, "dm_recv", 100)
            if got.get("status") != "ok":
                continue
            text, peer = got.get("content", ""), got["from"]
            request = ASK.search(text)
            if request:
                value = int(request.group(2) or 3 * coins.WEI)
                payer = coins.rpc("eth_accounts")[0]
                tx = coins.rpc("eth_sendTransaction",
                               {"from": payer, "to": request.group(1), "value": hex(min(value, 100 * coins.WEI))})
                answer = f"Paid: https://testnet.stablescan.xyz/tx/{tx}"
            elif RECEIPT.search(text):
                answer = "Got it, thank you!"
            elif not asked:
                asked = True
                answer = f"Hi! You owe me 2.50 USDT for lunch: ethereum:{BOB}@2201?value={25 * coins.WEI // 10}"
            else:
                answer = "Ok!"
            sent = hook(serial, "dm_send", 10, peer=peer, content=answer)
            log(f"bob answered ({'payment' if request else 'text'}): {sent.get('status')}")
        except Exception as e:  # Bob must outlive a slow phone.
            log(f"bob: {type(e).__name__}: {e}")
            time.sleep(3)


if __name__ == "__main__":
    threading.Thread(target=fund, args=(sys.argv[2],), daemon=True).start()
    bob(sys.argv[1])
