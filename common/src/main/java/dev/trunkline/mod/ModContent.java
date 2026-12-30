package dev.trunkline.mod;

import dan200.computercraft.api.pocket.IPocketUpgrade;
import dan200.computercraft.api.turtle.ITurtleUpgrade;
import dan200.computercraft.api.upgrades.UpgradeType;
import dev.trunkline.core.graph.Medium;
import dev.trunkline.mod.block.AccessPointBlock;
import dev.trunkline.mod.block.BackboneBlock;
import dev.trunkline.mod.block.CableBlock;
import dev.trunkline.mod.block.DeviceStates;
import dev.trunkline.mod.block.FacingDeviceBlock;
import dev.trunkline.mod.block.HardwareBlock;
import dev.trunkline.mod.block.NicBlock;
import dev.trunkline.mod.block.RackBlock;
import dev.trunkline.mod.block.PatchCableBlock;
import dev.trunkline.mod.block.RadioTowerBlock;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.cell.SimCardItem;
import dev.trunkline.mod.locker.LockerBlock;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.device.ClearDeviceRecipe;
import dev.trunkline.mod.device.DevicePointer;
import dev.trunkline.mod.peripheral.PeripheralBlockEntity;
import dev.trunkline.mod.relay.NetworkRelayBlock;
import dev.trunkline.mod.relay.NetworkRelayBlockEntity;
import dev.trunkline.mod.tap.CableTapBlock;
import dev.trunkline.mod.tap.CableTapBlockEntity;
import dev.trunkline.mod.fax.FaxBlock;
import dev.trunkline.mod.fax.FaxBlockEntity;
import dev.trunkline.mod.fax.FaxCopyRecipe;
import dev.trunkline.mod.fax.FaxMenu;
import dev.trunkline.mod.fax.FaxPageItem;
import dev.trunkline.mod.block.PhoneBlock;
import dev.trunkline.mod.block.TowerMastBlock;
import dev.trunkline.mod.item.AnalyzerItem;
import dev.trunkline.mod.lamp.SignalLampBlock;
import dev.trunkline.mod.lamp.SignalLampBlockEntity;
import dev.trunkline.mod.item.TooltipItems;
import dev.trunkline.mod.item.CableSpoolItem;
import dev.trunkline.mod.item.UpgradeItem;
import dev.trunkline.mod.upgrade.WirelessNicPocketUpgrade;
import dev.trunkline.mod.upgrade.WirelessNicTurtleUpgrade;
import dev.trunkline.platform.ContentSink;
import dev.trunkline.platform.Platform;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;

/**
 * Every object the mod registers: blocks, items, block entities, item components, the menu, the recipe serializer,
 * the creative tab and the computer upgrades. Creating them registers nothing; {@link #register} lists them and the
 * loader adds them. The class may only be touched while the registries are open and the platform is bound.
 */
public final class ModContent {
    /** One registered object. */
    public record Entry<T>(ResourceKey<? extends Registry<T>> registry, ResourceLocation id, T value) {
    }

    private static final List<Block> BLOCKS = new ArrayList<>();
    private static final List<Item> ITEMS = new ArrayList<>();
    /** By name, in registration order. */
    private static final Map<ResourceLocation, Block> BLOCK_IDS = new LinkedHashMap<>();
    /** By name, in registration order; the blocks' items too. */
    private static final Map<ResourceLocation, Item> ITEM_IDS = new LinkedHashMap<>();

    public static final Block COPPER_CABLE = block("copper_cable", new CableBlock(Medium.COPPER, cable(MapColor.COLOR_ORANGE)));
    public static final Block FIBER_CABLE = block("fiber_cable", new CableBlock(Medium.FIBER, cable(MapColor.COLOR_CYAN)));
    public static final Block PATCH_CABLE = block("patch_cable",
            new PatchCableBlock(cable(MapColor.COLOR_ORANGE).noCollission().dynamicShape()));
    public static final Block NETWORK_INTERFACE = device("network_interface", DeviceType.NIC);
    public static final Block NETWORK_SWITCH = device("network_switch", DeviceType.SWITCH);
    public static final Block ROUTER = device("router", DeviceType.ROUTER);
    public static final Block REGISTRY_NODE = device("registry_node", DeviceType.REGISTRY);
    public static final Block SERVER_RACK = device("server_rack", DeviceType.RACK);
    public static final Block ACCESS_POINT = block("access_point",
            new AccessPointBlock(metal().noOcclusion()));
    public static final Block RADIO_TOWER = block("radio_tower",
            new RadioTowerBlock(metal().noOcclusion()));
    public static final Block TOWER_MAST = block("tower_mast", new TowerMastBlock(metal().noOcclusion()));
    public static final Block BACKBONE_TERMINAL = device("backbone_terminal", DeviceType.BACKBONE);
    public static final Block PHONE = block("phone", new PhoneBlock(metal().noOcclusion().forceSolidOn()
            .lightLevel(state -> state.getValue(DeviceStates.CALL) == DeviceStates.Call.RINGING ? 10 : 0)));

