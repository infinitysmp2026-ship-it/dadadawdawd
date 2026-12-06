package dev.rebirth;

import com.google.gson.JsonArray;

/** One persisted death. Latest death per player UUID wins. */
public class DeathRecord {
    public String uuid;
    public String name;
    public String dimension;      // e.g. minecraft:overworld
    public double x, y, z;
    public float yaw, pitch;
    public long timestamp;        // epoch millis
    public boolean revived;
    public int totalExperience;   // XP points at death
    public JsonArray inventory = new JsonArray(); // [{slot:int,item:<ItemStack json>}]
}
