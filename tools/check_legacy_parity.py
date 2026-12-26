#!/usr/bin/env python3
"""Inventory settings labels; this is not evidence of behavior or release parity."""
import argparse
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
MODERN = ROOT / "app/src/main/kotlin/io/github/jqssun/airplay/ui/SettingsScreen.kt"
LEGACY = ROOT / "fireos-legacy/src/main/java/io/buzincast/legacy/LegacyActivity.java"
REFERENCE = re.compile(r"\bR\.string\.(setting_[a-z0-9_]+)\b")
SECONDARY = ("_desc", "_placeholder", "_no_permission", "_unavailable", "_all_desc", "_usb_desc")


def audit(modern_source, legacy_source):
    modern = {key for key in REFERENCE.findall(modern_source) if not key.endswith(SECONDARY)}
    legacy = set(REFERENCE.findall(legacy_source))
    return {
        "scope": "Settings resource references only, not feature coverage or behavioral equivalence",
        "modern_labels": sorted(modern),
        "shared_labels": sorted(modern & legacy),
        "unmatched_labels": sorted(modern - legacy),
        "parity_verified": False,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--modern", type=Path, default=MODERN)
    parser.add_argument("--legacy", type=Path, default=LEGACY)
    parser.add_argument("--require-labels", action="store_true",
                        help="Fail if any modern setting label has no legacy reference; not a release gate")
    args = parser.parse_args()
    result = audit(args.modern.read_text(encoding="utf-8"), args.legacy.read_text(encoding="utf-8"))
    print(json.dumps(result, indent=2, ensure_ascii=False))
    return int(args.require_labels and bool(result["unmatched_labels"]))


if __name__ == "__main__":
    raise SystemExit(main())
