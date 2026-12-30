package dev.trunkline.mod.gui.phone;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.mod.cell.CellService;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.platform.Platform;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.level.ServerPlayer;

/**
 * The server side of "Set up this phone" and of the search engine choice. The same rules as {@link PhoneScreens}:
 * who asks comes from the connection, the phone must be on screen and carried, and actions are rate limited.
 * Server thread only.
 */
public final class SetupScreens {
    private static final String ERROR = "gui.trunkline.cell.phoneset.error.";

    private final PhoneScreens screens;
    private final Map<UUID, SetupView> sent = new HashMap<>();

    SetupScreens(PhoneScreens screens) {
        this.screens = screens;
    }

    void forget(ServerPlayer player) {
        sent.remove(player.getUUID());
    }

    /** What the player's screen was last told, or null. */
    public SetupView current(ServerPlayer player) {
        return sent.get(player.getUUID());
    }

    void push(CellService service, ServerPlayer player, UUID phone, boolean always) {
        var view = view(service, player, phone);
        if (!always && view.equals(sent.get(player.getUUID()))) return;
        sent.put(player.getUUID(), view);
        if (Platform.get().canSend(player, SetupPackets.State.TYPE)) {
            Platform.get().send(player, new SetupPackets.State(view));
        }
    }

    private static SetupView view(CellService service, ServerPlayer player, UUID phone) {
        var data = service.data(player, phone);
        var state = service.setup(player, phone);
        var network = NetworkService.current();
        var suggested = network == null ? "" : network.config().web.searchEngine;
        var chosen = data.searchEngine();
        var config = service.number(player, phone);
        return new SetupView(phone.toString(), state.phase(), state.host(), state.domain(), state.name(),
                state.number(), config == null ? "" : PhoneScreens.clean(config.number()),
                state.error(), state.numberResult(),
                chosen.isEmpty() ? suggested : chosen, chosen, suggested);
    }

    /** An action from a client. Nothing in it is trusted. */
    public PhoneScreens.Outcome act(ServerPlayer player, String phoneId, int seq, SetupAction action) {
        UUID phone;
        try {
            phone = UUID.fromString(phoneId);
        } catch (IllegalArgumentException e) {
            return answer(player, seq, false, ERROR + "invalid");
        }
        if (screens.tooFast(player)) return answer(player, seq, false, "gui.trunkline.cell.error.too_fast");
        var service = CellService.current();
        if (service == null) return answer(player, seq, false, "gui.trunkline.cell.error.unavailable");
        if (!screens.shows(player, phone)) return answer(player, seq, false, "gui.trunkline.cell.error.no_screen");
        try {
            var key = perform(service, player, phone, seq, action);
            push(service, player, phone, false);
            return key == null ? PhoneScreens.Outcome.QUIET : answer(player, seq, true, key);
        } catch (NetException e) {
            var key = e.code.equals("not_held") ? "gui.trunkline.cell.error.not_held" : ERROR + e.code;
            return answer(player, seq, false, key);
        }
    }

    private static PhoneScreens.Outcome answer(ServerPlayer player, int seq, boolean ok, String key) {
        if (Platform.get().canSend(player, PhonePackets.Result.TYPE)) {
            Platform.get().send(player, new PhonePackets.Result(seq, ok, false, key));
        }
        return new PhoneScreens.Outcome(ok, key);
    }

    private static String limited(String value, int max) {
        if (value == null || value.length() > max) throw new NetException("invalid", "too long");
        return value;
    }

    /** The key to answer with ("" for nothing to say), or null when the answer comes later. */
    private String perform(CellService service, ServerPlayer player, UUID phone, int seq, SetupAction action) {
        switch (action.op()) {
            case "look" -> {
                // Only a link of the secure page of the tab on screen.
                if (!service.setupLook(player, phone, PhoneScreens.clean(limited(action.page(), 256)),
                        limited(action.code(), 12))) {
                    throw new NetException("page_changed", "that page is gone");
                }
            }
            case "take" -> service.setupTake(player, phone);
            case "dismiss" -> service.setupDismiss(player, phone);
            case "hurry" -> service.hurryPage(player, phone);
            case "engine" -> {
                service.data(player, phone).searchEngine(limited(action.text(), 100));
                return "gui.trunkline.cell.done.saved";
            }
            default -> throw new NetException("invalid", "no such action");
        }
        return "";
    }
}
