package dev.trunkline.mod.device;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.trunkline.core.device.VaultBook;
import dev.trunkline.core.engine.NetException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.GameProfileArgument;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

/**
 * {@code /trunkline devices list [player]}, {@code info <id>}, {@code give <id>} and {@code clear <id>}, for
 * operators (internet contract section 14). An id is the whole one, or the start of it as an item's tooltip shows
 * it; a short one finds broken devices only, a placed device needs the whole id.
 */
public final class DeviceCommands {
    /** How many devices {@code list} names, the latest ones; the others are counted. */
    static final int SHOWN = 20;
    private static final int MIN_PREFIX = 4;

    private DeviceCommands() {
    }

    public static LiteralArgumentBuilder<CommandSourceStack> node() {
        return Commands.literal("devices").requires(source -> source.hasPermission(2))
                .then(Commands.literal("list")
                        .executes(context -> list(context, null))
                        .then(Commands.argument("player", GameProfileArgument.gameProfile())
                                .executes(context -> {
                                    var found = GameProfileArgument.getGameProfiles(context, "player");
                                    return list(context, found.iterator().next().getId());
                                })))
                .then(Commands.literal("info").then(Commands.argument("id", StringArgumentType.word())
                        .executes(DeviceCommands::info)))
                .then(Commands.literal("give").then(Commands.argument("id", StringArgumentType.word())
                        .executes(DeviceCommands::give)))
                .then(Commands.literal("clear").then(Commands.argument("id", StringArgumentType.word())
                        .executes(DeviceCommands::clear)));
    }

    private static int list(CommandContext<CommandSourceStack> context, UUID owner) {
        var source = context.getSource();
        var all = DeviceVault.get(source.getServer()).list(owner);
        source.sendSuccess(() -> Component.translatable("commands.trunkline.devices.count", all.size()), false);
        for (var entry : all.subList(Math.max(0, all.size() - SHOWN), all.size())) {
            source.sendSuccess(() -> line(source.getServer(), entry), false);
        }
        if (all.size() > SHOWN) {
            source.sendSuccess(() -> Component.translatable("commands.trunkline.devices.more", all.size() - SHOWN)
                    .withStyle(ChatFormatting.GRAY), false);
        }
        return all.size();
    }

    private static MutableComponent line(MinecraftServer server, VaultBook.Entry<DeviceRecord> entry) {
        var id = entry.id().toString();
        var out = Component.literal(id.substring(0, 8)).withStyle(style -> style.withColor(ChatFormatting.AQUA)
                .withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, "/trunkline devices info " + id)));
        out = Component.empty().append(out).append(" ").append(kind(entry));
        if (!entry.label().isEmpty()) out.append(" \"").append(Component.literal(entry.label())).append("\"");
        out.append(" ").append(Component.translatable("commands.trunkline.devices.owner", owner(server, entry)));
        if (entry.contents()) out.append(" ").append(Component.translatable("commands.trunkline.devices.holds"));
        if (entry.cleared()) out.append(" ").append(Component.translatable("commands.trunkline.devices.cleared"));
        return out.append(" ").append(age(entry));
    }

    private static int info(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var entry = find(context);
        if (entry == null) return 0;
        var lines = new ArrayList<Component>();
        lines.add(Component.translatable("commands.trunkline.devices.info.id", entry.id().toString()));
        lines.add(kind(entry).copy().append(entry.label().isEmpty() ? "" : " \"" + entry.label() + "\""));
        lines.add(Component.translatable("commands.trunkline.devices.owner", owner(source.getServer(), entry)));
        lines.add(Component.translatable(entry.live() ? "commands.trunkline.devices.info.placed"
                : "commands.trunkline.devices.info.parked", entry.pos()));
        if (entry.contents()) lines.add(Component.translatable("commands.trunkline.devices.holds"));
        if (entry.cleared()) lines.add(Component.translatable("commands.trunkline.devices.cleared"));
        if (!entry.live()) lines.add(age(entry));
        lines.forEach(line -> source.sendSuccess(() -> line, false));
        return 1;
    }

    private static int give(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var player = source.getPlayerOrException();
        var entry = find(context);
        if (entry == null) return 0;
        var stack = DeviceVault.get(source.getServer()).give(entry.id());
        if (stack.isEmpty()) {
            source.sendFailure(Component.translatable("commands.trunkline.devices.placed"));
            return 0;
        }
        // Inventory.add without a free slot empties the stack in creative mode and says it was added.
        if (player.getInventory().getFreeSlot() >= 0) player.getInventory().add(stack);
        if (!stack.isEmpty()) player.drop(stack, false);
        source.sendSuccess(() -> Component.translatable("commands.trunkline.devices.given", kind(entry)), true);
        return 1;
    }

    private static int clear(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
        var source = context.getSource();
        var entry = find(context);
        if (entry == null) return 0;
        var player = source.getPlayer();
        try {
            if (!DeviceVault.get(source.getServer()).clear(entry.id(), player == null ? null : player.getUUID())) {
                source.sendFailure(Component.translatable("commands.trunkline.devices.not_cleared"));
                return 0;
            }
        } catch (NetException e) {
            source.sendFailure(Component.translatable("gui.trunkline.device.reset_refused"));
            return 0;
        }
        source.sendSuccess(() -> Component.translatable(entry.contents()
                ? "commands.trunkline.devices.cleared_holding" : "commands.trunkline.devices.done"), true);
        return 1;
    }

    /** The one device meant by the argument, or null after saying why not. */
    private static VaultBook.Entry<DeviceRecord> find(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var text = StringArgumentType.getString(context, "id").toLowerCase(java.util.Locale.ROOT);
        var vault = DeviceVault.get(source.getServer());
        // Listing also drops the cleared records whose time is over.
        var parked = vault.list(null);
        if (text.length() == 36) {
            try {
                var entry = vault.info(UUID.fromString(text));
                if (entry != null) return entry;
            } catch (IllegalArgumentException e) {
                // Not an id: it matches nothing below.
            }
        }
        var matches = matching(parked, text);
        if (matches.size() == 1) return matches.getFirst();
        source.sendFailure(Component.translatable(matches.isEmpty() ? "commands.trunkline.devices.unknown"
                : "commands.trunkline.devices.ambiguous", text));
        return null;
    }

    private static List<VaultBook.Entry<DeviceRecord>> matching(List<VaultBook.Entry<DeviceRecord>> entries,
            String prefix) {
        if (prefix.length() < MIN_PREFIX) return List.of();
        return entries.stream().filter(entry -> entry.id().toString().startsWith(prefix)).limit(2).toList();
    }

    private static Component kind(VaultBook.Entry<DeviceRecord> entry) {
        return BuiltInRegistries.BLOCK.get(ResourceLocation.parse(entry.kind())).getName();
    }

    private static String owner(MinecraftServer server, VaultBook.Entry<DeviceRecord> entry) {
        if (entry.owner() == null) return "-";
        var cache = server.getProfileCache();
        var profile = cache == null ? null : cache.get(entry.owner()).orElse(null);
        return profile == null ? entry.owner().toString() : profile.getName();
    }

    private static Component age(VaultBook.Entry<DeviceRecord> entry) {
        long minutes = Math.max(0, (System.currentTimeMillis() - entry.since()) / 60_000);
        return minutes < 120 ? Component.translatable("commands.trunkline.devices.age.minutes", minutes)
                : minutes < 48 * 60 ? Component.translatable("commands.trunkline.devices.age.hours", minutes / 60)
                : Component.translatable("commands.trunkline.devices.age.days", minutes / (24 * 60));
    }
}
