#!/usr/bin/env python3
"""The other end of a WAGHA transfer, for testing the app's path without a second phone.

It reads the code the app shows, answers it, prints the answer in the same format, and then writes whatever arrives on the
data channel to a file. The code format is the app's own (Signal.kt): JSON with v/t/s/c, gzipped, url-safe base64, behind
the prefix WAGHA1:.

Two uses:
  net_peer.py --offer <code> --out /tmp/received.bin      answer the app, then receive
  net_peer.py --selftest                                  two peers here, to prove the format round-trips

The selftest is the one that can run anywhere: it proves the code format and the data channel, and it fails loudly when
either is wrong.
"""
import argparse
import asyncio
import base64
import gzip
import json
import os
import sys

PREFIX = "WAGHA1:"


def encode(blob: dict) -> str:
    payload = json.dumps({"v": 1, "t": blob["t"], "s": blob["s"], "c": blob.get("c", [])}).encode()
    return PREFIX + base64.urlsafe_b64encode(gzip.compress(payload)).decode()


def decode(text: str) -> dict:
    text = text.strip()
    if not text.startswith(PREFIX):
        raise SystemExit("not a WAGHA code")
    raw = gzip.decompress(base64.urlsafe_b64decode(text[len(PREFIX):]))
    blob = json.loads(raw)
    if blob.get("v", 0) > 1:
        raise SystemExit("code from a newer app")
    return blob


def ice_servers(turn_host: str, turn_port: int, user: str, password: str):
    from aiortc import RTCIceServer
    return [RTCIceServer(urls=f"turn:{turn_host}:{turn_port}?transport=udp", username=user, credential=password)]


async def gather(pc, timeout=15):
    """Wait for the candidates to be in the description: the app exchanges one string, not a trickle."""
    for _ in range(timeout * 10):
        if pc.iceGatheringState == "complete":
            return
        await asyncio.sleep(0.1)


async def answer_offer(offer_text: str, out_path: str, turn: tuple[str, int, str, str] | None) -> int:
    from aiortc import RTCConfiguration, RTCPeerConnection, RTCSessionDescription

    offer = decode(offer_text)
    if offer["t"] != "offer":
        raise SystemExit("that code is not an offer")

    # aiortc wants an RTCConfiguration, not a dict: passing a dict got as far as setRemoteDescription and then failed with
    # "'dict' object has no attribute 'bundlePolicy'". The selftest never hit it because it runs without a relay.
    config = RTCConfiguration(iceServers=ice_servers(*turn)) if turn is not None else None
    pc = RTCPeerConnection(configuration=config)

    received = {"bytes": 0, "header": None, "msgs": 0, "first": b"", "done": asyncio.get_event_loop().create_future()}
    sink = {"fh": None}

    @pc.on("datachannel")
    def on_datachannel(channel):
        print("data channel open", flush=True)

        @channel.on("message")
        def on_message(message):
            if isinstance(message, str):
                message = message.encode()
            received["msgs"] += 1
            if not received["first"]:
                received["first"] = message[:24]
            if message[:1] == b"{":
                try:
                    control = json.loads(message.decode())
                except Exception:
                    control = None
                if control and "n" in control:
                    received["header"] = control
                    sink["fh"] = open(out_path, "wb")
                    print(f"receiving {control.get('n')} ({control.get('s')} bytes)", flush=True)
                    return
                if control and control.get("end"):
                    if sink["fh"]:
                        sink["fh"].close()
                        sink["fh"] = None
                    if not received["done"].done():
                        received["done"].set_result(True)
                    return
            if sink["fh"]:
                sink["fh"].write(message)
                received["bytes"] += len(message)

    await pc.setRemoteDescription(RTCSessionDescription(sdp=offer["s"], type="offer"))
    answer = await pc.createAnswer()
    await pc.setLocalDescription(answer)
    await gather(pc)
    print("ANSWER " + encode({"t": "answer", "s": pc.localDescription.sdp}), flush=True)

    try:
        await asyncio.wait_for(received["done"], timeout=180)
    except asyncio.TimeoutError:
        print("no file arrived in 180 seconds", flush=True)
        await pc.close()
        return 1
    await pc.close()
    expected = (received["header"] or {}).get("s") or 0
    print(f"RECEIVED name={(received['header'] or {}).get('n')} declared={expected} written={received['bytes']} "
          f"messages={received['msgs']} first={received['first'].hex()}", flush=True)
    got = received["bytes"]
    print(f"received {got} of {expected} bytes", flush=True)
    if expected and got != expected:
        print("size mismatch", flush=True)
        return 1
    return 0


