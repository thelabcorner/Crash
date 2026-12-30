#!/usr/bin/env python3
"""Independently verify Crash ledger rounds (commitment + crash point).

Usage: python3 tools/verify_round.py [path-to-rounds.jsonl]
Defaults to ./rounds.jsonl. For each record: recomputes
SHA256(serverSeed) vs commitment, and HMAC-SHA256(serverSeed,
clientSeed:nonce) -> first 52 bits -> crash (floored to cents, optional cap).
Exits non-zero if any round fails.
"""
import hashlib
import hmac
import json
import sys

path = sys.argv[1] if len(sys.argv) > 1 else "rounds.jsonl"
ok = True
count = 0
for line in open(path):
    line = line.strip()
    if not line:
        continue
    count += 1
    r = json.loads(line)
    commitment = hashlib.sha256(r["serverSeed"].encode()).hexdigest()
    digest = hmac.new(
        r["serverSeed"].encode(),
        f"{r['clientSeed']}:{r['nonce']}".encode(),
        hashlib.sha256,
    ).hexdigest()
    u = int(digest[:13], 16) / 2**52
    cents = int(max(1.0, (1 - r["edge"]) / (1 - u)) * 100)
    if r["maxCapCents"] > 0:
        cents = min(cents, r["maxCapCents"])
    c_ok = commitment == r["commitment"]
    x_ok = cents == r["crashCents"]
    ok = ok and c_ok and x_ok
    print(r["nonce"], "commit_ok=", c_ok, "crash_ok=", x_ok, f"{cents/100:.2f}x")
print(f"rounds={count} ALL_OK" if ok else "FAILED")
sys.exit(0 if ok else 1)
