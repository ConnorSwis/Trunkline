package dev.trunkline.mod.gui.phone;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.CallInfo;
import dev.trunkline.core.phone.CallOffer;
import dev.trunkline.core.host.WirelessNetwork;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.core.phone.PhoneStatus;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.block.DeviceSettings;
import dev.trunkline.mod.block.DeviceType;
import dev.trunkline.mod.cell.CellListener;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.cell.CellState;
import dev.trunkline.mod.cell.PhoneData;
import dev.trunkline.mod.cell.web.Endorsements;
import dev.trunkline.mod.cell.web.WebPage;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.gui.Unlocks;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.mod.phone.CallControl;
import dev.trunkline.mod.voice.VoiceBridge;
import dev.trunkline.platform.Platform;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import dev.trunkline.mod.cell.web.PhoneTools;
import java.util.HashMap;
import dev.trunkline.core.phone.SignupRequest;
import dev.trunkline.core.security.Crypto;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;
import dev.trunkline.mod.gui.phone.page.AppsAction;
import dev.trunkline.mod.gui.phone.page.AppsView;
import dev.trunkline.mod.gui.phone.page.PageAction;
import dev.trunkline.mod.gui.phone.page.PageView;
import dev.trunkline.mod.gui.phone.page.PhonePagePackets;
import dev.trunkline.mod.gui.phone.page.SimAction;
import dev.trunkline.mod.gui.phone.page.SuggestAction;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;

/**
 * The server side of the cellphone screen and of the phone block's screen. Every action is checked again: who
 * asks (from the connection), how often, whether the phone is still carried or the block still within reach,
 * whether the player may do it, and whether it is about the call or page the player was shown. Server thread only.
 */
public final class PhoneScreens implements CellListener {
    static final int ACTIONS_PER_SECOND = 20;
    /** The confirm sheet cannot be answered in its first second; a little less allows for lag. */
    static final int HOLD_TICKS = 14;
    private static final int UPDATE_TICKS = 5;
    /** Stands for a number which a locked phone does not say. */
    private static final String HIDDEN = "\u2022\u2022\u2022\u2022";
    private static final int LINK_BUDGET = 128 * 1024;
    /** Characters of text, tables and pictures of one web page which are sent. */
    static final int WEB_BUDGET = 96 * 1024;
    private static final int MAX_WEB_FORMS = 256;
    static final String CUT = "The rest of this page is too long to show on a phone.";
    private static final int MAX_DESK_RECENTS = 20;
    private static final int SIGNUP_ITERATIONS = 2000;

    /** The outcome of an action: "" for nothing to say. */
    public record Outcome(boolean ok, String key) {
        static final Outcome QUIET = new Outcome(true, "");
        /** The result is sent when the PIN has been checked; told apart from {@link #QUIET} by identity. */
        static final Outcome LATER = new Outcome(true, "");

        static Outcome done(String key) {
            return new Outcome(true, "gui.trunkline.cell.toast." + key);
        }

        static Outcome refused(String code) {
            return new Outcome(false, "gui.trunkline.cell.error." + code);
        }
    }

    /** What to say after a tap in an app which changed nothing that can be seen on its page. */
    private static Outcome doneInApp(PhoneTools.Act act) {
        if (act == null) return Outcome.QUIET;
        return switch (act.verb()) {
            case "sms" -> Outcome.done("text_sending");
            case "contact", "forward", "quiet" -> Outcome.done("saved");
            case "block" -> Outcome.done(act.get("on").equals("0") ? "unblocked" : "blocked");
            default -> Outcome.QUIET;
        };
    }

    private static final class Rate {
        long second;
        int count;
    }

    private static final class Session {
        UUID phone;
        String app = "home";
        String peer = "";
        /** When what is being looked at last changed. */
        int since;
        PhoneView sent;
        /** The pages sent on their own, as last sent. */
        final Map<String, PageView> pages = new HashMap<>();
        int pageRevision;
    }

    private static final class Desk {
        BlockPos pos;
        String dimension;
        DeskView sent;
    }

    /** A call of a phone block which is not yet in its recents. */
    private static final class Line {
        String peer;
        boolean outgoing;
        boolean verified;
        long activeSince = -1;
        /** Why a call which failed at once or later was over, if the telephone said. */
        String reason = "";
    }

    /** What a phone block remembers of its calls while the server runs. */
    private static final class Log {
        final ArrayList<PhoneView.RecentRow> calls = new ArrayList<>();
        final Map<String, Line> lines = new LinkedHashMap<>();
        /** The last call put into the recents: the telephone still says how it went for a while. */
        String recorded = "";
        List<String> members = List.of();
        String announcement = "";
        long announcedAt;
        int next = 1;
    }

    private static PhoneScreens current;

    private final MinecraftServer server;
    private final java.security.SecureRandom random = new java.security.SecureRandom();
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final Map<UUID, Desk> desks = new HashMap<>();
    private final Map<UUID, Rate> rates = new HashMap<>();
    private final Map<NodePos, Log> logs = new LinkedHashMap<>();
    /** Phone blocks asking an exchange for a number: "pending", or why it was refused. */
    private final Map<NodePos, String> signups = new HashMap<>();



    /** Sends the player's cellphone screen what has changed. */
    void refresh(CellService service, ServerPlayer player) {
        var session = sessions.get(player.getUUID());
        if (session != null) push(service, player, session, false);
    }

    /** Whether this cellphone is what the player's screen shows. */
    boolean shows(ServerPlayer player, UUID phone) {
        var session = sessions.get(player.getUUID());
        return session != null && session.phone.equals(phone);
    }

    private final SetupScreens setup = new SetupScreens(this);

    public SetupScreens setup() {
        return setup;
    }

    private PhoneScreens(MinecraftServer server) {
        this.server = server;
    }

    public static PhoneScreens of(MinecraftServer server) {
        if (current == null || current.server != server) {
            if (current != null) CellService.unlisten(current);
            current = new PhoneScreens(server);
            CellService.listen(current);
        }
        return current;
    }

    /** A reset telephone block forgets its recent calls and what its last sign-up came to. */
    public static void forget(NodePos node) {
        if (current == null) return;
        current.logs.remove(node);
        current.signups.remove(node);
    }

    public static void serverStarted(MinecraftServer server) {
        of(server);
    }

    public static void serverTick(MinecraftServer server) {
        try {
            of(server).tick();
        } catch (RuntimeException e) {
            TrunklineMod.LOG.error("The phone screens' tick failed", e);
        }
    }

    public static void serverStopped(MinecraftServer server) {
        if (current != null && current.server == server) {
            CellService.unlisten(current);
            current = null;
        }
    }

    private static void send(ServerPlayer player, CustomPacketPayload payload) {
        if (Platform.get().canSend(player, payload.type())) Platform.get().send(player, payload);
    }

    /** The player's screen is no longer watched: nothing more is fetched or polled for it. */
    private void end(UUID player) {
        var session = sessions.remove(player);
        var service = session == null ? null : CellService.current();
        if (service == null) return;
        // Screen closed: a question not answered yet is dropped.
        service.closeConfirm(session.phone);
    }

    public void forget(ServerPlayer player) {
        end(player.getUUID());
        desks.remove(player.getUUID());
        rates.remove(player.getUUID());
        setup.forget(player);
    }

    /** What the player's cellphone screen was last told, or null. */
    public PhoneView current(ServerPlayer player) {
        var session = sessions.get(player.getUUID());
        return session == null ? null : session.sent;
    }

    public DeskView currentDesk(ServerPlayer player) {
        var desk = desks.get(player.getUUID());
        return desk == null ? null : desk.sent;
    }

