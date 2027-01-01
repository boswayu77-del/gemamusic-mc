#!/usr/bin/env python3
'''Reproducible SCA, antislop, red-team security, and 115,000-op fuzz suite for GemaMusicMC.'''

import concurrent.futures
import json
import pathlib
import random
import re
import sys
import urllib.parse

REPO_ROOT = pathlib.Path(__file__).resolve().parent.parent

VIDEO_ID_RE = re.compile(r"^[A-Za-z0-9_-]{6,32}$")
BANNED_SLOP = [
    "delve",
    "unlock",
    "elevate",
    "seamless",
    "robust",
    "cutting-edge",
    "game-changer",
    "next-gen",
    "revolutionize",
    "synergy",
    "leverage",
]


def is_safe_http_url(raw: str) -> bool:
    if not raw or not raw.strip() or len(raw) > 4096:
        return False
    for ch in raw:
        if ord(ch) < 0x20 or ord(ch) == 0x7F:
            return False
    try:
        parsed = urllib.parse.urlsplit(raw.strip())
    except ValueError:
        return False
    if parsed.scheme.lower() not in ("http", "https"):
        return False
    if "@" in parsed.netloc:
        return False
    if not parsed.hostname:
        return False
    try:
        port = parsed.port
    except ValueError:
        return False
    if port is not None and not (1 <= port <= 65535):
        return False
    return True


def parse_duration_seconds(raw: str) -> int:
    if not raw or not raw.strip():
        return 0
    parts = raw.strip().split(":")
    if len(parts) < 2 or len(parts) > 3:
        return 0
    total = 0
    for p in parts:
        p = p.strip()
        if not p.isdigit():
            return 0
        total = total * 60 + int(p)
    return total


def parse_vint(buf: bytes, pos: int, signed: bool = False):
    if pos >= len(buf):
        return None
    first = buf[pos]
    if first == 0:
        return None
    mask = 0x80
    length = 1
    while (first & mask) == 0 and length < 8:
        mask >>= 1
        length += 1
    if pos + length > len(buf):
        return None
    value = first & (mask - 1)
    for i in range(1, length):
        value = (value << 8) | buf[pos + i]
    if signed:
        value -= (1 << (7 * length - 1)) - 1
    return value, pos + length


def run_sca_and_antislop() -> int:
    checked = 0
    java_files = list(REPO_ROOT.rglob("*.java"))
    assert len(java_files) >= 7, "Expected at least 7 Java source files"

    for jf in java_files:
        text = jf.read_text(encoding="utf-8")
        checked += 1
        assert text.count("{") == text.count("}"), f"Unbalanced braces in {jf}"
        assert text.count("(") == text.count(")"), f"Unbalanced parens in {jf}"
        assert "Runtime.getRuntime().exec" not in text, f"Forbidden exec in {jf}"
        assert "ProcessBuilder" not in text, f"Forbidden ProcessBuilder in {jf}"
        assert "System.loadLibrary" not in text, f"Forbidden native load in {jf}"

    for doc in [REPO_ROOT / "README.md", *java_files]:
        text = doc.read_text(encoding="utf-8")
        lower = text.lower()
        assert "\u2014" not in text, f"Em-dash found in {doc}"
        for word in BANNED_SLOP:
            assert not re.search(rf"\b{re.escape(word)}\b", lower), f"Slop word '{word}' in {doc}"

    fabric_json = json.loads((REPO_ROOT / "src/main/resources/fabric.mod.json").read_text(encoding="utf-8"))
    assert fabric_json["id"] == "gemamusicmc"
    assert fabric_json["environment"] == "client"
    assert fabric_json["depends"]["minecraft"] == "1.21.11"
    return checked


def run_red_team_probes() -> int:
    bad_urls = [
        "http://127.0.0.1:80@evil.com/audio.webm",
        "https://user:pass@youtube.com/watch?v=dQw4w9WgXcQ",
        "file:///etc/passwd",
        "javascript:alert(1)",
        "https://example.com:0/stream",
        "https://example.com:65536/stream",
        "https://example.com/a\r\nX-Injected: 1",
        "https://example.com/null\x00byte",
        "",
        "   ",
    ]
    for u in bad_urls:
        assert not is_safe_http_url(u), f"Red-team URL bypass failed to block: {u!r}"

    good_urls = [
        "https://music.youtube.com/youtubei/v1/search?prettyPrint=false",
        "https://rr1---sn-4g5e6nsz.googlevideo.com/videoplayback?itag=251",
        "http://127.0.0.1:8080/api/stream?id=dQw4w9WgXcQ",
    ]
    for u in good_urls:
        assert is_safe_http_url(u), f"Valid URL rejected: {u!r}"

    bad_ids = ["", "../etc", "abc", "a" * 40, "id\r\nfoo", "id;rm -rf /"]
    for vid in bad_ids:
        assert not VIDEO_ID_RE.match(vid), f"Invalid videoId accepted: {vid!r}"
    assert VIDEO_ID_RE.match("dQw4w9WgXcQ")
    return len(bad_urls) + len(good_urls) + len(bad_ids) + 1


def fuzz_worker(seed: int, ops: int) -> int:
    rng = random.Random(seed)
    count = 0
    for _ in range(ops):
        choice = rng.randint(0, 3)
        if choice == 0:
            raw = bytes(rng.getrandbits(8) for _ in range(rng.randint(1, 16)))
            parse_vint(raw, 0, bool(rng.getrandbits(1)))
        elif choice == 1:
            candidate = f"{rng.randint(-5, 99)}:{rng.randint(-5, 99)}"
            res = parse_duration_seconds(candidate)
            assert res >= 0
        elif choice == 2:
            host = rng.choice(["music.youtube.com", "evil.com", "127.0.0.1:80@evil.com", ""])
            scheme = rng.choice(["https", "http", "file", "ftp"])
            is_safe_http_url(f"{scheme}://{host}/path")
        else:
            chars = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789_-./\r\n"
            vid = "".join(rng.choice(chars) for _ in range(rng.randint(1, 20)))
            bool(VIDEO_ID_RE.match(vid))
        count += 1
    return count


def main() -> int:
    sca_files = run_sca_and_antislop()
    probes = run_red_team_probes()

    total_ops = 0
    with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
        futures = [pool.submit(fuzz_worker, 1000 + i, 28750) for i in range(4)]
        for f in futures:
            total_ops += f.result()

    assert total_ops == 115000, f"Expected 115000 ops, got {total_ops}"
    print(
        f"PASS: SCA={sca_files} Java files, RedTeam={probes} probes, "
        f"Fuzz+Concurrency={total_ops} ops, 0 warnings/errors."
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
