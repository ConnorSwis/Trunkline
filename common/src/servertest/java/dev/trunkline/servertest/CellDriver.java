package dev.trunkline.servertest;

import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.arguments.StringArgumentType.string;
import static com.mojang.brigadier.arguments.StringArgumentType.word;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.trunkline.core.service.CustomerBook.Change;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.router.Router;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.web.WebPage;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.mod.gui.phone.PhoneScreens;
import dev.trunkline.mod.gui.phone.PhoneView;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.UUID;
import java.util.function.Function;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * Stands in for what a player would do with a cellphone and on the router screen, which need a game client.
 * The player is a server player without a client; everything after that is the real {@link CellService} and
 * router, refusals included.
 */
final class CellDriver {
    private CellDriver() {
    }

    private static final java.util.Map<UUID, Connection> CONNECTIONS = new java.util.HashMap<>();

    static ArgumentBuilder<CommandSourceStack, ?> player() {
        return literal("player").then(argument("name", word())
                .then(literal("join").then(argument("pos", BlockPosArgument.blockPos()).executes(c -> run(c, x -> join(c)))))
                .then(literal("leave").executes(c -> run(c, x -> {
                    // As a connection which closes: only that way do the loaders forget the player and tell mods.
                    var connection = CONNECTIONS.remove(find(c).getUUID());
                    connection.disconnect(Component.literal("left"));
                    connection.handleDisconnection();
                    return "left";
                }))));
    }

