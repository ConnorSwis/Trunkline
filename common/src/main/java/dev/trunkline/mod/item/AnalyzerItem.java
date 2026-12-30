package dev.trunkline.mod.item;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.mod.block.DeviceBlock;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.block.Lights;
import dev.trunkline.mod.diag.Diagnosis;
import dev.trunkline.mod.diag.Radio;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.gui.services.ServiceScreens;
import dev.trunkline.mod.net.BackbonePairing;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

/**
 * The network analyzer. Used on a device it shows what works and what to do about what does not; used in the air
 * it shows the wireless networks which reach the player. A client which cannot show the screen gets chat lines. Sneaking, it pairs two backbone terminals.
 */
public final class AnalyzerItem extends Item {
    private static final String FIRST = "trunklinePairWith";

    public AnalyzerItem(Properties properties) {
        super(properties);
    }

    @Override
    public void appendHoverText(net.minecraft.world.item.ItemStack stack, TooltipContext context,
            java.util.List<Component> lines, net.minecraft.world.item.TooltipFlag flag) {
        TooltipItems.describe(this, lines);
    }

    @Override
    public InteractionResult useOn(UseOnContext context) {
        var level = context.getLevel();
        var pos = context.getClickedPos();
        var block = level.getBlockState(pos).getBlock();
        if (!(block instanceof NetworkBlock) && !(block instanceof DeviceBlock)) return InteractionResult.PASS;
        if (level.isClientSide || !(context.getPlayer() instanceof ServerPlayer player)) return InteractionResult.SUCCESS;
        var service = NetworkService.current();
        if (service == null || service.engine() == null) {
            player.sendSystemMessage(Component.translatable("commands.trunkline.unavailable"));
            return InteractionResult.CONSUME;
        }
        var node = Positions.node(level, pos);
        var spec = service.engine().node(node);
        if (player.isShiftKeyDown() && spec != null && spec.kind() == NodeKind.BACKBONE) {
            pair(service, player, context.getItemInHand(), node);
        } else if (ServiceScreens.canShow(player)) {
            ServiceScreens.of(service).report(player, pos);
        } else if (Access.locked(service, player, node)) {
            player.sendSystemMessage(Component.translatable("gui.trunkline.locked.open_first")
                    .withStyle(ChatFormatting.RED));
        } else {
            report(service, player, block.getName(), node).forEach(player::sendSystemMessage);
        }
        return InteractionResult.CONSUME;
    }

    /** The text of a diagnosis. */
    public static List<Component> report(NetworkService service, ServerPlayer player, Component name, NodePos pos) {
        var out = new ArrayList<Component>();
        out.add(Component.translatable("diag.trunkline.title", name, pos.x(), pos.y(), pos.z())
                .withStyle(ChatFormatting.AQUA));
        var own = dev.trunkline.mod.device.DeviceNames.seen(service, player, pos);
        if (!own.isEmpty()) out.add(Component.translatable("diag.trunkline.name", own));
        var findings = Diagnosis.device(service, pos);
        findings.forEach(finding -> out.addAll(finding.lines()));
        var light = service.lights().condition(pos);
        if (light != null) {
            var sentence = light.sentence();
            out.add(Component.translatable(sentence.key(), sentence.args().stream()
                            .map(a -> a.startsWith("@") ? Component.translatable(a.substring(1)) : (Object) a).toArray())
                    .withStyle(light.level() == Lights.FAULT ? ChatFormatting.RED : ChatFormatting.BLUE));
        } else if (findings.stream().allMatch(Diagnosis.Finding::ok)) {
            out.add(Component.translatable("diag.trunkline.healthy"));
        }
        return out;
    }

    private static void pair(NetworkService service, ServerPlayer player, ItemStack stack, NodePos pos) {
        try {
            Permissions.requireManage(service, player, pos);
            var data = stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
            var first = data.getString(FIRST);
            if (first.isEmpty() || first.equals(pos.toString())) {
                store(stack, pos.toString());
                player.sendSystemMessage(Component.translatable("item.trunkline.network_analyzer.pair_first"));
                return;
            }
            BackbonePairing.pair(service, player, NodePos.parse(first), pos);
            store(stack, "");
            player.sendSystemMessage(Component.translatable("item.trunkline.network_analyzer.paired"));
        } catch (NetException e) {
            store(stack, "");
            player.sendSystemMessage(Component.literal(e.getMessage()).withStyle(ChatFormatting.RED));
        }
    }

    private static void store(ItemStack stack, String value) {
        var tag = new CompoundTag();
        if (!value.isEmpty()) tag.putString(FIRST, value);
        stack.set(DataComponents.CUSTOM_DATA, CustomData.of(tag));
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player user, InteractionHand hand) {
        var stack = user.getItemInHand(hand);
        var service = NetworkService.current();
        if (level.isClientSide || !(user instanceof ServerPlayer player)) return InteractionResultHolder.success(stack);
        if (service == null || service.engine() == null) {
            player.sendSystemMessage(Component.translatable("commands.trunkline.unavailable"));
        } else if (player.isShiftKeyDown()) {
            store(stack, "");
            player.sendSystemMessage(Component.translatable("item.trunkline.network_analyzer.pair_cleared"));
        } else if (ServiceScreens.canShow(player)) {
            ServiceScreens.of(service).survey(player);
        } else {
            survey(service, player).forEach(player::sendSystemMessage);
        }
        return InteractionResultHolder.consume(stack);
    }

    /** The access points and towers whose radio reaches the player. */
    public static List<Component> survey(NetworkService service, ServerPlayer player) {
        var engine = service.engine();
        var here = Positions.node(player.level(), player.blockPosition());
        var limits = engine.limits();
        int chunks = (Math.max(limits.apRange, limits.towerRange + limits.maxMasts * limits.mastRange) >> 4) + 1;
        var out = new ArrayList<Component>();
        out.add(Component.translatable("diag.trunkline.survey").withStyle(ChatFormatting.AQUA));
        for (int cx = (here.x() >> 4) - chunks; cx <= (here.x() >> 4) + chunks; cx++) {
            for (int cz = (here.z() >> 4) - chunks; cz <= (here.z() >> 4) + chunks; cz++) {
                for (var node : engine.nodesInChunk(here.dim(), cx, cz)) {
                    if (node.kind() != NodeKind.ACCESS_POINT && node.kind() != NodeKind.TOWER) continue;
                    double distance = node.pos().distance(here);
                    if (distance > Radio.range(engine, node)) continue;
                    var name = node.attribute(node.kind() == NodeKind.TOWER ? "channel" : "ssid");
                    out.add(Component.translatable(node.attribute("key").isEmpty()
                            ? "diag.trunkline.survey.open" : "diag.trunkline.survey.locked", name, Math.round(distance)));
                }
            }
        }
        if (out.size() == 1) out.add(Component.translatable("diag.trunkline.survey.none"));
        return out;
    }
}
