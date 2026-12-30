package dev.trunkline.servertest;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.demo.DemoCommand;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;

/**
 * Used only by scripts/server-test, on its own throwaway server, and never shipped. A dedicated server test has
 * no human to press Answer, so {@code /trunklinetest answer <phone block>} (console only) does what the press
 * would do to the telephone itself. No voice is picked up and no audio is involved. {@link CellDriver} does the
 * same for cellphones and the router screen.
 */
public final class ServerTestMod {
    /** How a loader is told which payloads a stand-in player takes. Returns the loader's name, or what failed. */
    public interface ChannelAnnouncer {
        String announce(ServerPlayer player, Connection connection, List<ResourceLocation> ids)
                throws ReflectiveOperationException;
    }

    private static ChannelAnnouncer announcer = (player, connection, ids) -> "failed: no loader hook";

    /** Each loader sets this when its helper mod starts. */
    public static void announceWith(ChannelAnnouncer hook) {
        announcer = hook;
    }

    static String announce(ServerPlayer player, Connection connection, List<ResourceLocation> ids)
            throws ReflectiveOperationException {
        return announcer.announce(player, connection, ids);
    }

    /** Each loader calls this when the server collects its commands. */
    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        JourneyDriver.register(dispatcher);
        DemoCommand.register(dispatcher);
        dispatcher.register(
                Commands.literal("trunklinetest").requires(source -> source.hasPermission(4) && source.getEntity() == null)
                        .then(Commands.literal("answer").then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(ServerTestMod::answer)))
                        .then(Commands.literal("calls").executes(ServerTestMod::calls))
                        .then(Commands.literal("password").then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("password", StringArgumentType.word())
                                        .executes(ServerTestMod::password))))
                        .then(CellDriver.player()).then(CellDriver.cell()).then(CellDriver.router()).then(FaxDriver.fax()).then(LoadDriver.load()));
    }

    private static int answer(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var phones = NetworkService.current().engine().phones();
        var pos = BlockPosArgument.getBlockPos(context, "pos");
        int host = phones.hostId(Positions.node(context.getSource().getLevel(), pos));
        var status = phones.status(host);
        if (status.state() != PhoneState.RINGING_IN || !phones.answer(host, status.callId())) {
            context.getSource().sendFailure(Component.literal("not ringing: " + status.state().code()));
            return 0;
        }
        context.getSource().sendSuccess(() -> Component.literal("answered " + status.callId()), false);
        return 1;
    }

    /** What the owner types on a device's screen, so that programs which know it may change the device. */
    private static int password(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var pos = Positions.node(context.getSource().getLevel(), BlockPosArgument.getBlockPos(context, "pos"));
        NetworkService.current().engine().setDevicePassword(pos,
                StringArgumentType.getString(context, "password").getBytes(StandardCharsets.UTF_8));
        context.getSource().sendSuccess(() -> Component.literal("password set"), false);
        return 1;
    }

    private static int calls(CommandContext<CommandSourceStack> context) {
        var calls = NetworkService.current().engine().phones().activeCalls();
        var text = new StringBuilder("calls=" + calls.size());
        for (var call : calls) {
            text.append(" [").append(call.first().hostId()).append(" consented=").append(call.first().consented())
                    .append(", ").append(call.second().hostId()).append(" consented=")
                    .append(call.second().consented()).append(']');
        }
        context.getSource().sendSuccess(() -> Component.literal(text.toString()), false);
        return 1;
    }
}
