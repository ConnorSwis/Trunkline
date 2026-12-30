package dev.trunkline.core.engine;

import dev.trunkline.core.phone.Introduce;
import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.core.service.CustomerBook.Kind;

/** Which kind of service a packet uses. */
final class LineService {
    private static final int FAX_PORT = 5062;

    private LineService() {
    }

    static Kind of(Packet packet) {
        if (packet.proto == Proto.STREAM) {
            return packet.srcPort == FAX_PORT || packet.dstPort == FAX_PORT ? Kind.VOICE : Kind.DATA;
        }
        if (packet.proto != Proto.DATAGRAM || packet.data.length == 0 || packet.data[0] != '{') return Kind.DATA;
        // Read by what it is, not by its port: behind a home router a telephone's port outside need not be 5060.
        // The exchange's word about a caller is signalling too, though no telephone takes it.
        if (Introduce.parse(packet.data) != null) return Kind.VOICE;
        var method = PhoneNames.signal(packet.data);
        if (method == null) return Kind.DATA;
        return method.equals("MESSAGE") || method.equals("RECEIPT") ? Kind.TEXT : Kind.VOICE;
    }
}
