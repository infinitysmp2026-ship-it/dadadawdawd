package dev.rebirth;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.command.CommandSource;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

public final class RebirthCommand {
    private RebirthCommand() {}

    public static void register(CommandDispatcher<ServerCommandSource> dispatcher) {
        dispatcher.register(CommandManager.literal("rebirth")
                .requires(CommandManager.requirePermissionLevel(CommandManager.GAMEMASTERS_CHECK))
                .then(CommandManager.literal("start")
                        .then(CommandManager.argument("playerName", StringArgumentType.word())
                                .suggests((ctx, builder) ->
                                        CommandSource.suggestMatching(RebirthManager.STORE.names(), builder))
                                .executes(ctx -> RebirthManager.start(
                                        ctx.getSource(), StringArgumentType.getString(ctx, "playerName")))))
                .then(CommandManager.literal("reload")
                        .executes(ctx -> {
                            RebirthConfig.load();
                            ctx.getSource().sendFeedback(() -> Text.literal("Rebirth config reloaded.")
                                    .formatted(Formatting.LIGHT_PURPLE), false);
                            return 1;
                        })));
    }
}
