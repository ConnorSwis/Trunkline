package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.peripheral.IComputerAccess;
import dev.trunkline.core.engine.Check;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.host.InterfaceInfo;
import dev.trunkline.mod.block.DeviceBlockEntity;
import dev.trunkline.mod.net.NetworkService;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** A wired network interface: attaching it gives the computer an interface, detaching takes it away. */
final class NicPeripheral extends StationPeripheral {
    NicPeripheral(DeviceBlockEntity entity) {
        super(entity);
    }

    @Override
    public void attach(IComputerAccess computer) {
        super.attach(computer);
        var service = NetworkService.current();
        if (service != null && service.engine() != null) service.nics().attach(pos, computer);
    }

    @Override
    public void detach(IComputerAccess computer) {
        super.detach(computer);
        var service = NetworkService.current();
        if (service != null && service.engine() != null) service.nics().detach(pos, computer);
    }

    private InterfaceInfo info(NetworkService service, NetEngine engine) {
        var bound = service.nics().bound(pos);
        if (bound == null) return null;
        return engine.host(bound.computerId()).interfaces().stream()
                .filter(i -> i.name().equals(bound.interfaceName())).findFirst().orElse(null);
    }

    @Override
    protected void status(NetworkService service, NetEngine engine, Map<String, Object> out) {
        super.status(service, engine, out);
        var bound = service.nics().bound(pos);
        if (bound == null) return;
        out.put("computer", bound.computerId());
        out.put("interface", bound.interfaceName());
        var info = info(service, engine);
        if (info != null && info.address() != null) out.put("address", info.address().toString());
    }

    @Override
    protected void redact(Map<String, Object> out) {
        out.remove("computer");
        out.remove("interface");
        out.remove("address");
    }

    @Override
    protected Map<String, Object> counters(NetworkService service, NetEngine engine) {
        var info = info(service, engine);
        return info == null ? traffic(0, 0, 0, 0, 0)
                : traffic(info.rxPackets(), info.txPackets(), info.rxBytes(), info.txBytes(), info.drops());
    }

    @Override
    protected List<Check> checks(NetworkService service, NetEngine engine) {
        var checks = new ArrayList<>(super.checks(service, engine));
        if (!service.nics().rackHasRoom(pos)) {
            checks.add(new Check("rack", false, "the server rack of this chunk serves no more interfaces"));
        }
        return checks;
    }
}
