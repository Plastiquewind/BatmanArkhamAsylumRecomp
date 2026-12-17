"""Where this machine keeps what the tools need, so the repository holds no absolute paths.

Each lookup takes, in order: an environment variable, then local.json at the repository root (gitignored; see
local.example.json), then a search of the usual places. Nothing here is required at import time; a lookup that
finds nothing raises SystemExit with what to set.

- game_dir():     Batman: Arkham Asylum GOTY (Steam). ASYLUM_GAME_DIR / "game_dir"; else Steam's library folders.
- redist_dir():   the files unpacked from the game's own PhysX system software installer by tools/extract_redist.py
                  (game_pc/redist/ in the repository, gitignored): PhysX 2.8.1's loader and core, and the Visual C++
                  2005 runtime it carries.
- rebased_dir():  copies of the DLLs rebased to their bases in config/modules.json, for the analysis (game_pc/rebased/).
- analysis_dir(): the game's function analysis (derived from the game, gitignored): analysis/ in the repository.
- sevenzip():     7-Zip's 7z.exe, for extract_redist.py. SEVENZIP / "sevenzip"; else PATH and Program Files.
"""
import json
import os
import re
import shutil
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
GAME_FOLDER = "Batman Arkham Asylum GOTY"
EXE = "Binaries/ShippingPC-BmGame.exe"


def _local():
    path = ROOT / "local.json"
    if not path.is_file():
        return {}
    try:
        return json.loads(path.read_text(encoding="utf-8"))
    except ValueError as error:
        raise SystemExit(f"{path}: {error}")


def _setting(env, key):
    value = os.environ.get(env) or _local().get(key)
    if not value:
        return None
    path = Path(value).expanduser()
    return path if path.is_absolute() else ROOT / path


def steam_libraries():
    """Steam's library folders: the install from the registry and those listed in libraryfolders.vdf."""
    roots = []
    try:
        import winreg
        for hive, key, name in ((winreg.HKEY_CURRENT_USER, r"Software\Valve\Steam", "SteamPath"),
                                (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\WOW6432Node\Valve\Steam", "InstallPath"),
                                (winreg.HKEY_LOCAL_MACHINE, r"SOFTWARE\Valve\Steam", "InstallPath")):
            try:
                with winreg.OpenKey(hive, key) as handle:
                    roots.append(Path(winreg.QueryValueEx(handle, name)[0]))
            except OSError:
                pass
    except ImportError:
        roots += [Path.home() / ".steam/steam", Path.home() / ".local/share/Steam"]
    libraries = []
    for root in roots:
        libraries.append(root)
        vdf = root / "steamapps" / "libraryfolders.vdf"
        if vdf.is_file():
            for match in re.finditer(r'"path"\s+"([^"]+)"', vdf.read_text(encoding="utf-8", errors="replace")):
                libraries.append(Path(match.group(1).replace("\\\\", "\\")))
    seen, out = set(), []
    for library in libraries:
        if str(library).lower() not in seen:
            seen.add(str(library).lower())
            out.append(library)
    return out


def game_dir():
    path = _setting("ASYLUM_GAME_DIR", "game_dir")
    if path:
        return path
    for library in steam_libraries():
        candidate = library / "steamapps" / "common" / GAME_FOLDER
        if (candidate / EXE).is_file():
            return candidate
    raise SystemExit(f"{GAME_FOLDER} not found in Steam's libraries: set ASYLUM_GAME_DIR or game_dir in local.json")


def redist_dir():
    return _setting("ASYLUM_REDIST_DIR", "redist_dir") or ROOT / "game_pc" / "redist"


def rebased_dir():
    return ROOT / "game_pc" / "rebased"


def analysis_dir():
    return _setting("ASYLUM_ANALYSIS_DIR", "analysis_dir") or ROOT / "analysis"


def sevenzip():
    path = _setting("SEVENZIP", "sevenzip")
    if path:
        return path
    found = shutil.which("7z")
    if found:
        return Path(found)
    for base in (os.environ.get("ProgramFiles"), os.environ.get("ProgramFiles(x86)")):
        if base and (Path(base) / "7-Zip" / "7z.exe").is_file():
            return Path(base) / "7-Zip" / "7z.exe"
    raise SystemExit("No 7-Zip: install it, or set SEVENZIP or sevenzip in local.json")


def module_source(row):
    """A config/modules.json row's original file: "source" "redist" means redist_dir()/<file> (unpacked from the
    game's PhysX installer); without a source it is game_dir()/<path>."""
    source = row.get("source")
    if source == "redist":
        return redist_dir() / row["file"]
    if source:
        raise SystemExit(f"config/modules.json: unknown source {source!r} for {row.get('file')}")
    return game_dir() / row["path"]


def steam_headers():
    """The Steamworks SDK headers tools/gen_steam.py reads (STEAM_HEADERS or steam_headers in local.json)."""
    path = _setting("STEAM_HEADERS", "steam_headers")
    if path:
        return path
    raise SystemExit("The Steamworks SDK headers are not set: set STEAM_HEADERS or steam_headers in local.json")
