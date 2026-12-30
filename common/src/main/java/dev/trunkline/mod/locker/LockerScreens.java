package dev.trunkline.mod.locker;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.host.WirelessNetwork;
import dev.trunkline.core.locker.LockerBook;
import dev.trunkline.core.locker.LockerException;
import dev.trunkline.mod.gui.Access;
import dev.trunkline.mod.gui.LockedPackets;
import dev.trunkline.mod.gui.Permissions;
import dev.trunkline.mod.gui.Unlocks;
import dev.trunkline.mod.net.NetworkService;
import dev.trunkline.mod.net.Positions;
import dev.trunkline.platform.Platform;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.nio.charset.StandardCharsets;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;

/**
 * What a locker's screen and keypad do. The server decides everything; the screen only asks. Server thread only.
 */
public final class LockerScreens {
    private static final int ACTIONS_PER_SECOND = 20;

    private static final class Session {
        BlockPos pos;
        ResourceKey<Level> dimension;
        long second;
        int clicks;
        boolean keyShown;
        /** The owner's page is open. Otherwise it is the keypad, whoever stands there. */
        boolean owner;
        LockerView shown;
    }

    private static final Map<UUID, Session> SESSIONS = new LinkedHashMap<>();

    private LockerScreens() {
    }

    public static void serverStopped() {
        SESSIONS.clear();
    }

    /** Using the block: the keypad, for the owner and operators too. */
    public static void open(ServerPlayer player, LockerBlockEntity locker) {
        start(player, locker, false);
    }

