"""Pairing QR text for a RECEIVING device, and this machine's addresses.

The QR code carries the receiver's addresses, port, full certificate fingerprint, name and device id, so a sender can
connect with no discovery at all. The sender must check that the certificate it meets over TLS has exactly this
fingerprint (SendClient does the TLS handshake; the caller compares). No GUI or camera imports here.
"""

from __future__ import annotations

import ipaddress
import re
import socket
from typing import Dict, List, Optional
from urllib.parse import quote, unquote

PREFIX = "vidgrab://connect?"
_FP = re.compile(r"^[0-9a-fA-F]{64}$")


def build_pairing(hosts: List[str], port: int, fingerprint: str, name: str, device_id: str) -> str:
    return (f"{PREFIX}h={','.join(hosts)}&p={int(port)}&fp={fingerprint}"
            f"&n={quote(name, safe='')}&id={quote(device_id, safe='')}")


def parse_pairing(text: str) -> Optional[Dict]:
    """Returns {hosts, port, fp, name, id} or None when the text is not a valid pairing code."""
    t = (text or "").strip()
    if not t.startswith(PREFIX):
        return None
    q: Dict[str, str] = {}
    for part in t[len(PREFIX):].split("&"):
        k, sep, v = part.partition("=")
        if sep and k:
            q[k] = unquote(v)
    hosts = []
    for h in (q.get("h") or "").split(","):
        h = h.strip()
        try:
            if ipaddress.IPv4Address(h) and h not in hosts:
                hosts.append(h)
        except ValueError:
            pass
    try:
        port = int(q.get("p", ""))
    except ValueError:
        return None
    fp = q.get("fp", "")
    if not hosts or not (1 <= port <= 65535) or not _FP.match(fp):
        return None
    name = (q.get("n") or "").strip()[:60] or "device"
    dev_id = (q.get("id") or "").strip()[:80] or "qr-" + fp[:16].lower()
    return {"hosts": hosts, "port": port, "fp": fp.lower(), "name": name, "id": dev_id}


def lan_ips(default_ip: str = "") -> List[str]:
    """Every private IPv4 address of this machine, the default-route one first. Link-local (169.254) and
    loopback are left out. Uses only the standard library."""
    found: List[str] = []

    def add(ip: str) -> None:
        try:
            a = ipaddress.IPv4Address(ip)
        except ValueError:
            return
        if a.is_loopback or a.is_link_local or a.is_unspecified or a.is_multicast:
            return
        if ip not in found:
            found.append(ip)

    if default_ip:
        add(default_ip)
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            add(info[4][0])
    except OSError:
        pass
    return found
