"""Writes config/<module>.functions.json for the lift from the game's analysis (analysis/, see tools/analyze.py):
disasm32's function starts (not its alias entries, which sit inside other bodies) plus the exe's seeds (vtable slots
via augment_catalog, code after int3 padding, run-time misses in analysis/seeds_*.json). Starts inside a data
directory are dropped: old MSVC linkers keep the export and import tables in .text, and they decode as giant junk
bodies. The extents of disasm32's bodies tell the lift driver which addresses are known code.

The DLL analyses are made on the copies rebased to their config/modules.json bases (game_pc/rebased/), so their
addresses already match the lift.

usage: python tools/make_catalogs.py [--module <name>]...
"""
import argparse
import glob
import json

import pefile

import local_paths

ROOT = local_paths.ROOT
ANALYSIS = local_paths.analysis_dir()
MODULES = {row["name"]: row for row in json.loads((ROOT / "config/modules.json").read_text())["modules"]}


def catalog_sources(name):
    if MODULES[name].get("exe"):
        return ANALYSIS / "functions_aug.json", "seeds_*.json"
    return ANALYSIS / "dll" / f"{name}_functions.json", f"dll/seeds_{name}_*.json"


def data_ranges(name):
    row = MODULES[name]
    pe = pefile.PE(str(local_paths.rebased_dir() / row["file"]), fast_load=True)
    base = int(row["base"], 16)
    return [(base + e.VirtualAddress, base + e.VirtualAddress + e.Size) for e in pe.OPTIONAL_HEADER.DATA_DIRECTORY
            if e.VirtualAddress and e.Size and e.name != "IMAGE_DIRECTORY_ENTRY_SECURITY"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--module", action="append", choices=sorted(MODULES))
    args = parser.parse_args()
    for name in args.module or MODULES:
        catalog, seeds = catalog_sources(name)
        rows = json.loads(catalog.read_text())["functions"]
        starts = {r["address"] for r in rows if r.get("entry_kind", "start") != "alias"}
        extents = sorted((r["address"], r.get("end") or r["address"] + 1) for r in rows)
        for path in glob.glob(str(ANALYSIS / seeds)):
            starts |= set(json.loads(open(path).read()))
        spans = data_ranges(name)
        dropped = {a for a in starts if any(lo <= a < hi for lo, hi in spans)}
        starts -= dropped
        extents = [(a, e) for a, e in extents if not any(lo <= a < hi for lo, hi in spans)]
        (ROOT / "config" / f"{name}.functions.json").write_text(json.dumps(
            {"functions": [{"address": a} for a in sorted(starts)], "extents": extents}) + "\n")
        print(f"{name}: {len(starts)} entries, {len(dropped)} in data directories dropped")


if __name__ == "__main__":
    main()
