package dev.trunkline.servertest;

import static com.mojang.brigadier.arguments.StringArgumentType.greedyString;
import static com.mojang.brigadier.arguments.StringArgumentType.getString;
import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.Payloads;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.NetworkBlock;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellphoneItem;
import dev.trunkline.mod.gui.phone.PhoneAction;
import dev.trunkline.mod.gui.phone.PhonePackets;
import dev.trunkline.mod.locker.LockerAction;
import dev.trunkline.mod.locker.LockerBlockEntity;
import dev.trunkline.mod.locker.LockerScreens;
import dev.trunkline.mod.net.Managed;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.platform.PayloadSink;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;

/**
 * For scripts/load only: many stand-in players at once, what they do with their phones, counting of what the server
 * would send to their clients, and a few looks into the engine. {@code /trunklinetest load <operation> <arguments>}.
 * Everything runs through the real services; a refusal is counted, not raised.
 */
final class LoadDriver {
    private LoadDriver() {
    }

    static ArgumentBuilder<CommandSourceStack, ?> load() {
        return literal("load").then(argument("line", greedyString()).executes(LoadDriver::run));
    }

    // ---- what the clients would receive ----

    private record Sent(MinecraftServer server, ServerPlayer player, Object message) {
    }

    private static final LinkedBlockingQueue<Sent> QUEUE = new LinkedBlockingQueue<>();
    private static final Map<String, AtomicLong> BYTES = new java.util.concurrent.ConcurrentHashMap<>();
    private static final Map<String, AtomicLong> PACKETS = new java.util.concurrent.ConcurrentHashMap<>();
    private static final AtomicLong UNCOUNTED = new AtomicLong();
    private static Thread counter;

