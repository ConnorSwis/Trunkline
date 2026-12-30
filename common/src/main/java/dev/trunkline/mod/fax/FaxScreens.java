package dev.trunkline.mod.fax;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.fax.FaxDocument;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.SignupRequest;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.platform.Platform;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;

/**
 * The server side of the fax machine's screen. An action counts only for the machine whose menu the player has
 * open and can still reach. Server thread only.
 */
public final class FaxScreens {
    private static final int ACTIONS_PER_SECOND = 10;
    private static final int UPDATE_TICKS = 10;
    private static final int SIGNUP_ITERATIONS = 2000;
    /** Stands for a number which a locked screen does not say. */
    private static final String HIDDEN = "\u2022\u2022\u2022\u2022";

    /** The outcome of an action: a translation key, or "" for nothing to say. */
    public record Outcome(boolean ok, String key) {
        static final Outcome QUIET = new Outcome(true, "");

        static Outcome done(String key) {
            return new Outcome(true, "gui.trunkline.fax.toast." + key);
        }

        static Outcome refused(String code) {
            return new Outcome(false, "gui.trunkline.fax.error." + code);
        }
    }

    private static final class Session {
        int menu;
        int reading;
        int forwarding;
        long second;
        int actions;
        FaxView sent;
    }

    private static final Map<UUID, Session> SESSIONS = new LinkedHashMap<>();
    /** Machines asking an exchange for a number: "pending", or why it was refused. */
    private static final Map<NodePos, String> SIGNUPS = new LinkedHashMap<>();
    private static final SecureRandom RANDOM = new SecureRandom();

    private FaxScreens() {
    }

    public static void serverStopped(MinecraftServer server) {
        SESSIONS.clear();
        SIGNUPS.clear();
    }

    /** "" while nothing is asked of an exchange, "pending", or why the last asking was refused. */
    public static String signupState(NodePos node) {
        return SIGNUPS.getOrDefault(node, "");
    }

    /** A reset machine no longer shows what its sign-up came to. */
    static void forget(NodePos node) {
        SIGNUPS.remove(node);
    }

