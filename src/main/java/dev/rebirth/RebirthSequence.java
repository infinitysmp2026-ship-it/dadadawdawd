package dev.rebirth;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.serialization.JsonOps;
import net.minecraft.block.BlockState;
import net.minecraft.block.Blocks;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ExperienceOrbEntity;
import net.minecraft.entity.ItemEntity;
import net.minecraft.entity.effect.StatusEffectInstance;
import net.minecraft.entity.effect.StatusEffects;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.network.packet.s2c.play.BlockUpdateS2CPacket;
import net.minecraft.network.packet.s2c.play.HurtAnimationS2CPacket;
import net.minecraft.network.packet.s2c.play.SubtitleS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleFadeS2CPacket;
import net.minecraft.network.packet.s2c.play.TitleS2CPacket;
import net.minecraft.particle.BlockStateParticleEffect;
import net.minecraft.particle.DustParticleEffect;
import net.minecraft.particle.ParticleEffect;
import net.minecraft.particle.ParticleTypes;
import net.minecraft.registry.Registries;
import net.minecraft.registry.RegistryKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.sound.SoundCategory;
import net.minecraft.sound.SoundEvent;
import net.minecraft.sound.SoundEvents;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * One cinematic revival. Runs on the server, tick by tick.
 * Terrain changes are packet-only (fake blocks sent to nearby clients) and are restored at the end,
 * so the real world is never modified. The revived entity is the real player (same UUID/skin/name).
 */
public class RebirthSequence {

    public static class RebirthException extends Exception {
        public RebirthException(String msg) {
            super(msg);
        }
    }

    private record Cell(BlockPos pos, double key) {}

    private static class Frag {
        String tag;
        String blockId;
        double x, y, z;
        float scale;
        double dx, dy, dz;
        float ax, ay, az;
    }

    private static int counter = 0;
    private static final ParticleEffect BLACK = new DustParticleEffect(0x120016, 1.6f);

    private final int id = ++counter;
    private final MinecraftServer server;
    private final RebirthConfig cfg = RebirthConfig.get();
    private final DeathRecord rec;
    private final UUID targetId;
    private final UUID executorId;
    private final RegistryKey<World> worldKey;
    private final ServerWorld world;
    private final Random rng = new Random();

    private final Vec3d origin;
    private final BlockPos stage;      // feet block of the revived player (safe position)
    private final Vec3d stageCenter;
    private final double hiddenY;
    private final boolean originDiffers;

    private final int p1, p2, p3, p4, total;
    private int t = 0;
    private boolean finished = false;
    private boolean prevInvulnerable, prevNoGravity;

    private final Map<BlockPos, BlockState> fake = new LinkedHashMap<>();
    private final List<BlockPos> crater = new ArrayList<>();
    private final List<BlockPos> cracks = new ArrayList<>();
    private final List<BlockState> removed = new ArrayList<>();
    private final List<Frag> frags = new ArrayList<>();
    private int crackedCount = 0;

    public RebirthSequence(MinecraftServer server, DeathRecord rec, UUID targetId, UUID executorId, ServerWorld world)
            throws RebirthException {
        this.server = server;
        this.rec = rec;
        this.targetId = targetId;
        this.executorId = executorId;
        this.world = world;
        this.worldKey = world.getRegistryKey();
        this.origin = new Vec3d(rec.x, rec.y, rec.z);

        BlockPos s = findStage(world, origin);
        if (s == null) {
            throw new RebirthException("No safe position found within 6 blocks of the death location.");
        }
        this.stage = s;
        this.stageCenter = new Vec3d(s.getX() + 0.5, s.getY(), s.getZ() + 0.5);
        this.hiddenY = s.getY() - 3.9;
        this.originDiffers = origin.squaredDistanceTo(stageCenter) > 2.25;

        total = Math.max(80, (int) Math.round(cfg.animationSeconds * 20));
        p1 = total * 28 / 100;
        p2 = total * 22 / 100;
        p3 = total * 35 / 100;
        p4 = total - p1 - p2 - p3;

        buildCells();
    }

    // ------------------------------------------------------------------ setup

