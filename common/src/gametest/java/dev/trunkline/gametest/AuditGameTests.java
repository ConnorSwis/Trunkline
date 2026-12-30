package dev.trunkline.gametest;

import static dev.trunkline.gametest.GameTests.EMPTY_STRUCTURE;

import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.gui.screen.RouterView.RuleRow;
import dev.trunkline.mod.gui.screen.ScreenAction;
import dev.trunkline.mod.gui.screen.SwitchView;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.gui.phone.PhoneAction;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.ItemInteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/** What audits of the finished mod found wrong for players. */
public final class AuditGameTests {
    private static String key(Component component) {
        return component.getContents() instanceof TranslatableContents t ? t.getKey() : "";
    }


    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 600)
    public void theExampleModEchoesADatagram(GameTestHelper helper) {
        var router = new BlockPos(2, 2, 2);
        var cable = router.west();
        var echo = cable.west();
        var other = router.east(2);
        var owner = Players.join(helper, "moddev", new BlockPos(2, 2, 4));
        Devices.place(helper, router, ModContent.ROUTER, owner);
        helper.setBlock(cable, ModContent.COPPER_CABLE);
        helper.setBlock(router.east(), ModContent.COPPER_CABLE);
        helper.setBlock(echo, dev.trunkline.example.EchoMod.BLOCK);
        helper.setBlock(other, dev.trunkline.example.EchoMod.BLOCK);
        var server = dev.trunkline.example.EchoMod.start(helper.getLevel(), helper.absolutePos(echo));
        var client = dev.trunkline.api.TrunklineApi.get(helper.getLevel().getServer())
                .serviceHost(helper.getLevel(), helper.absolutePos(other));
        var socket = client.openDatagram(0);
        var sent = new boolean[1];
        helper.succeedWhen(() -> {
            helper.assertTrue(server.address().isPresent() && client.address().isPresent(), "no addresses");
            if (!sent[0]) {
                sent[0] = true;
                client.sendDatagram(socket, server.address().get(), dev.trunkline.example.EchoMod.PORT,
                        "hello".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            var reply = client.receiveDatagram(socket);
            helper.assertTrue(reply.isPresent()
                    && new String(reply.get().data(), java.nio.charset.StandardCharsets.UTF_8).equals("hello"), "no echo");
            owner.leave();
            Network.clear(helper, echo, cable, router, router.east(), other);
        });
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void everyRecipeCanBeUnlocked(GameTestHelper helper) {
        var server = helper.getLevel().getServer();
        var unlocked = server.getAdvancements().getAllAdvancements().stream()
                .flatMap(a -> a.value().rewards().recipes().stream()).collect(java.util.stream.Collectors.toSet());
        var missing = new ArrayList<String>();
        for (var recipe : server.getRecipeManager().getRecipes()) {
            if (recipe.id().getNamespace().equals("trunkline") && !unlocked.contains(recipe.id())) {
                missing.add(recipe.id().getPath());
            }
        }
        helper.assertTrue(missing.isEmpty(), "no advancement unlocks " + missing);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void everyItemSaysWhatItIsFor(GameTestHelper helper) {
        var silent = new ArrayList<String>();
        for (var item : BuiltInRegistries.ITEM) {
            var id = BuiltInRegistries.ITEM.getKey(item);
            if (!id.getNamespace().equals("trunkline")) continue;
            var lines = new ArrayList<Component>();
            item.appendHoverText(new ItemStack(item), Item.TooltipContext.of(helper.getLevel()), lines,
                    TooltipFlag.NORMAL);
            if (lines.stream().filter(line -> key(line).equals("tooltip.trunkline." + id.getPath())).count() != 1) {
                silent.add(id.getPath());
            }
        }
        helper.assertTrue(silent.isEmpty(), "no tooltip for " + silent);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void theAnalyzerSpeaksThePlayersLanguage(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "linguist", new BlockPos(2, 2, 4));
        try {
            Devices.place(helper, pos, ModContent.NETWORK_SWITCH, owner);
            var view = (SwitchView) Network.service(helper).screens().open(owner, helper.absolutePos(pos));
            // What the screen says is translation keys (or keys marked with @ among their arguments) and numbers.
            var spoken = new ArrayList<>(List.of(view.health().sentence()));
            view.health().problems().forEach(problem -> spoken.add(problem.text()));
            var fixed = spoken.stream().filter(m -> !m.key().startsWith("gui.trunkline.")
                    || m.args().stream().anyMatch(a -> !a.startsWith("@") && !a.matches("[0-9]+"))).toList();
            helper.assertTrue(fixed.isEmpty(), "fixed English in the screen: " + fixed);
            Network.service(helper).screens().close(owner);
        } finally {
            owner.leave();
        }
        Network.clear(helper, pos);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void oneClickCannotBlockEverything(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "clicker", new BlockPos(2, 2, 4));
        try {
            Devices.place(helper, pos, ModContent.ROUTER, owner);
            var screens = Network.service(helper).screens();
            var at = helper.absolutePos(pos);
            var view = (RouterView) screens.open(owner, at);
            // An empty form sends nothing chosen: the server must not turn that into a rule against everything.
            helper.assertTrue(!screens.act(owner, at, view.revision(),
                    new ScreenAction.AddRule(-1, new RuleRow("", "", "", "", 0, 0))).ok(),
                    "a rule was added by one click");
            helper.assertTrue(Network.engine(helper).router(Network.pos(helper, pos)).firewall().isEmpty(), "rule");
            screens.close(owner);
        } finally {
            owner.leave();
        }
        Network.clear(helper, pos);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void devicesOpenWithABlockInTheHand(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var owner = Players.join(helper, "builder", new BlockPos(2, 2, 4));
        try {
            Devices.place(helper, pos, ModContent.ROUTER, owner);
            var stack = new ItemStack(Items.STONE);
            owner.setItemInHand(InteractionHand.MAIN_HAND, stack);
            var at = helper.absolutePos(pos);
            var result = helper.getLevel().getBlockState(at).useItemOn(stack, helper.getLevel(), owner,
                    InteractionHand.MAIN_HAND, new BlockHitResult(Vec3.atCenterOf(at), Direction.UP, at, false));
            helper.assertTrue(result != ItemInteractionResult.SKIP_DEFAULT_BLOCK_INTERACTION, "stone is placed instead");
        } finally {
            owner.leave();
        }
        Network.clear(helper, pos);
        helper.succeed();
    }

    @GameTest(template = EMPTY_STRUCTURE)
    public void aClonedAccessPointKeepsItsKey(GameTestHelper helper) {
        var pos = new BlockPos(2, 2, 2);
        var copy = new BlockPos(5, 2, 2);
        var owner = Players.join(helper, "cloner", new BlockPos(2, 2, 4));
        Devices.place(helper, pos, ModContent.ACCESS_POINT, owner);
        Network.service(helper).changeSettings(Network.pos(helper, pos),
                java.util.Map.of("ssid", "cloned-lan", "key", "correct horse"));
        var from = helper.absolutePos(pos);
        var to = helper.absolutePos(copy);
        var server = helper.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(),
                "clone " + from.getX() + " " + from.getY() + " " + from.getZ() + " " + from.getX() + " "
                        + from.getY() + " " + from.getZ() + " " + to.getX() + " " + to.getY() + " " + to.getZ());
        helper.assertTrue(helper.getLevel().getBlockEntity(to) instanceof DeviceBlockEntity, "not cloned");
        helper.runAfterDelay(3, () -> {
            // Since internet contract section 14 a copied block is a blank device: the key stays with the original.
            var node = Network.node(helper, copy);
            helper.assertTrue(node != null && node.attribute("key").isEmpty()
                    && !node.attribute("ssid").equals("cloned-lan")
                    && node.attribute("owner").equals(owner.getUUID().toString()), "the copy is " + node);
            helper.assertTrue(Network.node(helper, pos).attribute("key").equals("correct horse"), "the original");
            owner.leave();
            Network.clear(helper, pos, copy);
            helper.succeed();
        });
    }

    @GameTest(template = EMPTY_STRUCTURE, timeoutTicks = 2000)
    public void thePhoneScreenKeepsUpWithTheCall(GameTestHelper helper) {
        var router = new BlockPos(3, 2, 2);
        var leftCable = new BlockPos(2, 2, 2);
        var left = new BlockPos(1, 2, 2);
        var rightCable = new BlockPos(4, 2, 2);
        var right = new BlockPos(5, 2, 2);
        var alice = Players.join(helper, "screena", new BlockPos(1, 2, 4));
        var bob = Players.join(helper, "screenb", new BlockPos(5, 2, 4));
        Devices.place(helper, router, ModContent.ROUTER, alice);
        helper.setBlock(leftCable, ModContent.COPPER_CABLE);
        helper.setBlock(rightCable, ModContent.COPPER_CABLE);
        Devices.place(helper, left, ModContent.PHONE, alice);
        Devices.place(helper, right, ModContent.PHONE, bob);
        var phones = Network.engine(helper).phones();
        var service = Network.service(helper);

        helper.startSequence()
                .thenWaitUntil(() -> {
                    for (var pos : new BlockPos[] { left, right }) {
                        helper.assertTrue(Network.engine(helper).builtinHost(Network.pos(helper, pos)).interfaces()
                                .getFirst().address() != null, "no address");
                    }
                })
                .thenExecute(() -> {
                    var address = Network.engine(helper).builtinHost(Network.pos(helper, right)).interfaces()
                            .getFirst().address().address().toString();
                    Devices.open(helper, alice, left);
                    helper.assertTrue(Devices.act(helper, alice, left, new PhoneAction.Dial("ip:" + address)).ok(), "dial");
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        phones.status(phones.hostId(Network.pos(helper, right))).state() == PhoneState.RINGING_IN,
                        "not ringing"))
                .thenExecute(() -> {
                    Devices.open(helper, bob, right);
                    var call = phones.status(phones.hostId(Network.pos(helper, right))).callId();
                    var answered = Devices.act(helper, bob, right, new PhoneAction.Answer(call));
                    // No voice mod here: do not say that a microphone is open.
                    helper.assertTrue(answered.ok() && answered.key().endsWith(".answered_silent"),
                            "the answerer is told: " + answered);
                })
                .thenWaitUntil(() -> helper.assertTrue(
                        phones.status(phones.hostId(Network.pos(helper, left))).state() == PhoneState.ACTIVE,
                        "caller not connected"))
                // Open screens follow the call within a few ticks.
                .thenIdle(10)
                .thenExecute(() -> {
                    var view = Devices.screens(helper).currentDesk(alice);
                    helper.assertTrue(view.call().state().equals("active"), "still says calling: " + view.call());
                    helper.assertTrue(view.call().name().isEmpty(), "a name for a bare address: " + view.call());
                    alice.leave();
                    bob.leave();
                    Network.clear(helper, left, leftCable, router, rightCable, right);
                })
                .thenSucceed();
    }
}
