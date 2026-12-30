package dev.trunkline.mod;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.device.DeviceCommands;
import dev.trunkline.mod.diag.Diagnosis;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.LockedPackets;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.locker.LockerData;
import dev.trunkline.mod.mixin.CommandSourceStackAccessor;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.persist.StatsCommand;
import dev.trunkline.mod.rack.RackManager;
import java.nio.charset.StandardCharsets;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

/**
 * {@code /trunkline status}, {@code devices} ({@link DeviceCommands}), {@code diagnose}, {@code password} (owner of the device, or an operator),
 * {@code rack} (own racks; operators see and switch all) and {@code phone} (the player's own pocket phones).
 */
final class TrunklineCommands {
    private static final SimpleCommandExceptionType NOT_A_DEVICE =
            new SimpleCommandExceptionType(Component.translatable("commands.trunkline.not_a_device"));
    private static final SimpleCommandExceptionType NOT_OWNER =
            new SimpleCommandExceptionType(Component.translatable("commands.trunkline.not_owner"));
    private static final SimpleCommandExceptionType LOCKED =
            new SimpleCommandExceptionType(Component.translatable("gui.trunkline.locked.open_first"));
    private static final SimpleCommandExceptionType UNAVAILABLE =
            new SimpleCommandExceptionType(Component.translatable("commands.trunkline.unavailable"));

    private static final SimpleCommandExceptionType NOT_IN_PERSON =
            new SimpleCommandExceptionType(Component.translatable("commands.trunkline.phone.not_in_person"));
    private static final SimpleCommandExceptionType NO_CALL =
            new SimpleCommandExceptionType(Component.translatable("commands.trunkline.phone.no_call"));
    private static final SimpleCommandExceptionType NO_COMPUTER =
            new SimpleCommandExceptionType(Component.translatable("commands.trunkline.diagnose.no_computer"));
    private static final SimpleCommandExceptionType BAD_ADDRESS =
            new SimpleCommandExceptionType(Component.translatable("commands.trunkline.diagnose.bad_address"));

    private TrunklineCommands() {
    }

