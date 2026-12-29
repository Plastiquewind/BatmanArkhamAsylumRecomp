# Batman: Arkham Asylum for Android

Native Android ARM64 port of **Batman: Arkham Asylum** (PC, Steam), built by statically recompiling the original
32-bit x86 executable and the DLLs it loads to C, compiling that C for AArch64 with the Android NDK, and supplying
an Android Win32 / Direct3D 9 compatibility host. Direct3D 9 runs on Vulkan through DXVK, on the device's driver or
a bundled Mesa Turnip, or on OpenGL ES. No x86 emulator runs on the phone.

> **The original port.** This repository is the original Batman: Arkham Asylum Android port, and its official
> builds are published only on its [Releases](https://github.com/Plastiquewind/BatmanArkhamAsylumRecomp/releases)
> page. Builds from forks are made and supported by their authors, not by this project.

> **Work in progress.** The port is in an early stage of development. Expect bugs, missing pieces and changes
> between builds.

**Bring your own game.** The port needs the files of the **Steam version** of Batman: Arkham Asylum. This
repository contains the port, its build tools and pinned dependencies. Original executables, DLLs, game assets, the
analysis of the game's code and the C generated from it are not part of it; every input is checked against the
SHA-256 of the Steam build recorded in `config/modules.json`.

This is an unofficial fan project, not affiliated with or endorsed by Warner Bros. Entertainment, Rocksteady
Studios, Eidos, DC or the other rights holders of Batman: Arkham Asylum. The game and its content belong to their
respective owners.

## Status and priorities

The port is under development. Its priorities are:

1. **Turnip.** DXVK on Mesa's Turnip driver (Adreno GPUs) is the renderer the port is built and tuned for.
2. **Touch and a physical controller.** The game is played with touch and with a gamepad: a handheld's built-in
   controls or a connected controller.
3. **Android devices with active cooling.** The game needs sustained CPU and GPU performance; handhelds with a fan
   hold it, passively cooled phones throttle.

Everything else is secondary: other drivers on Adreno (the system Vulkan driver, OpenGL ES), and phones without
active cooling. These may work, but get less attention and testing.

**Adreno GPUs are supported; Mali GPUs are an experiment.** On ARM Mali and Immortalis GPUs the launcher offers DXVK on
Mesa's PanVK driver as an experimental renderer, next to OpenGL ES. It may be slow, show glitches or not start at all on
a given device. Bug reports from Mali devices are welcome and stay open, but they get less attention and may not be fixed.

Devices with any other GPU (Samsung Xclipse, Imagination PowerVR and others) may run the port, but problems on them are
not investigated or fixed, and bug reports from them are closed. The launcher says so once, before the first start.

Pull requests that fix something on a GPU other than Adreno are considered, but the maintainer can check few such
devices, if any: such a pull request must not change anything on Adreno, must include evidence from the contributor's own
device (device, GPU, driver version, before and after), and may break again in a later release without notice.

## Requirements

- Windows 10 or 11 (x64) with the Steam version of Batman: Arkham Asylum installed.
- [Steamless](https://github.com/atom0s/Steamless) to unpack your copy of `ShippingPC-BmGame.exe` if it is Steam-stubbed.
- The Microsoft Visual C++ 2005 runtime (x86): `msvcr80.dll` and `msvcp80.dll`, from the game's redistributable
  folder; their hashes are pinned in `config/modules.json`.
- Python 3.12 or newer with `pefile` and `Pillow`.
- Android SDK with build-tools 36.0.0, platform android-37.0, CMake and NDK 27.2.12479018; a JDK 17 or newer.
- Git, and the [Vulkan SDK](https://vulkan.lunarg.com/) for `glslangValidator` (shader compiler for DXVK).

Clone with `--recursive`: the shared code is in git submodules under `ext/`.

## Configure

The tools find the game through Steam's library folders, the SDK through `ANDROID_SDK_ROOT` and the JDK through
`JAVA_HOME`. When something lives elsewhere, copy `local.example.json` to `local.json` (gitignored) and set it
there; the game folder is `game_dir` in `local.json` or the `ASYLUM_GAME_DIR` environment variable.

```powershell
python -m pip install pefile Pillow
$env:ANDROID_SDK_ROOT = Join-Path $env:LOCALAPPDATA "Android\Sdk"
$env:JAVA_HOME = "C:\Path\To\JDK"
```

`python tools/check_toolchain.py` builds an APK with no game lifted yet: it proves the toolchain, the shared
repositories, the game layer and the launcher before the first lift.

## Build the APK

1. **Supply and analyse the game's code once.** The lift reads the game's binaries from `game_pc/` and their
   function analysis from `analysis/`, both derived from your copy of the game and gitignored:
   - `game_pc/ShippingPC-BmGame.exe`: your copy, unpacked with Steamless if it is Steam-stubbed;
   - `game_pc/msvcr80.dll`, `game_pc/msvcp80.dll`;
   - the PhysX, APEX, NxCooking, Bink, libresample, wxWidgets and redistributable DLLs of the game, each next to
     its copy rebased to the private base `config/modules.json` gives it (`<name>.rebased.dll`), since these DLLs
     prefer the same base;
   - `analysis/functions_aug.json` and `analysis/seeds_gaps.json` for the executable, and
     `analysis/<module>_functions.json` for each DLL, made with the pcrecomp tools in
     `ext/x86-recomp-lifter/reference/pcrecomp/tools` (`disasm32.py`) and the lifter's `augment_catalog.py` and
     `gap_seeds.py`.

2. **Lift and build:**

   ```powershell
   python tools/make_catalogs.py                     # config/<module>.functions.json
   python tools/lift_asylum.py                       # generated/: C for ShippingPC-BmGame.exe and its DLLs
   python ext/android-port-build/tools/make_pe_tables.py    # PE tables of the lifted modules
   python ext/android-port-native-libs/tools/fetch_panvk.py # the PanVK driver for Mali GPUs
   python ext/android-port-build/tools/build_apk.py         # build/apk/arkhamasylum.apk
   ```

   `make_catalogs.py --module <name>` and `lift_asylum.py --module <name>` work on one module. After a change to
   the Steam emulation, `python tools/gen_steam.py` and `python tools/port_steam.py` write
   `android/game/steam.c` again.

The native libraries the APK bundles are built from upstream sources, except the experimental PanVK driver for Mali GPUs,
which `python ext/android-port-native-libs/tools/fetch_panvk.py` downloads finished (run it once before the first build);
the repository holds no prebuilt binaries.
`build_apk.py` first runs the native build of `ext/android-port-build`, which fetches the pinned sources of
`ext/android-port-native-libs` (Mesa, DXVK, vkd3d-shader, OpenAL Soft, Oboe) and builds them. The first build
downloads a few hundred MB and compiles Mesa; later builds reuse both.

The app icon and the loading splash are composed at build time from the installed game (`tools/launcher_art.py`),
and the launcher's backdrop is drawn there, so the repository holds none of the game's art.

`build_apk.py` signs with a local debug key unless a release key is configured (`PORT_KEYSTORE`, `PORT_KEY_ALIAS`
and `PORT_KEYSTORE_PASSWORD` or `PORT_KEYSTORE_PASSWORD_FILE`, or the matching entries of `local.json`). An APK
installs as an update only over one signed with the same key.

## Releases and updates

The launcher checks this repository's GitHub releases for a newer version. It reads `update.json` from the latest
release, shows the new version with its notes, and opens the APK's link in the browser; the player installs it from
there. A release is a `v*` tag (for example `v0.1.0`); `build_apk.py` takes the version from the tag on the
checked-out commit and derives the versionCode from it, so every later version installs over an earlier one. After
a GitHub release with the APK attached is published, `.github/workflows/update-manifest.yml` builds `update.json`
and attaches it to the latest release.

## Install and supply the game

1. Install the APK (Android 11+, arm64-v8a): `adb install -r --no-incremental build/apk/arkhamasylum.apk`.
2. Copy the installed Steam game's folder, the one that holds `BmGame`, to the device, for example to
   `/sdcard/ArkhamAsylum/game`, or pack it into a ZIP. `Binaries` and `Online` are not needed. In the launcher
   choose the folder or the ZIP on the **Game** page. Or let the launcher download the game, see
   [Steam](#steam-optional).
3. **Play**. The launcher's pages set the renderer, the game language, the resolution and graphics quality (a preset, or
   Custom with each setting on its own; the game itself has no graphics menu), the frame rate limit and FPS counter, the
   touch controls, their opacity and rumble, and the crash monitor. The game's settings, saves and logs are in
   `Android/data/com.arkhamasylumrecomp.port/files/userdata` (`arkhamasylum.log`).

## Steam (optional)

The port runs without a Steam account. If you sign in on the launcher's **Game** page, you also get:

- **Steam Cloud saves.** Before the game starts, the launcher fetches newer saves; after you quit, it sends yours. If saves
  changed both on this device and in Steam Cloud, it asks which to go on with and keeps a copy of the others.
- **Download from Steam.** Instead of copying the game from a PC, the launcher can download it (about 8 GB) to
  `/sdcard/ArkhamAsylum/game` or a folder you choose. It waits for Wi-Fi unless you allow mobile data, and can be paused.
- **Your Steam name** in the game instead of "Player".

Your Steam account must own the game; a copy lent through Steam Families does not count.

**Signing in.** Choose **Sign in to Steam…** and scan the QR code with the Steam app on another phone or tablet, under
Steam Guard. If the Steam app is on this device, or you have none, choose **Use password…** instead and enter your
account name and password; then approve the sign-in in the Steam app, or enter the code Steam asks for. The password
goes only to Steam and is not stored. The sign-in is stored encrypted on the device until you sign out.

**Good to know.** Quit the game from its own menu: some devices stop the whole app when you swipe it away, and the saves are
then sent the next time you open the launcher. Copies of replaced saves are in `SteamCloud.backup` and
`SteamCloud.conflicts`, beside the `SteamCloud` folder in `userdata`. Steam achievements are not supported.

This is not affiliated with or endorsed by Valve.

## Repository layout

| Path                                 | Contents                                                                                                                                                                                                                                               |
| ------------------------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `android/game`                       | What the host needs to know about Arkham Asylum: `port_game.h` (paths, executable, log names, Java package, Steam app id), hooks and tables (`game.c`), the generated Steam interfaces (`steam.c`), stubs, the wraps of game functions (`build.json`) |
| `android/app`                        | The game activity, input and touch controls in Java; manifest and icons                                                                                                                                                                                |
| `android/port.json`                  | The launcher's description of the port: pages, options, renderers, game files                                                                                                                                                                          |
| `config`                             | The pinned original inputs, the module list and the per-module function catalogs                                                                                                                                                                       |
| `tools`                              | This game's tools: catalog and lift drivers, Steam generators, launcher art, the APK build hook, the toolchain check                                                                                                                                   |
| `ext/android-win32-d3d9-host`        | The Win32 / Direct3D 9 host, its runtime headers, tests and tools (shared, git submodule)                                                                                                                                                              |
| `ext/x86-recomp-lifter`              | The x86-to-C lift on pcrecomp and its whole-program passes (shared, git submodule)                                                                                                                                                                     |
| `ext/android-port-native-libs`       | DXVK with the Android WSI, Mesa Turnip, vkd3d-shader and OpenAL Soft, built from pinned sources (shared, git submodule)                                                                                                                            |
| `ext/android-port-launcher`          | The launcher, from phys-winner's launcher base (shared, git submodule)                                                                                                                                                                                |
| `ext/android-port-app`               | Shared Java of the game activity: crash journal, game files in a folder or ZIP, FPS overlay (shared, git submodule)                                                                                                                                 |
| `ext/android-port-build`             | The native and APK builders, PE tables, profiling and device tools (shared, git submodule)                                                                                                                                                            |
| `CLAUDE.md`, `.claude/settings.json` | Notes for AI agents, and the settings that enable the [android-port-devkit](https://github.com/Plastiquewind/android-port-devkit) plugin                                                                                                               |

## License and credits

The port is licensed under the GNU General Public License, version 3 or (at your option) any later version; see
`LICENSE`. It runs on the shared repositories made from the
[Batman: Arkham City port](https://github.com/Plastiquewind/BatmanArkhamCityRecomp) by this port's author, and its
touch controls and launcher options come from that port. Those repositories contain code from
[phys-winner](https://github.com/phys-winner)'s ports (GPL-3.0), by way of their
[Unreal Tournament 3 port](https://github.com/phys-winner/pc_decomp_ut3), on which the Arkham City port was built:

- the Win32 / Direct3D 9 host and its ARM64 runtime (`ext/android-win32-d3d9-host`), from their Heroes of Might and
  Magic V port, itself based on their The Void port;
- the x86 lifting tools (`ext/x86-recomp-lifter`), from their The Void and Heroes V ports;
- the launcher, and the reader that plays the game from a stored ZIP, from their launcher base;
- DXVK's Android window code, from their Frostpunk port;
- the build tools in `ext/android-port-build`.

The x86 lift is generated by pcrecomp. Third-party components keep their own licenses, listed with their notices in
`THIRD_PARTY_NOTICES.md`: pcrecomp, MojoShader, dlmalloc, DXVK, vkd3d-shader, OpenAL Soft, Oboe, libadrenotools,
Mesa Turnip, fmt, Microsoft GSL, PFFFT, LLVM libc++ and linkernsbypass, among others.

Many thanks to phys-winner, the author of the [BioShock port](https://github.com/phys-winner/pc_decomp_bs1),
for the references and the inspiration.