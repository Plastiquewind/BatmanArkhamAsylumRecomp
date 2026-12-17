"""Writes config/modules.json and config/inputs.json for Batman: Arkham Asylum GOTY (Steam), and the rebased copies the
analysis reads (game_pc/rebased/, gitignored).

The lifted set is every image the game loads that the host does not answer: ShippingPC-BmGame.exe (not SteamStub-wrapped),
the Visual C++ 2005 runtime, the wxWidgets 2.8 libraries the executable imports, PhysX 2.8.1 with APEX, Bink and
libresample. PhysX's loader, core, device and CUDA runtime are not in Binaries/: they come from the game's own PhysX
installer (tools/extract_redist.py), as does the C runtime. Nearly every DLL prefers 0x10000000, so each gets a base
of its own below; the hashes are of the original files. Steam is answered by the host, not lifted. The bases and
hashes are the contract with the lifted code: run this only on purpose (a game update), then analyse and lift again.

usage: python tools/extract_redist.py && python tools/make_config.py
"""
import hashlib
import json
import sys

import pefile

import local_paths

ROOT = local_paths.ROOT
sys.path.insert(0, str(ROOT / "ext/x86-recomp-lifter/tools"))
from pe_rebase import rebase_image  # noqa: E402
MODULES = [
    # name, file, path below the game folder ("redist": from tools/extract_redist.py), base, exe
    ("asylum", "ShippingPC-BmGame.exe", "Binaries/ShippingPC-BmGame.exe", 0x00400000, True),
    ("msvcr80", "msvcr80.dll", "redist", 0x78130000, False),
    ("msvcp80", "msvcp80.dll", "redist", 0x7C420000, False),
    ("wxbase", "wxmsw28u_vc_custom.dll", "Binaries/wxmsw28u_vc_custom.dll", 0x10000000, False),
    ("wxcore", "wxmsw28u_core_vc_custom.dll", "Binaries/wxmsw28u_core_vc_custom.dll", 0x10200000, False),
    ("wxadv", "wxmsw28u_adv_vc_custom.dll", "Binaries/wxmsw28u_adv_vc_custom.dll", 0x10600000, False),
    ("wxaui", "wxmsw28u_aui_vc_custom.dll", "Binaries/wxmsw28u_aui_vc_custom.dll", 0x10700000, False),
    ("wxhtml", "wxmsw28u_html_vc_custom.dll", "Binaries/wxmsw28u_html_vc_custom.dll", 0x10800000, False),
    ("wxxml", "wxmsw28u_xml_vc_custom.dll", "Binaries/wxmsw28u_xml_vc_custom.dll", 0x10900000, False),
    ("wxxrc", "wxmsw28u_xrc_vc_custom.dll", "Binaries/wxmsw28u_xrc_vc_custom.dll", 0x10A00000, False),
    ("nxcooking", "NxCooking.dll", "Binaries/NxCooking.dll", 0x11000000, False),
    ("physxextensions", "PhysXExtensions.dll", "Binaries/PhysXExtensions.dll", 0x11100000, False),
    ("apex", "APEX_release.dll", "Binaries/APEX_release.dll", 0x11200000, False),
    ("physxloader", "PhysXLoader.dll", "redist", 0x11300000, False),
    ("physxcore", "PhysXCore.dll", "redist", 0x11400000, False),
    ("physxcooking", "PhysXCooking.dll", "redist", 0x11B00000, False),
    ("physxcudart", "physxcudart_20.dll", "redist", 0x11900000, False),
    ("physxdevice", "PhysXDevice.dll", "redist", 0x11A00000, False),
    ("libresample", "libresample.dll", "Binaries/libresample.dll", 0x12000000, False),
    ("binkw32", "binkw32.dll", "Binaries/binkw32.dll", 0x18000000, False),
]