    static ArgumentBuilder<CommandSourceStack, ?> cell() {
        return literal("cell").then(argument("name", word())
                // What a player does with the phone in hand: right click it, then clicks on its screen, each sent
                // as the packet the client would send and handled by the server's own receiver.
                .then(literal("use").executes(c -> run(c, x -> use(c))))
                .then(literal("screen").executes(c -> run(c, x -> screen(c))))
                .then(literal("watch").then(argument("app", word()).executes(c -> run(c, x -> act(c,
                        new PhoneAction.Watch(getString(c, "app"), ""))))
                        .then(argument("peer", greedyString()).executes(c -> run(c, x -> act(c,
                                new PhoneAction.Watch(getString(c, "app"), getString(c, "peer"))))))))
                .then(literal("open").then(argument("url", greedyString()).executes(c -> run(c, x -> act(c,
                        new PhoneAction.Navigate(getString(c, "url")))))))
                .then(literal("reload").executes(c -> run(c, x -> act(c, new PhoneAction.Reload()))))
                .then(literal("click").then(argument("text", greedyString()).executes(c -> run(c, x -> click(c)))))
                .then(literal("form").then(argument("button", greedyString()).executes(c -> run(c, x -> form(c)))))
                // "Install" on the app of the secure page on screen, then the tap which takes the offer.
                .then(literal("install").executes(c -> run(c, x -> {
                    cells().apps(find(c), phone(c), new AppsAction.Look(page(c).url()));
                    return "looking";
                })))
                .then(literal("take").then(argument("host", word()).executes(c -> run(c, x -> {
                    cells().apps(find(c), phone(c), new AppsAction.Take(getString(c, "host"), true));
                    return "installed";
                }))))
                .then(literal("confirm").executes(c -> run(c, x -> openConfirm(c))))
                // The sheet of the request just opened is on screen, which the client tells the server.
                .then(literal("sheet").executes(c -> run(c, x -> act(c,
                        new PhoneAction.Watch("confirm", view(c).confirm().id())))))
                .then(literal("yes").executes(c -> run(c, x -> answer(c, true))))
                .then(literal("no").executes(c -> run(c, x -> answer(c, false))))
                .then(literal("contact").then(argument("label", word()).then(argument("number", greedyString())
                        .executes(c -> run(c, x -> act(c, new PhoneAction.SaveContact(0, getString(c, "label"),
                                getString(c, "number"), "")))))))
                .then(literal("join").then(argument("ssid", word()).executes(c -> run(c, x -> act(c,
                        new PhoneAction.Join(getString(c, "ssid"), ""))))))
                .then(literal("exchange").then(argument("domain", word()).executes(c -> run(c, x -> act(c,
                        new PhoneAction.SignUp(getString(c, "domain"), getString(c, "name")))))))
                .then(literal("dial").then(argument("to", greedyString()).executes(c -> run(c, x -> act(c,
                        new PhoneAction.Dial(getString(c, "to")))))))
                .then(literal("pickup").executes(c -> run(c, x -> act(c,
                        new PhoneAction.Answer(view(c).call().callId())))))
                .then(literal("hangup").executes(c -> run(c, x -> act(c,
                        new PhoneAction.HangUp(view(c).call().callId())))))
                .then(literal("signup").executes(c -> run(c, x -> {
                    cells().signUp(find(c), phone(c), "", getString(c, "name"));
                    return "asked";
                })))
                .then(literal("state").executes(c -> run(c, x -> {
                    var s = cells().state(find(c), phone(c));
                    return "number=" + s.number() + " domain=" + s.domain() + " registered=" + s.registered()
                            + " network=" + s.network() + " carrier=" + s.carrier() + " signup=" + s.signup()
                            + " address=" + s.address();
                })))
                .then(literal("send").then(argument("to", string()).then(argument("text", greedyString())
                        .executes(c -> run(c, x -> cells().send(find(c), phone(c), getString(c, "to"),
                                getString(c, "text")).state().name())))))
                .then(literal("messages").executes(c -> run(c, x -> {
                    var out = new StringBuilder("messages:");
                    for (var m : cells().messages(find(c), phone(c))) {
                        out.append(" [").append(m.outgoing() ? "out " : "in ").append(m.peer()).append(' ')
                                .append(m.state()).append(" '").append(m.text()).append("']");
                    }
                    return out.toString();
                })))
                .then(literal("browse").then(argument("url", greedyString()).executes(c -> run(c, x -> {
                    cells().navigate(find(c), phone(c), getString(c, "url"));
                    return "loading";
                }))))
                .then(literal("page").executes(c -> run(c, x -> {
                    var web = cells().web(find(c), phone(c));
                    var page = web.page();
                    var out = new StringBuilder("loading=" + web.loading() + " url=" + web.address());
                    if (page != null) {
                        out.append(" status=").append(page.status()).append(" error=").append(page.error())
                                .append(" title=").append(page.title()).append(" text=");
                        page.blocks().forEach(b -> b.spans().forEach(s -> out.append(s.text()).append(' ')));
                    }
                    return out.toString();
                }))));
    }

    static ArgumentBuilder<CommandSourceStack, ?> router() {
        return literal("router").then(argument("pos", BlockPosArgument.blockPos())
                .then(literal("name").then(argument("text", greedyString()).executes(c -> run(c, x -> {
                    at(c).setName(getString(c, "text"));
                    return "named " + at(c).name();
                }))))
                .then(literal("devices").executes(c -> run(c, x -> {
                    var router = at(c);
                    var out = new StringBuilder("router='" + router.name() + "'");
                    for (var d : router.devices()) {
                        out.append(" [").append(d.hostId()).append(' ').append(d.address())
                                .append(d.wireless() ? " wireless" : "")
                                .append(router.barred().contains(d.id()) ? " blocked" : "")
                                .append(" name=").append(router.record(d.id()) == null ? null : router.record(d.id()).name())
                                .append(" reserved=").append(router.record(d.id()) == null ? null
                                        : router.record(d.id()).address()).append(']');
                    }
                    return out.toString();
                })))
                .then(literal("computer").then(argument("id", word())
                        .then(literal("name").then(argument("text", greedyString()).executes(c -> run(c, x -> {
                            at(c).change(device(c, computer(c)).id(), new Change().name(getString(c, "text")));
                            return "named";
                        }))))
                        .then(literal("reserve").then(argument("address", word()).executes(c -> run(c, x -> {
                            at(c).change(device(c, computer(c)).id(), new Change().address(Ip4.parse(getString(c, "address"))));
                            return "reserved";
                        }))))
                        .then(literal("block").executes(c -> run(c, x -> block(c, computer(c), true))))
                        .then(literal("unblock").executes(c -> run(c, x -> block(c, computer(c), false))))))
                .then(literal("cell").then(argument("name", word())
                        .then(literal("block").executes(c -> run(c, x -> block(c, cells().hostId(phone(c)), true))))
                        .then(literal("unblock").executes(c -> run(c, x -> block(c, cells().hostId(phone(c)), false)))))));
    }

