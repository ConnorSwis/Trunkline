package dev.trunkline.neoforge.shots;

import dev.trunkline.shots.Harness;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientChatReceivedEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.gui.CreativeTabsScreenPage;
import net.neoforged.neoforge.common.NeoForge;

/** NeoForge's side of the client harness. */
@Mod(value = "trunkline_shots", dist = Dist.CLIENT)
public final class ShotsNeoForge {
    private boolean started;

    public ShotsNeoForge(IEventBus modBus) {
        Harness.start(ShotsNeoForge::creativePage);
        // NeoForge has no "client started" event: the first tick is the first moment the client is whole.
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Pre event) -> {
            if (started) return;
            started = true;
            Harness.started(Minecraft.getInstance());
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post event) -> Harness.tick(Minecraft.getInstance()));
        NeoForge.EVENT_BUS.addListener((ClientChatReceivedEvent event) -> Harness.message(event.getMessage(),
                event instanceof ClientChatReceivedEvent.System system && system.isOverlay()));
    }

    /** NeoForge's screen offers only the current page; the list of pages is a private field of its patch. */
    private static String creativePage(CreativeModeInventoryScreen screen, CreativeModeTab tab) {
        try {
            var field = CreativeModeInventoryScreen.class.getDeclaredField("pages");
            field.setAccessible(true);
            var pages = (List<?>) field.get(screen);
            int page = -1;
            for (int i = 0; i < pages.size(); i++) {
                if (((CreativeTabsScreenPage) pages.get(i)).getVisibleTabs().contains(tab)) page = i;
            }
            return "page=" + page + " current=" + pages.indexOf(screen.getCurrentPage());
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot read the creative screen's pages", e);
        }
    }
}
