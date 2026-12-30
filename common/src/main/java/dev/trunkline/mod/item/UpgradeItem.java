package dev.trunkline.mod.item;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.List;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.context.UseOnContext;

/**
 * Raises the hardware tier of a router or switch where it stands, or of a backbone terminal (enterprise only). The
 * device keeps its identity and settings. Never a downgrade; used up only when it worked.
 */
public final class UpgradeItem extends Item {
    private final String tier;

    public UpgradeItem(String tier, Properties properties) {
        super(properties);
        this.tier = tier;
    }

    /** A device of an old world has no tier and already works as fast as an enterprise one. */
    private static int rank(String tier, boolean backbone) {
        return switch (tier) {
            case "basic" -> 0;
            case "advanced" -> 1;
            case "enterprise" -> 2;
            case "carrier" -> 3;
            default -> backbone ? 0 : 2;
        };
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        TooltipItems.describe(this, lines);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        var level = context.getLevel();
        var pos = context.getClickedPos();
        if (!(level.getBlockState(pos).getBlock() instanceof DeviceBlock block)) return InteractionResult.PASS;
        var type = block.type();
        if (type != DeviceType.ROUTER && type != DeviceType.SWITCH && type != DeviceType.BACKBONE) {
            return InteractionResult.PASS;
        }
        if (level.isClientSide || !(context.getPlayer() instanceof ServerPlayer player)) return InteractionResult.SUCCESS;
        var service = NetworkService.current();
        var node = Positions.node(level, pos);
        var spec = service == null || service.engine() == null ? null : service.engine().node(node);
        if (spec == null) {
            say(player, "unavailable", ChatFormatting.RED);
            return InteractionResult.CONSUME;
        }
        boolean backbone = type == DeviceType.BACKBONE;
        var access = Access.may(service, player, node);
        if (access == Access.Level.LOCKED) {
            player.displayClientMessage(Component.translatable("gui.trunkline.locked.open_first")
                    .withStyle(ChatFormatting.RED), true);
        } else if (access != Access.Level.MANAGE) {
            say(player, "denied", ChatFormatting.RED);
        } else if (backbone && !tier.equals("enterprise")) {
            say(player, "enterprise_only", ChatFormatting.RED);
        } else if (rank(spec.attribute(DeviceSettings.TIER), backbone) >= rank(tier, backbone)) {
            say(player, "no_gain", ChatFormatting.RED);
        } else {
            try {
                service.changeSettings(node, Map.of(DeviceSettings.TIER, tier));
            } catch (NetException e) {
                player.displayClientMessage(Component.literal(e.getMessage()).withStyle(ChatFormatting.RED), true);
                return InteractionResult.CONSUME;
            }
            context.getItemInHand().consume(1, player);
            level.playSound(null, pos, SoundEvents.SMITHING_TABLE_USE, SoundSource.BLOCKS, 1, 1);
            say(player, "done", ChatFormatting.GREEN);
            if (backbone) slowerEnd(player, service, spec.attribute(DeviceSettings.PAIR));
        }
        return InteractionResult.CONSUME;
    }

    /** A link runs at the speed of its slower end: says so while the other one is behind. */
    private void slowerEnd(ServerPlayer player, NetworkService service, String pair) {
        if (pair.isEmpty()) return;
        var other = service.engine().node(NodePos.parse(pair));
        if (other == null || rank(other.attribute(DeviceSettings.TIER), true) >= rank(tier, true)) return;
        player.sendSystemMessage(Component.translatable("item.trunkline.router_upgrade.slower_end")
                .withStyle(ChatFormatting.YELLOW));
    }

    private void say(ServerPlayer player, String key, ChatFormatting colour) {
        player.displayClientMessage(Component.translatable("item.trunkline.router_upgrade." + key,
                Component.translatable("gui.trunkline.tier." + tier)).withStyle(colour), true);
    }
}