    // ---- from the cellphones ----

    @Override
    public void open(ServerPlayer player, UUID phone) {
        var service = CellService.current();
        if (service == null) return;
        desks.remove(player.getUUID());
        var session = new Session();
        session.phone = phone;
        end(player.getUUID());
        sessions.put(player.getUUID(), session);
        // What a new SIM set up is sent ahead of the screen, which then opens on that page.
        try {
            if (service.simGreeting(player, phone)) session.app = "sim";
        } catch (NetException e) {
            // Not carried: push says so.
        }
        push(service, player, session, true);
    }

    @Override
    public void ringing(ServerPlayer player, UUID phone, String callId, String caller, boolean ringing,
            String kind) {
        send(player, new PhonePackets.Ring(phone.toString(), callId, clean(caller), ringing, kind));
    }

    @Override
    public void told(ServerPlayer player, UUID phone, String kind, String who, String peer) {
        send(player, new PhonePackets.Told(phone.toString(), kind, clean(who), clean(peer)));
    }

    @Override
    public void message(ServerPlayer player, UUID phone, String peer, String from, String text, boolean verified) {
        var session = sessions.get(player.getUUID());
        // The texts on screen already show it.
        if (session != null && session.phone.equals(phone) && session.app.equals("messages")
                && (session.peer.isEmpty() || session.peer.equals(peer))) {
            return;
        }
        send(player, new PhonePackets.Note(phone.toString(), clean(peer), clean(from), clean(text), verified));
    }

    @Override
    public void passwordChanged(ServerPlayer player, UUID phone, String ssid) {
        send(player, new PhonePackets.PasswordChanged(phone.toString(), clean(ssid)));
    }

    // ---- views ----

    /** Text from elsewhere is drawn literally: without Minecraft's formatting marker it cannot colour or hide. */
    static String clean(String text) {
        if (text == null) return "";
        // Nearly no text has the marker, and compiling the pattern for each one costs more than looking.
        if (text.indexOf('\u00A7') < 0) return text;
        // The marker goes together with the code letter after it.
        return text.replaceAll("(?s)\u00A7.?", "");
    }

    private static PhoneView.CallRow call(CellState.Call call) {
        if (call == null) return PhoneView.CallRow.NONE;
        return new PhoneView.CallRow(call.state(), call.callId(), clean(call.peer()), clean(call.peerName()),
                clean(call.peerAddress()), call.outgoing(), call.muted(), call.speaker(), call.consented(),
                call.seconds(), clean(call.voice()), clean(call.reason()), call.verified());
    }

    private static String name(List<PhoneView.ContactRow> contacts, String peer) {
        return contacts.stream().filter(c -> c.number().equals(peer)).map(PhoneView.ContactRow::name).findFirst()
                .orElse("");
    }

    /** A contact's number as this phone stores peers: without its own domain. */
    private static String local(String number, String domain) {
        var at = "@" + domain;
        return !domain.isEmpty() && number.endsWith(at) ? number.substring(0, number.length() - at.length()) : number;
    }

    /** The calls and questions of a phone for its screen; {@code name} is the contact's, or "". */
    static CallViews.CallsRow calls(List<CallInfo> calls, List<CallOffer> offers, UnaryOperator<String> peer,
            UnaryOperator<String> name, String notice) {
        var lines = calls.stream().limit(8).map(c -> {
            var who = clean(peer.apply(c.peer()));
            return new CallViews.LineRow(c.callId(), c.state().code(), who, clean(name.apply(who)),
                    "out".equals(c.direction()), c.verified(), c.consented(), c.held(), c.heldByPeer(), c.waiting(),
                    c.conference(), c.hosting(),
                    c.members().stream().limit(8)
                            .map(m -> new CallViews.MemberRow(clean(m.name()), m.verified())).toList(),
                    c.queued() == null ? -1 : c.queued().position(),
                    c.queued() == null ? "" : clean(c.queued().text()),
                    c.menu() == null ? "" : clean(c.menu().text()),
                    c.menu() == null ? List.<PhoneView.OptionRow>of() : c.menu().options().stream().limit(10)
                            .map(o -> new PhoneView.OptionRow(o.digit(), clean(o.label()))).toList(),
                    c.transfer() == null ? "" : c.transfer(), c.congested());
        }).toList();
        var asked = offers.stream().limit(4)
                .map(o -> new CallViews.OfferRow(o.offerId(), o.kind().name().toLowerCase(java.util.Locale.ROOT),
                        o.callId(), clean(peer.apply(o.by())), clean(peer.apply(o.to())), o.verified(),
                        o.newCallId() == null ? "" : o.newCallId()))
                .toList();
        return new CallViews.CallsRow(lines, asked, clean(notice));
    }

    PhoneView view(CellService service, ServerPlayer player, UUID phone, String app, String peer) {
        if (app.equals("messages") && !peer.isEmpty()) service.markRead(player, phone, peer);
        var state = service.state(player, phone);
        var domain = clean(state.domain());
        var contacts = service.contacts(player, phone).stream()
                .map(c -> new PhoneView.ContactRow(c.id(), clean(c.name()), clean(c.number()), clean(c.note())))
                .toList();
        var byPeer = contacts.stream().map(c -> new PhoneView.ContactRow(c.id(), c.name(),
                local(c.number(), domain), c.note())).toList();
        var recents = service.recents(player, phone).stream()
                .map(r -> new PhoneView.RecentRow(r.id(), clean(r.peer()), name(byPeer, clean(r.peer())),
                        r.outgoing(), r.answered(), r.at(), r.seconds(), r.verified(), ""))
                .toList();
        var texts = new ArrayList<PhoneView.TextRow>();
        if (app.equals("messages")) {
            for (var m : service.messages(player, phone)) {
                var failed = m.state() == PhoneData.Delivery.FAILED;
                // The list is of what was received; a text which did not go out is kept there so that it is seen.
                if (m.outgoing() && !failed) continue;
                var who = clean(m.peer());
                texts.addFirst(new PhoneView.TextRow(m.key(), who, name(byPeer, who), clean(m.text()), m.at(),
                        !m.read(), m.outgoing(), clean(m.error()), m.signed(), clean(m.address())));
            }
        }
        var bookmarks = service.bookmarks(player, phone).stream()
                .map(b -> new PhoneView.BookmarkRow(b.id(), clean(b.title()), clean(b.url()))).toList();
        var remembered = service.data(player, phone).wifi();
        List<PhoneView.NetworkRow> networks = !app.equals("settings") ? List.of()
                : service.networks(player, phone).stream().sorted(PhoneScreens::order).limit(32)
                        .map(n -> {
                            var entry = remembered.entries().stream()
                                    .filter(e -> e.ssid().equals(n.ssid())
                                            && (e.kind().isEmpty() || e.owner().equals(n.owner())))
                                    .findFirst().orElse(null);
                            return new PhoneView.NetworkRow(CellService.ref(n), clean(n.ssid()), n.kind(), n.locked(),
                                    n.joined(), clean(n.carrier()), n.signal(), entry == null ? 0 : entry.id(),
                                    service.carrierRefusal(player, phone, n));
                        })
                        .toList();
        List<PhoneView.KnownRow> known = !app.equals("settings") ? List.of()
                : service.knownNetworks(player, phone).stream()
                        .map(k -> new PhoneView.KnownRow(k.id(), clean(k.ssid()), k.kind(), k.password(), k.auto(),
                                k.changed(), k.inRange(), k.connected(), k.signal()))
                        .toList();
        var trusted = service.trusted(player, phone);
        var web = app.equals("web")
                ? web(service.shownWeb(player, phone), service.vouchers(player, phone), trusted) : PhoneView.WebRow.NONE;
        var confirm = confirm(service, player, phone);
        var settings = state.settings();
        var data = service.data(player, phone);
        var lines = calls(service.calls(player, phone), service.offers(player, phone), data::normalise,
                who -> name(byPeer, who), service.announcement(player, phone));
        var prefs = new CallViews.PrefsRow(data.blocked().stream().map(PhoneScreens::clean).toList(), data.doNotDisturb(),
                clean(data.forwardTo()), data.forwardMode(),
                service.forwardConfirmed(player, phone), data.missed(),
                service.messages(player, phone).size());
        return new PhoneView(phone.toString(), clean(state.number()), domain, clean(state.exchange()),
                state.registered(), state.online(), clean(state.address()), clean(state.network()),
                clean(state.kind()), state.signal(),
                clean(state.carrier()), state.unread(), call(state.call()), clean(state.signup()),
                settings.ringtone(), settings.silent(), settings.wallpaper(), contacts, recents, texts, bookmarks, networks, known, service.manual(player, phone), remembered.openNetworks(), web,
                app.equals("web") && web.address().isEmpty() ? sites() : List.of(), confirm, trusted,
                clean(service.signUpPage(player, phone)), lines, prefs);
    }