    private void buildCells() {
        int r = cfg.terrainEffectRadius;
        List<Cell> list = new ArrayList<>();
        for (int dx = -r; dx <= r; dx++) {
            for (int dz = -r; dz <= r; dz++) {
                double d = Math.sqrt(dx * dx + dz * dz);
                if (d > r) continue;
                int gy = groundY(stage.getX() + dx, stage.getZ() + dz);
                if (gy == Integer.MIN_VALUE) continue;
                BlockPos p = new BlockPos(stage.getX() + dx, gy, stage.getZ() + dz);
                if (d <= 1.5) {
                    crater.add(p);
                } else if (rng.nextDouble() < 0.55) {
                    list.add(new Cell(p, d + rng.nextDouble() * 1.4));
                }
            }
        }
        list.sort(Comparator.comparingDouble(Cell::key));
        for (Cell c : list) cracks.add(c.pos());
    }

    private int groundY(int x, int z) {
        for (int y = stage.getY() + 1; y >= stage.getY() - 3; y--) {
            BlockPos p = new BlockPos(x, y, z);
            if (canFake(p) && world.getBlockState(p.up()).getCollisionShape(world, p.up()).isEmpty()) return y;
        }
        return Integer.MIN_VALUE;
    }

    private boolean canFake(BlockPos p) {
        BlockState s = world.getBlockState(p);
        return !s.isAir() && s.getFluidState().isEmpty() && s.isFullCube(world, p)
                && world.getBlockEntity(p) == null && s.getHardness(world, p) >= 0f;
    }

