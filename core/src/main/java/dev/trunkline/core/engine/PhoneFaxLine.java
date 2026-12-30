package dev.trunkline.core.engine;

import dev.trunkline.core.addr.Ip4;
import dev.trunkline.core.fax.FaxLine;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.Phones;

/** The fax line of a telephone: its signalling port, which {@link Phones} shares with fax. */
final class PhoneFaxLine implements FaxLine {
    private final Phones phones;

    PhoneFaxLine(Phones phones) {
        this.phones = phones;
    }

    @Override
    public void listen(int hostId, Signals signals) {
        phones.faxListener(hostId, signals == null ? null : signals::receive);
    }

    @Override
    public String send(int hostId, Ip4 to, int port, byte[] data) {
        return phones.sendFax(hostId, to, port, data);
    }

    @Override
    public PhoneConfig config(int hostId) {
        return phones.config(hostId);
    }

    @Override
    public boolean registered(int hostId) {
        return phones.status(hostId).registered();
    }

    @Override
    public String nearby(int hostId, String target) {
        return phones.nearbyTarget(hostId, target);
    }
}
