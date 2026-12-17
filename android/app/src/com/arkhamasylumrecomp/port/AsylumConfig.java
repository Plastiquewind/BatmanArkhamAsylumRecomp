package com.arkhamasylumrecomp.port;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** What Steam's BmLauncher.exe does before the game's first start, done before each start here.
 *
 *  Right after FEngineLoop::PreInit (which opens the game window) the game reads [Engine.Engine] Language from
 *  ..\BmGame\Config\UserEngine.ini. When it is empty it starts BmLauncher.exe and returns 0, so the start ends in
 *  ExitProcess(0) a moment after the window opens. BmLauncher writes that file into the user's configuration
 *  folder (Launcher.ini UserConfigPath, below Documents): the language from its culture map (en=Int), plus its
 *  engine defaults the first time. This writes the same file when it is missing, and adds the language to one that
 *  has none; a language already there is the player's and stays. The game's ini files are ANSI text.
 *
 *  The launcher's options (port.json "resolution", "graphics", "game_language", "fps_limit") then go into
 *  BmEngine.ini (what the game reads) and UserEngine.ini (the layer the game merges in when it regenerates
 *  BmEngine.ini), and "camera_sensitivity" into BmInput.ini. "game" leaves the game's values, so its own menu
 *  stays in charge. */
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

    /** [SystemSettings] for the render resolution (a height; the width follows the display's shape, as in the
     *  host's mode list) and the graphics preset; empty when both are "game" or unknown. With a resolution the game
     *  runs fullscreen: windowed, it keeps its window centred on the desktop. */
    static Map<String, String> video(String resolution, String graphics, int displayWidth, int displayHeight) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        int[] size = resolution(resolution, displayWidth, displayHeight);
        if (size != null) {
            values.put("ResX", Integer.toString(size[0]));
            values.put("ResY", Integer.toString(size[1]));
            values.put("ScreenPercentage", "100.000000");
            values.put("Fullscreen", "True");
        }
        values.putAll(graphics(graphics));
        return values;
    }

    static int[] resolution(String value, int displayWidth, int displayHeight) {
        if (value == null || !value.matches("540|720|900|1080")) return null;
        int height = Integer.parseInt(value);
        if (displayWidth < displayHeight || displayHeight <= 0) return new int[]{(height * 16 / 9 + 7) / 8 * 8, height};
        return new int[]{renderWidth(displayWidth, displayHeight, height), height};
    }

    /** The width the host's mode list gives this height on the display (d3d9_dxvk.c, dxvk_modes). */
    static int renderWidth(int displayWidth, int displayHeight, int height) {
        return (int)((((long)height * displayWidth + displayHeight / 2) / displayHeight + 7) / 8 * 8);
    }

    /** The game's own [SystemSettings] keys for each preset; this game has no light shaft or reflection keys. */
    static Map<String, String> graphics(String preset) {
        LinkedHashMap<String, String> v = new LinkedHashMap<>();
        String[] keys = {"DetailMode", "DynamicShadows", "LightEnvironmentShadows", "MotionBlur", "DepthOfField",
            "AmbientOcclusion", "LensFlares", "Distortion", "MaxShadowResolution", "MaxAnisotropy"};
        String[] values;
        if ("low".equals(preset)) values = new String[]{"0", "False", "False", "False", "False", "False", "False", "False", "256", "2"};
        else if ("medium".equals(preset)) values = new String[]{"1", "True", "True", "False", "True", "False", "True", "True", "512", "4"};
        else if ("high".equals(preset)) values = new String[]{"2", "True", "True", "True", "True", "True", "True", "True", "1024", "8"};
        else return v;
        for (int i = 0; i < keys.length; i++) v.put(keys[i], values[i]);
        return v;
    }

    /** The localization folders of BmGame/Localization the launcher offers (port.json "game_language"). */
    static final String[] LANGUAGES = {"INT", "FRA", "DEU", "ITA", "ESN"};

    /** Applies the options to BmEngine.ini and UserEngine.ini; returns how many files changed. fps: the port's
     *  frame cap; the game's own smoother (MaxSmoothedFrameRate 62) would stop a higher one first, so its ceiling
     *  becomes the cap + 2 (62 at or below 60). 0 leaves it. */
    static int apply(File userdata, String resolution, String graphics, String language, int fps,
                     int displayWidth, int displayHeight) throws IOException {
        Map<String, Map<String, String>> sections = new LinkedHashMap<>();
        Map<String, String> video = video(resolution, graphics, displayWidth, displayHeight);
        if (!video.isEmpty()) sections.put("SystemSettings", video);
        LinkedHashMap<String, String> engine = new LinkedHashMap<>();
        if (language != null && Arrays.asList(LANGUAGES).contains(language)) engine.put("Language", language);
        if (fps > 0) {
            String smooth = Math.max(62, fps + 2) + ".000000";
            engine.put("MaxSmoothedFrameRate", smooth);
            sections.put("Engine.GameEngine", Collections.singletonMap("MaxSmoothedFrameRate", smooth));
        }
        if (!engine.isEmpty()) sections.put("Engine.Engine", engine);
        int changed = 0;
        if (sections.isEmpty()) return 0;
        for (String name : new String[]{"BmEngine.ini", "UserEngine.ini"}) {
            File file = new File(userdata, CONFIG + "/" + name);
            if (!file.isFile()) continue;
            String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1), result = text;
            for (Map.Entry<String, Map<String, String>> section : sections.entrySet())
                result = put(result, section.getKey(), section.getValue());
            if (!result.equals(text)) { write(file, result); changed++; }
        }
        return changed;
    }

    /** The text with these keys set in every section of that name (the game reads the last occurrence of a key);
     *  keys no such section has go after the first one's last line, and a missing section at the end. */
    static String put(String text, String name, Map<String, String> values) {
        String nl = text.contains("\r\n") ? "\r\n" : "\n";
        List<String> lines = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        boolean active = false;
        int insertAt = -1;
        for (String line : text.split("\r?\n", -1)) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) {
                if (active && insertAt < 0) insertAt = contentEnd(lines);
                active = trimmed.equalsIgnoreCase("[" + name + "]");
            } else {
                int equals = trimmed.indexOf('=');
                if (active && equals > 0) {
                    String key = trimmed.substring(0, equals).trim();
                    for (Map.Entry<String, String> wanted : values.entrySet())
                        if (wanted.getKey().equalsIgnoreCase(key)) {
                            line = wanted.getKey() + "=" + wanted.getValue();
                            seen.add(wanted.getKey());
                        }
                }
            }
            lines.add(line);
        }
        if (active && insertAt < 0) insertAt = contentEnd(lines);
        List<String> missing = new ArrayList<>();
        for (Map.Entry<String, String> wanted : values.entrySet())
            if (!seen.contains(wanted.getKey())) missing.add(wanted.getKey() + "=" + wanted.getValue());
        if (insertAt >= 0) lines.addAll(insertAt, missing);
        else if (!missing.isEmpty()) {
            int end = contentEnd(lines);
            List<String> block = new ArrayList<>();
            if (end > 0) block.add("");
            block.add("[" + name + "]");
            block.addAll(missing);
            lines.addAll(end, block);
        }
        return String.join(nl, lines);
    }

    /** Where the lines' last non-empty one ends. */
    private static int contentEnd(List<String> lines) {
        int end = lines.size();
        while (end > 0 && lines.get(end - 1).trim().isEmpty()) end--;
        return end;
    }

    /** The right stick's camera speed, percent of the game's own (camera_sensitivity, 50 to 100): the Speed of the
     *  aTurn/aLookup bindings of XboxTypeS_RightX/Y in [Engine.PlayerInput] of BmInput.ini become the shipped
     *  values (aTurn 1.0; aLookup 0.8, or 1.0 in the binding that also feeds aRawRHJoyUp) times the percent. The
     *  file exists after the first start. True when it changed. */
    static boolean cameraSpeed(File userdata, int percent) throws IOException {
        File file = new File(userdata, CONFIG + "/BmInput.ini");
        if (percent <= 0 || !file.isFile()) return false;
        String text = new String(Files.readAllBytes(file.toPath()), StandardCharsets.ISO_8859_1);
        String result = cameraSpeed(text, Math.max(50, Math.min(100, percent)) / 100f);
        if (result.equals(text)) return false;
        write(file, result);
        return true;
    }

    private static final Pattern RIGHT_STICK = Pattern.compile(
        "(Bindings=\\(Name=\"XboxTypeS_Right[XY]\",Command=\"Axis (aTurn|aLookup) Speed=)[-+]?[0-9.]+([^\\r\\n]*)");

    static String cameraSpeed(String text, float scale) {
        StringBuilder out = new StringBuilder();
        boolean active = false;
        for (String line : text.split("(?<=\\n)")) {
            String trimmed = line.trim();
            if (trimmed.startsWith("[") && trimmed.endsWith("]")) active = trimmed.equalsIgnoreCase("[Engine.PlayerInput]");
            Matcher m = active ? RIGHT_STICK.matcher(line) : null;
            if (m != null && m.find()) {
                float base = "aTurn".equals(m.group(2)) || m.group(3).contains("aRawRHJoyUp") ? 1.0f : 0.8f;
                line = line.substring(0, m.start()) + m.group(1) + String.format(Locale.ROOT, "%.2f", base * scale)
                    + m.group(3) + line.substring(m.end());
            }
            out.append(line);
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
