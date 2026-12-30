package dev.trunkline.demo;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.net.NetworkService;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * {@code /trunkline demo build|remove|status}: the demonstration town which scripts/ build on their own servers.
 * Test-only code, registered by the server-test helper mod and never shipped.
 */
public final class DemoCommand {
    private DemoCommand() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(Commands.literal("trunkline")
                .then(Commands.literal("demo").requires(source -> source.hasPermission(2))
                        .then(Commands.literal("build")
                                .executes(c -> build(c,
                                        // Beside the player, so that nobody stands inside it.
                                        c.getSource().getPlayerOrException().blockPosition().offset(3, 0, 2)))
                                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                        .executes(c -> build(c, BlockPosArgument.getBlockPos(c, "pos")))))
                        .then(Commands.literal("remove").executes(DemoCommand::remove))
                        .then(Commands.literal("status").executes(DemoCommand::status))));
    }

    private static void say(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text), false);
    }

    private static int build(CommandContext<CommandSourceStack> context, BlockPos origin)
            throws CommandSyntaxException {
        var demo = new DemoManager(NetworkService.current());
        var source = context.getSource();
        try {
            demo.build(source.getLevel(), origin);
        } catch (DemoManager.DemoException | NetException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
        say(source, "Demo built at " + origin.toShortString() + " with " + demo.northDomain() + " and "
                + demo.southDomain() + ". Allow a minute for setup, then run /trunkline demo status.");
        return 1;
    }

    private static int remove(CommandContext<CommandSourceStack> context) {
        var demo = new DemoManager(NetworkService.current());
        var source = context.getSource();
        try {
            var removal = demo.remove();
            say(source, "Removed " + removal.removed() + " blocks and " + removal.domains().size()
                    + " domains. Kept the disks for computers " + removal.computers() + ".");
            for (var pos : removal.kept()) say(source, "Kept the block at " + pos.toShortString() + " because it changed.");
        } catch (DemoManager.DemoException | NetException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
        return 1;
    }

    /** Succeeds (result 1) only when everything of the demonstration is working. */
    private static int status(CommandContext<CommandSourceStack> context) {
        var demo = new DemoManager(NetworkService.current());
        var source = context.getSource();
        if (!demo.built()) {
            source.sendFailure(Component.literal("No demo found."));
            return 0;
        }
        var lines = demo.status();
        long failing = lines.stream().filter(line -> !line.ok()).count();
        say(source, "Demo checks passed: " + (lines.size() - failing) + " of " + lines.size() + ".");
        for (var line : lines) {
            source.sendSuccess(() -> Component.translatable(line.ok() ? "diag.trunkline.ok" : "diag.trunkline.fail",
                    line.name(), line.detail()).withStyle(line.ok() ? ChatFormatting.GREEN : ChatFormatting.RED), false);
        }
        return failing == 0 ? 1 : 0;
    }
}
