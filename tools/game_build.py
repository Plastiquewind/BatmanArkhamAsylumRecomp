"""Batman: Arkham Asylum's hooks of the shared APK build (ext/android-port-build/tools/build_apk.py).

resources(res): the app icon and the launcher's backdrop and loading splash, composed from the player's installed
game at build time (tools/launcher_art.py), so the repository holds none of the game's art.
"""
import launcher_art


def resources(res):
    launcher_art.icon(res / "drawable-nodpi/ic_game.png")
    launcher_art.backdrop(res / "drawable-nodpi/launcher_backdrop.jpg")
    launcher_art.splash(res / "drawable-nodpi/game_splash.jpg")
