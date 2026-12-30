package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.firewall.Firewall;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.graph.PortRef;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.host.NetIf;
import dev.trunkline.core.router.RouteEntry;
import dev.trunkline.core.router.RouterRole;
import dev.trunkline.core.service.CustomerBook;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;

/**
 * The way a packet would take, without sending anything: what {@code routerReceive} and {@code forward} decide,
 * router by router. Used to explain a failure and to reserve the capacity a call takes. Engine lock held.
 */
final class PathWalk {
    /** One stretch of the way; {@code forwarding} is the router which sends it, or null. */
    record Step(PortRef from, PortRef to, boolean radioFrom, boolean radioTo, NodePos forwarding) {
    }

    static final class Result {
        final List<Step> steps = new ArrayList<>();
        final StringBuilder path = new StringBuilder();
        DropReason reason;
        /** Where it ends; null when the destination is a router itself or the way does not reach. */
        NetEngine.Receiver end;
        boolean router;
    }

    private final NetEngine engine;

    PathWalk(NetEngine engine) {
        this.engine = engine;
    }

    /**
     * {@code inside} is the interface meant behind a home router, when the caller knows it (a call); null lets
     * only forwards through from outside. {@code port} 0 asks about the address alone.
     */
    Result walk(HostStack host, Ip4 destination, int port, NetIf inside) {
        var out = new Result();
        var choice = engine.forwarding.route(host, destination, Ip4.ANY);
        if (choice.drop() != null) {
            out.reason = choice.drop();
            return out;
        }
        var target = choice.target();
        var iface = choice.iface();
        if (iface != null) {
            out.steps.add(step(iface.port(), target, iface.wireless, null));
        }
        var source = iface == null ? destination : iface.usableAddress();
        var sender = iface == null ? null : iface.device;
        var dst = destination;
        int ttl = engine.limits().ttl;
        NodePos previousRouter = null;
        var visited = new HashSet<DeviceId>();
        while (target.router() != null) {
            var in = target.router();
            var pos = in.pos();
            if (engine.approvals.refuses(pos, in.face(), previousRouter == null ? sender
                    : engine.devices.get(previousRouter))) {
                return refused(out, DropReason.NOT_APPROVED);
            }
            var state = engine.routers.get(pos);
            var home = engine.homes.get(pos);
            var me = engine.devices.get(pos);
            var here = engine.config(in).address();
            out.path.append(here.address()).append(" -> ");
            var wan = home == null || home.uplink == null ? null : home.uplink.address().address();
            if (wan != null && dst.equals(wan)) {
                var through = translated(state, port, inside);
                if (through != null) {
                    dst = through;
                } else if (port == 0) {
                    out.router = true;
                    return out;
                } else {
                    return refused(out, DropReason.NAT_REFUSED);
                }
            } else if (home != null && in.face() == home.wan) {
                return refused(out, DropReason.NAT_REFUSED);
            } else {
                for (int face = 0; face < 6; face++) {
                    var address = engine.config(new PortRef(pos, face)).address();
                    if (address != null && address.address().equals(dst)) {
                        out.router = true;
                        return out;
                    }
                }
            }
            if (!visited.add(me)) return refused(out, DropReason.ROUTE_LOOP);
            if (--ttl <= 0) return refused(out, DropReason.TTL_EXPIRED);
            boolean access = engine.role(pos) == RouterRole.ACCESS;
            var upLine = access ? engine.lines.from(me, in, previousRouter, previousRouter == null ? sender : null) : null;
            // For a call: an introduced one carries its audio as its signalling.
            boolean announced = inside != null
                    && engine.introductions.between(pos, source, dst, port, engine.tickNow());
            boolean upOwn = access && upLine == null && previousRouter == null && sender != null
                    && engine.ownCard(pos, in, sender);
            boolean call = inside != null;
            var kind = call ? CustomerBook.Kind.VOICE : CustomerBook.Kind.DATA;
            if (upLine == null && !announced && ttl == engine.limits().ttl - 1 && sender != null
                    && (!upOwn || engine.book.hasService(me, sender))
                    && engine.forwarding.restricted(pos, sender, kind) && !engine.lines.free(pos, state, dst)) {
                return refused(out, DropReason.RESTRICTED);
            }
            if (!Firewall.allows(state.firewall, "datagram", source, dst, port)) {
                return refused(out, DropReason.FIREWALL);
            }
            RouteEntry route = engine.routing.lookup(pos, dst);
            if (route == null) return refused(out, DropReason.NO_ROUTE);
            var exit = new PortRef(pos, route.face());
            NetEngine.Receiver next;
            if (route.next() != null) {
                next = NetEngine.Receiver.of(route.next());
            } else {
                next = engine.forwarding.receiverOn(exit, dst);
                if (next == null) return refused(out, engine.forwarding.missing(dst));
            }
            if (engine.approvals.refuses(pos, route.face(), next.iface() != null ? next.iface().device
                    : engine.devices.get(next.router().pos()))) {
                return refused(out, DropReason.NOT_APPROVED);
            }
            if (home != null && home.uplink != null && route.face() == home.wan) {
                if (state.nat.size() >= state.nat.limit()) return refused(out, DropReason.NAT_FULL);
                source = home.uplink.address().address();
                sender = null;
            }
            var downLine = access ? engine.lines.to(me, exit, next) : null;
            // A house behind this router's neighbour is bound by its own record, on a line or not.
            var upHouse = upLine == null && previousRouter != null && engine.role(previousRouter) == RouterRole.HOME
                    ? engine.devices.get(previousRouter) : null;
            var downHouse = downLine == null && route.next() != null
                    && engine.role(route.next().pos()) == RouterRole.HOME ? engine.devices.get(route.next().pos()) : null;
            var who = upLine != null ? upLine.customer()
                    : engine.book.hasService(me, upHouse) ? upHouse : null;
            var whom = downLine != null ? downLine.customer()
                    : engine.book.hasService(me, downHouse) ? downHouse : null;
            if (!announced && (who != null && !engine.lines.free(pos, state, dst) && engine.forwarding.restricted(pos, who, kind)
                    || whom != null && !engine.lines.free(pos, state, source)
                            && engine.forwarding.restricted(pos, whom, kind))) {
                return refused(out, DropReason.RESTRICTED);
            }
            if (engine.role(pos) == RouterRole.BORDER) {
                var fromPeer = previousRouter != null && engine.separated(pos, previousRouter)
                        ? engine.peerName(in, previousRouter) : null;
                var toPeer = route.next() != null && engine.separated(pos, route.next().pos())
                        ? engine.peerName(exit, route.next().pos()) : null;
                if (fromPeer != null || toPeer != null) {
                    var no = engine.borders().admit(me, fromPeer, toPeer, source, dst, 0, engine.wallNow());
                    if (no != null) return refused(out, no);
                }
            }
            var from = previousRouter == null || upLine != null ? null : engine.devices.get(previousRouter);
            var to = route.next() == null || downLine != null ? null : engine.devices.get(route.next().pos());
            boolean downOwn = access && downLine == null && next.iface() != null
                    && engine.ownCard(pos, exit, next.iface().device);
            if (access && upLine == null && downLine == null && (previousRouter == null
                    || engine.ownRouter(pos, in, previousRouter))
                    && (route.next() == null || engine.ownRouter(pos, exit, route.next().pos()))) {
                from = null;
                to = null;
            }
            var no = engine.inspect.carriage(state, me, from, to, source, dst);
            if (no != null) return refused(out, no);
            if (next.router() == null && downLine == null && !announced && next.iface() != null
                    && !next.iface().anycast && (!downOwn || engine.book.hasService(me, next.iface().device))
                    && engine.forwarding.restricted(pos, next.iface().device, kind)
                    && !engine.lines.free(pos, state, source) && !engine.lines.free(pos, state, dst)) {
                return refused(out, DropReason.RESTRICTED);
            }
            out.steps.add(step(exit, next, false, pos));
            previousRouter = pos;
            target = next;
        }
        out.end = target;
        if (engine.approvals.switches) {
            // The sender of the last stretch is the router before it, or the computer itself.
            var one = previousRouter != null ? engine.devices.get(previousRouter)
                    : iface == null ? null : iface.device;
            var other = target.iface() == null ? null : target.iface().device;
            var last = out.steps.isEmpty() ? null : out.steps.getLast();
            if (one != null && other != null && last != null
                    && !engine.approvals.passes(last.from(), last.to(), one, other)) {
                return refused(out, DropReason.NOT_APPROVED);
            }
        }
        return out;
    }

    private static Result refused(Result out, DropReason reason) {
        out.reason = reason;
        return out;
    }

    private static Step step(PortRef from, NetEngine.Receiver to, boolean radioFrom, NodePos forwarding) {
        return new Step(from, to.port(), radioFrom, to.iface() != null && to.iface().wireless, forwarding);
    }

    /** Where a home router would send what comes to its outside address, or null. */
    private static Ip4 translated(dev.trunkline.core.router.RouterState state, int port, NetIf inside) {
        for (var forward : state.nat.forwards()) {
            if (port >= forward.first() && port <= forward.last()) return forward.to();
        }
        return inside == null || inside.usableAddress() == null ? null : inside.usableAddress();
    }

    /** Whether a link on the way has a queue so long that more would be dropped. */
    boolean busy(Result result) {
        if (!engine.limits().sharedCapacity) return false;
        for (var step : result.steps) {
            for (var key : engine.capacity.route(step.from(), step.to(), step.radioFrom(), step.radioTo(),
                    step.forwarding()).keys()) {
                if (engine.capacity.links.sample(key).queueUs() > 300_000) return true;
            }
        }
        return false;
    }
}
