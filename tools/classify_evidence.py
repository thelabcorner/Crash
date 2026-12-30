#!/usr/bin/env python3
"""Regenerate docs/smoke-evidence/classification.json + verify-output.txt.

Provenance: the ACT-*.png files are frames reconstructed from live
`map` protocol packets received by a mineflayer bot (protocol 26.1,
translated to the Paper 26.3 server via ViaVersion/ViaBackwards). The
bot first physically placed the 12 item frames and filled maps on the
backdrop wall (verified census: maps 0-11 in correct positions), then
stood before the wall as a framed viewer (empty hand) receiving the
streamed tiles; captured post-fix in the frames-c run with the current
shipped wall.svg template (218 frames saved, 151 classified into act
windows derived from ledger round-end times). SOURCE below records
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

# Recorded from the framed-viewer capture run (frames-c, current template)
# classification output.
SOURCE = {
    "BETTING": {"file": "ACT-BETTING.png", "sourceFrame": "frame-1798615382467.png",
                "ts": 1798615382467, "nonce": 72, "candidates": 86},
    "FLYING": {"file": "ACT-FLYING.png", "sourceFrame": "frame-1798615407627.png",
               "ts": 1798615407627, "nonce": 73, "candidates": 25},
    "CRASHED": {"file": "ACT-CRASHED.png", "sourceFrame": "frame-1798615431265.png",
                "ts": 1798615431265, "nonce": 74, "candidates": 40,
                "redCentre": 0.1373070987654321},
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
               "viewer (empty hand) receiving streamed full-tile map packets; reconstructed "
               "512x384 frames with the vanilla palette extracted from MapPalette.getColor; "
               "acts classified by ledger round-end windows (post 5s + betting 10s model); "
               "framed-viewer capture frames-c with the current shipped wall.svg template."),
    "framesClassified": 151,
    "totalFrames": 218,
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
