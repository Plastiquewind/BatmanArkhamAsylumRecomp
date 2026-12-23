/* game.c of this port: the definitions port_game.h declares. */
#include <jni.h>
#include <stddef.h>
#include <stdint.h>
#include <string.h>
#include <stdlib.h>
#include "port_game.h"
#include "asylum_objects.h"

_Static_assert(OB_STATE_GAMEPLAY == PORT_STATE_GAMEPLAY && OB_STATE_MENU == PORT_STATE_MENU &&
               OB_STATE_PAUSED == PORT_STATE_PAUSED && OB_STATE_MINIGAME == PORT_STATE_MINIGAME &&
               OB_STATE_UNKNOWN == PORT_STATE_UNKNOWN,
               "ob_gameplay_state reports PORT_STATE_* bits");

/* System DLLs the game imports that the host answers without a file (besides the host's own list in pe.c). */
/* Imports the host answers itself that are not in its own list: Steam and D3DX (the executable), the session, fault
 * report, DPAPI and GDI+ calls of the executable (GDI+ only for screenshots), and msvcrt's _getdrives, which the
 * VC80 runtime imports. */
const char *const port_game_pseudo_dlls[] = {
    "steam_api.dll", "d3dx9_43.dll", "wtsapi32.dll", "faultrep.dll", "crypt32.dll", "gdiplus.dll", "msvcrt.dll",
};
const size_t port_game_pseudo_dll_count = sizeof port_game_pseudo_dlls / sizeof port_game_pseudo_dlls[0];

/* Imports of one DLL answered by another, e.g. {"msvcr80.dll", "msvcr90.dll"}. */
const port_dll_alias port_game_dll_aliases[] = { {"", ""} };
const size_t port_game_dll_alias_count = 0;

/* Registry values the game reads, e.g. its installation directory: {"HKLM\\Software\\Vendor\\Game",
 * "InstallDir", 1 (REG_SZ), 0, PORT_GAME_ROOT}; and every key that exists, parents included. */
/* PhysXLoader 2.8.1 (from the PhysX system software, which installs it in system32) loads PhysXCore.dll from
 * "<PhysXCore Path>\v2.8.1\" under this key, unless a local-core switch (HKLM\Software\AGEIA Technologies,
 * enableLocalPhysXCore, matched against the network adapter's MAC address) is set, which it is not here. The
 * folder need not exist: the host resolves a library by its file name, and PhysXCore.dll is lifted. Without the
 * value the game shows "Failed to initialise NVIDIA PhysX" and exits. */
const port_reg_value port_game_registry[] = {
    {"HKLM\\Software\\Ageia Technologies", "PhysXCore Path", 1u /* REG_SZ */, 0,
     "C:\\Program Files\\NVIDIA Corporation\\PhysX\\Engine"},
};
const size_t port_game_registry_count = sizeof port_game_registry / sizeof port_game_registry[0];
const char *const port_game_registry_keys[] = {
    "HKLM\\Software\\Ageia Technologies",
};
const size_t port_game_registry_key_count = sizeof port_game_registry_keys / sizeof port_game_registry_keys[0];

/* "key=" lines of the installation's UTF-16 text files to serve changed, e.g. PC-only prompts. */
const port_text port_game_texts[] = {
#include "texts.inc"
};
const size_t port_game_text_count = sizeof port_game_texts / sizeof port_game_texts[0];

/* The game thread, once a frame: poll the game's state here if the port needs it. */
void port_game_frame(void)
{
    ob_probe_tick();
    ob_gameplay_tick();
    ob_camera_tick();
}

/* camera_sensitivity from the menu over the running game (GameActivity). */
JNIEXPORT void JNICALL PORT_JNI(GameActivity, nativeCameraSpeed)(JNIEnv *env, jclass type, jint percent)
{
    (void)env; (void)type;
    ob_camera_speed(percent);
}

/* PORT_STATE_* bits from the game's objects (asylum_objects.c); the touch pad hides in the front end and the pause
 * menu. */
int port_game_state(void) { return ob_gameplay_state(); }

/* The startup movies the game plays whatever its command line says:
 * baa_logo_run_v5_h264 (the Batman: Arkham Asylum logo), UTlogo, Legal and Black.
 * The launcher's "skip intro" (PORT_SKIP_INTRO, skipping when absent) hides them;
 * a missing movie is one the game passes over. */
int port_game_hidden_file(const char *leaf)
{
    static const char *const movies[] = {
        "baa_logo_run_v5_h264.bik", "utlogo.bik", "legal.bik", "black.bik",
    };
    for (size_t i = 0; i < sizeof movies / sizeof *movies; i++)
        if (!strcasecmp(leaf, movies[i])) {
            const char *value = getenv("PORT_SKIP_INTRO");
            return !value || !*value || (strcmp(value, "0") && strcmp(value, "false"));
        }
    return 0;
}

/* The GLES renderer's shader pairs to prelink while a map loads (FNV-1a 64 of the vertex and pixel bytecode,
 * (D3DCOLOR input mask << 8) | alpha-test variant); none until collected from devices (shader_pairs.py). */
const uint64_t d3d_shipped_pairs[][3] = { {0, 0, 0} };
const uint32_t d3d_shipped_pair_count = 0;
