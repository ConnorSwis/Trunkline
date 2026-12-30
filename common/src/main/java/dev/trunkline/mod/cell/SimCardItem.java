package dev.trunkline.mod.cell;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import dan200.computercraft.api.media.IMedia;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.item.TooltipItems;
import java.util.List;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.level.Level;

/**
 * The removable SIM. The item, and the phone it is in, carry only {@link #SIM}: which SIM and which insertion; a
 * written card also carries {@link #LABEL}, its number and name, for the tooltip. Account, passwords, networks and
 * the rest of what it sets up are world data ({@link Sims}).
 *
 * <p>Put in by right-clicking a phone with it, or by using a phone with the card in the other hand.
 *
 * <p>Owner: carrier.
 */
public final class SimCardItem extends Item {
    /** {@code gen} rises with each insertion, so that a copied item goes dead. */
    public record Ref(UUID simId, int gen) {
    }

    private static final Codec<Ref> CODEC = RecordCodecBuilder.create(instance -> instance.group(
            UUIDUtil.CODEC.fieldOf("id").forGetter(Ref::simId),
            Codec.INT.fieldOf("gen").forGetter(Ref::gen)).apply(instance, Ref::new));

    public static final DataComponentType<Ref> SIM = DataComponentType.<Ref>builder()
            .persistent(CODEC)
            .networkSynchronized(StreamCodec.composite(
                    UUIDUtil.STREAM_CODEC, Ref::simId,
                    ByteBufCodecs.VAR_INT, Ref::gen,
                    Ref::new))
            .build();

    /** What a written card shows. No secrets. */
    public record Label(String number, String name) {
    }

    private static final Codec<Label> LABEL_CODEC = RecordCodecBuilder.create(instance -> instance.group(
            Codec.STRING.fieldOf("number").forGetter(Label::number),
            Codec.STRING.fieldOf("name").forGetter(Label::name)).apply(instance, Label::new));

    public static final DataComponentType<Label> LABEL = DataComponentType.<Label>builder()
            .persistent(LABEL_CODEC)
            .networkSynchronized(StreamCodec.composite(
                    ByteBufCodecs.STRING_UTF8, Label::number,
                    ByteBufCodecs.STRING_UTF8, Label::name,
                    Label::new))
            .build();

    /** What a drive's {@code disk.getLabel()} says. Nothing on the card is a file system. */
    public static final IMedia MEDIA = new IMedia() {
        @Override
        public String getLabel(HolderLookup.Provider registries, ItemStack stack) {
            var label = stack.get(LABEL);
            return label == null ? null : label.number();
        }
    };

    public SimCardItem(Properties properties) {
        super(properties);
    }

    /**
     * Puts the card into the phone, in the inventory or from the hand. The client only moves the two item
     * components, which the server then decides about (in creative mode the client's items are what counts).
     * Returns false if nothing was changed; the holder has then been told why.
     */
    public static boolean putIn(Player player, ItemStack phone, ItemStack card) {
        if (!(player instanceof ServerPlayer server)) {
            if (phone.get(SIM) != null) return false; // a blank card in the way is for the server to swap
            var ref = card.get(SIM);
            phone.set(SIM, new Ref(ref == null ? UUID.randomUUID() : ref.simId(), ref == null ? 1 : ref.gen() + 1));
            card.shrink(1);
            return true;
        }
        var label = card.get(LABEL);
        try {
            var sims = Sims.get(server.server);
            // A blank card tried first makes way for a written one.
            if (label != null && phone.get(SIM) != null) sims.removeBlank(server, phone);
            sims.insert(phone, card, CellphoneItem.id(phone));
        } catch (NetException e) {
            say(server, switch (e.code) {
                case "used" -> Component.translatable("gui.trunkline.cell.sim.put.replaced");
                case "exists" -> Component.translatable("gui.trunkline.cell.sim.put.full");
                default -> Component.translatable("gui.trunkline.cell.sim.put.failed", e.getMessage());
            });
            return false;
        }
        if (label == null) {
            say(server, Component.translatable("gui.trunkline.cell.sim.put.blank"));
        } else if (label.name().isEmpty()) {
            say(server, Component.translatable("gui.trunkline.cell.sim.put.hello", label.number()));
        } else {
            say(server, Component.translatable("gui.trunkline.cell.sim.put.hello.named", label.name(), label.number()));
        }
        return true;
    }

    private static void say(ServerPlayer player, Component line) {
        player.displayClientMessage(line, false);
    }

    /** Using the card while the other hand holds a phone without one. */
    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        var stack = player.getItemInHand(hand);
        var phone = player.getItemInHand(hand == InteractionHand.MAIN_HAND ? InteractionHand.OFF_HAND
                : InteractionHand.MAIN_HAND);
        if (!(phone.getItem() instanceof CellphoneItem) || phone.get(SIM) != null && stack.get(LABEL) == null) {
            return InteractionResultHolder.pass(stack);
        }
        if (player instanceof ServerPlayer server) CellphoneItem.putInAndOpen(server, phone, stack);
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    /** A card written before cards had a label gets one. */
    @Override
    public void inventoryTick(ItemStack stack, Level level, Entity entity, int slot, boolean selected) {
        if (level.getServer() == null || stack.get(SIM) == null || stack.get(LABEL) != null
                || level.getGameTime() % 40 != 0) return;
        var label = Sims.get(level.getServer()).label(stack.get(SIM).simId());
        if (label != null) stack.set(LABEL, label);
    }

    @Override
    public Component getName(ItemStack stack) {
        return stack.get(LABEL) == null ? Component.translatable("item.trunkline.sim_card.blank") : super.getName(stack);
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> lines, TooltipFlag flag) {
        var label = stack.get(LABEL);
        if (label != null) {
            lines.add(Component.translatable("tooltip.trunkline.sim_card.number", label.number())
                    .withStyle(ChatFormatting.WHITE));
            if (!label.name().isEmpty()) {
                lines.add(Component.literal(label.name()).withStyle(ChatFormatting.GRAY));
            }
        }
        TooltipItems.describe(this, lines);
    }
}