    /** True if the password screen went up in place of the owner's page. */
    private static boolean locked(ServerPlayer player, LockerBlockEntity locker) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return false;
        var pos = locker.getBlockPos().immutable();
        return Access.gate(service, player, pos, () -> {
            if (player.serverLevel().getBlockEntity(pos) instanceof LockerBlockEntity now) start(player, now, true);
        }, "gui.trunkline.locker.use_keypad", () -> {
            if (player.serverLevel().getBlockEntity(pos) instanceof LockerBlockEntity now) start(player, now, false);
        });
    }

    /** Whether the player may use the owner's page now. */
    static boolean manages(ServerPlayer player, LockerBlockEntity locker) {
        var service = NetworkService.current();
        if (service == null || service.engine() == null) return locker.canManage(player);
        return Permissions.canManage(service, player, Positions.node(locker.getLevel(), locker.getBlockPos()));
    }

    private static void start(ServerPlayer player, LockerBlockEntity locker, boolean owner) {
        var session = new Session();
        session.pos = locker.getBlockPos();
        session.dimension = player.level().dimension();
        session.owner = owner && manages(player, locker);
        SESSIONS.put(player.getUUID(), session);
        send(player, locker, true,
                session.owner ? view(player, locker, "", 0, false) : keypad(player, locker, ""));
    }

    private static LockerView keypad(ServerPlayer player, LockerBlockEntity locker, String message) {
        var service = NetworkService.current();
        boolean password = service != null && service.engine() != null
                && Access.hasPassword(service, Positions.node(locker.getLevel(), locker.getBlockPos()));
        // The last argument offers the Manage button.
        return LockerView.keypad(message, password || locker.canManage(player));
    }

    /** The view this player's screen was last given, or null if no locker screen is open. */
    public static LockerView shown(ServerPlayer player) {
        var session = SESSIONS.get(player.getUUID());
        return session == null ? null : session.shown;
    }

    private static void send(ServerPlayer player, LockerBlockEntity locker, boolean open, LockerView view) {
        var session = SESSIONS.get(player.getUUID());
        if (session != null) session.shown = view;
        if (Platform.get().canSend(player, LockerPackets.State.TYPE)) {
            Platform.get().send(player, new LockerPackets.State(open, locker.getBlockPos(), view));
        }
    }

    /** What the screen of this locker shows to this player. */
    public static LockerView view(ServerPlayer player, LockerBlockEntity locker, String message, int fresh,
            boolean network) {
        return view(player, locker, message, fresh, network, false);
    }

    private static LockerView view(ServerPlayer player, LockerBlockEntity locker, String message, int fresh,
            boolean network, boolean showKey) {
        if (!manages(player, locker)) return keypad(player, locker, message);
        var entry = locker.entry();
        var slots = new ArrayList<LockerView.Slot>();
        for (int slot = 0; slot < LockerBook.SLOTS; slot++) {
            var things = locker.summary(slot).stream()
                    .map(t -> new LockerView.Thing((String) t.get("name"), (Integer) t.get("count"))).toList();
            slots.add(new LockerView.Slot(entry.book.used(slot), entry.book.code(slot), entry.book.keep(slot), things));
        }
        var service = NetworkService.current();
        var address = "";
        var networks = new ArrayList<LockerView.Net>();
        var key = "";
        if (service != null && service.engine() != null) {
            var machines = service.lockers();
            address = machines.address(Positions.node(locker.getLevel(), locker.getBlockPos()));
            if (network) {
                if (showKey) key = machines.key(locker);
                try {
                    for (WirelessNetwork each : machines.survey(locker)) {
                        if (networks.size() == LockerPackets.MAX_LIST) break;
                        networks.add(new LockerView.Net(each.ssid(), each.kind(), each.owner(), each.locked(),
                                each.signal()));
                    }
                } catch (NetException e) {
                    message = "no_wifi";
                }
            }
        }
        return new LockerView(true, message, slots, fresh, address, key,
                entry.attached, entry.ssid, networks, entry.passwordStamp() != null);
    }

    private static boolean reaches(ServerPlayer player, BlockPos pos) {
        return player.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5)
                <= Permissions.REACH * Permissions.REACH;
    }

    /** A click from a player's screen. */
    static void act(ServerPlayer player, BlockPos pos, LockerAction action) {
        var session = SESSIONS.get(player.getUUID());
        if (session == null || !session.pos.equals(pos) || session.dimension != player.level().dimension()) return;
        if (action instanceof LockerAction.Close) {
            SESSIONS.remove(player.getUUID());
            return;
        }
        if (player.isSpectator() || !LockerBlockEntity.realPlayer(player) || !reaches(player, pos)
                || !player.serverLevel().isLoaded(pos)
                || !(player.serverLevel().getBlockEntity(pos) instanceof LockerBlockEntity locker)) {
            SESSIONS.remove(player.getUUID());
            return;
        }
        long second = player.server.getTickCount() / 20;
        if (session.second != second) {
            session.second = second;
            session.clicks = 0;
        }
        if (++session.clicks > ACTIONS_PER_SECOND) return;
        // Whoever typed the password may forget it again, the owner or not.
        if (action instanceof LockerAction.LockNow) {
            var service = NetworkService.current();
            if (service != null && service.engine() != null) {
                Access.lockNow(service, player, Positions.node(locker.getLevel(), locker.getBlockPos()));
            }
            start(player, locker, false);
            return;
        }
        // Set by somebody else while the page was open: nothing more goes out.
        if (!(action instanceof LockerAction.Code) && locker.canManage(player) && locked(player, locker)) {
            SESSIONS.remove(player.getUUID());
            return;
        }
        if (action instanceof LockerAction.OwnerPage) {
            // The Manage button: the password screen if one is to be typed, else the owner's page.
            if (locked(player, locker)) SESSIONS.remove(player.getUUID());
            else if (manages(player, locker)) start(player, locker, true);
            else send(player, locker, false, keypad(player, locker, "denied"));
            return;
        }
        if (action instanceof LockerAction.ShowKey) session.keyShown = true;
        if (action instanceof LockerAction.HideKey) session.keyShown = false;
        boolean network = action instanceof LockerAction.Network || action instanceof LockerAction.NewKey
                || action instanceof LockerAction.Attached || action instanceof LockerAction.Join
                || action instanceof LockerAction.Leave || action instanceof LockerAction.ShowKey
                || action instanceof LockerAction.HideKey || action instanceof LockerAction.SetPassword;
        var message = perform(player, locker, action);
        // Opening a slot puts its own screen up.
        if (message != null) {
            send(player, locker, false, session.owner
                    ? view(player, locker, message, 0, network, session.keyShown) : keypad(player, locker, message));
        }
    }

    /**
     * Does what was asked. Returns the message to show, empty for none, or null if a slot was opened and there is
     * nothing to show.
     */
    public static String perform(ServerPlayer player, LockerBlockEntity locker, LockerAction action) {
        if (action instanceof LockerAction.Code typed) return type(player, locker, typed.code());
        if (!manages(player, locker)) return "denied";
        var service = NetworkService.current();
        try {
            switch (action) {
                case LockerAction.Open open -> {
                    return show(player, locker, index(open.slot()), false, true) ? null : "busy";
                }
                case LockerAction.NewCode fresh -> locker.setCode(index(fresh.slot()), null);
                case LockerAction.SetCode set -> locker.setCode(index(set.slot()), set.code());
                case LockerAction.Keep keep -> locker.keepCode(index(keep.slot()), keep.on());
                case LockerAction.Free free -> locker.clearCode(index(free.slot()));
                case LockerAction.Attached attached -> {
                    locker.entry().attached = attached.on();
                    locker.entry().changed();
                }
                case LockerAction.NewKey renew -> service.lockers().newKey(locker);
                case LockerAction.Join join ->
                        service.lockers().join(locker, join.ssid(), join.kind(), join.owner(), join.password());
                case LockerAction.Leave leave ->
                        service.lockers().leave(Positions.node(locker.getLevel(), locker.getBlockPos()));
                case LockerAction.Network network -> {
                }
                case LockerAction.ShowKey show -> {
                }
                case LockerAction.HideKey hide -> {
                }
                case LockerAction.LockNow lock -> {
                }
                case LockerAction.OwnerPage page -> {
                }
                case LockerAction.SetPassword set -> {
                    var password = set.password();
                    if (password.length() > LockedPackets.MAX_PASSWORD) return "invalid";
                    var bytes = password.isEmpty() ? null : password.getBytes(StandardCharsets.UTF_8);
                    if (service == null || service.engine() == null) {
                        locker.entry().setPassword(bytes);
                    } else {
                        service.lockers().setPassword(locker, bytes);
                        if (bytes != null) {
                            Unlocks.setBy(service, player, Positions.node(locker.getLevel(), locker.getBlockPos()));
                        }
                    }
                    return password.isEmpty() ? "password_removed" : "password_set";
                }
                case LockerAction.Code code -> {
                }
                case LockerAction.Close close -> {
                }
            }
        } catch (LockerException e) {
            return e.code;
        } catch (NetException e) {
            return "wrong_key".equals(e.code) ? "wrong_key" : "no_wifi";
        }
        return "";
    }

    private static int index(int slot) {
        if (slot < 1 || slot > LockerBook.SLOTS) throw new LockerException("invalid", "no such slot");
        return slot - 1;
    }

    /** The keypad. */
    private static String type(ServerPlayer player, LockerBlockEntity locker, String code) {
        var entry = locker.entry();
        boolean manage = manages(player, locker);
        long now = player.server.getTickCount();
        if (!manage && entry.keypad.locked(now)) return "locked";
        int slot = entry.book.find(code);
        if (slot < 0) {
            if (!manage) entry.keypad.wrong(now);
            return "no_code";
        }
        boolean keep = entry.book.keep(slot);
        // A code set ahead of time waits for its things.
        if (!keep && locker.contents().empty(slot)) return "nothing";
        return show(player, locker, slot, !keep, false) ? null : "busy";
    }

    /** Opens a slot as a row. False if somebody else has it open. */
    private static boolean show(ServerPlayer player, LockerBlockEntity locker, int slot, boolean takeOnly,
            boolean owner) {
        // What the player has open now closes first, so that it cannot release the slot just taken.
        if (player.containerMenu != player.inventoryMenu) player.closeContainer();
        if (!locker.take(slot, player.getUUID())) return false;
        var opened = player.openMenu(new SimpleMenuProvider(
                (id, inventory, who) -> new LockerMenu(id, inventory, locker, slot, takeOnly, owner),
                Component.translatable("gui.trunkline.locker.slot", slot + 1)));
        if (opened.isEmpty()) {
            locker.release(slot, player.getUUID());
            return false;
        }
        return true;
    }

    /** The owner closed a slot: the screen comes back, with the new code large if one was just made. */
    static void closed(ServerPlayer player, LockerBlockEntity locker, int slot, String fresh) {
        if (!player.isAlive() || player.hasDisconnected() || !manages(player, locker)
                || !reaches(player, locker.getBlockPos())) {
            return;
        }
        var session = new Session();
        session.pos = locker.getBlockPos();
        session.dimension = player.level().dimension();
        session.owner = true;
        SESSIONS.put(player.getUUID(), session);
        send(player, locker, true, view(player, locker, "", fresh == null ? 0 : slot + 1, false));
    }
}
