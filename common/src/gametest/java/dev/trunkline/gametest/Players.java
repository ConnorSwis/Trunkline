package dev.trunkline.gametest;

import com.mojang.authlib.GameProfile;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.phys.Vec3;

/** Server players without a client, which remember what they are told. */
final class Players {
    static final class Recorder extends ServerPlayer {
        final List<Component> messages = new ArrayList<>();
        /** The test server gives operators no level of its own. */
        boolean operator;

        private Recorder(MinecraftServer server, ServerLevel level, GameProfile profile, ClientInformation info) {
            super(server, level, profile, info);
        }

        @Override
        public boolean hasPermissions(int level) {
            return operator || super.hasPermissions(level);
        }

        @Override
        public void sendSystemMessage(Component message, boolean overlay) {
            messages.add(message);
        }

        @Override
        public void sendSystemMessage(Component message) {
            messages.add(message);
        }

        void standAt(GameTestHelper helper, BlockPos relative) {
            var at = Vec3.atBottomCenterOf(helper.absolutePos(relative));
            moveTo(at.x, at.y, at.z, 0, 0);
        }

        /** The commands behind the buttons of every message received. */
        List<String> buttons() {
            var out = new ArrayList<String>();
            messages.forEach(message -> collect(message, out));
            return out;
        }

        private static void collect(Component part, List<String> out) {
            var click = part.getStyle().getClickEvent();
            if (click != null && click.getAction() == ClickEvent.Action.RUN_COMMAND) out.add(click.getValue());
            part.getSiblings().forEach(sibling -> collect(sibling, out));
        }

        /** Runs a command as if typed; returns whether it succeeded. */
        boolean type(String command) {
            var before = new int[] { 0 };
            var source = createCommandSourceStack().withCallback((success, result) -> {
                if (success) before[0]++;
            });
            server.getCommands().performPrefixedCommand(source, command);
            return before[0] > 0;
        }

        void leave() {
            server.getPlayerList().remove(this);
        }
    }

    private Players() {
    }

    static Recorder join(GameTestHelper helper, String name, BlockPos at) {
        var server = helper.getLevel().getServer();
        var profile = new GameProfile(UUID.randomUUID(), name);
        var cookie = CommonListenerCookie.createInitial(profile, false);
        var player = new Recorder(server, helper.getLevel(), profile, cookie.clientInformation());
        var connection = new Connection(PacketFlow.SERVERBOUND);
        new EmbeddedChannel(connection);
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        player.standAt(helper, at);
        player.messages.clear();
        return player;
    }
}
