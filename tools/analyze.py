"""Finds the functions of every lifted image (config/modules.json) with pcrecomp's tools, into analysis/ (gitignored).

The executable gets the full set: PE layout, RTTI, vtables, disasm32 (about an hour and several GB of memory),
then the lifter's vtable-slot augmentation and gap seeds. Each DLL gets disasm32 alone, on its copy rebased by
tools/make_config.py, into analysis/dll/<name>_functions.json. Steps whose output exists are skipped, so an
interrupted run picks up where it stopped; disasm32 runs one image at a time.

usage: python tools/analyze.py [--module <name>]... [--force]
"""
import argparse
import json
import subprocess
import sys

import local_paths

ROOT = local_paths.ROOT
T = ROOT / "ext/x86-recomp-lifter/reference/pcrecomp/tools"
L = ROOT / "ext/x86-recomp-lifter/tools"
A = local_paths.analysis_dir()


def run(output, command, log=None, force=False):
    if output.exists() and not force:
        print(f"have {output.relative_to(ROOT)}", flush=True)
        return
    print(f"make {output.relative_to(ROOT)}", flush=True)
    output.parent.mkdir(parents=True, exist_ok=True)
    with open(log or output.with_suffix(".log"), "w") as handle:
        subprocess.run([sys.executable, *map(str, command)], check=True, stdout=handle, stderr=subprocess.STDOUT)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--module", action="append")
    parser.add_argument("--force", action="store_true", help="redo steps whose output exists")
    args = parser.parse_args()
    rows = json.loads((ROOT / "config/modules.json").read_text())["modules"]
    for row in rows:
        if args.module and row["name"] not in args.module:
            continue
        image = local_paths.rebased_dir() / row["file"]
        if row.get("exe"):
            run(A / "pe_analysis.json", [T / "pe/pe_analyze.py", image, "--json", A / "pe_analysis.json"], force=args.force)
            run(A / "rtti.json", [T / "cpp/rtti.py", image, "-o", A / "rtti.json"], force=args.force)
            run(A / "vtables.json", [T / "cpp/vtable_scan.py", image, "-o", A / "vtables.json"], force=args.force)
            run(A / "functions.json", [T / "disasm/disasm32.py", image, "-o", A / "functions.json"],
                log=A / "disasm32.log", force=args.force)
            run(A / "functions_aug.json", [L / "augment_catalog.py", image, A / "functions.json", A / "vtables.json",
                                           "-o", A / "functions_aug.json"], force=args.force)
            run(A / "seeds_gaps.json", [L / "gap_seeds.py", image, A / "functions_aug.json", "-o", A / "seeds_gaps.json"],
                force=args.force)
        else:
            out = A / "dll" / f"{row['name']}_functions.json"
            # disasm32 itself, through a wrapper that lets it read past the end of a code section.
            run(out, [ROOT / "tools/disasm32_sections.py", image, "-o", out], force=args.force)


if __name__ == "__main__":
    main()
