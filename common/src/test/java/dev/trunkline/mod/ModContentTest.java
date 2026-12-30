package dev.trunkline.mod;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import dev.trunkline.platform.BlockMenuFactory;
import dev.trunkline.platform.Platform;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * The registry names saved worlds hold, and their order, as before the NeoForge port. The two computer upgrade
 * types are left out: naming ComputerCraft's registries needs the mod, which only the GameTests run with.
 */
class ModContentTest {
    private static final List<String> BLOCKS = List.of("copper_cable", "fiber_cable", "patch_cable",
            "network_interface", "network_switch", "router", "registry_node", "server_rack", "access_point",
            "radio_tower", "tower_mast", "backbone_terminal", "phone", "fax_machine", 
            "pickup_locker", "signal_lamp", "cable_tap", "network_relay");

    private static final class TestPlatform implements Platform {
        @Override
        public Path configDir() {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean place(ServerPlayer player, BlockPos pos, net.minecraft.world.level.block.state.BlockState state) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isModLoaded(String id) {
            return false;
        }

        @Override
        public CreativeModeTab.Builder creativeTab() {
            return CreativeModeTab.builder(CreativeModeTab.Row.TOP, 0);
        }

        @Override
        @SuppressWarnings("unchecked")
        public <M extends AbstractContainerMenu> MenuType<M> blockMenu(BlockMenuFactory<M> factory) {
            // Any menu type will do: only the loaders can make the real one.
            return (MenuType<M>) (MenuType<?>) MenuType.GENERIC_9x1;
        }

        @Override
        public void openBlockMenu(ServerPlayer player, MenuProvider menu, BlockPos pos) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean canSend(ServerPlayer player, CustomPacketPayload.Type<?> type) {
            return false;
        }

        @Override
        public void send(ServerPlayer player, CustomPacketPayload payload) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean mayBreak(ServerPlayer player, BlockPos pos) {
            throw new UnsupportedOperationException();
        }
    }

    @BeforeAll
    static void openRegistries() throws ReflectiveOperationException {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        Platform.bind(new TestPlatform());
        // Vanilla closes its registries at the end of its bootstrap; creating blocks and items needs them open.
        for (var registry : List.of(BuiltInRegistries.BLOCK, BuiltInRegistries.ITEM,
                BuiltInRegistries.BLOCK_ENTITY_TYPE)) {
            var frozen = MappedRegistry.class.getDeclaredField("frozen");
            frozen.setAccessible(true);
            frozen.set(registry, false);
            var holders = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            holders.setAccessible(true);
            holders.set(registry, new IdentityHashMap<>());
        }
    }

    private static List<ModContent.Entry<?>> own() {
        var entries = new ArrayList<ModContent.Entry<?>>();
        ModContent.registerOwn(ModContent.collector(entries));
        return entries;
    }

    private static List<String> names(ResourceKey<? extends Registry<?>> registry) {
        return own().stream().filter(entry -> entry.registry().equals(registry)).map(entry -> {
            assertEquals("trunkline", entry.id().getNamespace());
            return entry.id().getPath();
        }).toList();
    }

    @Test
    void registryNamesAndTheirOrderAreKept() {
        // The items which are not blocks came between the older blocks and the newer ones.
        var items = new ArrayList<>(BLOCKS.subList(0, 15));
        items.addAll(List.of("fax_page", "network_analyzer", "wireless_nic", "handset", "cellphone",
                "sim_card", "router_upgrade_advanced", "router_upgrade_enterprise",
                "router_upgrade_carrier", "cable_spool"));
        items.addAll(BLOCKS.subList(15, BLOCKS.size()));
        assertEquals(BLOCKS, names(Registries.BLOCK));
        assertEquals(items, names(Registries.ITEM));
        assertEquals(List.of("fax_page", "phone_id", "sim", "sim_label", "device"), names(Registries.DATA_COMPONENT_TYPE));
        assertEquals(List.of("device", "fax_machine", "pickup_locker", "signal_lamp", "cable_tap", "network_relay"),
                names(Registries.BLOCK_ENTITY_TYPE));
        assertEquals(List.of("fax_machine"), names(Registries.MENU));
        assertEquals(List.of("fax_copy", "clear_device"), names(Registries.RECIPE_SERIALIZER));
        assertEquals(List.of("main"), names(Registries.CREATIVE_MODE_TAB));
        assertEquals(BLOCKS.size() + items.size() + 5 + 6 + 1 + 2 + 1, own().size(), "something is listed which no line above names");
    }

    @Test
    void everyCallListsTheSameObjects() {
        var first = own();
        var second = own();
        assertEquals(first.size(), second.size());
        for (int i = 0; i < first.size(); i++) assertSame(first.get(i).value(), second.get(i).value());
    }

    /** A block entity with items which is not listed would take no items from pipes on NeoForge. */
    @Test
    void everyBlockEntityWithItemsIsListedForItemTransfer() {
        var holding = new ArrayList<>();
        var seen = 0;
        for (var entry : own()) {
            if (!(entry.value() instanceof BlockEntityType<?> type)) continue;
            var block = own().stream().map(ModContent.Entry::value)
                    .filter(value -> value instanceof Block candidate && type.isValid(candidate.defaultBlockState()))
                    .map(Block.class::cast).findFirst().orElseThrow();
            seen++;
            if (type.create(BlockPos.ZERO, block.defaultBlockState()) instanceof Container) holding.add(type);
        }
        assertEquals(6, seen); // network devices, fax machine, locker, lamp, tap and relay
        assertEquals(holding, ModContent.inventoryEntities());
    }

    @Test
    void theCreativeListsAndPeripheralsAreAsBefore() {
        assertEquals(BLOCKS.size(), ModContent.blocks().size());
        assertEquals(List.of(ModContent.NETWORK_ANALYZER, ModContent.WIRELESS_NIC, ModContent.HANDSET,
                ModContent.CELLPHONE, ModContent.SIM_CARD, ModContent.ROUTER_UPGRADE_ADVANCED,
                ModContent.ROUTER_UPGRADE_ENTERPRISE, ModContent.ROUTER_UPGRADE_CARRIER, ModContent.CABLE_SPOOL),
                ModContent.items());
        assertEquals(List.of(ModContent.DEVICE_ENTITY, ModContent.FAX_ENTITY, ModContent.LOCKER_ENTITY,
                ModContent.LAMP_ENTITY, ModContent.TAP_ENTITY, ModContent.RELAY_ENTITY), ModContent.peripheralEntities());
    }
}