    private static BlockPos findStage(ServerWorld w, Vec3d pos) {
        BlockPos base = BlockPos.ofFloored(pos);
        int[] dys = {0, 1, -1, 2, -2, 3, -3, -4, -5};
        for (int r = 0; r <= 6; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue;
                    for (int dy : dys) {
                        BlockPos feet = base.add(dx, dy, dz);
                        if (isSafeFeet(w, feet)) return feet;
                    }
                }
            }
        }
        return null;
    }

    private static boolean isSafeFeet(ServerWorld w, BlockPos feet) {
        if (!w.getWorldBorder().contains(feet)) return false;
        BlockPos below = feet.down();
        BlockState bs = w.getBlockState(below);
        if (!bs.isSideSolidFullSquare(w, below, net.minecraft.util.math.Direction.UP)) return false;
        if (bs.isOf(Blocks.MAGMA_BLOCK) || bs.isOf(Blocks.CACTUS) || bs.isOf(Blocks.CAMPFIRE)
                || bs.isOf(Blocks.SOUL_CAMPFIRE)) return false;
        for (BlockPos p : new BlockPos[]{feet, feet.up()}) {
            BlockState s = w.getBlockState(p);
            if (!s.getCollisionShape(w, p).isEmpty()) return false;
            if (!s.getFluidState().isEmpty()) return false;
            if (s.isOf(Blocks.FIRE) || s.isOf(Blocks.SOUL_FIRE) || s.isOf(Blocks.CACTUS)
                    || s.isOf(Blocks.SWEET_BERRY_BUSH) || s.isOf(Blocks.WITHER_ROSE)
                    || s.isOf(Blocks.POWDER_SNOW) || s.isOf(Blocks.COBWEB) || s.isOf(Blocks.NETHER_PORTAL)
                    || s.isOf(Blocks.END_PORTAL)) return false;
        }
        return true;
    }

    // ------------------------------------------------------------------ lifecycle

    public boolean isTarget(UUID id) {
        return targetId.equals(id);
    }

    private ServerPlayerEntity getTarget() {
        return server.getPlayerManager().getPlayer(targetId);
    }

    /** Called once, right after the command is accepted. */
    public void begin() {
        ServerPlayerEntity target = getTarget();
        if (target == null) return;
        if (target.isDead()) {
            // still on the death screen: do the vanilla respawn so the dead state is cleared
            target = server.getPlayerManager().respawnPlayer(target, false, Entity.RemovalReason.KILLED);
        }
        prevInvulnerable = target.isInvulnerable();
        prevNoGravity = target.hasNoGravity();
        target.stopRiding();
        target.extinguish();
        target.setInvulnerable(true);
        target.setNoGravity(true);
        target.addStatusEffect(new StatusEffectInstance(StatusEffects.SLOWNESS, total + 60, 10, false, false, false));
        if (!cfg.skipAnimation) {
            place(target, hiddenY, rec.yaw, 0f);
        }
    }

    /** Skip-animation path: revive instantly. */
    public void finishNow() {
        ServerPlayerEntity target = getTarget();
        if (target == null) return;
        finish(target);
    }

    /** @return true when the sequence is over */
    public boolean tick() {
        if (finished) return true;
        ServerPlayerEntity target = getTarget();
        if (target == null || target.isDead() || target.isRemoved()) {
            abort("the target player left or died during the animation");
            return true;
        }

        if (t < p1) {
            phase1(target, t, p1);
        } else if (t < p1 + p2) {
            phase2(target, t - p1, p2);
        } else if (t < p1 + p2 + p3) {
            phase3(target, t - p1 - p2, p3);
        } else if (t < total) {
            phase4(target, t - p1 - p2 - p3, p4);
        } else {
            finish(target);
            return true;
        }
        t++;
        if (t % 40 == 0) resendFakes();
        return finished;
    }

    public void abort(String reason) {
        if (finished) return;
        finished = true;
        cleanupVisuals();
        ServerPlayerEntity target = getTarget();
        if (target != null) {
            releaseTarget(target);
            place(target, stage.getY(), rec.yaw, 0f);
        }
        rec.revived = false;
        RebirthManager.STORE.save();
        tellExecutor("Rebirth aborted: " + reason, Formatting.RED);
        RebirthMod.LOGGER.warn("Rebirth for {} aborted: {}", rec.name, reason);
    }

    private void finish(ServerPlayerEntity target) {
        finished = true;
        cleanupVisuals();
        releaseTarget(target);

        float yaw = faceYaw();
        target.teleport(world, stageCenter.x, stageCenter.y, stageCenter.z, Set.of(), yaw, 0f, false);
        target.setVelocity(Vec3d.ZERO);
        target.extinguish();

        if (cfg.fullHealth) {
            target.setHealth(target.getMaxHealth());
            target.getHungerManager().setFoodLevel(20);
            target.getHungerManager().setSaturationLevel(5.0f);
        }
        if (cfg.restoreInventory) restoreInventory(target);
        if (cfg.restoreExperience) restoreExperience(target);

        sound(SoundEvents.BLOCK_BEACON_ACTIVATE, stageCenter.x, stageCenter.y, stageCenter.z, 1.2f, 0.6f);
        particles(ParticleTypes.PORTAL, stageCenter.x, stageCenter.y + 1, stageCenter.z, 40, 0.5, 0.8, 0.5, 0.6);

        if (cfg.showTitle && !cfg.titleText.isEmpty()) showTitle(cfg.titleText);
        tellExecutor(rec.name + " has been reborn.", Formatting.LIGHT_PURPLE);
    }

    private void releaseTarget(ServerPlayerEntity target) {
        target.setInvulnerable(prevInvulnerable);
        target.setNoGravity(prevNoGravity);
        target.removeStatusEffect(StatusEffects.SLOWNESS);
        target.removeStatusEffect(StatusEffects.DARKNESS);
    }

    private void cleanupVisuals() {
        restoreFakes();
        killFragments();
    }

    // ------------------------------------------------------------------ phases

    /** Phase 1 - ground awakening: shaking, purple/black particles, glowing cracks, low ambience. */
    private void phase1(ServerPlayerEntity target, int lt, int len) {
        double f = lt / (double) len;
        place(target, hiddenY, rec.yaw, 0f);

        if (lt == 0) sound(SoundEvents.ENTITY_WARDEN_HEARTBEAT, stageCenter.x, stageCenter.y, stageCenter.z, 2.0f, 0.5f);
        if (lt % 18 == 0) sound(SoundEvents.ENTITY_WARDEN_HEARTBEAT, stageCenter.x, stageCenter.y, stageCenter.z, 1.6f, 0.5f + (float) f * 0.3f);
        if (lt == len / 2) sound(SoundEvents.BLOCK_SCULK_SHRIEKER_SHRIEK, stageCenter.x, stageCenter.y, stageCenter.z, 0.7f, 0.4f);

        // spreading glowing cracks (client-side fake blocks only)
        int want = (int) (f * cracks.size());
        while (crackedCount < want) {
            BlockPos p = cracks.get(crackedCount++);
            double r = rng.nextDouble();
            BlockState st = r < 0.5 ? Blocks.CRYING_OBSIDIAN.getDefaultState()
                    : r < 0.85 ? Blocks.BLACKSTONE.getDefaultState() : Blocks.POLISHED_BLACKSTONE.getDefaultState();
            setFake(p, st);
            particles(new BlockStateParticleEffect(ParticleTypes.BLOCK, world.getBlockState(p)),
                    p.getX() + 0.5, p.getY() + 1.05, p.getZ() + 0.5, 6, 0.3, 0.1, 0.3, 0.05);
        }

        // dark purple energy spreading outward
        double radius = 0.4 + f * cfg.terrainEffectRadius;
        ring(purple(1.2f), radius, stage.getY() + 0.15, 18, 0.08);
        ring(BLACK, radius * 0.8, stage.getY() + 0.1, 12, 0.08);

        // particles rising from the ground
        for (int i = 0; i < 3; i++) {
            double a = rng.nextDouble() * Math.PI * 2;
            double d = rng.nextDouble() * radius;
            double px = stageCenter.x + Math.cos(a) * d;
            double pz = stageCenter.z + Math.sin(a) * d;
            particles(purple(1.0f), px, stage.getY() + 0.1, pz, 2, 0.1, 0.4, 0.1, 0.02);
            particles(BLACK, px, stage.getY() + 0.1, pz, 1, 0.1, 0.3, 0.1, 0.02);
        }
        particles(ParticleTypes.PORTAL, stageCenter.x, stage.getY() + 0.5, stageCenter.z, 4, 0.6, 0.3, 0.6, 0.3);
        if (originDiffers) {
            particles(ParticleTypes.PORTAL, origin.x, origin.y + 0.5, origin.z, 6, 0.4, 0.5, 0.4, 0.4);
            particles(purple(1.2f), origin.x, origin.y + 0.2, origin.z, 4, 0.3, 0.4, 0.3, 0.02);
        }
        if (lt % 4 == 0) shake(16);
    }

    /** Phase 2 - ground break: crater, flying fragments, smoke, purple energy. */
    private void phase2(ServerPlayerEntity target, int lt, int len) {
        place(target, hiddenY, rec.yaw, 0f);

        if (lt == 0) {
            breakCrater();
            spawnFragments();
            sound(SoundEvents.BLOCK_ROOTED_DIRT_BREAK, stageCenter.x, stageCenter.y, stageCenter.z, 2.0f, 0.5f);
            sound(SoundEvents.BLOCK_SCULK_SHRIEKER_SHRIEK, stageCenter.x, stageCenter.y, stageCenter.z, 1.0f, 0.5f);
            BlockState dirt = removed.isEmpty() ? Blocks.DIRT.getDefaultState() : removed.get(0);
            particles(new BlockStateParticleEffect(ParticleTypes.BLOCK, dirt),
                    stageCenter.x, stage.getY() + 0.3, stageCenter.z, 70, 0.8, 0.3, 0.8, 0.25);
            particles(ParticleTypes.LARGE_SMOKE, stageCenter.x, stage.getY() + 0.3, stageCenter.z, 40, 0.6, 0.4, 0.6, 0.08);
            particles(ParticleTypes.REVERSE_PORTAL, stageCenter.x, stage.getY() + 0.5, stageCenter.z, 60, 0.5, 0.6, 0.5, 0.2);
            if (cfg.cameraEffects) {
                for (ServerPlayerEntity v : viewers(24)) {
                    v.addStatusEffect(new StatusEffectInstance(StatusEffects.DARKNESS, 80, 0, false, false, false));
                }
            }
        }
        if (lt == 4) riseFragments();
        if (lt % 3 == 0) {
            sound(SoundEvents.BLOCK_ROOTED_DIRT_BREAK, stageCenter.x, stageCenter.y, stageCenter.z, 0.8f, 0.6f);
        }

        // purple energy erupting from the crater + dark smoke
        particles(purple(1.5f), stageCenter.x, stage.getY() + 0.2, stageCenter.z, 6, 0.3, 0.1, 0.3, 0.12);
        particles(ParticleTypes.LARGE_SMOKE, stageCenter.x, stage.getY() + 0.3, stageCenter.z, 2, 0.4, 0.1, 0.4, 0.03);
        particles(BLACK, stageCenter.x, stage.getY() + 0.3, stageCenter.z, 3, 0.4, 0.2, 0.4, 0.06);
        particles(ParticleTypes.WITCH, stageCenter.x, stage.getY() + 0.5, stageCenter.z, 3, 0.5, 0.3, 0.5, 0.02);
        particles(ParticleTypes.SOUL_FIRE_FLAME, stageCenter.x, stage.getY() + 0.2, stageCenter.z, 1, 0.3, 0.05, 0.3, 0.05);

        // energy wave
        if (lt % 10 == 0) {
            double f = lt / (double) len;
            ring(purple(1.6f), 0.8 + f * cfg.terrainEffectRadius, stage.getY() + 0.2, 24, 0.05);
        }
        if (lt % 3 == 0) shake(18);
    }

    /** Phase 3 - emergence: the real player rises smoothly out of the crater. */
    private void phase3(ServerPlayerEntity target, int lt, int len) {
        double f = (lt + 1) / (double) len;
        double e = f * f * (3 - 2 * f); // smoothstep
        double y = hiddenY + (stage.getY() - hiddenY) * e;
        float yaw = rec.yaw + 360f * (float) e;
        float pitch = (float) (35.0 * (1.0 - e));
        place(target, y, yaw, pitch);

        if (lt == 0) {
            sound(SoundEvents.ENTITY_WARDEN_EMERGE, stageCenter.x, stageCenter.y, stageCenter.z, 2.0f, 0.7f);
            hoverFragments(len);
        }
        if (lt % 15 == 0) sound(SoundEvents.ENTITY_WARDEN_HEARTBEAT, stageCenter.x, stageCenter.y, stageCenter.z, 1.5f, 0.6f);

        // aura around the body
        double ang = lt * 0.55;
        for (int k = 0; k < 3; k++) {
            double a = ang + k * 2.094;
            double py = y + 0.2 + ((lt * 3 + k * 7) % 20) / 20.0 * 1.6;
            particles(purple(1.3f), stageCenter.x + Math.cos(a) * 0.75, py, stageCenter.z + Math.sin(a) * 0.75,
                    1, 0.02, 0.02, 0.02, 0);
        }
        particles(ParticleTypes.LARGE_SMOKE, stageCenter.x, stage.getY() + 0.2, stageCenter.z, 2, 0.4, 0.1, 0.4, 0.02);
        particles(BLACK, stageCenter.x, y + 1.0, stageCenter.z, 3, 0.4, 0.7, 0.4, 0.02);
        particles(ParticleTypes.PORTAL, stageCenter.x, y + 1.0, stageCenter.z, 6, 0.4, 0.8, 0.4, 0.4);
        particles(ParticleTypes.SOUL_FIRE_FLAME, stageCenter.x, y + 0.5, stageCenter.z, 1, 0.3, 0.5, 0.3, 0.02);
        BlockState dirt = removed.isEmpty() ? Blocks.DIRT.getDefaultState() : removed.get(rng.nextInt(removed.size()));
        particles(new BlockStateParticleEffect(ParticleTypes.BLOCK, dirt), stageCenter.x, stage.getY() + 0.2,
                stageCenter.z, 3, 0.5, 0.1, 0.5, 0.15);
        if (lt % 5 == 0) shake(12);
    }

    /** Phase 4 - awakening: stands, turns to the executor, energy wave expands, aura fades. */
    private void phase4(ServerPlayerEntity target, int lt, int len) {
        double f = (lt + 1) / (double) len;
        float yaw = MathHelper.lerpAngleDegrees((float) f, rec.yaw, faceYaw());
        float pitch = (float) (20.0 * (1.0 - f));
        place(target, stage.getY(), yaw, pitch);

        if (lt == 0) {
            sound(SoundEvents.BLOCK_BEACON_ACTIVATE, stageCenter.x, stageCenter.y, stageCenter.z, 1.5f, 0.5f);
            sound(SoundEvents.BLOCK_RESPAWN_ANCHOR_SET_SPAWN, stageCenter.x, stageCenter.y, stageCenter.z, 1.5f, 0.6f);
            dropFragments();
            shake(20);
            particles(purple(2.0f), stageCenter.x, stage.getY() + 1.0, stageCenter.z, 50, 0.6, 0.9, 0.6, 0.15);
        }

        float size = (float) (1.8 * (1.0 - f) + 0.4); // aura fades
        double wave = 0.6 + f * (cfg.terrainEffectRadius + 1.5);
        ring(new DustParticleEffect(cfg.colorInt(), size), wave, stage.getY() + 0.15, 30, 0.04);
        ring(new DustParticleEffect(cfg.colorInt(), size), wave * 0.7, stage.getY() + 1.0, 22, 0.04);
        particles(ParticleTypes.PORTAL, stageCenter.x, stage.getY() + 1.0, stageCenter.z,
                (int) (10 * (1.0 - f)) + 1, 0.4, 0.8, 0.4, 0.3);
        particles(new DustParticleEffect(cfg.colorInt(), size), stageCenter.x, stage.getY() + 1.0, stageCenter.z,
                (int) (8 * (1.0 - f)) + 1, 0.35, 0.8, 0.35, 0.01);
        if (lt == len / 2) restoreFakes(); // the ground closes up again
    }

    // ------------------------------------------------------------------ crater, fake blocks, fragments

    private void breakCrater() {
        for (BlockPos p : crater) {
            removed.add(world.getBlockState(p));
            setFake(p, Blocks.AIR.getDefaultState());
            cracks.remove(p);
        }
        BlockPos c = stage.down();
        for (int k = 1; k <= 1; k++) {
            BlockPos p = c.down(k);
            if (canFake(p)) setFake(p, Blocks.AIR.getDefaultState());
        }
    }

    private void setFake(BlockPos p, BlockState s) {
        BlockPos ip = p.toImmutable();
        fake.put(ip, s);
        sendBlock(ip, s);
    }

    private void sendBlock(BlockPos p, BlockState s) {
        BlockUpdateS2CPacket pkt = new BlockUpdateS2CPacket(p, s);
        for (ServerPlayerEntity pl : world.getPlayers()) {
            if (pl.squaredDistanceTo(stageCenter) < 128 * 128) pl.networkHandler.sendPacket(pkt);
        }
    }

    private void resendFakes() {
        for (Map.Entry<BlockPos, BlockState> e : fake.entrySet()) sendBlock(e.getKey(), e.getValue());
    }

    private void restoreFakes() {
        for (BlockPos p : fake.keySet()) sendBlock(p, world.getBlockState(p)); // real state from the world
        fake.clear();
    }

    private void spawnFragments() {
        int n = Math.max(6, (int) Math.round(12 * Math.max(0.3, cfg.particleIntensity)));
        for (int i = 0; i < n; i++) {
            Frag f = new Frag();
            BlockState st = removed.isEmpty() ? Blocks.DIRT.getDefaultState() : removed.get(rng.nextInt(removed.size()));
            f.blockId = Registries.BLOCK.getId(st.getBlock()).toString();
            f.tag = "rebirth_fx_" + id + "_" + i;
            f.x = stageCenter.x + (rng.nextDouble() - 0.5) * 2.4;
            f.y = stage.getY() + 0.1;
            f.z = stageCenter.z + (rng.nextDouble() - 0.5) * 2.4;
            f.scale = 0.4f + rng.nextFloat() * 0.4f;
            f.dx = (rng.nextDouble() - 0.5) * 2.8;
            f.dy = 1.6 + rng.nextDouble() * 2.4;
            f.dz = (rng.nextDouble() - 0.5) * 2.8;
            double ax = rng.nextDouble() - 0.5, ay = rng.nextDouble() - 0.5, az = rng.nextDouble() - 0.5;
            double len = Math.max(0.001, Math.sqrt(ax * ax + ay * ay + az * az));
            f.ax = (float) (ax / len);
            f.ay = (float) (ay / len);
            f.az = (float) (az / len);
            frags.add(f);
            double h = f.scale / 2.0;
            cmd(String.format(Locale.ROOT,
                    "summon minecraft:block_display %.3f %.3f %.3f {block_state:{Name:\"%s\"},"
                            + "Tags:[\"rebirth_fx\",\"rebirth_seq_%d\",\"%s\"],interpolation_duration:20,"
                            + "transformation:{left_rotation:[0f,0f,0f,1f],right_rotation:[0f,0f,0f,1f],"
                            + "scale:[%.3ff,%.3ff,%.3ff],translation:[%.3ff,%.3ff,%.3ff]}}",
                    f.x, f.y, f.z, f.blockId, id, f.tag,
                    (double) f.scale, (double) f.scale, (double) f.scale, -h, -h, -h));
        }
    }

    private void riseFragments() {
        for (Frag f : frags) mergeFrag(f, f.dx, f.dy, f.dz, f.scale, 2.5, 40);
    }

    private void hoverFragments(int dur) {
        for (Frag f : frags) mergeFrag(f, f.dx * 0.8, f.dy + 0.7, f.dz * 0.8, f.scale, 6.0, Math.max(20, dur));
    }

    private void dropFragments() {
        for (Frag f : frags) mergeFrag(f, f.dx * 0.4, -0.2, f.dz * 0.4, f.scale * 0.8f, 8.0, 22);
    }

    private void killFragments() {
        if (frags.isEmpty()) return;
        cmd("kill @e[type=minecraft:block_display,tag=rebirth_seq_" + id + "]");
        frags.clear();
    }

    private void mergeFrag(Frag f, double dx, double dy, double dz, float scale, double angle, int dur) {
        double h = scale / 2.0;
        double s = Math.sin(angle / 2), c = Math.cos(angle / 2);
        cmd(String.format(Locale.ROOT,
                "data merge entity @e[type=minecraft:block_display,tag=%s,limit=1] "
                        + "{start_interpolation:0,interpolation_duration:%d,transformation:{"
                        + "left_rotation:[%.4ff,%.4ff,%.4ff,%.4ff],right_rotation:[0f,0f,0f,1f],"
                        + "scale:[%.3ff,%.3ff,%.3ff],translation:[%.4ff,%.4ff,%.4ff]}}",
                f.tag, dur, f.ax * s, f.ay * s, f.az * s, c,
                (double) scale, (double) scale, (double) scale, -h + dx, -h + dy, -h + dz));
    }

    private void cmd(String command) {
        try {
            server.getCommandManager().executeWithPrefix(server.getCommandSource().withSilent(),
                    "execute in " + worldKey.getValue() + " run " + command);
        } catch (Exception e) {
            RebirthMod.LOGGER.warn("Rebirth fx command failed: {}", command, e);
        }
    }

    // ------------------------------------------------------------------ helpers

    private void place(ServerPlayerEntity p, double y, float yaw, float pitch) {
        p.teleport(world, stageCenter.x, y, stageCenter.z, Set.of(), yaw, pitch, false);
        p.setVelocity(Vec3d.ZERO);
    }

    private float faceYaw() {
        ServerPlayerEntity ex = executorId == null ? null : server.getPlayerManager().getPlayer(executorId);
        if (ex == null || ex.getEntityWorld() != world) return rec.yaw;
        double dx = ex.getX() - stageCenter.x;
        double dz = ex.getZ() - stageCenter.z;
        return (float) (Math.atan2(dz, dx) * 180.0 / Math.PI) - 90f;
    }

    private ParticleEffect purple(float size) {
        return new DustParticleEffect(cfg.colorInt(), size);
    }

    private int scaled(int n) {
        if (n <= 0 || cfg.particleIntensity <= 0) return 0;
        return Math.max(1, (int) Math.round(n * cfg.particleIntensity));
    }

    private void particles(ParticleEffect e, double x, double y, double z, int n,
                           double dx, double dy, double dz, double speed) {
        int c = scaled(n);
        if (c > 0) world.spawnParticles(e, x, y, z, c, dx, dy, dz, speed);
    }

    private void ring(ParticleEffect e, double radius, double y, int points, double jitter) {
        int c = scaled(points);
        for (int i = 0; i < c; i++) {
            double a = Math.PI * 2 * i / c;
            world.spawnParticles(e, stageCenter.x + Math.cos(a) * radius, y, stageCenter.z + Math.sin(a) * radius,
                    1, jitter, 0.05, jitter, 0);
        }
    }

    private void sound(SoundEvent s, double x, double y, double z, float vol, float pitch) {
        float v = (float) (vol * cfg.soundVolume);
        if (v <= 0f) return;
        world.playSound(null, x, y, z, s, SoundCategory.AMBIENT, v, pitch);
    }

    private List<ServerPlayerEntity> viewers(double radius) {
        List<ServerPlayerEntity> out = new ArrayList<>();
        for (ServerPlayerEntity p : world.getPlayers()) {
            if (p.squaredDistanceTo(stageCenter) <= radius * radius) out.add(p);
        }
        return out;
    }

    /** Camera shake: vanilla hurt-tilt animation (no damage), sent to nearby players. */
    private void shake(double radius) {
        if (!cfg.cameraEffects) return;
        for (ServerPlayerEntity v : viewers(radius)) {
            v.networkHandler.sendPacket(new HurtAnimationS2CPacket(v.getId(), rng.nextFloat() * 360f));
        }
    }

    private void showTitle(String text) {
        Text sub = Text.literal(text).formatted(Formatting.DARK_PURPLE, Formatting.BOLD);
        for (ServerPlayerEntity v : viewers(64)) {
            v.networkHandler.sendPacket(new TitleFadeS2CPacket(10, 70, 20));
            v.networkHandler.sendPacket(new SubtitleS2CPacket(sub));
            v.networkHandler.sendPacket(new TitleS2CPacket(Text.empty()));
        }
    }

    private void tellExecutor(String msg, Formatting color) {
        ServerPlayerEntity ex = executorId == null ? null : server.getPlayerManager().getPlayer(executorId);
        if (ex != null) ex.sendMessage(Text.literal(msg).formatted(color), false);
    }

    // ------------------------------------------------------------------ inventory / xp restoration

    private void restoreInventory(ServerPlayerEntity p) {
        var ops = server.getRegistryManager().getOps(JsonOps.INSTANCE);
        PlayerInventory inv = p.getInventory();
        Set<Item> items = new HashSet<>();
        for (JsonElement el : rec.inventory) {
            JsonObject o = el.getAsJsonObject();
            int slot = o.get("slot").getAsInt();
            ItemStack st = ItemStack.CODEC.parse(ops, o.get("item")).result().orElse(ItemStack.EMPTY);
            if (st.isEmpty() || slot < 0 || slot >= inv.size()) continue;
            items.add(st.getItem());
            if (inv.getStack(slot).isEmpty()) inv.setStack(slot, st); // never overwrite what they already carry
        }
        if (cfg.clearDroppedItemsOnRestore && !items.isEmpty()) {
            Box box = new Box(rec.x - 8, rec.y - 8, rec.z - 8, rec.x + 8, rec.y + 8, rec.z + 8);
            for (ItemEntity ie : world.getEntitiesByClass(ItemEntity.class, box, e -> items.contains(e.getStack().getItem()))) {
                ie.discard();
            }
        }
    }

    private void restoreExperience(ServerPlayerEntity p) {
        int missing = rec.totalExperience - p.totalExperience;
        if (missing > 0) p.addExperience(missing);
        if (cfg.clearDroppedItemsOnRestore) {
            Box box = new Box(rec.x - 8, rec.y - 8, rec.z - 8, rec.x + 8, rec.y + 8, rec.z + 8);
            for (ExperienceOrbEntity orb : world.getEntitiesByClass(ExperienceOrbEntity.class, box, e -> true)) {
                orb.discard();
            }
        }
    }
}
