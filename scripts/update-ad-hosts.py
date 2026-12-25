#!/usr/bin/env python3
"""Rebuilds the ad and pop-up host list the built-in browser uses.

The lists are HaGeZi's DNS blocklists "Light" and "Pop-Up Ads" (GPL-3.0, https://github.com/hagezi/dns-blocklists).
Each name also covers its subdomains. The app only needs to answer "is this host on the list?", so it ships sorted
64-bit FNV-1a hashes (big endian) instead of the names: small on disk and in memory.

Run: python scripts/update-ad-hosts.py [commit]
Without a commit it uses the newest one. The commit that was used is written next to the list.
"""
import json
import pathlib
import re
import struct
import sys
import urllib.request

REPO = "hagezi/dns-blocklists"
LISTS = ["wildcard/light-onlydomains.txt", "wildcard/popupads-onlydomains.txt"]
# Google's ad host: the list leaves it out because some shops link through it, and the app never blocks a page you open.
EXTRA = {"doubleclick.net"}
OUT = pathlib.Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "assets"
NAME = re.compile(r"^[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?(\.[a-z0-9_]([a-z0-9_-]*[a-z0-9_])?)+$")


def fetch(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": "ad-host-list-builder"})
    with urllib.request.urlopen(request, timeout=60) as reply:
        return reply.read()


def fnv1a(text: str) -> int:
    value = 0xCBF29CE484222325
    for byte in text.encode("ascii"):
        value = ((value ^ byte) * 0x100000001B3) & 0xFFFFFFFFFFFFFFFF
    return value


def main() -> None:
    if len(sys.argv) > 1:
        commit = sys.argv[1]
    else:
        commit = json.loads(fetch(f"https://api.github.com/repos/{REPO}/commits/main"))["sha"]
    hosts: set[str] = set(EXTRA)
    for path in LISTS:
        text = fetch(f"https://raw.githubusercontent.com/{REPO}/{commit}/{path}").decode("utf-8")
        found = {line.strip().lower() for line in text.splitlines() if NAME.match(line.strip().lower())}
        if len(found) < 1000:
            raise SystemExit(f"{path}: only {len(found)} names, the format may have changed")
        hosts |= found

    def covered(host: str) -> bool:
        parts = host.split(".")
        return any(".".join(parts[i:]) in hosts for i in range(1, len(parts) - 1))

    kept = sorted(h for h in hosts if not covered(h))
    hashes = sorted({fnv1a(h) for h in kept})
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "ad_hosts.bin").write_bytes(b"".join(struct.pack(">Q", h) for h in hashes))
    (OUT / "ad_hosts_source.txt").write_text(
        f"HaGeZi's DNS Blocklists (Light and Pop-Up Ads), GPL-3.0\nhttps://github.com/{REPO}\ncommit {commit}\n{len(hashes)} hosts\n",
        encoding="utf-8", newline="\n",
    )
    print(f"{len(hashes)} hosts from {commit}")


if __name__ == "__main__":
    main()
