package dev.rebirth;

import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.registry.RegistryKey;
import net.minecraft.registry.RegistryKeys;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.Identifier;
import net.minecraft.world.World;

import java.util.UUID;

/** Global state: death store, the single active sequence, event wiring and command logic. */
public final class RebirthManager {
    public static final DeathStore STORE = new DeathStore();
    private static RebirthSequence active;

    private RebirthManager() {}

    public static void init() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            STORE.load(server);
            for (ServerWorld w : server.getWorlds()) {
                // remove orphaned display entities left behind by a crash mid-animation
                try {
                    server.getCommandManager().executeWithPrefix(server.getCommandSource().withSilent(),
                            "execute in " + w.getRegistryKey().getValue()
                                    + " run kill @e[type=minecraft:block_display,tag=rebirth_fx]");
                } catch (Exception ignored) {
                }
            }
        });

        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            if (active != null) {
                active.abort("the server is stopping");
                active = null;
            }
            STORE.save();
        });

        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (active == null) return;
            try {
                if (active.tick()) active = null;
            } catch (Throwable t) {
                RebirthMod.LOGGER.error("Rebirth sequence crashed, aborting", t);
                try {
                    active.abort("internal error (see server log)");
                } catch (Throwable ignored) {
                }
                active = null;
            }
        });

        // Snapshot the player right before they die (inventory/xp are still intact here).
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> {
            if (entity instanceof ServerPlayerEntity p) STORE.record(p);
            return true;
        });

        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            if (active != null && active.isTarget(handler.getPlayer().getUuid())) {
                active.abort("the player disconnected - run the command again when they are back");
                active = null;
            }
        });
    }

    private static int error(ServerCommandSource src, String msg) {
        src.sendError(Text.literal(msg));
        return 0;
    }

    public static int start(ServerCommandSource src, String name) {
        MinecraftServer server = src.getServer();

        if (!name.matches("[A-Za-z0-9_]{1,16}")) {
            return error(src, "'" + name + "' is not a valid Minecraft username.");
        }
        if (active != null) {
            return error(src, "Another rebirth animation is already running. Wait for it to finish.");
        }

        ServerPlayerEntity online = server.getPlayerManager().getPlayer(name);
        DeathRecord rec = STORE.byName(name);

        if (rec == null) {
            if (online != null) {
                return error(src, online.getNameForScoreboard() + " has never died (no death record exists).");
            }
            return error(src, "No death record for '" + name + "'. The name is unknown, or that player has never died.");
        }
        if (rec.revived) {
            return error(src, rec.name + " has already been revived for their latest death.");
        }
        if (rec.dimension == null || rec.uuid == null || !Double.isFinite(rec.x) || !Double.isFinite(rec.y)
                || !Double.isFinite(rec.z)) {
            return error(src, "The death record of " + rec.name + " is invalid.");
        }
        int expiry = RebirthConfig.get().recordExpiryMinutes;
        if (expiry > 0 && System.currentTimeMillis() - rec.timestamp > expiry * 60_000L) {
            return error(src, "The death record of " + rec.name + " is too old (limit: " + expiry + " minutes).");
        }

        Identifier dimId = Identifier.tryParse(rec.dimension);
        ServerWorld world = dimId == null ? null
                : server.getWorld(RegistryKey.of(RegistryKeys.WORLD, dimId));
        if (world == null) {
            return error(src, "The dimension of the death (" + rec.dimension + ") is not available on this server.");
        }

        if (online == null) {
            return error(src, rec.name + " is offline. Their death record is saved - run this again when they are online.");
        }

        ServerPlayerEntity executor = src.getPlayer();
        UUID executorId = executor == null ? null : executor.getUuid();

        RebirthSequence seq;
        try {
            seq = new RebirthSequence(server, rec, online.getUuid(), executorId, world);
        } catch (RebirthSequence.RebirthException e) {
            return error(src, e.getMessage());
        }

        rec.revived = true; // blocks duplicate requests; reverted if the sequence aborts
        STORE.save();
        active = seq;
        src.sendFeedback(() -> Text.literal("Rebirth started for " + rec.name + " at "
                + (int) rec.x + ", " + (int) rec.y + ", " + (int) rec.z + " (" + rec.dimension + ").")
                .formatted(Formatting.LIGHT_PURPLE), true);

        seq.begin();
        if (RebirthConfig.get().skipAnimation) {
            seq.finishNow();
            active = null;
        }
        return 1;
    }
}
