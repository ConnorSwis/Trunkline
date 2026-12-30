package dev.trunkline.client.fax;

import dev.trunkline.mod.fax.FaxMenu;
import dev.trunkline.mod.fax.FaxPackets;
import dev.trunkline.mod.fax.FaxPageItem;
import dev.trunkline.platform.ClientPayloadSink;
import dev.trunkline.platform.MenuScreenSink;
import net.minecraft.client.Minecraft;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;

/** Opens the fax machine's screen and printed fax pages. */
public final class FaxClient {
    private FaxClient() {
    }

    public static void payloads(ClientPayloadSink sink) {
        sink.on(FaxPackets.State.TYPE, state -> {
            if (Minecraft.getInstance().screen instanceof FaxScreen screen
                    && screen.getMenu().pos().equals(state.view().pos())) {
                screen.update(state.view());
            }
        });
        sink.on(FaxPackets.Answer.TYPE, answer -> {
            if (Minecraft.getInstance().screen instanceof FaxScreen screen) screen.answer(answer.ok(), answer.key());
        });
    }

    public static void menuScreens(MenuScreenSink sink) {
        sink.add(FaxMenu.TYPE, FaxScreen::new);
    }

    /** A right click with a printed fax page opens it; everything else passes. */
    public static InteractionResult useItem(Player player, Level level, InteractionHand hand) {
        var page = player.getItemInHand(hand).get(FaxPageItem.CONTENT);
        if (!level.isClientSide || page == null) return InteractionResult.PASS;
        Minecraft.getInstance().setScreen(new FaxPageScreen(page));
        return InteractionResult.SUCCESS;
    }
}