    /** Encodes on a thread of its own, as a server's network threads would, so that the tick does not pay for it. */
    private static synchronized void startCounter(MinecraftServer server) {
        if (counter != null && counter.isAlive()) return;
        StreamCodec<ByteBuf, Packet<? super net.minecraft.network.protocol.game.ClientGamePacketListener>> codec =
                GameProtocols.CLIENTBOUND_TEMPLATE.bind(RegistryFriendlyByteBuf.decorator(server.registryAccess())).codec();
        counter = new Thread(() -> {
            var buffer = Unpooled.buffer(1 << 16);
            while (true) {
                try {
                    var sent = QUEUE.take();
                    count(codec, buffer, sent.message());
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "load-byte-counter");
        counter.setDaemon(true);
        counter.setPriority(Thread.MIN_PRIORITY);
        counter.start();
    }

    @SuppressWarnings("unchecked")
    private static void count(StreamCodec<ByteBuf, Packet<? super net.minecraft.network.protocol.game.ClientGamePacketListener>> codec,
            ByteBuf buffer, Object message) {
        if (message instanceof ClientboundBundlePacket bundle) {
            bundle.subPackets().forEach(p -> count(codec, buffer, p));
            return;
        }
        if (!(message instanceof Packet<?> packet)) return;
        try {
            buffer.clear();
            codec.encode(buffer, (Packet<? super net.minecraft.network.protocol.game.ClientGamePacketListener>) packet);
        } catch (RuntimeException e) {
            UNCOUNTED.incrementAndGet();
            return;
        }
        String kind;
        if (packet instanceof ClientboundCustomPayloadPacket custom) {
            var id = custom.payload().type().id();
            kind = id.getNamespace().equals("trunkline") ? "mod_payloads" : "other_payloads";
        } else {
            var name = packet.type().id().getPath();
            if (name.startsWith("block_entity")) kind = "block_entity";
            else if (name.startsWith("block_update") || name.startsWith("section_blocks")) kind = "block_updates";
            else if (name.startsWith("level_chunk") || name.startsWith("light_update")) kind = "chunks_and_light";
            else if (name.contains("entity") || name.contains("teleport") || name.contains("head")) kind = "entities";
            else kind = "other";
        }
        BYTES.computeIfAbsent(kind, k -> new AtomicLong()).addAndGet(buffer.writerIndex());
        PACKETS.computeIfAbsent(kind, k -> new AtomicLong()).incrementAndGet();
    }

    /** Takes every packet off the wire, so that nothing piles up, and answers chunk batches as a client would. */
    private static final class Wire extends ChannelOutboundHandlerAdapter {
        private final MinecraftServer server;
        private ServerPlayer player;

        Wire(MinecraftServer server) {
            this.server = server;
        }

        @Override
        public void write(ChannelHandlerContext context, Object message, ChannelPromise promise) {
            QUEUE.add(new Sent(server, player, message));
            if (message instanceof ClientboundChunkBatchFinishedPacket && player != null) {
                var who = player;
                server.tell(new net.minecraft.server.TickTask(server.getTickCount(),
                        () -> who.connection.chunkSender.onChunkBatchReceivedByClient(64f)));
            }
            promise.setSuccess();
        }
    }

    // ---- stand-ins ----

    private static UUID id(String kind, String name) {
        return UUID.nameUUIDFromBytes((kind + ":" + name).getBytes(StandardCharsets.UTF_8));
    }

    private static UUID phoneId(int n) {
        return id("phone", "p" + n);
    }

    private static ServerPlayer player(MinecraftServer server, int n) {
        return server.getPlayerList().getPlayer(id("player", "p" + n));
    }

    private static final List<CustomPacketPayload.Type<?>> TO_CLIENT = new ArrayList<>();

    /** What this server may send to a client, as the mod declares it. */
    private static synchronized List<CustomPacketPayload.Type<?>> toClient() {
        if (TO_CLIENT.isEmpty()) {
            Payloads.register(new PayloadSink() {
                @Override
                public <T extends CustomPacketPayload> void toClient(CustomPacketPayload.Type<T> type,
                        StreamCodec<? super RegistryFriendlyByteBuf, T> codec) {
                    TO_CLIENT.add(type);
                }

                @Override
                public <T extends CustomPacketPayload> void toServer(CustomPacketPayload.Type<T> type,
                        StreamCodec<? super RegistryFriendlyByteBuf, T> codec, BiConsumer<T, ServerPlayer> handler) {
                }
            });
        }
        return TO_CLIENT;
    }

    private static String channels = "unset";

    /** A real client announces which payloads it takes; without that the mod sends the stand-ins nothing. */
    private static void announce(ServerPlayer player, Connection connection) {
        var ids = toClient().stream().map(CustomPacketPayload.Type::id).toList();
        try {
            channels = ServerTestMod.announce(player, connection, ids);
        } catch (ReflectiveOperationException | RuntimeException e) {
            channels = "failed: " + e;
        }
    }

    private static boolean join(MinecraftServer server, int n, Vec3 at) {
        if (player(server, n) != null) return false;
        var name = "p" + n;
        var level = server.overworld();
        var profile = new GameProfile(id("player", name), name);
        var cookie = CommonListenerCookie.createInitial(profile, false);
        var player = new ServerPlayer(server, level, profile, ClientInformation.createDefault());
        var connection = new Connection(PacketFlow.SERVERBOUND);
        var channel = new EmbeddedChannel(connection);
        var wire = new Wire(server);
        channel.pipeline().addLast("load-wire", wire);
        wire.player = player;
        server.getPlayerList().placeNewPlayer(connection, player, cookie);
        announce(player, connection);
        player.moveTo(at.x, at.y, at.z, 0, 0);
        var wanted = phoneId(n);
        var inventory = player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (wanted.equals(CellphoneItem.id(inventory.getItem(slot)))) return true;
        }
        var stack = new ItemStack(ModContent.CELLPHONE);
        stack.set(CellphoneItem.PHONE_ID, wanted);
        inventory.add(stack);
        return true;
    }

    // ---- the engine ----

    private static String work() {
        var engine = NetworkService.current().engine();
        var work = engine.work();
        var out = new StringBuilder();
        out.append("refreshes=").append(work.refreshes()).append(" topologyBuilds=").append(work.topologyBuilds())
                .append(" partialBuilds=").append(work.partialBuilds())
                .append(" routeComputations=").append(work.routeComputations())
                .append(" refreshNanos=").append(work.refreshNanos())
                .append(" refreshMaxNanos=").append(work.refreshMaxNanos())
                .append(" mostInTick=").append(work.mostInTick())
                .append(" mostNanosInTick=").append(work.mostNanosInTick()).append(' ');
        work.phaseNanos().forEach((name, value) -> out.append("phase.").append(name).append('=').append(value).append(' '));
        work.callers().forEach((name, value) -> out.append("caller.").append(name).append('=').append(value).append(' '));
        work.reasons().forEach((name, value) -> out.append("reason.").append(name).append('=').append(value).append(' '));
        for (var gauge : engine.gauges()) out.append(gauge.id()).append('=').append(gauge.value()).append(' ');
        return out.toString().trim();
    }

    /** Derives everything again {@code times} times and says how long each took: the price of one rebuild. */
    private static String rebuild(int times) {
        var engine = NetworkService.current().engine();
        var out = new StringBuilder("ms=");
        for (int i = 0; i < times; i++) {
            out.append(i == 0 ? "" : ",").append(String.format(java.util.Locale.ROOT, "%.3f", engine.timedRefresh() / 1e6));
        }
        return out.toString();
    }

    // ---- operations ----

    private static final Map<String, Integer> REFUSED = new TreeMap<>();

    private static boolean attempt(Runnable action) {
        try {
            action.run();
            return true;
        } catch (NetException e) {
            REFUSED.merge(e.code, 1, Integer::sum);
            return false;
        } catch (RuntimeException e) {
            REFUSED.merge(e.getClass().getSimpleName(), 1, Integer::sum);
            return false;
        }
    }

    /** The stand-ins whose phone screen the last round of page requests opened. */
    private static final java.util.Set<Integer> SHOWN = new java.util.HashSet<>();

    /** Puts the phones away, as players do: an open screen costs the server something on every update. */
    private static int closeScreens(MinecraftServer server) {
        int closed = 0;
        for (int n : SHOWN) {
            var player = player(server, n);
            if (player == null) continue;
            player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(
                    new PhonePackets.Act(phoneId(n).toString(), 0, new PhoneAction.Close())));
            closed++;
        }
        SHOWN.clear();
        return closed;
    }

    private static List<Integer> online(MinecraftServer server, int of) {
        var out = new ArrayList<Integer>();
        for (int n = 1; n <= of; n++) if (player(server, n) != null) out.add(n);
        return out;
    }

    private static List<Integer> pick(MinecraftServer server, int of, int k, Random random) {
        var all = online(server, of);
        java.util.Collections.shuffle(all, random);
        return all.subList(0, Math.min(k, all.size()));
    }

    private static BlockPos pos(String[] word, int at) {
        return new BlockPos(Integer.parseInt(word[at]), Integer.parseInt(word[at + 1]), Integer.parseInt(word[at + 2]));
    }

    private static DeviceBlockEntity device(MinecraftServer server, BlockPos pos) {
        if (server.overworld().getBlockEntity(pos) instanceof DeviceBlockEntity entity) return entity;
        throw new IllegalArgumentException("no device at " + pos.toShortString());
    }

    private static void own(MinecraftServer server, BlockPos pos, String owner) {
        var service = NetworkService.current();
        var uuid = id("player", owner);
        device(server, pos).setOwner(uuid);
        service.blockPlaced(server.overworld(), pos, (NetworkBlock) server.overworld().getBlockState(pos).getBlock(), uuid);
    }

    private static int run(CommandContext<CommandSourceStack> context) {
        var source = context.getSource();
        var word = getString(context, "line").split(" ");
        String answer;
        try {
            answer = perform(source.getServer(), word);
        } catch (NetException e) {
            source.sendFailure(Component.literal("refused " + e.code + ": " + e.getMessage()));
            return 0;
        } catch (ReflectiveOperationException | RuntimeException e) {
            source.sendFailure(Component.literal("failed: " + e));
            return 0;
        }
        source.sendSuccess(() -> Component.literal(answer), false);
        return 1;
    }

    private static String done(int ok, int of) {
        return "ok=" + ok + " of=" + of;
    }

    private static String perform(MinecraftServer server, String[] w) throws ReflectiveOperationException {
        var level = server.overworld();
        startCounter(server);
        switch (w[0]) {
            // owner <pos> <name>
            case "owner" -> {
                own(server, pos(w, 1), w[4]);
                return "owned";
            }
            // settings <pos> key=value ...
            case "settings" -> {
                var changes = new java.util.HashMap<String, String>();
                for (int i = 4; i < w.length; i++) {
                    var pair = w[i].split("=", 2);
                    changes.put(pair[0], pair.length > 1 && !pair[1].isEmpty() ? pair[1] : null);
                }
                NetworkService.current().changeSettings(Positions.node(level, pos(w, 1)), changes);
                return "set";
            }
            // managed <pos> <home password>
            case "managed" -> {
                var service = NetworkService.current();
                var at = Positions.node(level, pos(w, 1));
                Managed.setHomePassword(service, at, w[4], false);
                service.changeSettings(at, java.util.Collections.singletonMap(DeviceSettings.MANAGED, "true"));
                return "managed";
            }
            // join <first> <last> <x> <y> <z> <dx> <dz> <per row> : all in this one tick
            case "join" -> {
                int first = Integer.parseInt(w[1]), last = Integer.parseInt(w[2]), row = Integer.parseInt(w[8]);
                var origin = pos(w, 3);
                int joined = 0;
                for (int n = first; n <= last; n++) {
                    int i = n - 1;
                    var at = new Vec3(origin.getX() + (i % row) * Integer.parseInt(w[6]) + 0.5, origin.getY(),
                            origin.getZ() + (i / row) * Integer.parseInt(w[7]) + 0.5);
                    if (join(server, n, at)) joined++;
                }
                return done(joined, last - first + 1) + " channels=" + channels;
            }
            case "leave" -> {
                int left = 0;
                for (int n = Integer.parseInt(w[1]); n <= Integer.parseInt(w[2]); n++) {
                    var player = player(server, n);
                    if (player == null) continue;
                    server.getPlayerList().remove(player);
                    left++;
                }
                return done(left, left);
            }
            // wifi <n> <ssid> <key>
            case "wifi" -> {
                int n = Integer.parseInt(w[1]);
                boolean ok = attempt(() -> CellService.current().join(player(server, n), phoneId(n), w[2], w[3]));
                return done(ok ? 1 : 0, 1) + " " + REFUSED;
            }
            // signup <of> <exchange> : every online phone without a number asks for one
            case "signup" -> {
                var cells = CellService.current();
                int ok = 0, have = 0, asked = 0;
                for (int n : online(server, Integer.parseInt(w[1]))) {
                    var player = player(server, n);
                    var state = new Object[1];
                    if (!attempt(() -> state[0] = cells.state(player, phoneId(n)))) continue;
                    if (((dev.trunkline.mod.cell.CellState) state[0]).number() != null) {
                        have++;
                        continue;
                    }
                    asked++;
                    if (attempt(() -> cells.signUp(player, phoneId(n), w[2], "p" + n))) ok++;
                }
                return done(ok, asked) + " have=" + have + " " + REFUSED;
            }
            // phones <of> : how the phones stand
            case "phones" -> {
                var cells = CellService.current();
                int online = 0, addressed = 0, numbered = 0, registered = 0, calling = 0;
                for (int n : online(server, Integer.parseInt(w[1]))) {
                    online++;
                    var player = player(server, n);
                    var state = new dev.trunkline.mod.cell.CellState[1];
                    if (!attempt(() -> state[0] = cells.state(player, phoneId(n)))) continue;
                    var s = state[0];
                    if (s.address() != null) addressed++;
                    if (s.number() != null) numbered++;
                    if (s.registered()) registered++;
                    var host = cells.hostId(phoneId(n));
                    if (host >= 0 && NetworkService.current().engine().phones().status(host).state() != PhoneState.IDLE) calling++;
                }
                return "online=" + online + " addressed=" + addressed + " numbered=" + numbered + " registered="
                        + registered + " in_call=" + calling;
            }
            // calls <of> <pairs> <seed> ; pickup <of> ; hangup <of>
            case "calls" -> {
                var cells = CellService.current();
                var chosen = pick(server, Integer.parseInt(w[1]), 2 * Integer.parseInt(w[2]),
                        new Random(Long.parseLong(w[3])));
                int ok = 0;
                for (int i = 0; i + 1 < chosen.size(); i += 2) {
                    int a = chosen.get(i), b = chosen.get(i + 1);
                    if (attempt(() -> {
                        var to = cells.state(player(server, b), phoneId(b)).number();
                        if (to == null) throw new NetException("no_number", "");
                        cells.dial(player(server, a), phoneId(a), to);
                    })) ok++;
                }
                return done(ok, chosen.size() / 2) + " " + REFUSED;
            }
            case "pickup", "hangup" -> {
                var cells = CellService.current();
                var phones = NetworkService.current().engine().phones();
                int ok = 0, of = 0;
                for (int n : online(server, Integer.parseInt(w[1]))) {
                    int host = cells.hostId(phoneId(n));
                    if (host < 0) continue;
                    var status = phones.status(host);
                    var state = status.state();
                    if (w[0].equals("pickup") ? state != PhoneState.RINGING_IN : state == PhoneState.IDLE) continue;
                    of++;
                    if (w[0].equals("pickup")) {
                        if (attempt(() -> cells.answer(player(server, n), phoneId(n), status.callId()))) ok++;
                    } else if (attempt(() -> cells.hangup(player(server, n), phoneId(n)))) {
                        ok++;
                    }
                }
                return done(ok, of) + " " + REFUSED;
            }
            // texts <of> <k> <seed>
            case "texts" -> {
                var cells = CellService.current();
                var random = new Random(Long.parseLong(w[3]));
                var chosen = pick(server, Integer.parseInt(w[1]), Integer.parseInt(w[2]), random);
                var all = online(server, Integer.parseInt(w[1]));
                int ok = 0;
                for (int n : chosen) {
                    int to = all.get(random.nextInt(all.size()));
                    if (attempt(() -> {
                        var number = cells.state(player(server, to), phoneId(to)).number();
                        if (number == null) throw new NetException("no_number", "");
                        cells.send(player(server, n), phoneId(n), number, "load test " + random.nextInt(100000));
                    })) ok++;
                }
                return done(ok, chosen.size()) + " " + REFUSED;
            }
            // browse <of> <k> <seed> <url> ...
            case "browse" -> {
                var cells = CellService.current();
                var random = new Random(Long.parseLong(w[3]));
                var chosen = pick(server, Integer.parseInt(w[1]), Integer.parseInt(w[2]), random);
                int ok = 0;
                closeScreens(server);
                for (int n : chosen) {
                    SHOWN.add(n);
                    var url = w[4 + random.nextInt(w.length - 4)];
                    // Opening the phone shows its screen, so that the page is sent to the client.
                    attempt(() -> cells.show(player(server, n), phoneId(n)));
                    if (attempt(() -> cells.navigate(player(server, n), phoneId(n), url))) ok++;
                }
                return done(ok, chosen.size()) + " " + REFUSED;
            }
            case "close" -> {
                int closed = closeScreens(server);
                return done(closed, closed);
            }
            // pages <of> : what the browsers show
            case "pages" -> {
                var cells = CellService.current();
                int loaded = 0, failed = 0, none = 0;
                for (int n : online(server, Integer.parseInt(w[1]))) {
                    try {
                        var page = cells.web(player(server, n), phoneId(n)).page();
                        if (page == null) none++;
                        else if (page.error() == null) loaded++;
                        else failed++;
                    } catch (NetException e) {
                        none++;
                    }
                }
                return "loaded=" + loaded + " failed=" + failed + " none=" + none;
            }
            // address <pos> : of a device which has a computer of its own built in (fax, desk phone)
            case "address" -> {
                var host = NetworkService.current().engine().builtinHost(Positions.node(level, pos(w, 1)));
                var at = host == null || host.interfaces().isEmpty() ? null : host.interfaces().getFirst().address();
                return at == null ? "no address" : "address=" + at.address();
            }
            // locker <pos> <owner> <n> <code> : the owner sets a code, then somebody types it at the keypad
            case "locker" -> {
                var at = pos(w, 1);
                var player = player(server, Integer.parseInt(w[5]));
                if (player == null || !(level.getBlockEntity(at) instanceof LockerBlockEntity locker)) return done(0, 1);
                var ok = attempt(() -> {
                    var owner = player(server, Integer.parseInt(w[4]));
                    LockerScreens.perform(owner == null ? player : owner, locker, new LockerAction.SetCode(0, w[6]));
                    LockerScreens.open(player, locker);
                    LockerScreens.perform(player, locker, new LockerAction.Code(w[6]));
                    LockerScreens.perform(player, locker, new LockerAction.Close());
                });
                player.closeContainer();
                return done(ok ? 1 : 0, 1) + " " + REFUSED;
            }
            case "bytes" -> {
                var out = new StringBuilder("queued=" + QUEUE.size() + " uncounted=" + UNCOUNTED.get()
                        + " channels=" + channels.replace(' ', '_'));
                new TreeMap<>(BYTES).forEach((kind, value) -> out.append(' ').append(kind).append('=').append(value.get())
                        .append(':').append(PACKETS.get(kind).get()));
                return out.toString();
            }
            case "work" -> {
                return work();
            }
            case "rebuild" -> {
                return rebuild(Integer.parseInt(w[1]));
            }
            case "refused" -> {
                return REFUSED.toString();
            }
            // Networking stops as a whole: blocks, computers and players stay, nothing of the mod's network runs.
            case "dormant" -> {
                NetworkService.stop(server);
                return "dormant";
            }
            default -> {
                return "unknown operation " + w[0];
            }
        }
    }
}
