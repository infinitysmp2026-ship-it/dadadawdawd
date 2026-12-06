package dev.rebirth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.fabricmc.loader.api.FabricLoader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/** config/rebirth.json - edit it and run /rebirth reload. */
public class RebirthConfig {
    public double animationSeconds = 14.0;       // total length of the sequence
    public double particleIntensity = 1.0;       // 0.0 - 3.0
    public String auraColor = "#8A2BE2";         // hex RGB
    public double soundVolume = 1.0;             // 0.0 - 2.0
    public int terrainEffectRadius = 4;          // 1 - 8 blocks (visual only)
    public boolean restoreInventory = false;     // give back the items the player had when they died
    public boolean clearDroppedItemsOnRestore = true; // remove the dropped copies near the death spot
    public boolean restoreExperience = false;    // give back the XP the player had when they died
    public boolean fullHealth = true;            // full health + food on revival
    public boolean showTitle = true;             // cinematic title
    public String titleText = "REAPER HAS BEEN REBORN";
    public boolean cameraEffects = true;         // darkness pulses + camera shake for nearby players
    public boolean skipAnimation = false;        // revive instantly, no cinematic
    public int recordExpiryMinutes = 1440;       // death records older than this can't be revived (0 = never expire)

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static RebirthConfig instance = new RebirthConfig();

    public static RebirthConfig get() {
        return instance;
    }

    private static Path path() {
        return FabricLoader.getInstance().getConfigDir().resolve("rebirth.json");
    }

    public static void load() {
        Path p = path();
        try {
            if (Files.exists(p)) {
                RebirthConfig c = GSON.fromJson(Files.readString(p, StandardCharsets.UTF_8), RebirthConfig.class);
                if (c != null) instance = c;
            }
            instance.clamp();
            Files.createDirectories(p.getParent());
            Files.writeString(p, GSON.toJson(instance), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            RebirthMod.LOGGER.error("Could not load rebirth.json, using defaults", e);
            instance = new RebirthConfig();
        }
    }

    private void clamp() {
        animationSeconds = Math.max(4.0, Math.min(120.0, animationSeconds));
        particleIntensity = Math.max(0.0, Math.min(3.0, particleIntensity));
        soundVolume = Math.max(0.0, Math.min(2.0, soundVolume));
        terrainEffectRadius = Math.max(1, Math.min(8, terrainEffectRadius));
        if (auraColor == null) auraColor = "#8A2BE2";
        if (titleText == null) titleText = "";
    }

    public int colorInt() {
        try {
            return Integer.parseInt(auraColor.replace("#", "").trim(), 16) & 0xFFFFFF;
        } catch (NumberFormatException e) {
            return 0x8A2BE2;
        }
    }
}