    public static final Block FAX_MACHINE = block("fax_machine", new FaxBlock(metal().noOcclusion()));
    public static final BlockEntityType<FaxBlockEntity> FAX_ENTITY = BlockEntityType.Builder
            .of(FaxBlockEntity::new, FAX_MACHINE).build(null);

    // The locker resists explosions; who may mine it is the block's own rule.
    public static final Block LOCKER = block("pickup_locker",
            new LockerBlock(metal().strength(2.5F, 1200F).noOcclusion()));
    public static final BlockEntityType<LockerBlockEntity> LOCKER_ENTITY =
            BlockEntityType.Builder.of(LockerBlockEntity::new, LOCKER).build(null);

    /** Printed by a fax machine only, so it has no recipe and is not among {@link #items()} or in the creative tab. */
    public static final Item FAX_PAGE = named("fax_page", new FaxPageItem(new Item.Properties().stacksTo(1)));

    public static final Item NETWORK_ANALYZER = item("network_analyzer", new AnalyzerItem(new Item.Properties().stacksTo(1)));
    public static final Item WIRELESS_NIC = item("wireless_nic", new TooltipItems.Plain(new Item.Properties()));
    public static final Item HANDSET = item("handset", new TooltipItems.Plain(new Item.Properties()));

    public static final Item CELLPHONE = item("cellphone", new CellphoneItem(new Item.Properties().stacksTo(1)));
    public static final Item SIM_CARD = item("sim_card", new SimCardItem(new Item.Properties().stacksTo(1)));

    public static final Item ROUTER_UPGRADE_ADVANCED = item("router_upgrade_advanced",
            new UpgradeItem("advanced", new Item.Properties()));
    public static final Item ROUTER_UPGRADE_ENTERPRISE = item("router_upgrade_enterprise",
            new UpgradeItem("enterprise", new Item.Properties()));
    public static final Item ROUTER_UPGRADE_CARRIER = item("router_upgrade_carrier",
            new UpgradeItem("carrier", new Item.Properties()));
    public static final Item CABLE_SPOOL = item("cable_spool", new CableSpoolItem(new Item.Properties().stacksTo(1)));

    public static final Block SIGNAL_LAMP = block("signal_lamp", new SignalLampBlock(metal().noOcclusion().forceSolidOn()
            .lightLevel(state -> state.getValue(DeviceStates.PATTERN) == DeviceStates.Pattern.OFF ? 0 : 12)));
    public static final Block CABLE_TAP = block("cable_tap", new CableTapBlock(metal().noOcclusion()));
    public static final Block NETWORK_RELAY = block("network_relay", new NetworkRelayBlock(metal().noOcclusion()));
    public static final BlockEntityType<SignalLampBlockEntity> LAMP_ENTITY =
            BlockEntityType.Builder.of(SignalLampBlockEntity::new, SIGNAL_LAMP).build(null);
    public static final BlockEntityType<CableTapBlockEntity> TAP_ENTITY =
            BlockEntityType.Builder.of(CableTapBlockEntity::new, CABLE_TAP).build(null);
    public static final BlockEntityType<NetworkRelayBlockEntity> RELAY_ENTITY =
            BlockEntityType.Builder.of(NetworkRelayBlockEntity::new, NETWORK_RELAY).build(null);

    public static final UpgradeType<WirelessNicPocketUpgrade> POCKET_NIC =
            UpgradeType.simpleWithCustomItem(WirelessNicPocketUpgrade::new);
    public static final UpgradeType<WirelessNicTurtleUpgrade> TURTLE_NIC =
            UpgradeType.simpleWithCustomItem(WirelessNicTurtleUpgrade::new);

    public static final BlockEntityType<DeviceBlockEntity> DEVICE_ENTITY = BlockEntityType.Builder
            .of(DeviceBlockEntity::new, NETWORK_INTERFACE, NETWORK_SWITCH, ROUTER, REGISTRY_NODE, SERVER_RACK,
                    ACCESS_POINT, RADIO_TOWER, BACKBONE_TERMINAL, PHONE)
            .build(null);

    private static final CreativeModeTab TAB = Platform.get().creativeTab()
            .title(Component.translatable("itemGroup.trunkline.main"))
            .icon(() -> new ItemStack(ROUTER))
            .displayItems((parameters, output) -> {
                BLOCKS.forEach(output::accept);
                ITEMS.forEach(output::accept);
            })
            .build();

    private ModContent() {
    }

    private static BlockBehaviour.Properties cable(MapColor color) {
        return BlockBehaviour.Properties.of().mapColor(color).strength(0.4F).sound(SoundType.WOOL).noOcclusion();
    }

    // forceSolidOn above and on the lamp: water would wash away a block this small.
    private static BlockBehaviour.Properties metal() {
        return BlockBehaviour.Properties.of().mapColor(MapColor.METAL)
                .strength(2.5F).sound(SoundType.METAL).requiresCorrectToolForDrops();
    }

