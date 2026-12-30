package dev.trunkline.servertest;

import static com.mojang.brigadier.arguments.BoolArgumentType.bool;
import static com.mojang.brigadier.arguments.BoolArgumentType.getBool;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.string;
import static com.mojang.brigadier.arguments.StringArgumentType.word;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.trunkline.mod.cell.Sims;
import dev.trunkline.mod.cell.web.WebApps;
import dev.trunkline.mod.fax.FaxAction;
import dev.trunkline.mod.fax.FaxPackets;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.gui.phone.page.PageAction;
import dev.trunkline.mod.gui.phone.page.PhonePagePackets;
import dev.trunkline.mod.gui.phone.page.SimAction;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Used only by scripts/server-test (journeys.py, scripts/robustness/limits.py), never shipped: what a player does
 * on the phone's pages and on a fax machine's screen, sent as the packet the
 * client would send and handled by the server's own receiver. Console only. Player and phone names are those of
 * {@code /trunklinetest player}.
 */
public final class JourneyDriver {
    private JourneyDriver() {
    }

    public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        dispatcher.register(literal("trunklinejourney")
                .requires(source -> source.hasPermission(4) && source.getEntity() == null)
                .then(literal("use").then(player().then(argument("pos", BlockPosArgument.blockPos())
                        .executes(JourneyDriver::use))))
                .then(literal("view").then(player()
                        .then(literal("sim").executes(c -> say(c,
                                Sims.get(server(c)).view(find(c), phone(c), find(c).getMainHandItem()).toString())))
                        .then(literal("apps").executes(c -> say(c,
                                WebApps.get(server(c)).view(find(c), phone(c), true).toString())))))
                .then(literal("sim").then(player()
                        .then(literal("insert").executes(c -> page(c, new PageAction.Sim(new SimAction.Insert()))))
                        .then(literal("eject").executes(c -> page(c, new PageAction.Sim(new SimAction.Eject()))))
                        .then(literal("move").executes(c -> page(c, new PageAction.Sim(new SimAction.Move()))))
                        .then(literal("activate").then(text("exchange").then(text("code").executes(c -> page(c,
                                new PageAction.Sim(new SimAction.Activate(getString(c, "exchange"),
                                        getString(c, "code"))))))))))
                .then(literal("apps").then(player()
                        .then(literal("look").then(text("page").executes(c -> apps(c,
                                new AppsAction.Look(getString(c, "page"))))))
                        .then(literal("take").then(text("host").then(argument("notify", bool()).executes(c -> apps(c,
                                new AppsAction.Take(getString(c, "host"), getBool(c, "notify")))))))
                        .then(literal("open").then(text("id").executes(c -> apps(c,
                                new AppsAction.Open(getString(c, "id"))))))
                        .then(literal("remove").then(text("id").executes(c -> apps(c,
                                new AppsAction.Remove(getString(c, "id"))))))
                        .then(literal("link").then(text("page").then(text("code").executes(c -> apps(c,
                                new AppsAction.Link(getString(c, "page"), getString(c, "code")))))))))
                // The screen of a fax machine; open it first with "use".
                .then(literal("fax").then(player()
                        .then(literal("signup").then(text("exchange").executes(c -> send(c,
                                new FaxPackets.Act(new FaxAction.SignUp(getString(c, "exchange")))))))
                        .then(literal("send").then(text("number").executes(c -> send(c,
                                new FaxPackets.Act(new FaxAction.Send(getString(c, "number"))))))))));
    }

    private static ArgumentBuilder<CommandSourceStack, ?> player() {
        return argument("name", word());
    }

    /** A word, or a quoted string; "" is an empty value. */
    private static com.mojang.brigadier.builder.RequiredArgumentBuilder<CommandSourceStack, String> text(String name) {
        return argument(name, string());
    }

    private static net.minecraft.server.MinecraftServer server(CommandContext<CommandSourceStack> context) {
        return context.getSource().getServer();
    }

    private static UUID id(String kind, String name) {
        return UUID.nameUUIDFromBytes((kind + ":" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static UUID phone(CommandContext<CommandSourceStack> context) {
        return id("phone", getString(context, "name"));
    }

    private static ServerPlayer find(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var player = server(context).getPlayerList().getPlayer(id("player", getString(context, "name")));
        if (player == null) {
            throw new com.mojang.brigadier.exceptions.SimpleCommandExceptionType(
                    Component.literal("that player is not online")).create();
        }
        return player;
    }

    private static int say(CommandContext<CommandSourceStack> context, String text) {
        context.getSource().sendSuccess(() -> Component.literal(text), false);
        return 1;
    }

    private static int send(CommandContext<CommandSourceStack> context, CustomPacketPayload packet)
            throws CommandSyntaxException {
        find(context).connection.handleCustomPayload(new ServerboundCustomPayloadPacket(packet));
        return say(context, "sent");
    }

    private static int page(CommandContext<CommandSourceStack> context, PageAction action)
            throws CommandSyntaxException {
        return send(context, new PhonePagePackets.Act(phone(context).toString(), 0, action));
    }

    private static int apps(CommandContext<CommandSourceStack> context, AppsAction action)
            throws CommandSyntaxException {
        return page(context, new PageAction.Apps(action));
    }

    /** Stands the player north of the block and right-clicks it with what is in the main hand. */
    private static int use(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var player = find(context);
        var pos = BlockPosArgument.getBlockPos(context, "pos");
        var stand = Vec3.atBottomCenterOf(pos.north());
        player.moveTo(stand.x, stand.y, stand.z, 0, 30);
        var hit = new BlockHitResult(Vec3.atCenterOf(pos).relative(Direction.NORTH, 0.5), Direction.NORTH, pos, false);
        var result = player.gameMode.useItemOn(player, player.serverLevel(), player.getMainHandItem(),
                InteractionHand.MAIN_HAND, hit);
        return say(context, "used " + result);
    }
}