    private static String use(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var player = find(context);
        var inventory = player.getInventory();
        for (int slot = 0; slot < 9; slot++) {
            if (phone(context).equals(CellphoneItem.id(inventory.getItem(slot)))) inventory.selected = slot;
        }
        player.connection.handleUseItem(new ServerboundUseItemPacket(InteractionHand.MAIN_HAND, 0, player.getYRot(),
                player.getXRot()));
        return view(context) == null ? "nothing opened" : "open";
    }

    private static PhoneView view(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        return PhoneScreens.of(context.getSource().getServer()).current(find(context));
    }

    private static String act(CommandContext<CommandSourceStack> context, PhoneAction action)
            throws CommandSyntaxException {
        var packet = new PhonePackets.Act(phone(context).toString(), 0, action);
        find(context).connection.handleCustomPayload(new ServerboundCustomPayloadPacket(packet));
        return "sent";
    }

    /** Answers the sheet on the holder's screen; no PIN is given. */
    private static String answer(CommandContext<CommandSourceStack> context, boolean yes)
            throws CommandSyntaxException {
        var view = view(context);
        if (view == null || !view.confirm().state().equals("ready")) {
            throw new NetException("not_found", "there is no sheet on that screen");
        }
        return act(context, new PhoneAction.AnswerConfirm(view.confirm().id(), yes, ""));
    }

    private static WebPage page(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var page = cells().web(find(context), phone(context)).page();
        if (page == null) throw new NetException("not_found", "no page");
        return page;
    }

    private static String click(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var text = getString(context, "text");
        var link = page(context).blocks().stream().flatMap(b -> b.spans().stream())
                .filter(s -> s.link() != null && s.text().contains(text)).findFirst()
                .orElseThrow(() -> new NetException("not_found", "no link says " + text));
        return act(context, new PhoneAction.Navigate(link.link()));
    }

    /** Taps the first confirm link of the page on screen. */
    private static String openConfirm(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var page = page(context);
        var link = page.blocks().stream().flatMap(b -> b.spans().stream())
                .filter(s -> s.link() != null && s.link().startsWith("trunkline:confirm?id=")).findFirst()
                .orElseThrow(() -> new NetException("not_found", "nothing to confirm on this page"));
        return act(context, new PhoneAction.OpenConfirm(page.url(),
                link.link().substring(link.link().indexOf('=') + 1)));
    }

    /** {@code form <button>|name=value|name=value}: fills the named fields and presses that button. */
    private static String form(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var parts = getString(context, "button").split("\\|");
        var page = page(context);
        for (int number = 0; number < page.forms().size(); number++) {
            var fields = page.forms().get(number).fields();
            for (int press = 0; press < fields.size(); press++) {
                if (!fields.get(press).type().equals("submit") || !fields.get(press).value().equals(parts[0])) continue;
                var values = new ArrayList<PhoneAction.Value>();
                for (int i = 1; i < parts.length; i++) {
                    var pair = parts[i].split("=", 2);
                    for (int field = 0; field < fields.size(); field++) {
                        if (fields.get(field).name().equals(pair[0])) {
                            values.add(new PhoneAction.Value(field, pair.length > 1 ? pair[1] : ""));
                        }
                    }
                }
                return act(context, new PhoneAction.Submit(page.url(), number, values, press));
            }
        }
        throw new NetException("not_found", "no button says " + parts[0]);
    }