    static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
        var root = Commands.literal(TrunklineMod.ID);
        StatsCommand.register(root);
        dispatcher.register(root
                .then(DeviceCommands.node())
                .then(Commands.literal("status").executes(TrunklineCommands::status))
                .then(Commands.literal("diagnose").then(Commands.argument("pos", BlockPosArgument.blockPos())
                        .executes(TrunklineCommands::diagnose)
                        .then(Commands.literal("to").then(Commands.argument("address", StringArgumentType.word())
                                .executes(c -> path(c, 0))
                                .then(Commands.argument("port", IntegerArgumentType.integer(1, 65535))
                                        .executes(c -> path(c, IntegerArgumentType.getInteger(c, "port"))))))))
                .then(Commands.literal("rights").requires(source -> source.hasPermission(2))
                        .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("computer", IntegerArgumentType.integer(0))
                                        .then(Commands.argument("rights", StringArgumentType.greedyString())
                                                .executes(TrunklineCommands::rights)))))
                .then(Commands.literal("password")
                        .then(Commands.literal("set").then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .then(Commands.argument("password", StringArgumentType.greedyString())
                                        .executes(c -> password(c, StringArgumentType.getString(c, "password"))))))
                        .then(Commands.literal("clear").then(Commands.argument("pos", BlockPosArgument.blockPos())
                                .executes(c -> password(c, null)))))
                .then(Commands.literal("rack")
                        .then(Commands.literal("list").executes(TrunklineCommands::listRacks))
                        .then(Commands.literal("enable").requires(source -> source.hasPermission(2))
                                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                        .executes(c -> setRack(c, true))))
                        .then(Commands.literal("disable").requires(source -> source.hasPermission(2))
                                .then(Commands.argument("pos", BlockPosArgument.blockPos())
                                        .executes(c -> setRack(c, false)))))
                .then(Commands.literal("phone")
                        .then(token("answer", (service, player, value) -> service.phones().answerPocket(player, value),
                                "phone.trunkline.answered"))
                        .then(token("confirm", (service, player, value) -> service.phones().confirmPocket(player, value),
                                "phone.trunkline.answered"))
                        .then(token("decline", (service, player, value) -> service.phones().declinePocket(player, value),
                                "phone.trunkline.declined"))
                        .then(Commands.literal("hangup").executes(c -> calls(c,
                                (service, player) -> service.phones().hangupPockets(player), "phone.trunkline.hung_up")))
                        .then(Commands.literal("mute")
                                .then(Commands.literal("on").executes(c -> calls(c,
                                        (service, player) -> service.phones().mutePockets(player, true),
                                        "phone.trunkline.muted")))
                                .then(Commands.literal("off").executes(c -> calls(c,
                                        (service, player) -> service.phones().mutePockets(player, false),
                                        "phone.trunkline.unmuted"))))
                        .then(Commands.literal("status").executes(c -> calls(c,
                                (service, player) -> service.phones().remind(player), null)))));
    }

    private interface PromptAction {
        boolean run(NetworkService service, ServerPlayer player, String token);
    }

    private interface CallAction {
        int run(NetworkService service, ServerPlayer player);
    }

    /**
     * The player who typed or clicked this command. Commands run on a player's behalf (command blocks,
     * functions, {@code /execute as}) are refused, because these commands open a microphone.
     */
    private static ServerPlayer human(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrException();
        if (((CommandSourceStackAccessor) source).trunkline$source() != player) throw NOT_IN_PERSON.create();
        return player;
    }

    private static ArgumentBuilder<CommandSourceStack, ?> token(String name, PromptAction action, String success) {
        return Commands.literal(name).then(Commands.argument("token", StringArgumentType.word()).executes(c -> {
            var player = human(c);
            var service = service();
            try {
                if (!action.run(service, player, StringArgumentType.getString(c, "token"))) throw NO_CALL.create();
            } catch (NetException e) {
                c.getSource().sendFailure(Component.literal(e.getMessage()));
                return 0;
            }
            // Do not promise an open microphone to somebody who has no voice chat.
            var shown = success.equals("phone.trunkline.answered")
                    && !dev.trunkline.mod.voice.VoiceBridge.get().hasVoice(player.getUUID())
                    ? "phone.trunkline.answered_silent" : success;
            c.getSource().sendSuccess(() -> Component.translatable(shown), false);
            return 1;
        }));
    }

    private static int calls(CommandContext<CommandSourceStack> context, CallAction action, String success)
            throws CommandSyntaxException {
        var player = human(context);
        int count = action.run(service(), player);
        if (count == 0) throw NO_CALL.create();
        if (success != null) context.getSource().sendSuccess(() -> Component.translatable(success), false);
        return count;
    }

    private static int status(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var service = service();
        var source = context.getSource();
        var player = source.getPlayer();
        // What the whole server does says how many others are about and whether they are on a call.
        if (!source.hasPermission(2)) {
            ownRacks(source, service, player);
            return 1;
        }
        var metrics = service.engine().metrics();
        long drops = metrics.drops().values().stream().mapToLong(Long::longValue).sum();
        source.sendSuccess(() -> Component.translatable("commands.trunkline.status.network",
                metrics.delivered(), metrics.forwarded(), drops), false);
        source.sendSuccess(() -> Component.translatable("commands.trunkline.status.computers",
                service.computers().size(), service.engine().phones().activeCalls().size()), false);
        ownRacks(source, service, player);
        return 1;
    }

    private static void ownRacks(CommandSourceStack source, NetworkService service, ServerPlayer player) {
        var racks = service.racks().list().stream()
                .filter(rack -> player != null && rack.owner().equals(player.getUUID())).toList();
        if (player != null) {
            long working = racks.stream().filter(RackManager.Rack::active).count();
            source.sendSuccess(() -> Component.translatable("commands.trunkline.status.racks",
                    working, racks.size()), false);
        }
    }

    /** A device the player owns, or one next to them. */
    private static NodePos device(CommandContext<CommandSourceStack> context, NetworkService service)
            throws CommandSyntaxException {
        var source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        var node = Positions.node(source.getLevel(), pos);
        if (service.engine().node(node) == null && service.racks().get(node) == null) throw NOT_A_DEVICE.create();
        var player = source.getPlayer();
        if (!source.hasPermission(2) && (player == null || !Permissions.canManage(service, player, node)
                && player.position().distanceToSqr(pos.getCenter()) > Permissions.REACH * Permissions.REACH)) {
            throw NOT_OWNER.create();
        }
        if (player != null && !source.hasPermission(2) && Access.locked(service, player, node)) throw LOCKED.create();
        return node;
    }

    private static int diagnose(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var service = service();
        var findings = Diagnosis.device(service, device(context, service));
        for (var finding : findings) {
            finding.lines().forEach(line -> context.getSource().sendSuccess(() -> line, false));
        }
        return (int) findings.stream().filter(finding -> !finding.ok()).count() == 0 ? 1 : 0;
    }

    /** Walks the path from the computer on a network interface to an address. */
    private static int path(CommandContext<CommandSourceStack> context, int port) throws CommandSyntaxException {
        var service = service();
        var source = context.getSource();
        var node = device(context, service);
        var player = source.getPlayer();
        // The path names every router on the way, so it is for the interface's owner.
        if (!source.hasPermission(2) && (player == null || !Permissions.canManage(service, player, node))) {
            throw NOT_OWNER.create();
        }
        var bound = service.nics().bound(node);
        if (bound == null) throw NO_COMPUTER.create();
        Ip4 address;
        try {
            address = Ip4.parse(StringArgumentType.getString(context, "address"));
        } catch (IllegalArgumentException | NetException e) {
            throw BAD_ADDRESS.create();
        }
        boolean ok = true;
        for (var check : service.engine().diagnose(bound.computerId(), address, port)) {
            ok &= check.ok();
            source.sendSuccess(() -> Component.translatable(check.ok() ? "diag.trunkline.ok" : "diag.trunkline.fail",
                    check.name(), check.detail()).withStyle(check.ok() ? ChatFormatting.GREEN : ChatFormatting.RED), false);
        }
        return ok ? 1 : 0;
    }

    private static NetworkService service() throws CommandSyntaxException {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) throw UNAVAILABLE.create();
        return service;
    }

    /** Gives a computer rights on a router: lines, routes and settings, or none. */
    private static int rights(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var service = service();
        var source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        var node = Positions.node(source.getLevel(), pos);
        int computer = IntegerArgumentType.getInteger(context, "computer");
        var text = StringArgumentType.getString(context, "rights").strip();
        var wanted = text.equals("none") ? java.util.Set.<String>of()
                : java.util.Set.copyOf(java.util.Arrays.asList(text.split("[, ]+")));
        var engine = service.engine();
        var spec = engine.node(node);
        var id = engine.deviceId(node);
        if (spec == null || id == null || spec.kind() != NodeKind.ROUTER) throw NOT_A_DEVICE.create();
        try {
            engine.locked(() -> {
                engine.rights().set(id, computer, wanted);
                return null;
            });
        } catch (NetException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
        service.settingsChanged();
        source.sendSuccess(() -> Component.translatable("commands.trunkline.rights", computer,
                wanted.isEmpty() ? "none" : String.join(", ", new java.util.TreeSet<>(wanted))), true);
        return 1;
    }

    private static int password(CommandContext<CommandSourceStack> context, String password)
            throws CommandSyntaxException {
        var service = service();
        var source = context.getSource();
        BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
        if (!(source.getLevel().getBlockEntity(pos) instanceof DeviceBlockEntity device)) throw NOT_A_DEVICE.create();
        var player = source.getPlayer();
        boolean owner = player != null && player.getUUID().equals(device.owner());
        if (!owner && !source.hasPermission(2)) throw NOT_OWNER.create();
        // A longer one could never be typed on the locked screen.
        if (password != null && password.length() > LockedPackets.MAX_PASSWORD) {
            source.sendFailure(Component.translatable("commands.trunkline.password.too_long",
                    LockedPackets.MAX_PASSWORD));
            return 0;
        }
        try {
            var node = Positions.node(source.getLevel(), pos);
            var bytes = password == null ? null : password.getBytes(StandardCharsets.UTF_8);
            var locker = LockerData.get(source.getServer()).find(node);
            if (device instanceof LockerBlockEntity && locker != null) {
                locker.setPassword(bytes);
            } else {
                // The home password of a managed router must not also give management.
                if (bytes != null && service.engine().managed(node)
                        && service.engine().checkHomePassword(node, bytes)) {
                    source.sendFailure(Component.literal("use another one than the home password"));
                    return 0;
                }
                service.engine().setDevicePassword(node, bytes);
            }
        } catch (NetException e) {
            source.sendFailure(Component.literal(e.getMessage()));
            return 0;
        }
        source.sendSuccess(() -> Component.translatable(password == null
                ? "commands.trunkline.password.cleared" : "commands.trunkline.password.set"), false);
        return 1;
    }

    private static int listRacks(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayer();
        boolean all = source.hasPermission(2);
        var racks = service().racks().list().stream()
                .filter(rack -> all || player != null && rack.owner().equals(player.getUUID())).toList();
        source.sendSuccess(() -> Component.translatable("commands.trunkline.rack.count", racks.size()), false);
        for (var rack : racks) {
            source.sendSuccess(() -> Component.literal(rack.pos() + (all ? " owner=" + rack.owner() : "") + " ")
                    .append(rack.statusText()), false);
        }
        return racks.size();
    }

    private static int setRack(CommandContext<CommandSourceStack> context, boolean enabled)
            throws CommandSyntaxException {
        var service = service();
        NodePos pos = Positions.node(context.getSource().getLevel(), BlockPosArgument.getBlockPos(context, "pos"));
        if (!service.racks().setEnabled(pos, enabled)) throw NOT_A_DEVICE.create();
        context.getSource().sendSuccess(() -> Component.translatable(
                enabled ? "commands.trunkline.rack.enabled" : "commands.trunkline.rack.disabled"), true);
        return 1;
    }
}
