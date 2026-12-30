package dev.trunkline.mod.voice;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.NodeSpec;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;

/**
 * Two computers' phones and a phone node on one placed cable. No Lua runs: the telephones are driven through
 * the core's Java interface, as the gameplay code will.
 */
public final class CallRig {
    public static final int ALICE_PHONE = 91001, BOB_PHONE = 91002;
    private static final BlockPos ALICE_NIC = new BlockPos(0, 2, 1);
    private static final BlockPos BOB_NIC = new BlockPos(4, 2, 1);
    private static final BlockPos CABLE = new BlockPos(2, 2, 1);
    private static final BlockPos DESK = new BlockPos(2, 2, 2);

    public final GameTestHelper helper;
    public final NetEngine engine;
    public final NodePos desk;
    public final int deskPhone;

    CallRig(GameTestHelper helper) {
        this.helper = helper;
        var network = NetworkService.current();
        helper.assertTrue(network != null && network.engine() != null, "the network is not running");
        engine = network.engine();
        helper.setBlock(ALICE_NIC, ModContent.NETWORK_INTERFACE);
        for (int x = 1; x <= 3; x++) helper.setBlock(new BlockPos(x, 2, 1), ModContent.COPPER_CABLE);
        helper.setBlock(BOB_NIC, ModContent.NETWORK_INTERFACE);
        computer(ALICE_PHONE, ALICE_NIC, "10.44.0.1", "100");
        computer(BOB_PHONE, BOB_NIC, "10.44.0.2", "200");
        // There is no phone block yet, so the graph node is put directly.
        desk = Positions.node(helper.getLevel(), helper.absolutePos(DESK));
        engine.put(NodeSpec.device(desk, NodeKind.PHONE));
        deskPhone = engine.phones().hostId(desk);
        engine.host(deskPhone).configureStatic("eth0", Cidr.parse("10.44.0.9/24"), null, List.of());
        engine.phones().configure(deskPhone, new PhoneConfig("900", null, null, null, null));
    }

    private void computer(int id, BlockPos nic, String address, String number) {
        engine.attachNic(id, "eth0", Positions.node(helper.getLevel(), helper.absolutePos(nic)));
        engine.host(id).start();
        engine.host(id).configureStatic("eth0", Cidr.parse(address + "/24"), null, List.of());
        engine.phones().configure(id, new PhoneConfig(number, null, null, null, null));
    }

    public PhoneState state(int host) {
        return engine.phones().status(host).state();
    }

    public void expect(int host, PhoneState state) {
        helper.assertTrue(state(host) == state, "phone " + host + " is " + state(host) + ", not " + state);
    }

    public void cutCable() {
        helper.setBlock(CABLE, Blocks.AIR);
    }

    public void repairCable() {
        helper.setBlock(CABLE, ModContent.COPPER_CABLE);
    }

    /** A mock server player standing {@code east} blocks from the start of the cable. */
    public ServerPlayer player(double east) {
        var player = helper.makeMockServerPlayerInLevel();
        stand(player, east);
        return player;
    }

    public void stand(ServerPlayer player, double east) {
        var origin = helper.absolutePos(new BlockPos(0, 2, 3));
        player.setPos(origin.getX() + 0.5 + east, origin.getY(), origin.getZ() + 0.5);
    }

    /** Puts CC: Tweaked's pocket computer with this computer id in the player's inventory. */
    @SuppressWarnings("unchecked")
    public void givePocket(ServerPlayer player, int computerId) {
        var item = BuiltInRegistries.ITEM.get(ResourceLocation.parse("computercraft:pocket_computer_advanced"));
        var type = (DataComponentType<Object>) BuiltInRegistries.DATA_COMPONENT_TYPE.get(
                ResourceLocation.parse("computercraft:computer_id"));
        var stack = new ItemStack(item);
        stack.set(type, type.codecOrThrow().parse(NbtOps.INSTANCE, IntTag.valueOf(computerId)).getOrThrow());
        helper.assertTrue(player.getInventory().add(stack), "the inventory is full");
    }

    public void clear() {
        for (int id : new int[] { ALICE_PHONE, BOB_PHONE }) {
            engine.host(id).stop();
            engine.detachNic(id, "eth0");
        }
        engine.remove(desk);
        for (int x = 0; x <= 4; x++) helper.setBlock(new BlockPos(x, 2, 1), Blocks.AIR);
    }

    void runWithoutVoiceMod() {
        var call = new String[1];
        helper.startSequence()
                .thenIdle(5)
                .thenExecute(() -> call[0] = engine.phones().dial(ALICE_PHONE, "ip:10.44.0.2", true))
                .thenWaitUntil(() -> expect(BOB_PHONE, PhoneState.RINGING_IN))
                .thenExecute(() -> helper.assertTrue(engine.phones().answer(BOB_PHONE, call[0]), "answer"))
                .thenWaitUntil(() -> expect(ALICE_PHONE, PhoneState.ACTIVE))
                .thenIdle(5)
                .thenExecute(() -> {
                    var status = engine.phones().voiceStatusOf(ALICE_PHONE);
                    helper.assertTrue(status.equals("no_voice_mod"), "voice status " + status);
                    helper.assertTrue(VoiceMod.snapshot().routes().isEmpty(), "routes without a voice mod");
                    clear();
                })
                .thenSucceed();
    }
}