    /** Registered names for the browser's start page: none, unless the operator keeps the old listing. */
    private static List<String> sites() {
        var network = NetworkService.current();
        if (network == null || network.engine() == null || !network.config().web.listRegisteredSites) {
            return List.of();
        }
        var engine = network.engine();
        return engine.locked(() -> engine.registry().domains()).stream().limit(12).map(PhoneScreens::clean).toList();
    }

    private static int order(WirelessNetwork a, WirelessNetwork b) {
        if (a.joined() != b.joined()) return a.joined() ? -1 : 1;
        if (a.signal() != b.signal()) return b.signal() - a.signal();
        return a.ssid().compareToIgnoreCase(b.ssid());
    }

    private static PhoneView.ConfirmRow confirm(CellService service, ServerPlayer player, UUID phone) {
        var q = service.question(player, phone);
        boolean pin = service.hasPin(player, phone);
        int wait = service.pinWait(player, phone);
        if (q.state().isEmpty()) {
            return new PhoneView.ConfirmRow("", "", "", "", "", 0, "", "", pin, wait);
        }
        // The text is shown exactly as it will be signed: the client draws it as literal characters.
        return new PhoneView.ConfirmRow(q.state(), q.id(), clean(q.name()), clean(q.host()), q.text(),
                (int) Math.max(0, (q.expires() - System.currentTimeMillis()) / 1000), q.answer(), q.code(), pin, wait);
    }

    static PhoneView.WebRow web(CellService.Web web, List<Endorsements.Voucher> vouchers,
            List<String> trusted) {
        var page = web.page();
        var blocks = new ArrayList<PhoneView.BlockRow>();
        var forms = new ArrayList<PhoneView.FormRow>();
        if (page != null) {
            // Every span repeats its whole address, so the links of one page share a budget: beyond it the
            // text stays and stops being a link, and the packet stays far below its limit.
            var budget = new int[] {LINK_BUDGET};
            int text = 0;
            for (var b : page.blocks()) {
                var row = blocks.size() < 1000 ? block(b, budget) : null;
                if (row != null) text += size(row);
                if (row == null || text > WEB_BUDGET) {
                    // Said on the page itself: nothing is left out without a word.
                    blocks.add(new PhoneView.BlockRow(WebPage.Kind.TEXT.name(),
                            List.of(new PhoneView.SpanRow(CUT, "")), List.of(), 0, List.of(), List.of(), List.of(),
                            -1, -1));
                    break;
                }
                blocks.add(row);
            }
            int filled = 0;
            for (var form : page.forms().stream().limit(MAX_WEB_FORMS).toList()) {
                for (var f : form.fields()) filled += f.value().length() + f.label().length() + 16;
                if (filled > WEB_BUDGET) break;
                forms.add(new PhoneView.FormRow(form.fields().stream().limit(64).map(f -> new PhoneView.FieldRow(
                        clean(f.name()), clean(f.type()), clean(f.value()), clean(f.label()),
                        f.options().stream().limit(64)
                                .map(o -> new PhoneView.OptionRow(clean(o.value()), clean(o.label()))).toList(),
                        f.checked())).toList(),
                        PhoneTools.isAction(form.action()) ? clean(form.action()) : ""));
            }
        }
        return new PhoneView.WebRow(clean(web.address()), page == null ? "" : clean(page.title()),
                page == null ? "" : clean(page.error()), page == null ? 0 : page.status(), web.loading(),
                web.canBack(), web.canForward(), blocks, forms,
                page != null && page.error() == null && page.url().startsWith("https:") ? clean(page.url()) : "",
                vouchers.stream().map(v -> new PhoneView.VoucherRow(clean(v.authority()),
                        trusted.contains(v.authority()) ? clean(v.name()) : "", trusted.contains(v.authority())))
                        .toList(), web.tab(),
                web.tabs().stream().map(t -> new PhoneView.TabRow(t.id(), clean(t.title()), clean(t.address()),
                        t.secure())).toList(),
                web.recent().stream().map(v -> new PhoneView.VisitRow(clean(v.url()), clean(v.title()))).toList(),
                clean(web.app()), web.answered(), web.allowed(), clean(web.screen()));
    }

    /** The characters of a block, links aside: they have a budget of their own. */
    private static int size(PhoneView.BlockRow row) {
        int size = 16;
        for (var span : row.spans()) size += span.text().length();
        for (var cells : row.rows()) for (var cell : cells) size += cell.length() + 2;
        for (var line : row.text()) size += line.length() * 3;
        return size;
    }

    private static PhoneView.BlockRow block(WebPage.Block b, int[] budget) {
        // A table with links is its spans: cut short, rows would be lost without a word.
        var spans = b.spans().stream().limit(b.kind() == WebPage.Kind.TABLE ? 2048 : 256)
                .map(s -> {
                    var link = clean(s.link());
                    if (link.length() > budget[0]) link = "";
                    budget[0] -= link.length();
                    return new PhoneView.SpanRow(clean(s.text()), link);
                }).toList();
        var rows = b.rows().stream().limit(100)
                .map(r -> r.stream().limit(16).map(PhoneScreens::clean).toList()).toList();
        var picture = b.picture();
        return new PhoneView.BlockRow(b.kind().name(), spans, rows, picture == null ? 0 : picture.width(),
                picture == null ? List.of() : picture.text().stream().map(PhoneScreens::clean).toList(),
                picture == null ? List.of() : picture.fg(), picture == null ? List.of() : picture.bg(), b.form(),
                b.field());
    }

    private void push(CellService service, ServerPlayer player, Session session, boolean open) {
        var drawn = new PhoneView[1];
        service.reading(player, session.phone, () -> {
            drawn[0] = view(service, player, session.phone, session.app, session.peer);
            setup.push(service, player, session.phone, open);
            pushPages(service, player, session);
        });
        var view = drawn[0];
        if (!open && session.sent != null && view.withoutSeconds().equals(session.sent.withoutSeconds())) return;
        session.sent = view;
        send(player, new PhonePackets.State(open, view));
    }

    /** The sections a screen showing {@code app} draws from. */
    static List<String> sections(String app) {
        return switch (app) {
            case "home" -> List.of("apps");
            case "web" -> List.of("apps", "suggest");
            case "settings" -> List.of("sim", "suggest");
            case "sim", "apps", "suggest" -> List.of(app);
            default -> List.of();
        };
    }