    /** What the player's screen was last told, as one line, without the parts a test does not look at. */
    private static String screen(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var view = view(context);
        if (view == null) return "closed";
        var out = new StringBuilder("number=" + view.number() + " domain=" + view.domain() + " registered="
                + view.registered() + " network=" + view.network() + " address=" + view.address() + " plan="
                + view.portal());
        var call = view.call();
        out.append(" call=[").append(call.state()).append(" peer=").append(call.peer()).append(" name=").append(call.name())
                .append(" verified=")
                .append(call.verified()).append(']');
        for (var received : view.texts()) {
            out.append(" text=[").append(received.peer()).append(' ')
                    .append(received.verified() ? "verified" : "unverified").append(" '").append(received.text())
                    .append("']");
        }
        var asked = view.confirm();
        if (!asked.state().isEmpty()) {
            out.append(" sheet=[").append(asked.state()).append(' ').append(asked.domain()).append(" '")
                    .append(asked.text()).append("' ").append(asked.answer()).append(' ').append(asked.code())
                    .append(']');
        }
        return out.toString();
    }

    private static int computer(CommandContext<CommandSourceStack> context) {
        return Integer.parseInt(getString(context, "id"));
    }

    private static String block(CommandContext<CommandSourceStack> context, int host, boolean blocked)
            throws CommandSyntaxException {
        at(context).change(device(context, host).id(), new Change().blocked(blocked));
        return blocked ? "blocked" : "unblocked";
    }

    private static Router at(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var pos = BlockPosArgument.getBlockPos(context, "pos");
        return NetworkService.current().engine().router(Positions.node(context.getSource().getLevel(), pos));
    }

    private static Router.Device device(CommandContext<CommandSourceStack> context, int host)
            throws CommandSyntaxException {
        return at(context).devices().stream().filter(d -> d.hostId() == host).findFirst()
                .orElseThrow(() -> new NetException("not_found", "the router does not see host " + host));
    }

    private static CellService cells() {
        return CellService.current();
    }

    private static UUID id(String kind, String name) {
        return UUID.nameUUIDFromBytes((kind + ":" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static UUID phone(CommandContext<CommandSourceStack> context) {
        return id("phone", getString(context, "name"));
    }

    private static ServerPlayer find(CommandContext<CommandSourceStack> context) {
        var player = context.getSource().getServer().getPlayerList()
                .getPlayer(id("player", getString(context, "name")));
        if (player == null) throw new NetException("not_found", "that player is not online");
        return player;
    }

    /** Joins like a player would; the inventory is kept by the server, so the phone is given only once. */
    private static String join(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var server = context.getSource().getServer();
        var level = context.getSource().getLevel();
        var name = getString(context, "name");
        var profile = new GameProfile(id("player", name), name);
        var cookie = CommonListenerCookie.createInitial(profile, false);
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        var connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        CONNECTIONS.put(player.getUUID(), connection);
        var at = Vec3.atBottomCenterOf(BlockPosArgument.getBlockPos(context, "pos"));
        player.moveTo(at.x, at.y, at.z, 0, 0);
        var wanted = id("phone", name);
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (wanted.equals(CellphoneItem.id(inventory.getItem(slot)))) return "joined with its phone";
        }
        var stack = new ItemStack(ModContent.CELLPHONE);
        stack.set(CellphoneItem.PHONE_ID, wanted);
        inventory.add(stack);
        return "joined with a new phone";
    }

    private interface Action {
        String apply(CommandSourceStack source) throws CommandSyntaxException;
    }

    private static int run(CommandContext<CommandSourceStack> context, Action action) throws CommandSyntaxException {
        try {
            var answer = action.apply(context.getSource());
            context.getSource().sendSuccess(() -> Component.literal(answer), false);
            return 1;
        } catch (NetException e) {
            context.getSource().sendFailure(Component.literal("refused " + e.code + ": " + e.getMessage()));
            return 0;
        }
    }
}
