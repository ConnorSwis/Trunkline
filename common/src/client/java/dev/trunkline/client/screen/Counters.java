package dev.trunkline.client.screen;

import dev.trunkline.mod.gui.screen.DeviceRow;
import dev.trunkline.mod.gui.screen.RouterView;
import dev.trunkline.mod.gui.screen.ScreenView;
import dev.trunkline.mod.gui.screen.SwitchView;
import java.util.List;

/**
 * Traffic moves the counters of a view all the time. A screen whose view differs in nothing else keeps its widgets
 * and only updates the ones which show a number ({@code live} in the screen).
 */
final class Counters {
    private Counters() {
    }

    /** Whether the two differ, and only in numbers which {@code page} of the screen does not have to be rebuilt for. */
    static boolean only(ScreenView before, ScreenView after, String page) {
        return !before.equals(after) && still(before, page).equals(still(after, page));
    }

    private static ScreenView still(ScreenView view, String page) {
        return switch (view) {
            case RouterView router -> still(router, page);
            case SwitchView v -> new SwitchView(v.pos(), v.manage(), v.revision(), v.health(), v.name(), v.links(),
                    still(v.devices()), 0, 0, 0, v.deviceId(), v.passwordSet(), v.tier(),
                    v.approval(), v.waiting(), v.approved());
            default -> view;
        };
    }

    private static RouterView still(RouterView v, String page) {
        var ports = v.ports().stream().map(p -> new RouterView.Port(p.side(), p.name(), p.linked(), p.enabled(),
                p.auto(), p.address(), p.dhcp(), p.first(), p.last(), p.defaultFirst(), p.defaultLast(), p.dns(),
                p.attached(), p.devices(), 0, 0, 0, 0, 0)).toList();
        // Customers and agreements are written out on one page each, which is rebuilt when they move.
        List<RouterView.Customer> customers = page.equals("customers") ? v.customers() : List.of();
        var business = v.business();
        if (!page.equals("settings")) {
            business = new RouterView.Business(business.home(), business.search(), business.directory(),
                    business.agreementsOnly(), business.deals().stream().map(d -> new RouterView.Deal(d.router(),
                            d.selling(), d.rate(), 0, d.accepted(), d.state(), 0)).toList());
        }
        return new RouterView(v.pos(), v.manage(), v.revision(), v.health(), v.name(), v.owner(), ports,
                still(v.devices()), v.rules(), v.routes(), v.neighbours(), v.passwordSet(), v.deviceId(),
                v.otherNetworks(), v.namesReachable(), v.access(), customers, business, v.tier(),
                page.equals("internet") ? v.internet() : RouterView.Internet.HIDDEN, v.computers(),
                v.links().stream().map(l -> new RouterView.LinkRow(l.port(), l.neighbour(), l.up(), l.limit(), 0, 0, 0))
                        .toList(), v.approval(), v.waiting(), v.approved());
    }

    private static List<DeviceRow> still(List<DeviceRow> devices) {
        return devices.stream().map(d -> new DeviceRow(d.id(), d.port(), d.address(), d.name(), d.label(), d.kind(),
                d.computer(), d.reserved(), d.blocked(), d.online(), d.attached(), 0, 0)).toList();
    }
}