    /** Sends each section on screen which differs from what was sent before. */
    private void pushPages(CellService service, ServerPlayer player, Session session) {
        // The Hello page also lists the apps a SIM offers, as they are looked at.
        var names = new ArrayList<>(sections(session.app));
        if (session.app.equals("sim")) names.add("apps");
        for (var name : names) {
            PageView view;
            try {
                view = capped(service.page(player, session.phone, name, session.app.equals("apps")));
            } catch (NetException e) {
                continue; // one store which cannot answer must not close the whole screen
            }
            var before = session.pages.get(name);
            if (view.equals(before)) continue;
            // A phone without web apps is not told so on every home screen.
            if (before == null && !name.equals(session.app) && AppsView.EMPTY.equals(view)) continue;
            session.pages.put(name, view);
            send(player, new PhonePagePackets.State(session.phone.toString(), ++session.pageRevision, view));
        }
    }

    /** The page packets carry at most {@link PhonePagePackets#MAX_LIST} of anything. */
    static PageView capped(PageView view) {
        int max = PhonePagePackets.MAX_LIST;
        return switch (view) {
            case AppsView a when a.apps().size() > max || a.notices().size() > max ->
                new AppsView(a.apps().subList(0, Math.min(max, a.apps().size())),
                        a.notices().subList(0, Math.min(max, a.notices().size())), a.offer(), a.unread(),
                        a.problem(), a.sim());
            default -> view;
        };
    }

    private void tick() {
        trackBlocks();
        if (server.getTickCount() % UPDATE_TICKS != 0) return;
        var service = CellService.current();
        for (var entry : new ArrayList<>(sessions.entrySet())) {
            var player = server.getPlayerList().getPlayer(entry.getKey());
            if (player == null || service == null) {
                end(entry.getKey());
                continue;
            }
            try {
                push(service, player, entry.getValue(), false);
            } catch (NetException e) {
                end(entry.getKey());
                send(player, new PhonePackets.Result(0, false, true, "gui.trunkline.cell.error.not_held"));
            }
        }
        for (var entry : new ArrayList<>(desks.entrySet())) {
            var player = server.getPlayerList().getPlayer(entry.getKey());
            var desk = entry.getValue();
            var entity = player == null || !player.level().dimension().location().toString().equals(desk.dimension)
                    ? null : phoneBlock(player, desk.pos);
            if (entity == null) {
                desks.remove(entry.getKey());
                if (player != null) {
                    send(player, new PhonePackets.Result(0, false, true, "gui.trunkline.cell.error.out_of_reach"));
                }
                continue;
            }
            pushDesk(player, desk, entity, false);
        }
    }

    // ---- cellphone actions ----

    boolean tooFast(ServerPlayer player) {
        var rate = rates.computeIfAbsent(player.getUUID(), id -> new Rate());
        long second = server.getTickCount() / 20;
        if (rate.second != second) {
            rate.second = second;
            rate.count = 0;
        }
        return ++rate.count > ACTIONS_PER_SECOND;
    }

    private static String text(String value, int max) {
        if (value == null || value.length() > max) throw new NetException("invalid", "too long");
        return value;
    }

    /** An action from a client about a cellphone. Nothing in it is trusted. */
    public Outcome act(ServerPlayer player, String phoneId, int seq, PhoneAction action) {
        var session = sessions.get(player.getUUID());
        UUID phone;
        try {
            phone = UUID.fromString(phoneId);
        } catch (IllegalArgumentException e) {
            return answer(player, seq, Outcome.refused("invalid"));
        }
        boolean shown = session != null && session.phone.equals(phone);
        if (action instanceof PhoneAction.Close) {
            if (shown) end(player.getUUID());
            return Outcome.QUIET;
        }
        if (tooFast(player)) return answer(player, seq, Outcome.refused("too_fast"));
        var service = CellService.current();
        if (service == null) return answer(player, seq, Outcome.refused("unavailable"));
        if (action instanceof PhoneAction.Show) {
            try {
                service.show(player, phone);
                return Outcome.QUIET;
            } catch (NetException e) {
                return answer(player, seq, Outcome.refused(e.code));
            }
        }
        // Without the screen open only the banner's two keys work.
        if (!shown && !(action instanceof PhoneAction.Answer || action instanceof PhoneAction.Decline)) {
            return answer(player, seq, Outcome.refused("no_screen"));
        }
        Outcome outcome;
        try {
            // Refuses with "not_held" before anything else is looked at.
            service.state(player, phone);
            outcome = perform(service, player, phone, session, seq, action);
        } catch (NetException e) {
            outcome = Outcome.refused(e.code);
        } catch (IllegalArgumentException e) {
            outcome = Outcome.refused("invalid");
        }
        if (shown) {
            try {
                push(service, player, session, false);
            } catch (NetException e) {
                end(player.getUUID());
                send(player, new PhonePackets.Result(seq, false, true, "gui.trunkline.cell.error.not_held"));
                return outcome;
            }
        }
        return outcome == Outcome.LATER ? outcome : answer(player, seq, outcome);
    }

    /** A click on one of the pages which are sent on their own. Nothing in it is trusted. */
    public Outcome pageAct(ServerPlayer player, String phoneId, int seq, PageAction action) {
        var session = sessions.get(player.getUUID());
        UUID phone;
        try {
            phone = UUID.fromString(phoneId);
        } catch (IllegalArgumentException e) {
            return answer(player, seq, Outcome.refused("invalid"));
        }
        if (tooFast(player)) return answer(player, seq, Outcome.refused("too_fast"));
        var service = CellService.current();
        if (service == null) return answer(player, seq, Outcome.refused("unavailable"));
        if (session == null || !session.phone.equals(phone)) {
            return answer(player, seq, Outcome.refused("no_screen"));
        }
        Outcome outcome = Outcome.QUIET;
        try {
            performPage(service, player, phone, action);
        } catch (NetException e) {
            outcome = Outcome.refused(e.code);
        } catch (IllegalArgumentException e) {
            outcome = Outcome.refused("invalid");
        }
        try {
            push(service, player, session, false);
        } catch (NetException e) {
            end(player.getUUID());
            send(player, new PhonePackets.Result(seq, false, true, "gui.trunkline.cell.error.not_held"));
            return outcome;
        }
        return answer(player, seq, outcome);
    }

    private static void performPage(CellService service, ServerPlayer player, UUID phone, PageAction action) {
        bounded(action);
        switch (action) {
            case PageAction.Sim a -> service.sim(player, phone, a.action());
            case PageAction.Apps a -> service.apps(player, phone, a.action());
            case PageAction.Suggest a -> service.suggest(player, phone, a.action());
        }
    }

    /** No string of a page action is longer than this server has a use for. */
    static void bounded(PageAction action) {
        switch (action) {
            case PageAction.Sim a -> {
                if (a.action() instanceof SimAction.Activate activate) {
                    text(activate.exchange(), 253);
                    text(activate.code(), 32);
                }
            }
            case PageAction.Apps a -> {
                switch (a.action()) {
                    case AppsAction.Look look -> {
                        text(look.page(), 512);
                        text(look.app(), 253);
                        text(look.then(), 128);
                    }
                    case AppsAction.Take take -> text(take.host(), 253);
                    case AppsAction.Allow allow -> text(allow.id(), 128);
                    case AppsAction.Default def -> {
                        text(def.id(), 128);
                        text(def.kind(), 8);
                    }
                    case AppsAction.Open open -> text(open.id(), 128);
                    case AppsAction.Set set -> text(set.id(), 128);
                    case AppsAction.Remove remove -> text(remove.id(), 128);
                    case AppsAction.Link link -> {
                        text(link.page(), 512);
                        text(link.code(), 32);
                    }
                    default -> {
                    }
                }
            }
            case PageAction.Suggest a -> {
                switch (a.action()) {
                    case SuggestAction.Use use -> text(use.kind(), 16);
                    case SuggestAction.Dismiss dismiss -> text(dismiss.kind(), 16);
                    case SuggestAction.SetHome set -> text(set.url(), PhoneData.MAX_URL);
                }
            }
        }
    }

