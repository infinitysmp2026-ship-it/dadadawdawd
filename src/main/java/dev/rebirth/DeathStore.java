package dev.rebirth;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.reflect.TypeToken;
import com.mojang.serialization.JsonOps;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Persistent death records, stored in <world>/rebirth_deaths.json (survive restarts and logouts). */
public class DeathStore {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Type MAP_TYPE = new TypeToken<LinkedHashMap<String, DeathRecord>>() {}.getType();

    private final Map<String, DeathRecord> records = new LinkedHashMap<>();
    private MinecraftServer server;
    private Path file;

    public synchronized void load(MinecraftServer server) {
        this.server = server;
        this.file = server.getSavePath(WorldSavePath.ROOT).resolve("rebirth_deaths.json");
        records.clear();
        try {
            if (Files.exists(file)) {
                Map<String, DeathRecord> loaded = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), MAP_TYPE);
                if (loaded != null) records.putAll(loaded);
            }
        } catch (IOException | RuntimeException e) {
            RebirthMod.LOGGER.error("Could not read rebirth_deaths.json", e);
        }
    }

    public synchronized void save() {
        if (file == null) return;
        try {
            Files.writeString(file, GSON.toJson(records, MAP_TYPE), StandardCharsets.UTF_8);
        } catch (IOException e) {
            RebirthMod.LOGGER.error("Could not write rebirth_deaths.json", e);
        }
    }

    public synchronized void record(ServerPlayerEntity p) {
        if (server == null) return;
        DeathRecord r = new DeathRecord();
        r.uuid = p.getUuidAsString();
        r.name = p.getNameForScoreboard();
        ServerWorld w = p.getEntityWorld();
        r.dimension = w.getRegistryKey().getValue().toString();
        r.x = p.getX();
        r.y = p.getY();
        r.z = p.getZ();
        r.yaw = p.getYaw();
        r.pitch = p.getPitch();
        r.timestamp = System.currentTimeMillis();
        r.revived = false;
        r.totalExperience = p.totalExperience;

        var ops = server.getRegistryManager().getOps(JsonOps.INSTANCE);
        PlayerInventory inv = p.getInventory();
        for (int slot = 0; slot < inv.size(); slot++) {
            ItemStack st = inv.getStack(slot);
            if (st.isEmpty()) continue;
            final int s = slot;
            ItemStack.CODEC.encodeStart(ops, st).result().ifPresent((JsonElement el) -> {
                JsonObject o = new JsonObject();
                o.addProperty("slot", s);
                o.add("item", el);
                r.inventory.add(o);
            });
        }
        records.put(r.uuid, r);
        save();
    }

    /** Latest record for a username (case-insensitive), or null. */
    public synchronized DeathRecord byName(String name) {
        DeathRecord best = null;
        for (DeathRecord r : records.values()) {
            if (r.name != null && r.name.equalsIgnoreCase(name)) {
                if (best == null || r.timestamp > best.timestamp) best = r;
            }
        }
        return best;
    }

    public synchronized List<String> names() {
        List<String> out = new ArrayList<>();
        for (DeathRecord r : records.values()) {
            if (!r.revived && r.name != null) out.add(r.name);
        }
        return out;
    }
}