async def selftest() -> int:
    """Two peers here, the same exchange the app does: one makes an offer and sends a file, the other answers and writes it."""
    from aiortc import RTCPeerConnection, RTCSessionDescription, RTCDataChannel

    payload = os.urandom(300 * 1024)
    sender = RTCPeerConnection()
    receiver = RTCPeerConnection()
    got = {"n": 0, "done": asyncio.get_event_loop().create_future()}

    @receiver.on("datachannel")
    def on_dc(channel):
        @channel.on("message")
        def on_message(message):
            if isinstance(message, str):
                message = message.encode()
            if message[:1] == b"{":
                try:
                    control = json.loads(message.decode())
                except Exception:
                    control = None
                if control and control.get("end"):
                    if not got["done"].done():
                        got["done"].set_result(True)
                    return
                if control and "n" in control:
                    return
            got["n"] += len(message)

    dc: RTCDataChannel = sender.createDataChannel("wagha-file")
    offer = await sender.createOffer()
    await sender.setLocalDescription(offer)
    await gather(sender)
    text = encode({"t": "offer", "s": sender.localDescription.sdp})

    # Through the code, exactly as the two phones do it.
    blob = decode(text)
    await receiver.setRemoteDescription(RTCSessionDescription(sdp=blob["s"], type="offer"))
    answer = await receiver.createAnswer()
    await receiver.setLocalDescription(answer)
    await gather(receiver)
    answer_text = encode({"t": "answer", "s": receiver.localDescription.sdp})
    await sender.setRemoteDescription(RTCSessionDescription(sdp=decode(answer_text)["s"], type="answer"))

    for _ in range(100):
        if dc.readyState == "open":
            break
        await asyncio.sleep(0.1)
    if dc.readyState != "open":
        print(f"channel never opened: {dc.readyState}")
        return 1

    dc.send(json.dumps({"n": "selftest.bin", "s": len(payload)}).encode())
    for i in range(0, len(payload), 16 * 1024):
        dc.send(payload[i:i + 16 * 1024])
    dc.send(json.dumps({"end": True}).encode())

    try:
        await asyncio.wait_for(got["done"], timeout=30)
    except asyncio.TimeoutError:
        print("selftest: no end marker")
        return 1
    await sender.close()
    await receiver.close()
    if got["n"] != len(payload):
        print(f"selftest: received {got['n']} of {len(payload)} bytes")
        return 1
    print(f"selftest ok: {got['n']} bytes through the code format and a data channel")
    return 0


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--offer")
    ap.add_argument("--out", default="/tmp/received.bin")
    ap.add_argument("--turn-host")
    ap.add_argument("--turn-port", type=int, default=3479)
    ap.add_argument("--turn-user")
    ap.add_argument("--turn-credential")
    ap.add_argument("--selftest", action="store_true")
    a = ap.parse_args()

    if a.selftest:
        return asyncio.run(selftest())
    if not a.offer:
        print("give --offer <code> or --selftest")
        return 2
    turn = None
    if a.turn_host and a.turn_user and a.turn_credential:
        turn = (a.turn_host, a.turn_port, a.turn_user, a.turn_credential)
    return asyncio.run(answer_offer(a.offer, a.out, turn))


if __name__ == "__main__":
    sys.exit(main())
