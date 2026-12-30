package dev.trunkline.testing;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IComputerAccess;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.graph.NodePos;
import dev.trunkline.core.service.AccessRules;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * {@link GuideRouter} with the few further calls the wiki pages make: {@code ports}, {@code rules},
 * {@code setRules} for service rules and {@code unlock}. The mod's own peripheral needs a world.
 */
public final class WikiRouter implements IPeripheral {
    private final GuideRouter guide;
    private final NetEngine engine;
    private final NodePos pos;

    WikiRouter(NetEngine engine, NodePos pos) {
        this.guide = new GuideRouter(engine, pos);
        this.engine = engine;
        this.pos = pos;
    }

    @Override
    public String getType() {
        return "trunkline_router";
    }

    @Override
    public boolean equals(IPeripheral other) {
        return this == other;
    }

    boolean asked(int computer) {
        return guide.asked(computer);
    }

    void allow(int computer) {
        guide.allow(computer);
    }

    @LuaFunction
    public final Object[] requestAccess(IComputerAccess computer, IArguments args) throws LuaException {
        return guide.requestAccess(computer, args);
    }

    @LuaFunction
    public final Object[] devices(IComputerAccess computer, IArguments args) throws LuaException {
        return guide.devices(computer, args);
    }

    @LuaFunction
    public final Object[] device(IComputerAccess computer, String idOrAddress) {
        return guide.device(computer, idOrAddress);
    }

    @LuaFunction
    public final Object[] setDevice(IComputerAccess computer, IArguments args) throws LuaException {
        return guide.setDevice(computer, args);
    }

    @LuaFunction
    public final Object[] ports() {
        return engine.locked(() -> {
            var out = new ArrayList<Object>();
            var sides = new String[] { "down", "up", "north", "south", "west", "east" };
            var ports = engine.router(pos).ports();
            for (var i = 0; i < ports.size(); i++) {
                var row = new LinkedHashMap<String, Object>();
                row.put("side", sides[i]);
                var address = ports.get(i).config().address();
                if (address != null) row.put("address", address.toString());
                out.add(row);
            }
            return new Object[] { out };
        });
    }

    @LuaFunction
    public final Object[] setRules(IArguments args) throws LuaException {
        Map<?, ?> rules = args.getTable(0);
        var free = new ArrayList<String>();
        if (rules.get("free") instanceof Map<?, ?> list) list.values().forEach(each -> free.add((String) each));
        for (var key : rules.keySet()) {
            if (!"open".equals(key) && !"portal".equals(key) && !"free".equals(key)) {
                throw new LuaException("unknown field " + key);
            }
        }
        engine.router(pos).setRules(new AccessRules((Boolean) rules.get("open"), (String) rules.get("portal"),
                free.stream().map(f -> dev.trunkline.core.addr.Cidr.parse(f.contains("/") ? f : f + "/32")).toList()));
        return new Object[] { true };
    }
}