    /** What to do when a PIN check finishes: show what changed and send the result of that action. */
    private Consumer<String> later(ServerPlayer player, UUID phone, int seq, Outcome success) {
        return problem -> {
            var session = sessions.get(player.getUUID());
            var service = CellService.current();
            if (service != null && session != null && session.phone.equals(phone)) {
                try {
                    push(service, player, session, false);
                } catch (NetException e) {
                    end(player.getUUID());
                }
            }
            answer(player, seq, problem == null ? success : Outcome.refused(problem));
        };
    }

    private static Outcome answer(ServerPlayer player, int seq, Outcome outcome) {
        send(player, new PhonePackets.Result(seq, outcome.ok(), false, outcome.key()));
        return outcome;
    }

    private static boolean has(CellService service, ServerPlayer player, UUID phone, String callId) {
        return service.calls(player, phone).stream().anyMatch(c -> c.callId().equals(callId));
    }

    private static boolean call(CellService service, ServerPlayer player, UUID phone, PhoneAction action) {
        bounded(action);
        return service.control(player, phone, action);
    }

    private static Outcome controlled(CellService service, ServerPlayer player, UUID phone, PhoneAction action) {
        return call(service, player, phone, action) ? Outcome.QUIET : Outcome.refused("call_gone");
    }

    /** Nothing a call action carries is longer than a number. */
    private static void bounded(PhoneAction action) {
        switch (action) {
            case PhoneAction.Transfer a -> text(a.target(), 160);
            case PhoneAction.Invite a -> text(a.target(), 160);
            case PhoneAction.Digit a -> text(a.digit(), 1);
            case PhoneAction.Conference a -> {
                if (a.callIds().size() > 8) throw new NetException("invalid", "too many calls");
            }
            default -> {
            }
        }
    }

    private static Outcome answered(ServerPlayer player) {
        // The page says "On a call"; only the want of voice is worth a message over it.
        return VoiceBridge.get().hasVoice(player.getUUID()) ? Outcome.QUIET : Outcome.done("answered_silent");
    }

