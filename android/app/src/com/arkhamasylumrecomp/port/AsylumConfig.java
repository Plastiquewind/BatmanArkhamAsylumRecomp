package com.arkhamasylumrecomp.port;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** What Steam's BmLauncher.exe does before the game's first start, done before each start here.
 *
 *  Right after FEngineLoop::PreInit (which opens the game window) the game reads [Engine.Engine] Language from
 *  ..\BmGame\Config\UserEngine.ini. When it is empty it starts BmLauncher.exe and returns 0, so the start ends in
 *  ExitProcess(0) a moment after the window opens. BmLauncher writes that file into the user's configuration
 *  folder (Launcher.ini UserConfigPath, below Documents): the language from its culture map (en=Int), plus its
 *  engine defaults the first time. This writes the same file when it is missing, and adds the language to one that
 *  has none; a language already there is the player's and stays. The game's ini files are ANSI text. */
final class AsylumConfig {
    static final String CONFIG = "Documents/Square Enix/Batman Arkham Asylum GOTY/BmGame/Config";
    static final String LANGUAGE = "Int";

    /* Launcher.ini: [Engine.Engine] and [DevOptions.Shaders] as BmLauncher copies them on its first run, with the
       language it picks for English. Its [SystemSettings] presets are left out: the game's defaults apply. */
    static final String USER_ENGINE = String.join("\r\n",
        "[Configuration]",
        "BasedOn=..\\BmGame\\Config\\DefaultEngine.ini",
        "",
        "[Engine.Engine]",
        "Language=" + LANGUAGE,
        "PhysXLevel=0",
        "",
        "[DevOptions.Shaders]",
        "bAllowMultiThreadedShaderCompile=True",
        "");

    private AsylumConfig() {}

    /** True when it wrote UserEngine.ini. */
    static boolean prepare(File userdata) throws IOException {
        File config = new File(userdata, CONFIG);
        File user = new File(config, "UserEngine.ini");
        if (!user.isFile()) {
            if (!config.isDirectory() && !config.mkdirs()) throw new IOException("Cannot create " + config);
            write(user, USER_ENGINE);
            return true;
        }
        String text = new String(Files.readAllBytes(user.toPath()), StandardCharsets.ISO_8859_1);
        String result = withLanguage(text);
        if (result.equals(text)) return false;
        write(user, result);
        return true;
    }

    /** The text with Language=Int in [Engine.Engine] unless that section already names a language. */
    static String withLanguage(String text) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        String[] lines = text.split("\r?\n", -1);
        int section = -1, end = lines.length;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i].trim();
            if (section < 0 && line.equalsIgnoreCase("[Engine.Engine]")) section = i;
            else if (section >= 0 && line.startsWith("[")) { end = i; break; }
        }
        StringBuilder out = new StringBuilder();
        if (section < 0) {
            out.append(text);
            if (!text.isEmpty() && !text.endsWith("\n")) out.append(nl);
            return out.append("[Engine.Engine]").append(nl).append("Language=").append(LANGUAGE).append(nl).toString();
        }
        for (int i = section + 1; i < end; i++) {
            String line = lines[i].trim();
            if (line.regionMatches(true, 0, "Language=", 0, 9) && line.length() > 9) return text;
        }
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            boolean emptyLanguage = i > section && i < end && line.trim().equalsIgnoreCase("Language=");
            if (!emptyLanguage) out.append(line);
            if (i == section) out.append(nl).append("Language=").append(LANGUAGE);
            if (i < lines.length - 1 && !emptyLanguage) out.append(nl);
        }
        return out.toString();
    }

    private static void write(File file, String text) throws IOException {
        File temporary = new File(file.getParentFile(), file.getName() + ".port.tmp");
        Files.write(temporary.toPath(), text.getBytes(StandardCharsets.ISO_8859_1));
        try {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