    static void open(ServerPlayer player, FaxBlockEntity fax) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return;
        var pos = fax.getBlockPos().immutable();
        // With a password, the screen shows nothing of the machine's until it is typed; the pages in it can be
        // taken out without.
        if (Access.gate(service, player, pos, () -> {
            if (player.serverLevel().getBlockEntity(pos) instanceof FaxBlockEntity now) open(player, now);
        }, "gui.trunkline.locked.collect_faxes", () -> {
            if (player.serverLevel().getBlockEntity(pos) instanceof FaxBlockEntity now) show(service, player, now);
        })) {
            return;
        }
        show(service, player, fax);
    }

    private static void show(NetworkService service, ServerPlayer player, FaxBlockEntity fax) {
        service.faxes().blockPresent(Positions.node(player.level(), fax.getBlockPos()));
        dev.trunkline.platform.Platform.get().openBlockMenu(player, new net.minecraft.world.SimpleMenuProvider(
                (id, inventory, viewer) -> new FaxMenu(id, inventory, fax, fax.getBlockPos()),
                Component.translatable("block.trunkline.fax_machine")), fax.getBlockPos());
        SESSIONS.remove(player.getUUID());
        push(service, player);
    }

    private static FaxBlockEntity machine(ServerPlayer player) {
        return player.containerMenu instanceof FaxMenu menu && menu.stillValid(player)
                && player.serverLevel().getBlockEntity(menu.pos()) instanceof FaxBlockEntity fax ? fax : null;
    }

    private static Session session(ServerPlayer player) {
        var session = SESSIONS.get(player.getUUID());
        if (session == null || session.menu != player.containerMenu.containerId) {
            session = new Session();
            session.menu = player.containerMenu.containerId;
            SESSIONS.put(player.getUUID(), session);
        }
        return session;
    }

    public static void serverTick(MinecraftServer server) {
        var service = NetworkService.current();
        if (service == null || service.server() != server || server.getTickCount() % UPDATE_TICKS != 0) return;
        SESSIONS.keySet().removeIf(id -> {
            var player = server.getPlayerList().getPlayer(id);
            return player != null ? !(player.containerMenu instanceof FaxMenu) : true;
        });
        for (var player : server.getPlayerList().getPlayers()) push(service, player);
    }

    private static void push(NetworkService service, ServerPlayer player) {
        var fax = machine(player);
        if (fax == null) return;
        var session = session(player);
        var view = view(service, player, fax, session.reading, session.forwarding);
        if (view.equals(session.sent)) return;
        session.sent = view;
        if (Platform.get().canSend(player, FaxPackets.State.TYPE)) {
            Platform.get().send(player, new FaxPackets.State(view));
        }
    }

    /** What the screen of this machine shows to this player. */
    public static FaxView view(NetworkService service, ServerPlayer player, FaxBlockEntity fax, int reading,
            int forwarding) {
        var node = Positions.node(player.level(), fax.getBlockPos());
        var phones = service.engine().phones();
        int host = phones.hostId(node);
        var config = phones.config(host);
        var book = service.faxes().library().find(FaxLibrary.key(node));
        if (Access.locked(service, player, node)) {
            // Only what anybody sees by looking at the machine and what is in its slots.
            String title = "";
            int pages = 0;
            String problem = "";
            try {
                var chosen = FaxDocuments.read(fax.getItem(FaxBlockEntity.DOCUMENT));
                if (chosen != null) {
                    title = chosen.title();
                    pages = chosen.pages().size();
                }
            } catch (NetException e) {
                problem = e.code;
            }
            return new FaxView(fax.getBlockPos(), false, config == null ? "" : HIDDEN,
                    config == null ? "none" : "online", "", fax.printer(), title, pages, problem, 0, false, List.of(),
                    List.of(), List.of(), List.of(), List.of(), true, List.of());
        }
        boolean manage = Permissions.canManage(service, player, node);
        var grants = new ArrayList<FaxView.Grant>();
        if (manage) fax.grants().all().forEach((computer, mask) -> grants.add(new FaxView.Grant(computer, mask)));
        var received = new ArrayList<FaxView.Arrival>();
        var sent = new ArrayList<FaxView.Outgoing>();
        var contacts = new ArrayList<FaxView.Contact>();
        List<String> blocked = List.of();
        List<String> pages = List.of();
        if (book != null) {
            for (var f : book.received().reversed()) {
                received.add(new FaxView.Arrival(f.seq(), f.from(), f.document().title(), f.document().pages().size(),
                        fax.printedPages(f), f.at(), f.verified()));
            }
            book.sent().forEach(s -> sent.add(new FaxView.Outgoing(s.to(), s.title(), s.pages(), s.at(), s.state())));
            book.contacts().forEach(c -> contacts.add(new FaxView.Contact(c.name(), c.number())));
            blocked = book.blocked();
            var open = book.find(reading);
            if (open != null) pages = open.document().pages();
        }
        String document = "";
        int count = 0;
        String problem = "";
        var forwarded = book == null ? null : book.find(forwarding);
        try {
            var chosen = forwarded != null ? forwarded.document()
                    : FaxDocuments.read(fax.getItem(FaxBlockEntity.DOCUMENT));
            if (chosen != null) {
                document = chosen.title();
                count = chosen.pages().size();
            }
        } catch (NetException e) {
            problem = e.code;
        }
        return new FaxView(fax.getBlockPos(), manage,
                config == null ? "" : config.identity(),
                config == null ? "none" : !config.hasExchange() || phones.status(host).registered() ? "online"
                        : "registering",
                SIGNUPS.getOrDefault(node, ""), fax.printer(), document, count, problem,
                forwarded == null ? 0 : forwarding, book != null && book.knownOnly(), received, sent, contacts,
                blocked, pages, book == null || book.autoPrint(), grants,
                manage && service.engine().hasDevicePassword(node));
    }

    /** An action of a player's open screen. */
    public static Outcome act(ServerPlayer player, FaxAction action) {
        var service = NetworkService.current();
        var fax = service == null || service.engine() == null ? null : machine(player);
        Outcome outcome;
        if (fax == null) {
            outcome = Outcome.refused("out_of_reach");
        } else {
            var session = session(player);
            long second = player.server.getTickCount() / 20;
            if (session.second != second) {
                session.second = second;
                session.actions = 0;
            }
            if (++session.actions > ACTIONS_PER_SECOND) {
                outcome = Outcome.refused("too_fast");
            } else {
                try {
                    outcome = apply(service, player, fax, session, action);
                } catch (NetException e) {
                    outcome = Outcome.refused(e.code);
                }
            }
        }
        if (!outcome.key().isEmpty() && Platform.get().canSend(player, FaxPackets.Answer.TYPE)) {
            Platform.get().send(player, new FaxPackets.Answer(outcome.ok(), outcome.key()));
        }
        if (fax != null && machine(player) != null) push(service, player);
        return outcome;
    }

    private static Outcome apply(NetworkService service, ServerPlayer player, FaxBlockEntity fax, Session session,
            FaxAction action) {
        var node = Positions.node(player.level(), fax.getBlockPos());
        var key = FaxLibrary.key(node);
        var library = service.faxes().library();
        var book = library.book(key, FaxMachines.KEPT);
        var phones = service.engine().phones();
        int host = phones.hostId(node);
        if (action instanceof FaxAction.LockNow) {
            Access.lockNow(service, player, node);
            if (!Access.locked(service, player, node)) return Outcome.QUIET;
            session.reading = 0;
            session.forwarding = 0;
            player.closeContainer();
            open(player, fax);
            return Outcome.QUIET;
        }
        if (Access.locked(service, player, node)) {
            session.reading = 0;
            session.forwarding = 0;
            // Sending what somebody puts in is like dialling; everything else is the owner's.
            if (!(action instanceof FaxAction.Send)) return Outcome.refused("locked");
        }
        switch (action) {
            case FaxAction.Send send -> {
                var forwarded = book.find(session.forwarding);
                var document = forwarded != null ? forwarded.document()
                        : FaxDocuments.read(fax.getItem(FaxBlockEntity.DOCUMENT));
                if (document == null) return Outcome.refused("no_document");
                library.send(service.engine().faxes(), key, FaxMachines.KEPT, host, send.to().strip(), document);
                session.forwarding = 0;
                return Outcome.done("sending");
            }
            case FaxAction.Read read -> session.reading = read.seq();
            case FaxAction.Forward forward -> session.forwarding = forward.seq();
            case FaxAction.PrintAgain again -> {
                var found = book.find(again.seq());
                if (found == null || book.autoPrint() && fax.printedPages(found) < found.document().pages().size()) {
                    return Outcome.refused("still_printing");
                }
                fax.print(library, key, book, found);
                return Outcome.done("printing");
            }
            case FaxAction.SaveContact save -> {
                var name = FaxDocument.cleanTitle(save.name());
                var number = save.number().strip();
                if (name.isEmpty() || name.length() > 32 || dev.trunkline.core.phone.PhoneNames.parse(number) == null) {
                    return Outcome.refused("invalid");
                }
                if (!book.saveContact(name, number)) return Outcome.refused("list_full");
                library.changed(key);
                return Outcome.done("saved");
            }
            default -> {
                // Everything else changes the machine: its owner and operators only.
                Permissions.requireManage(service, player, node);
                switch (action) {
                    case FaxAction.DeleteContact delete -> book.deleteContact(delete.name());
                    case FaxAction.Delete delete -> book.delete(delete.seq());
                    case FaxAction.Block block -> {
                        var number = block.number().strip();
                        if (dev.trunkline.core.phone.PhoneNames.parse(number) == null) return Outcome.refused("invalid");
                        if (!book.block(number)) return Outcome.refused("list_full");
                    }
                    case FaxAction.Unblock unblock -> book.unblock(unblock.number());
                    case FaxAction.KnownOnly known -> book.knownOnly(known.on());
                    case FaxAction.AutoPrint auto -> book.autoPrint(auto.on());
                    case FaxAction.SetGrant grant -> {
                        if (grant.computer() < 0) return Outcome.refused("invalid");
                        if (!fax.setGrant(grant.computer(), grant.mask())) return Outcome.refused("list_full");
                    }
                    case FaxAction.SignUp signUp -> signUp(service, player.server, node, host, signUp.exchange());
                    case FaxAction.SetNumber n -> {
                        var password = n.password().getBytes(StandardCharsets.UTF_8);
                        phones.configure(host, new PhoneConfig(n.number().strip(), blank(n.domain()),
                                blank(n.exchange()), blank(n.account()), password.length == 0 ? null : password));
                    }
                    case FaxAction.RemoveNumber ignored -> {
                        SIGNUPS.remove(node);
                        phones.configure(host, null);
                    }
                    default -> throw new NetException("invalid", "not an action of a fax machine");
                }
                library.changed(key);
                return Outcome.done("saved");
            }
        }
        return Outcome.QUIET;
    }

    private static String blank(String value) {
        var out = value.strip();
        return out.isEmpty() ? null : out;
    }

    /** Gets the machine a number from {@code exchange}; the password is made up here and never shown. */
    public static void signUp(NetworkService service, MinecraftServer server, NodePos node, int host,
            String exchange) {
        var phones = service.engine().phones();
        if (phones.config(host) != null) throw new NetException("exists", "this machine already has a number");
        if ("pending".equals(SIGNUPS.get(node))) throw new NetException("in_use", "still asking");
        var chosen = exchange.strip().toLowerCase(java.util.Locale.ROOT);
        if (chosen.isEmpty()) throw new NetException("invalid", "name an exchange");
        var secret = new byte[16];
        var salt = new byte[16];
        RANDOM.nextBytes(secret);
        RANDOM.nextBytes(salt);
        var password = HexFormat.of().formatHex(secret).getBytes(StandardCharsets.US_ASCII);
        var request = new SignupRequest(null, salt, SIGNUP_ITERATIONS,
                Crypto.passwordHash(password, salt, SIGNUP_ITERATIONS), null);
        SIGNUPS.put(node, "pending");
        try {
            phones.signUp(host, chosen, request, reply -> server.execute(() -> {
                if (!reply.ok()) {
                    SIGNUPS.put(node, reply.error());
                    return;
                }
                SIGNUPS.remove(node);
                try {
                    if (phones.config(host) == null) {
                        phones.configure(host, new PhoneConfig(reply.number(), reply.domain(), chosen,
                                reply.account(), password));
                    }
                } catch (NetException e) {
                    SIGNUPS.put(node, e.code);
                }
            }));
        } catch (NetException e) {
            SIGNUPS.remove(node);
            throw e;
        }
    }
}