    private Outcome perform(CellService service, ServerPlayer player, UUID phone, Session session,
            int seq, PhoneAction action) {
        return switch (action) {
            case PhoneAction.Watch watch -> {
                if (!List.of("home", "phone", "messages", "contacts", "web", "settings", "confirm", "sim", "apps",
                        "suggest").contains(watch.app())) {
                    throw new NetException("invalid", "no such app");
                }
                var seen = text(watch.peer(), 160);
                if (!watch.app().equals(session.app) || !seen.equals(session.peer)) {
                    session.since = server.getTickCount();
                    if (session.app.equals("confirm") && !watch.app().equals("confirm")) service.closeConfirm(phone);
                    if (watch.app().equals("apps")) service.refreshNotices(player, phone);
                }
                session.app = watch.app();
                session.peer = seen;
                if (watch.app().equals("web")) service.showWeb(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.Close ignored -> Outcome.QUIET;
            case PhoneAction.Show ignored -> Outcome.QUIET;
            case PhoneAction.Browser ignored -> {
                service.leaveApp(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.OpenConfirm c -> {
                service.openConfirm(player, phone, text(c.page(), 512), text(c.id(), 32));
                yield Outcome.QUIET;
            }
            case PhoneAction.AnswerConfirm a -> {
                // Only on the sheet of that request, and only after it was on screen for a second.
                if (!session.app.equals("confirm") || !session.peer.equals(a.id())) {
                    yield Outcome.refused("not_shown");
                }
                if (a.yes() && server.getTickCount() - service.questionReadyAt(player, phone) < HOLD_TICKS) {
                    yield Outcome.refused("too_fast");
                }
                yield service.answerConfirm(player, phone, text(a.id(), 32), a.yes(), text(a.pin(), 16),
                        later(player, phone, seq, Outcome.QUIET)) ? Outcome.LATER : Outcome.QUIET;
            }
            case PhoneAction.SetPin p -> {
                var next = text(p.next(), 16);
                service.setPin(player, phone, text(p.current(), 16), next,
                        later(player, phone, seq, Outcome.done(next.isEmpty() ? "pin_removed" : "pin_saved")));
                yield Outcome.LATER;
            }
            case PhoneAction.ResetPin ignored -> {
                service.resetPin(player, phone);
                yield Outcome.done("pin_reset");
            }
            case PhoneAction.Trust t -> {
                var authority = text(t.authority(), 253);
                if (service.vouchers(player, phone).stream().noneMatch(v -> v.authority().equals(authority))) {
                    yield Outcome.refused("page_changed");
                }
                service.trust(player, phone, authority);
                yield Outcome.done("trusted");
            }
            case PhoneAction.Distrust d -> {
                service.distrust(player, phone, text(d.authority(), 253));
                yield Outcome.done("distrusted");
            }
            case PhoneAction.Dial dial -> {
                service.dial(player, phone, text(dial.target(), 160));
                yield Outcome.QUIET;
            }
            case PhoneAction.Answer a -> call(service, player, phone, a) ? answered(player)
                    : Outcome.refused("call_gone");
            case PhoneAction.AnswerEnd a -> call(service, player, phone, a) ? answered(player)
                    : Outcome.refused("call_gone");
            // An accepted transfer: the new number only rings now, and the page says so.
            case PhoneAction.Connect a -> controlled(service, player, phone, a);
            case PhoneAction.Resume r -> service.resume(player, phone, text(r.callId(), 128)) ? answered(player)
                    : Outcome.refused("call_gone");
            case PhoneAction.Block b -> {
                service.block(player, phone, text(b.number(), 160), b.on());
                yield Outcome.done(b.on() ? "blocked" : "unblocked");
            }
            case PhoneAction.Disturb d -> {
                service.doNotDisturb(player, phone, d.dnd());
                yield Outcome.QUIET;
            }
            case PhoneAction.ForwardCalls f -> {
                service.forwardCalls(player, phone, text(f.to(), 160), f.mode());
                yield Outcome.done("saved");
            }
            case PhoneAction.SeenMissed ignored -> {
                service.seenMissed(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.HangUp h -> controlled(service, player, phone, h);
            case PhoneAction.Decline d -> controlled(service, player, phone, d);
            case PhoneAction.Unhold a -> controlled(service, player, phone, a);
            case PhoneAction.Hold a -> controlled(service, player, phone, a);
            case PhoneAction.EndAll a -> controlled(service, player, phone, a);
            case PhoneAction.Transfer a -> controlled(service, player, phone, a);
            case PhoneAction.TransferTo a -> controlled(service, player, phone, a);
            case PhoneAction.Refuse a -> controlled(service, player, phone, a);
            case PhoneAction.Conference a -> controlled(service, player, phone, a);
            case PhoneAction.Invite a -> controlled(service, player, phone, a);
            case PhoneAction.Remove a -> controlled(service, player, phone, a);
            case PhoneAction.Digit a -> controlled(service, player, phone, a);
            case PhoneAction.Mute m -> {
                if (!has(service, player, phone, m.callId())) yield Outcome.refused("call_gone");
                service.mute(player, phone, m.on());
                yield Outcome.QUIET;
            }
            case PhoneAction.Speaker s -> {
                if (!has(service, player, phone, s.callId())) yield Outcome.refused("call_gone");
                yield service.speaker(player, phone, s.on()) ? Outcome.QUIET : Outcome.refused("no_speaker");
            }
            case PhoneAction.Send s -> {
                service.send(player, phone, text(s.to(), 160), text(s.text(), PhoneData.MAX_URL * 2));
                yield Outcome.QUIET;
            }
            case PhoneAction.DeleteMessage d -> {
                service.deleteMessage(player, phone, d.key());
                yield Outcome.done("deleted");
            }
            case PhoneAction.SaveContact c -> {
                service.saveContact(player, phone, new PhoneData.Contact(c.id(), text(c.name(), 64),
                        text(c.number(), 160), text(c.note(), 200)));
                yield Outcome.done("saved");
            }
            case PhoneAction.DeleteContact d -> {
                service.deleteContact(player, phone, d.id());
                yield Outcome.done("deleted");
            }
            // The recent calls are a desk phone's page; on a cellphone an app removes them.
            case PhoneAction.DeleteRecent ignored -> Outcome.refused("invalid");
            case PhoneAction.ClearRecents ignored -> Outcome.refused("invalid");
            case PhoneAction.Join join -> {
                service.join(player, phone, text(join.network(), 16), text(join.ssid(), 64), text(join.key(), 64));
                yield Outcome.done("joined");
            }
            case PhoneAction.Leave ignored -> {
                service.leave(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.ConnectKnown k -> {
                service.connectKnown(player, phone, k.id());
                yield Outcome.done("joined");
            }
            case PhoneAction.ForgetNetwork k -> {
                service.forgetNetwork(player, phone, k.id());
                yield Outcome.done("forgotten");
            }
            case PhoneAction.RestoreNetwork ignored -> {
                service.restoreNetwork(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.AutoConnect k -> {
                service.autoConnect(player, phone, k.id(), k.on());
                yield Outcome.QUIET;
            }
            case PhoneAction.OpenNetworks o -> {
                service.joinOpenNetworks(player, phone, o.on());
                yield Outcome.QUIET;
            }
            case PhoneAction.SignUp s -> {
                service.signUp(player, phone, text(s.exchange(), 128), text(s.name(), PhoneData.MAX_NAME));
                yield Outcome.QUIET;
            }
            case PhoneAction.SetNumber n -> {
                service.setNumber(player, phone, text(n.number(), 64), text(n.domain(), 128),
                        text(n.exchange(), 128), text(n.account(), 64), text(n.password(), PhoneConfig.MAX_PASSWORD));
                yield Outcome.done("saved");
            }
            case PhoneAction.RemoveNumber ignored -> {
                // A SIM's number leaves with the SIM.
                if (service.simNumber(player, phone)) yield Outcome.refused("sim_inserted");
                service.removeNumber(player, phone);
                yield Outcome.done("number_removed");
            }
            case PhoneAction.Settings s -> {
                service.settings(player, phone, new PhoneData.Settings(s.ringtone(), s.silent(), s.wallpaper()));
                yield Outcome.QUIET;
            }
            case PhoneAction.Navigate n -> {
                service.navigate(player, phone, text(n.url(), PhoneData.MAX_URL));
                yield Outcome.QUIET;
            }
            case PhoneAction.Back ignored -> {
                service.back(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.Forward ignored -> {
                service.forward(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.Reload ignored -> {
                service.reload(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.StartPage ignored -> {
                service.startPage(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.NewTab ignored -> service.newTab(player, phone) ? Outcome.QUIET
                    : Outcome.refused("tab_limit");
            case PhoneAction.SelectTab t -> {
                service.selectTab(player, phone, t.id());
                yield Outcome.QUIET;
            }
            case PhoneAction.CloseTab t -> {
                service.closeTab(player, phone, t.id());
                yield Outcome.QUIET;
            }
            case PhoneAction.ClearVisited ignored -> {
                service.clearVisited(player, phone);
                yield Outcome.QUIET;
            }
            case PhoneAction.Submit submit -> {
                var page = service.web(player, phone).page();
                if (page == null || !clean(page.url()).equals(submit.page())) yield Outcome.refused("page_changed");
                var values = new HashMap<Integer, String>();
                for (var value : submit.values()) values.put(value.field(), value.value());
                yield service.submit(player, phone, submit.form(), values, submit.submitter()) ? Outcome.QUIET
                        : Outcome.refused("form");
            }
            case PhoneAction.Sense sense -> {
                var page = service.web(player, phone).page();
                if (page == null || !clean(page.url()).equals(sense.page())) yield Outcome.refused("page_changed");
                yield service.sense(player, phone, sense.form(), sense.field()) ? Outcome.QUIET
                        : Outcome.refused("form");
            }
            case PhoneAction.AppScreen screen -> {
                var page = service.web(player, phone).page();
                if (page == null || !clean(page.url()).equals(screen.page())) yield Outcome.refused("page_changed");
                service.appScreen(player, phone, text(screen.target(), 512));
                yield Outcome.QUIET;
            }
            case PhoneAction.AppAct tap -> {
                var page = service.web(player, phone).page();
                if (page == null || !clean(page.url()).equals(tap.page())) yield Outcome.refused("page_changed");
                var fields = new HashMap<String, String>();
                for (var field : tap.fields()) fields.put(field.name(), field.value());
                service.appAct(player, phone, text(tap.action(), 2048), fields);
                var act = PhoneTools.act(tap.action(), fields);
                if (act != null && act.verb().equals("sms")) {
                    // An app's page shows no list of what went out: say at once that it did not go.
                    var sent = service.messages(player, phone);
                    if (!sent.isEmpty() && sent.getLast().state() == PhoneData.Delivery.FAILED) {
                        yield Outcome.refused(sent.getLast().error());
                    }
                }
                yield doneInApp(act);
            }
            case PhoneAction.SaveBookmark b -> {
                service.saveBookmark(player, phone, new PhoneData.Bookmark(b.id(), text(b.title(), 64),
                        text(b.url(), PhoneData.MAX_URL)));
                yield Outcome.done("saved");
            }
            case PhoneAction.MoveBookmark m -> {
                service.moveBookmark(player, phone, m.id(), m.by());
                yield Outcome.QUIET;
            }
            case PhoneAction.DeleteBookmark d -> {
                service.deleteBookmark(player, phone, d.id());
                yield Outcome.done("deleted");
            }
            case PhoneAction.SetDevicePassword ignored -> throw new NetException("invalid", "a cellphone has none");
            case PhoneAction.LockDevice ignored -> throw new NetException("invalid", "a cellphone has none");
            case PhoneAction.ClearCookies ignored -> {
                service.clearCookies(player, phone);
                yield Outcome.done("cookies");
            }
            case PhoneAction.Reset ignored -> {
                service.reset(player, phone);
                session.pages.clear();
                yield Outcome.done("reset");
            }
        };
    }

    // ---- phone blocks ----

    private static DeviceBlockEntity phoneBlock(ServerPlayer player, BlockPos pos) {
        var level = player.serverLevel();
        if (!player.isAlive() || player.isSpectator() || !level.isLoaded(pos)
                || player.position().distanceToSqr(pos.getCenter()) > Permissions.REACH * Permissions.REACH) {
            return null;
        }
        return level.getBlockEntity(pos) instanceof DeviceBlockEntity e && e.type() == DeviceType.PHONE ? e : null;
    }

    /** Opens the screen of the phone block at {@code pos}. */
    public DeskView openDesk(ServerPlayer player, BlockPos pos) {
        var network = NetworkService.current();
        var entity = phoneBlock(player, pos);
        if (network == null || network.engine() == null || entity == null) return null;
        network.screens().close(player);
        end(player.getUUID());
        desks.remove(player.getUUID());
        // A ringing or running call is taken without the password; else the phone asks, and offers to go without.
        var node = Positions.node(player.level(), pos);
        var phones = network.engine().phones();
        var spot = pos.immutable();
        if (Access.locked(network, player, node) && phones.status(phones.hostId(node)).callId() == null
                && Access.gate(network, player, spot, () -> openDesk(player, spot),
                        "gui.trunkline.locked.use_phone", () -> showDesk(player, spot))) {
            return null;
        }
        return showDesk(player, pos);
    }

    private DeskView showDesk(ServerPlayer player, BlockPos pos) {
        var network = NetworkService.current();
        var entity = phoneBlock(player, pos);
        if (network == null || network.engine() == null || entity == null) return null;
        var desk = new Desk();
        desk.pos = pos.immutable();
        desk.dimension = player.level().dimension().location().toString();
        desks.put(player.getUUID(), desk);
        pushDesk(player, desk, entity, true);
        return desk.sent;
    }

    private DeskView deskView(NetworkService network, ServerPlayer player, BlockPos pos, DeviceBlockEntity entity) {
        var node = Positions.node(player.level(), pos);
        var phones = network.engine().phones();
        int host = phones.hostId(node);
        var config = phones.config(host);
        var status = phones.status(host);
        var address = network.engine().builtinHost(node).interfaces().stream()
                .filter(i -> i.up() && i.address() != null).map(i -> i.address().address().toString()).findFirst()
                .orElse("");
        // An unplugged phone keeps its address for a while; it is not on the network all the same.
        boolean cabled = network.engine().diagnoseDevice(node).stream()
                .anyMatch(c -> c.name().equals("link") && c.ok());
        var log = logs.computeIfAbsent(node, key -> new Log());
        var call = PhoneView.CallRow.NONE;
        if (status.callId() != null) {
            var line = log.lines.get(status.callId());
            int seconds = status.state() == PhoneState.ACTIVE && line != null && line.activeSince >= 0
                    ? (int) ((server.getTickCount() - line.activeSince) / 20) : 0;
            call = new PhoneView.CallRow(status.state().code(), status.callId(), clean(status.peer()), "",
                    status.peerAddress() == null ? "" : status.peerAddress().toString(),
                    "out".equals(status.direction()), status.muted(), entity.speaker(), status.consented(), seconds,
                    clean(phones.voiceStatusOf(host)), clean(status.reason()), status.verified());
        }
        var talker = network.phones().playerOf(host);
        boolean busy = talker != null && !talker.equals(player.getUUID()) && status.callId() != null;
        boolean manage = Permissions.canManage(network, player, node);
        // A locked phone says who is calling and nothing about itself.
        boolean hidden = Access.locked(network, player, node);
        if (hidden && call != PhoneView.CallRow.NONE) {
            call = new PhoneView.CallRow(call.state(), call.callId(), call.peer(), call.name(), "", call.outgoing(),
                    call.muted(), call.speaker(), call.consented(), call.seconds(), call.voice(), call.reason(),
                    call.verified());
        }
        return new DeskView(pos, manage, busy, config == null ? "" : hidden ? HIDDEN : clean(config.number()),
                config == null || hidden ? "" : clean(config.domain()),
                config == null || !manage ? "" : clean(config.exchange()),
                config == null || !manage ? "" : clean(config.account()), status.registered(), cabled && !address.isEmpty(),
                hidden ? "" : address, call, manage ? List.copyOf(log.calls.reversed()) : List.of(),
                manage && network.engine().hasDevicePassword(node), manage ? signups.getOrDefault(node, "") : "",
                calls(phones.calls(host), phones.offers(host), UnaryOperator.identity(), who -> "",
                        announced(node, log)));
    }

    private void pushDesk(ServerPlayer player, Desk desk, DeviceBlockEntity entity, boolean open) {
        var network = NetworkService.current();
        if (network == null || network.engine() == null) return;
        DeskView view;
        try {
            view = deskView(network, player, desk.pos, entity);
        } catch (NetException e) {
            return; // just placed: the network has not seen the block yet
        }
        if (!open && desk.sent != null && view.withoutSeconds().equals(desk.sent.withoutSeconds())) return;
        desk.sent = view;
        dev.trunkline.mod.gui.ControlPackets.send(network, player, desk.pos);
        send(player, new PhonePackets.Desk(open, view));
    }

    /** An action from a client about a phone block. Consent is given only through the phone manager. */
    public Outcome deskAct(ServerPlayer player, BlockPos pos, int seq, PhoneAction action) {
        var desk = desks.get(player.getUUID());
        boolean shown = desk != null && desk.pos.equals(pos)
                && desk.dimension.equals(player.level().dimension().location().toString());
        if (action instanceof PhoneAction.Close) {
            if (shown) desks.remove(player.getUUID());
            return Outcome.QUIET;
        }
        if (!shown) return answer(player, seq, Outcome.refused("no_screen"));
        if (tooFast(player)) return answer(player, seq, Outcome.refused("too_fast"));
        var network = NetworkService.current();
        if (network == null || network.engine() == null) return answer(player, seq, Outcome.refused("unavailable"));
        var entity = phoneBlock(player, pos);
        if (entity == null) {
            desks.remove(player.getUUID());
            send(player, new PhonePackets.Result(seq, false, true, "gui.trunkline.cell.error.out_of_reach"));
            return Outcome.refused("out_of_reach");
        }
        Outcome outcome;
        try {
            outcome = performDesk(network, player, pos, entity, action);
        } catch (NetException e) {
            outcome = Outcome.refused(e.code);
        } catch (IllegalArgumentException e) {
            outcome = Outcome.refused("invalid");
        }
        // Gone if the phone was locked just now: the locked screen has its place.
        if (desks.get(player.getUUID()) == desk) pushDesk(player, desk, entity, false);
        return answer(player, seq, outcome);
    }

    private Outcome performDesk(NetworkService network, ServerPlayer player, BlockPos pos, DeviceBlockEntity entity,
            PhoneAction action) {
        var node = Positions.node(player.level(), pos);
        var block = network.phones();
        var phones = network.engine().phones();
        int host = phones.hostId(node);
        if (CallControl.handles(action)) {
            bounded(action);
            if (action instanceof PhoneAction.Dial dial) text(dial.target(), 160);
            if (!block.control(player, node, action)) return Outcome.refused("call_gone");
            return action instanceof PhoneAction.Answer || action instanceof PhoneAction.AnswerEnd
                    || action instanceof PhoneAction.Resume
                    ? answered(player) : Outcome.QUIET;
        }
        switch (action) {
            case PhoneAction.LockDevice ignored -> {
                Access.lockNow(network, player, node);
                desks.remove(player.getUUID());
                openDesk(player, pos);
            }
            case PhoneAction.Mute m -> {
                if (!CallControl.has(phones, host, m.callId())) return Outcome.refused("call_gone");
                block.mute(player, node, m.on());
            }
            case PhoneAction.Speaker s -> block.setSpeaker(player, node, s.on());
            case PhoneAction.DeleteRecent d -> {
                Permissions.requireManage(network, player, node);
                deleteDeskRecent(node, d.id());
                return Outcome.done("deleted");
            }
            case PhoneAction.ClearRecents ignored -> {
                Permissions.requireManage(network, player, node);
                clearDeskRecents(node);
                return Outcome.done("deleted");
            }
            case PhoneAction.SetNumber n -> {
                Permissions.requireManage(network, player, node);
                var old = phones.config(host);
                var password = text(n.password(), PhoneConfig.MAX_PASSWORD);
                var next = new PhoneConfig(text(n.number(), 64).strip(), blank(n.domain()), blank(n.exchange()),
                        blank(n.account()), password.isEmpty() ? null : password.getBytes(StandardCharsets.UTF_8));
                if (password.isEmpty() && old != null && old.accountName().equals(next.accountName())) {
                    next = new PhoneConfig(next.number(), next.domain(), next.exchange(), next.account(),
                            old.password());
                }
                phones.configure(host, next);
                return Outcome.done("saved");
            }
            case PhoneAction.SignUp s -> {
                Permissions.requireManage(network, player, node);
                signUpDesk(network, node, host, text(s.exchange(), 128));
            }
            case PhoneAction.RemoveNumber ignored -> {
                Permissions.requireManage(network, player, node);
                signups.remove(node);
                phones.configure(host, null);
                return Outcome.done("number_removed");
            }
            case PhoneAction.SetDevicePassword p -> {
                Permissions.requireManage(network, player, node);
                var password = text(p.password(), DeviceSettings.MAX_KEY);
                network.engine().setDevicePassword(node,
                        password.isEmpty() ? null : password.getBytes(StandardCharsets.UTF_8));
                if (!password.isEmpty()) Unlocks.setBy(network, player, node);
                return Outcome.done(password.isEmpty() ? "password_removed" : "saved");
            }
            default -> throw new NetException("invalid", "a phone block cannot do that");
        }
        return Outcome.QUIET;
    }

    /** The recent calls of a phone block, the newest first. Server thread only, as the three which follow. */
    public List<PhoneView.RecentRow> deskRecents(NodePos node) {
        var log = logs.get(node);
        return log == null ? List.of() : List.copyOf(log.calls.reversed());
    }

    /** False if the block has no recent call of that id. */
    public boolean deleteDeskRecent(NodePos node, int id) {
        var log = logs.get(node);
        return log != null && log.calls.removeIf(r -> r.id() == id);
    }

    public void clearDeskRecents(NodePos node) {
        var log = logs.get(node);
        if (log != null) log.calls.clear();
    }

    /** "" while nothing is asked of an exchange, "pending", or why the last asking was refused. */
    public String deskSignup(NodePos node) {
        return signups.getOrDefault(node, "");
    }

    /** Gets the block a number from {@code exchange}; the password is made up here and never shown. */
    public void signUpDesk(NetworkService network, NodePos node, int host, String exchange) {
        var phones = network.engine().phones();
        if (phones.config(host) != null) throw new NetException("exists", "this phone already has a number");
        if ("pending".equals(signups.get(node))) throw new NetException("in_use", "still asking");
        var chosen = exchange.strip().toLowerCase(java.util.Locale.ROOT);
        if (chosen.isEmpty()) throw new NetException("no_carrier", "name an exchange");
        var secret = new byte[16];
        var salt = new byte[16];
        random.nextBytes(secret);
        random.nextBytes(salt);
        var password = HexFormat.of().formatHex(secret).getBytes(StandardCharsets.US_ASCII);
        var request = new SignupRequest(null, salt, SIGNUP_ITERATIONS,
                Crypto.passwordHash(password, salt, SIGNUP_ITERATIONS), null);
        signups.put(node, "pending");
        try {
            phones.signUp(host, chosen, request, reply -> server.execute(() -> {
                if (!reply.ok()) {
                    signups.put(node, reply.error());
                    return;
                }
                signups.remove(node);
                try {
                    if (phones.config(host) == null) {
                        phones.configure(host, new PhoneConfig(reply.number(), reply.domain(), chosen,
                                reply.account(), password));
                    }
                } catch (NetException e) {
                    signups.put(node, e.code);
                }
            }));
        } catch (NetException e) {
            signups.remove(node);
            throw e;
        }
    }

    private static String blank(String value) {
        var out = text(value, 128).strip();
        return out.isEmpty() ? null : out;
    }

    private String announced(NodePos node, Log log) {
        return server.getTickCount() - log.announcedAt < 120 ? log.announcement : "";
    }

    /** Follows the calls of phone blocks so that each one ends up in that block's recents once. */
    private void trackBlocks() {
        var network = NetworkService.current();
        if (network == null || network.engine() == null) return;
        for (var node : network.phones().blocks()) {
            List<CallInfo> calls;
            PhoneStatus status;
            try {
                int host = network.engine().phones().hostId(node);
                calls = network.engine().phones().calls(host);
                status = network.engine().phones().status(host);
            } catch (NetException e) {
                logs.remove(node);
                continue;
            }
            var over = status.callId();
            boolean unlisted = over != null && calls.stream().noneMatch(c -> c.callId().equals(over));
            var log = logs.get(node);
            if (log == null) {
                if (calls.isEmpty() && !unlisted) continue;
                logs.put(node, log = new Log());
            }
            // A call which failed at once was never listed.
            if (unlisted && !over.equals(log.recorded) && !log.lines.containsKey(over)) {
                var line = new Line();
                line.peer = status.peer();
                line.outgoing = "out".equals(status.direction());
                line.verified = status.verified();
                log.lines.put(over, line);
            }
            var ended = over == null ? null : log.lines.get(over);
            if (ended != null && status.reason() != null) ended.reason = status.reason();
            var members = new ArrayList<String>();
            for (var call : calls) {
                var line = log.lines.computeIfAbsent(call.callId(), id -> new Line());
                line.peer = call.peer();
                line.outgoing = "out".equals(call.direction());
                line.verified = call.verified();
                if (call.state() == PhoneState.ACTIVE && line.activeSince < 0) {
                    line.activeSince = server.getTickCount();
                }
                if (call.hosting() && call.conference() && call.state() == PhoneState.ACTIVE) members.add(call.peer());
                call.members().forEach(m -> members.add(m.name()));
            }
            var known = new ArrayList<>(log.members);
            for (var name : members) {
                if (known.remove(name)) continue;
                log.announcement = clean(name);
                log.announcedAt = server.getTickCount();
                var at = Positions.block(node);
                var level = server.getLevel(Positions.dimension(node));
                if (level != null) {
                    level.playSound(null, at, SoundEvents.NOTE_BLOCK_CHIME.value(), SoundSource.BLOCKS, 1.0F, 1.5F);
                }
            }
            log.members = members;
            var present = calls.stream().map(CallInfo::callId).toList();
            for (var id : List.copyOf(log.lines.keySet())) {
                if (!present.contains(id)) {
                    record(log, log.lines.remove(id));
                    log.recorded = id;
                }
            }
        }
    }

    private void record(Log log, Line line) {
        boolean answered = line.activeSince >= 0;
        if (line.peer == null) return;
        log.calls.add(new PhoneView.RecentRow(log.next++, clean(line.peer), "", line.outgoing, answered,
                System.currentTimeMillis() / 1000,
                answered ? (int) ((server.getTickCount() - line.activeSince) / 20) : 0, line.verified,
                clean(line.reason)));
        while (log.calls.size() > MAX_DESK_RECENTS) log.calls.removeFirst();
    }
}
