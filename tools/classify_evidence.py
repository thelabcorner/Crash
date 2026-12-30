#!/usr/bin/env python3
"""Regenerate docs/smoke-evidence/classification.json + verify-output.txt.

Provenance: the ACT-*.png files are frames reconstructed from live
`map` protocol packets received by a mineflayer bot (protocol 26.1,
translated to the Paper 26.3 server via ViaVersion/ViaBackwards). The
bot first physically placed the 12 item frames and filled maps on the
backdrop wall (verified census: maps 0-11 in correct positions), then
stood before the wall as a framed viewer (empty hand) receiving the
streamed tiles via ImageFrame's animated fake-map service (fake ids
swapped at tick rate, 5,362 swaps observed); captured in the frames-d
run with the current shipped wall.svg template (267 frames saved, 199
classified into act windows derived from ledger round-end times).
SOURCE below records
that capture run's chosen source frames; this script binds them to the
persisted files by SHA-256 and cross-references the ledger sample
(round nonce -> crashCents/commitment), and regenerates verify-output.txt
by running tools/verify_round.py on the sample as plain UTF-8.
"""
import hashlib
import json
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
EVIDENCE = ROOT / "docs" / "smoke-evidence"

# Recorded from the animated framed-viewer capture run (frames-d,
# current template) classification output.
SOURCE = {
    "BETTING": {"file": "ACT-BETTING.png", "sourceFrame": "frame-1798616994556.png",
                "ts": 1798616994556, "nonce": 87, "candidates": 68},
    "FLYING": {"file": "ACT-FLYING.png", "sourceFrame": "frame-1798616979556.png",
               "ts": 1798616979556, "nonce": 86, "candidates": 93},
    "CRASHED": {"file": "ACT-CRASHED.png", "sourceFrame": "frame-1798617075119.png",
                "ts": 1798617075119, "nonce": 90, "candidates": 38,
                "redCentre": 0.14035493827160495},
}

ledger = {}
for line in (EVIDENCE / "rounds-sample.jsonl").read_text(encoding="utf-8").splitlines():
    if line.strip():
        r = json.loads(line)
        ledger[r["nonce"]] = r

summary = {}
for act, src in SOURCE.items():
    persisted = EVIDENCE / src["file"]
    digest = hashlib.sha256(persisted.read_bytes()).hexdigest()
    rec = ledger[src["nonce"]]
    entry = {
        "persistedFile": src["file"],
        "sha256": digest,
        "sourceFrame": src["sourceFrame"],
        "capturedAtEpochMs": src["ts"],
        "act": act,
        "roundNonce": src["nonce"],
        "candidates": src["candidates"],
        "ledgerCrashCents": rec["crashCents"],
        "ledgerCrashMultiplier": rec["crashCents"] / 100,
        "ledgerCommitmentPrefix": rec["commitment"][:16],
    }
    if "redCentre" in src:
        entry["redCentre"] = src["redCentre"]
    summary[act] = entry

out = {
    "method": ("mineflayer protocol bot (MC 26.1 via ViaVersion/ViaBackwards) connected to "
               "Paper 26.3; physically placed the 12 item frames with the delivered wall maps "
               "(census-verified maps 0-11 in order), then stood before the wall as a framed "
               "viewer (empty hand) receiving ImageFrame animated-service fake-map swaps "
               "(5,362 swaps observed; each fake map delivered once per player, unchanged "
               "tiles reuse fake ids); reconstructed 512x384 frames from the displayed "
               "fake maps with the vanilla palette extracted from MapPalette.getColor; "
               "acts classified by ledger round-end windows (post 5s + betting 10s model); "
               "animated framed-viewer capture frames-d with the current shipped template."),
    "framesClassified": 199,
    "totalFrames": 267,
    "summary": summary,
}
(EVIDENCE / "classification.json").write_text(json.dumps(out, indent=2) + "\n", encoding="utf-8")

result = subprocess.run(
    [sys.executable, str(ROOT / "tools" / "verify_round.py"), str(EVIDENCE / "rounds-sample.jsonl")],
    capture_output=True, text=True, check=True,
)
(EVIDENCE / "verify-output.txt").write_text(result.stdout, encoding="utf-8")
print(result.stdout)
print("classification.json regenerated")
