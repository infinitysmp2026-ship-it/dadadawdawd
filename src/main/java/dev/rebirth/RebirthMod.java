package dev.rebirth;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class RebirthMod implements ModInitializer {
    public static final String MOD_ID = "rebirth";
    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize() {
        RebirthConfig.load();
        RebirthManager.init();
        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) ->
                RebirthCommand.register(dispatcher));
        LOGGER.info("Rebirth Mod loaded.");
    }
}
