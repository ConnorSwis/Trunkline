package dev.trunkline.mod.fax;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodeKind;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.phone.PhoneState;
import dev.trunkline.mod.TrunklineMod;
import dev.trunkline.mod.net.NetworkService;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Keeps the telephone of every fax machine running and taking faxes, loaded or not, and declines voice calls to
 * them. Server thread only.
 */
public final class FaxMachines {
    /** Faxes a machine keeps (docs/protocols/phone.md). */
    public static final int KEPT = 16;

    private final NetworkService service;
    private final Set<NodePos> attached = new LinkedHashSet<>();
    private final Set<Integer> hosts = new LinkedHashSet<>();
    private boolean restored;
    private boolean observing;

    public FaxMachines(NetworkService service) {
        this.service = service;
    }

    public FaxLibrary library() {
        return FaxData.get(service.server()).library();
    }

    /** A fax machine was placed or loaded. */
    public void blockPresent(NodePos pos) {
        var phones = service.engine().phones();
        observe();
        int host = phones.hostId(pos);
        hosts.add(host);
        if (attached.contains(pos)) return;
        try {
            service.engine().faxes().receivePerMinute(service.config().fax.sendPerMinute);
            if (service.engine().faxes().attach(host, library().inbox(FaxLibrary.key(pos), KEPT))) attached.add(pos);
        } catch (NetException e) {
            TrunklineMod.LOG.warn("The fax machine at {} cannot take faxes: {}", pos, e.getMessage());
        }
    }

    /**
     * The machine here vanished unnoticed, or a new blank one was put where faxes were left: they are set aside,
     * not handed to whoever's machine stands here next.
     */
    public void leftBehind(NodePos pos, boolean machineStays) {
        var library = library();
        var key = FaxLibrary.key(pos);
        var book = library.find(key);
        if (book == null || book.isBlank()) return;
        library.setAside(key);
        if (!machineStays) {
            attached.remove(pos);
        } else if (attached.contains(pos)) {
            // It goes on listening, with an empty book.
            try {
                library.book(key, KEPT);
            } catch (NetException e) {
                TrunklineMod.LOG.warn("The fax machine at {} has no book: {}", pos, e.getMessage());
            }
        }
    }

    public void blockRemoved(NodePos pos) {
        attached.remove(pos);
        var library = library();
        if (library.find(FaxLibrary.key(pos)) != null) library.remove(FaxLibrary.key(pos));
    }

    private void observe() {
        if (observing) return;
        observing = true;
        var phones = service.engine().phones();
        // Nobody can answer a fax machine.
        phones.observe((host, block, status) -> {
            if (status.state() == PhoneState.RINGING_IN) {
                service.server().execute(() -> {
                    if (hosts.contains(host)) phones.decline(host, status.callId());
                });
            }
        });
    }

    /** After a restart, machines in chunks nobody has loaded must still receive. */
    public void tick() {
        if (service.server().getTickCount() % 600 == 0) library().finishAside();
        if (restored) return;
        restored = true;
        var library = library();
        for (var node : service.engine().nodesOfKind(NodeKind.PHONE)) {
            if (library.find(FaxLibrary.key(node.pos())) != null) blockPresent(node.pos());
        }
    }
}
