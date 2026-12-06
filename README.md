# Rebirth Mod (Fabric, Minecraft Java 1.21.11)

`/rebirth start <playerName>` plays a cinematic resurrection at the exact spot where that player died.
The revived player is the REAL player (same UUID, name, skin) - no NPC, no fake player.

## Build (Windows / Mac / Linux)
1. Install JDK 21.
2. Easiest: open this folder in IntelliJ IDEA (Gradle imports automatically), then run the Gradle task `build`.
   Or in a terminal inside this folder: `gradle wrapper --gradle-version 9.2.1` (once), then
   `./gradlew build` (Windows: `gradlew.bat build`).
3. The jar is `build/libs/rebirth-mod-1.0.0.jar`  (ignore `-sources.jar`).
4. Put the jar in `mods/` together with Fabric API (for 1.21.11) and Fabric Loader 0.18.1+.

If Gradle says a version does not exist, copy the newest numbers for 1.21.11 from
https://fabricmc.net/develop/ into `gradle.properties`.

## Use
- Needs operator (permission level 2). The target player must be ONLINE (a death record is kept for offline players
  and the command tells you to retry when they join).
- If the target is still on the death screen, the mod performs the vanilla respawn for them first.
- `/rebirth reload` reloads `config/rebirth.json`.
- Death records: `<world>/rebirth_deaths.json` (persistent, latest death per player).

## How the effects work
Everything is server-side and works with vanilla clients (no client mod needed):
- Terrain changes (glowing cracks, crater) are fake block packets only. The real world is never modified and the
  fake blocks are restored at the end (also on abort/stop).
- Flying dirt fragments are temporary `block_display` entities, removed at the end (and on next server start if a crash left any).
- The player is moved smoothly (every tick) from under the ground up to the surface, then turns to face you.
- Camera effects = Darkness pulses + vanilla hurt-tilt shake for players within ~20 blocks.
- If the death spot is unsafe, the nearest safe spot (within 6 blocks) is used for the emergence; the first phase
  particles still start at the original death location.

## config/rebirth.json
animationSeconds, particleIntensity, auraColor, soundVolume, terrainEffectRadius, restoreInventory,
clearDroppedItemsOnRestore, restoreExperience, fullHealth, showTitle, titleText, cameraEffects,
skipAnimation, recordExpiryMinutes.

Note: restoreInventory gives back the items from the moment of death into EMPTY slots only; with
clearDroppedItemsOnRestore=true the dropped item entities within 8 blocks are removed to avoid duplicates.

## If the build shows compile errors
This source was written without being able to compile it. 1.21.11 is a heavily changed version, so the most
likely spots are: `getEntityWorld()`, `PlayerManager.respawnPlayer(...)`, `CommandManager.GAMEMASTERS_CHECK`,
`new DustParticleEffect(int, float)`, `ServerPlayerEntity.teleport(...)` and `HurtAnimationS2CPacket`.
Send the exact error lines and each one is a one-line fix.
