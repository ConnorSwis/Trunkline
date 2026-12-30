package dev.trunkline.servertest;

import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.trunkline.mod.fax.FaxAction;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.fax.FaxMenu;
import dev.trunkline.mod.fax.FaxPackets;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Stands in for the fax machine's screen. {@code send} makes a player of {@link CellDriver} use the machine, which
 * opens its menu, and then sends the packet a client would send, so the loader's menu hook and receiver and the
 * server's checks are the real ones. What a client draws is not covered.
 */
final class FaxDriver {
    private FaxDriver() {
    }

    static ArgumentBuilder<CommandSourceStack, ?> fax() {
        return literal("fax").then(argument("pos", BlockPosArgument.blockPos())
                .then(literal("address").executes(FaxDriver::address))
                .then(literal("send").then(argument("name", com.mojang.brigadier.arguments.StringArgumentType.word())
                        .then(argument("to", greedyString()).executes(FaxDriver::send)))));
    }

    private static int address(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var pos = BlockPosArgument.getBlockPos(context, "pos");
        var host = NetworkService.current().engine()
                .builtinHost(Positions.node(context.getSource().getLevel(), pos));
        var address = host == null || host.interfaces().isEmpty() ? null : host.interfaces().getFirst().address();
        var text = address == null ? "no address" : "address=" + address.address();
        context.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int send(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var pos = BlockPosArgument.getBlockPos(context, "pos");
        var name = getString(context, "name");
        var player = source.getServer().getPlayerList().getPlayerByName(name);
        if (player == null || !(source.getLevel().getBlockEntity(pos) instanceof FaxBlockEntity)) {
            source.sendFailure(Component.literal("no such player or fax machine"));
            return 0;
        }
        // What a right click does: the block opens its screen through the loader's menu hook.
        var hit = new BlockHitResult(Vec3.atCenterOf(pos), Direction.UP, pos, false);
        player.gameMode.useItemOn(player, player.serverLevel(), player.getMainHandItem(), InteractionHand.MAIN_HAND, hit);
        if (!(player.containerMenu instanceof FaxMenu)) {
            source.sendFailure(Component.literal("the fax machine's screen did not open"));
            return 0;
        }
        player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(
                new FaxPackets.Act(new FaxAction.Send(getString(context, "to")))));
        source.sendSuccess(() -> Component.literal("sent"), false);
        return 1;
    }
}
