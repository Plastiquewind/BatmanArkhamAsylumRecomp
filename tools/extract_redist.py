"""Unpacks the DLLs the lift needs from the game's own PhysX system software installer
(redist/PhysX_9.08.14_9.09.0814_SystemSoftware.exe) into game_pc/redist/ (gitignored). Nothing is installed or run.

The game delay-loads PhysXLoader.dll, which the installer puts in the system; the loader then opens the PhysXCore.dll and
PhysXCooking.dll of the SDK version the game was built with (2.8.1, as NxCooking.dll's PDB path says). The installer is a WISE
executable holding an MSI whose cabinet carries every 2.x core side by side, each file named <file>.<component GUID>;
the component of each file used here is pinned below, and the result is checked against config/modules.json by the
lift driver. The MSI also carries the Visual C++ 2005 SP1 runtime (8.0.50727.762) the game was built against, used
instead of whatever WinSxS on this machine holds.

usage: python tools/extract_redist.py
"""
import shutil
import subprocess
import tempfile
from pathlib import Path

import local_paths

INSTALLER = "redist/PhysX_9.08.14_9.09.0814_SystemSoftware.exe"
OLE = b"\xd0\xcf\x11\xe0\xa1\xb1\x1a\xe1"
FILES = {
    "PhysXLoader.dll": "PhysXLoader.dll.EFBABE66_E43C_474F_A6F1_F0312317E9E1",       # 2.8.1.33
    "PhysXCore.dll": "PhysXCore.dll.6CB22D51_BF57_36A9_B82B_D8B0F0F46D53",           # 2.8.1.33
    # The MSI's File table installs this member as PhysXCooking.dll, which PhysXLoader opens next to the core.
    "PhysXCooking.dll": "NxCooking.dll.6CB22D51_BF57_36A9_B82B_D8B0F0F46D53",        # 2.8.1.33
    "PhysXDevice.dll": "PhysXDevice.dll.EFBABE66_E43C_474F_A6F1_F0312317E9E1",       # 9.7.30
    "physxcudart_20.dll": "physxcudart_20.dll.8411CAB1_77D8_41F8_B107_07F845725F8D",
    "msvcr80.dll": "msvcr80.dll.8.0.50727.762.98CB24AD_52FB_DB5F_FF1F_C8B3B9A1E18E",
    "msvcp80.dll": "msvcp80.dll.8.0.50727.762.98CB24AD_52FB_DB5F_FF1F_C8B3B9A1E18E",
}


def main():
    raw = (local_paths.game_dir() / INSTALLER).read_bytes()
    start = raw.find(OLE)                    # the first compound file is the product MSI; the rest are small transforms
    if start < 0:
        raise SystemExit(f"{INSTALLER}: no MSI inside")
    end = raw.find(OLE, start + len(OLE))
    out = local_paths.redist_dir()
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="asylum-redist-") as temporary:
        work = Path(temporary)
        (work / "product.msi").write_bytes(raw[start:end if end > 0 else len(raw)])
        subprocess.run([str(local_paths.sevenzip()), "x", "-y", f"-o{work / 'msi'}", str(work / "product.msi")],
                       check=True, stdout=subprocess.DEVNULL)
        for name, member in FILES.items():
            source = work / "msi" / member
            if not source.is_file():
                raise SystemExit(f"{INSTALLER}: {member} missing")
            shutil.copyfile(source, out / name)
            print(f"{name:20s} <- {member}")


if __name__ == "__main__":
    main()