# Switch tables the decoder cannot bound: the reverse-copy tail of the Visual C++ memcpy/memmove, entered as
# jmp [ecx*4 + table] with ecx from -7 to 0. Each copy of the CRT (msvcr80 itself and the DLLs that link it
# statically) has two, one per copy direction. Found by the unrolled `mov eax, [esi+ecx*4+0x1c]` sequence they
# point at; the first run trapped at msvcr80's 0x78145684 without them.
JUMP_TABLES = {
    "msvcr80": [0x781452E0, 0x78145650],
    "nxcooking": [0x1109AAB0, 0x1109CA40],
    "physxextensions": [0x1110DBE0, 0x11116070],
    "physxloader": [0x11307650, 0x113091D0],
    "physxcore": [0x116E7040, 0x116E74F0],
    "physxcooking": [0x11B34F80, 0x11B352F0],
    "physxcudart": [0x11916668, 0x11918118],
    "libresample": [0x12006008, 0x12008398],
}

# Other switch tables, as (address, first_index, count). The executable's decompressor at 0x17FBF50 dispatches on
# a literal byte plus a state offset (jmp [edx*4 + 0x1801328] with edx = byte + esi, bounded by cmp edx, 0x2FF):
# the index is a sum of two registers, which the decoder does not bound. Run 8 trapped at its case 0x17FC0EF.
OTHER_JUMP_TABLES = {
    "asylum": [(0x1801328, 0, 768)],
}


def jump_table_rows(name, image, base):
    rows = []
    for address in JUMP_TABLES.get(name, []):
        start = address - 7 * 4 - base
        table = image[start:start + 8 * 4]
        if len(table) != 32:
            raise SystemExit(f"{name}: jump table {address:#x} outside the image")
        rows.append({"address": hex(address), "first_index": -7, "count": 8,
                     "sha256": hashlib.sha256(table).hexdigest()})
    for address, first, count in OTHER_JUMP_TABLES.get(name, []):
        start = address + 4 * first - base
        table = image[start:start + 4 * count]
        if len(table) != 4 * count:
            raise SystemExit(f"{name}: jump table {address:#x} outside the image")
        rows.append({"address": hex(address), "first_index": first, "count": count,
                     "sha256": hashlib.sha256(table).hexdigest()})
    return rows


def main():
    modules, inputs, spans = [], [], []
    rebased = local_paths.rebased_dir()
    rebased.mkdir(parents=True, exist_ok=True)
    for name, file, where, base, exe in MODULES:
        row = {"name": name, "file": file}
        if where == "redist":
            row.update(path=file, source="redist")
        else:
            row["path"] = where
        raw = local_paths.module_source(row).read_bytes()
        pe = pefile.PE(data=raw, fast_load=True)
        if pe.FILE_HEADER.Machine != 0x14C or pe.OPTIONAL_HEADER.Magic != 0x10B:
            raise SystemExit(f"{file}: not PE32 i386")
        size = pe.OPTIONAL_HEADER.SizeOfImage
        preferred = pe.OPTIONAL_HEADER.ImageBase
        spans.append((base, base + size, file))
        row = {"name": name, "file": file, "sha256": hashlib.sha256(raw).hexdigest(), "base": hex(base),
               "exe": exe, **{k: v for k, v in row.items() if k not in ("name", "file")}}
        modules.append(row)
        inputs.append({"path": row["path"], "size": len(raw), "sha256": row["sha256"],
                       "machine": hex(pe.FILE_HEADER.Machine), "image_base": hex(preferred),
                       "entry_point": hex(preferred + pe.OPTIONAL_HEADER.AddressOfEntryPoint), "image_size": size})
        image = raw if preferred == base else rebase_image(raw, base)[0]
        if preferred != base and rebase_image(image, preferred)[0] != raw:
            raise SystemExit(f"{file}: rebasing back does not give the original")
        (rebased / file).write_bytes(image)
        tables = jump_table_rows(name, pefile.PE(data=image, fast_load=True).get_memory_mapped_image(), base)
        if tables:
            row["jump_tables"] = tables
        print(f"{name:16s} {file:30s} {base:#010x} {size:#9x}" + ("" if preferred == base else f"  (from {preferred:#x})"))
    spans.sort()
    for (a, b, f), (c, d, g) in zip(spans, spans[1:]):
        if b > c:
            raise SystemExit(f"{f} overlaps {g}")
    (ROOT / "config/modules.json").write_text(json.dumps({"modules": modules}, indent=1) + "\n", encoding="utf-8", newline="\n")
    (ROOT / "config/inputs.json").write_text(json.dumps({"schema_version": 1, "main_module": "Binaries/ShippingPC-BmGame.exe",
                                                         "modules": inputs}, indent=1) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()