    private static Block device(String name, DeviceType type) {
        // None may hide what is beside it: the models have recesses, which would be dark inside a solid block.
        var properties = metal().noOcclusion();
        return block(name, switch (type) {
            case ROUTER, SWITCH -> new HardwareBlock(type, properties);
            case NIC -> new NicBlock(properties);
            case RACK -> new RackBlock(properties);
            case BACKBONE -> new BackboneBlock(properties);
            default -> new FacingDeviceBlock(type, properties);
        });
    }

    private static Block block(String name, Block block) {
        BLOCK_IDS.put(TrunklineMod.id(name), block);
        named(name, new TooltipItems.OfBlock(block, new Item.Properties()));
        BLOCKS.add(block);
        return block;
    }

    private static Item item(String name, Item item) {
        named(name, item);
        ITEMS.add(item);
        return item;
    }

    private static Item named(String name, Item item) {
        ITEM_IDS.put(TrunklineMod.id(name), item);
        return item;
    }

    public static List<Block> blocks() {
        return List.copyOf(BLOCKS);
    }

    /** The items which are not blocks. */
    public static List<Item> items() {
        return List.copyOf(ITEMS);
    }

    /** The block entity types which have a peripheral: each entity gives it by {@code peripheral()}. */
    public static List<BlockEntityType<? extends PeripheralBlockEntity>> peripheralEntities() {
        return List.of(DEVICE_ENTITY, FAX_ENTITY, LOCKER_ENTITY, LAMP_ENTITY, TAP_ENTITY, RELAY_ENTITY);
    }

    /**
     * The block entity types which hold items ({@code Container}). Fabric offers every one of them to item transfer
     * by itself; NeoForge has to be told, or pipes and ComputerCraft's inventory methods would not see them.
     */
    public static List<BlockEntityType<? extends BlockEntity>> inventoryEntities() {
        return List.of(FAX_ENTITY);
    }

    /** Lists every registered object, the same ones on every call. */
    public static void register(ContentSink sink) {
        registerOwn(sink);
        // ComputerCraft's own registries: naming them needs the mod itself, not only its API.
        sink.add(IPocketUpgrade.typeRegistry(), TrunklineMod.id("wireless_nic"), POCKET_NIC);
        sink.add(ITurtleUpgrade.typeRegistry(), TrunklineMod.id("wireless_nic"), TURTLE_NIC);
    }

    /** All but the computer upgrades, which the unit tests cannot name. */
    static void registerOwn(ContentSink sink) {
        sink.add(Registries.DATA_COMPONENT_TYPE, TrunklineMod.id("fax_page"), FaxPageItem.CONTENT);
        sink.add(Registries.DATA_COMPONENT_TYPE, TrunklineMod.id("phone_id"), CellphoneItem.PHONE_ID);
        sink.add(Registries.DATA_COMPONENT_TYPE, TrunklineMod.id("sim"), SimCardItem.SIM);
        sink.add(Registries.DATA_COMPONENT_TYPE, TrunklineMod.id("sim_label"), SimCardItem.LABEL);
        sink.add(Registries.DATA_COMPONENT_TYPE, TrunklineMod.id("device"), DevicePointer.TYPE);
        BLOCK_IDS.forEach((id, block) -> sink.add(Registries.BLOCK, id, block));
        ITEM_IDS.forEach((id, item) -> sink.add(Registries.ITEM, id, item));
        sink.add(Registries.BLOCK_ENTITY_TYPE, TrunklineMod.id("device"), DEVICE_ENTITY);
        sink.add(Registries.BLOCK_ENTITY_TYPE, TrunklineMod.id("fax_machine"), FAX_ENTITY);
        sink.add(Registries.BLOCK_ENTITY_TYPE, TrunklineMod.id("pickup_locker"), LOCKER_ENTITY);
        sink.add(Registries.BLOCK_ENTITY_TYPE, TrunklineMod.id("signal_lamp"), LAMP_ENTITY);
        sink.add(Registries.BLOCK_ENTITY_TYPE, TrunklineMod.id("cable_tap"), TAP_ENTITY);
        sink.add(Registries.BLOCK_ENTITY_TYPE, TrunklineMod.id("network_relay"), RELAY_ENTITY);
        sink.add(Registries.MENU, TrunklineMod.id("fax_machine"), FaxMenu.TYPE);
        sink.add(Registries.RECIPE_SERIALIZER, TrunklineMod.id("fax_copy"), FaxCopyRecipe.SERIALIZER);
        sink.add(Registries.RECIPE_SERIALIZER, TrunklineMod.id("clear_device"), ClearDeviceRecipe.SERIALIZER);
        sink.add(Registries.CREATIVE_MODE_TAB, TrunklineMod.id("main"), TAB);
    }

    /** What {@link #register} lists, in its order. */
    public static List<Entry<?>> contents() {
        var entries = new ArrayList<Entry<?>>();
        register(collector(entries));
        return List.copyOf(entries);
    }

    static ContentSink collector(List<Entry<?>> entries) {
        return new ContentSink() {
            @Override
            public <T> void add(ResourceKey<? extends Registry<T>> registry, ResourceLocation id, T value) {
                entries.add(new Entry<>(registry, id, value));
            }
        };
    }
}
