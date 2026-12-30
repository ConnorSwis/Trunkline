package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Cidr;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.border.BorderTable;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.registry.ProviderLedger;
import dev.trunkline.core.router.RouterState;
import dev.trunkline.core.router.RouterTier;
import java.util.List;

/** What the engine knows about border routers, for the table of their routes and rules. Engine lock held. */
final class BorderForwarding implements BorderTable.Network {
    private final NetEngine engine;

    BorderForwarding(NetEngine engine) {
        this.engine = engine;
    }

    /** The provider a border router names, if its owner holds it, or null. */
    private ProviderLedger.Provider provider(DeviceId border) {
        var pos = engine.positionOf(border);
        var spec = pos == null ? null : engine.graph.get(pos);
        if (spec == null) return null;
        long asn;
        try {
            asn = Long.parseLong(spec.attribute("asn"));
        } catch (NumberFormatException e) {
            return null;
        }
        var provider = engine.registry().providers().byAsn(asn);
        return provider != null && !provider.retired() && provider.player().equals(spec.attribute("owner"))
                ? provider : null;
    }

    @Override
    public long asn(DeviceId border) {
        var provider = provider(border);
        return provider == null ? 0 : provider.asn();
    }

    @Override
    public boolean peerLive(DeviceId border, String peerId, int port, Ip4 nextHop) {
        var pos = engine.positionOf(border);
        return pos != null && port >= 0 && port < RouterState.PORTS && peer(pos, port, nextHop) != null;
    }

    /** The router port with this address on the network of a port of this router, or null. */
    PortRef peer(NodePos pos, int port, Ip4 nextHop) {
        engine.derived.refresh();
        var out = new PortRef(pos, port);
        if (!engine.active(out)) return null;
        for (var other : engine.topology().segmentOf(out).members) {
            if (other.face() >= 0 && !other.pos().equals(pos) && engine.routers.containsKey(other.pos())
                    && engine.active(other) && engine.config(other).address().address().equals(nextHop)) {
                return other;
            }
        }
        return null;
    }

    @Override
    public boolean mayAnnounce(long asn, Cidr prefix) {
        return engine.registry().providers().mayAnnounce(asn, prefix);
    }

    @Override
    public RouterTier tier(DeviceId border) {
        var pos = engine.positionOf(border);
        return pos == null ? RouterTier.STANDARD : RouterTier.of(engine.graph.get(pos));
    }

    @Override
    public List<Cidr> ownPrefixes(DeviceId border) {
        var provider = provider(border);
        return provider == null ? List.of() : provider.prefixes();
    }
}
