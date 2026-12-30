package dev.trunkline.mod.lamp;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dan200.computercraft.api.peripheral.IPeripheral;
import dev.trunkline.mod.block.DeviceStates;
import java.util.LinkedHashMap;

/** {@code trunkline_lamp}: a program's colour, pattern and name. Whoever has a computer beside the lamp may set them. */
final class LampPeripheral implements IPeripheral {
    private final SignalLampBlockEntity lamp;

    LampPeripheral(SignalLampBlockEntity lamp) {
        this.lamp = lamp;
    }

    @Override
    public String getType() {
        return "trunkline_lamp";
    }

    @Override
    public Object getTarget() {
        return lamp;
    }

    @Override
    public boolean equals(IPeripheral other) {
        return other == this || other instanceof LampPeripheral p && p.lamp == lamp;
    }

    private static DeviceStates.Pattern pattern(String name) throws LuaException {
        var pattern = DeviceStates.Pattern.named(name);
        if (pattern == null) throw new LuaException("a pattern is off, steady, blink, pulse or alarm");
        return pattern;
    }

    private static int colour(int rgb) throws LuaException {
        if (rgb < 0 || rgb > 0xFFFFFF) throw new LuaException("a colour is 0x000000 to 0xFFFFFF");
        return rgb;
    }

    /** {@code type, name, pattern, copying, rgb}; {@code rgb} is absent while the lamp copies. */
    @LuaFunction(mainThread = true)
    public final Object info() {
        var out = new LinkedHashMap<String, Object>();
        out.put("type", getType());
        out.put("name", lamp.name());
        out.put("pattern", lamp.getBlockState().getValue(DeviceStates.PATTERN).getSerializedName());
        out.put("copying", !lamp.manual());
        if (lamp.manual()) out.put("rgb", lamp.rgb());
        return out;
    }

    /**
     * {@code set({name=, rgb=, pattern=})}: all of it or none. Without a pattern a colour keeps the lamp's own, or
     * shows steadily; a pattern alone makes a lamp which copied white.
     */
    @LuaFunction(mainThread = true)
    public final boolean set(IArguments args) throws LuaException {
        var table = args.getTable(0);
        for (var key : table.keySet()) {
            if (!("name".equals(key) || "rgb".equals(key) || "pattern".equals(key))) {
                throw new LuaException("unknown field " + key);
            }
        }
        String name = null;
        if (table.containsKey("name")) {
            if (!(table.get("name") instanceof String text)) throw new LuaException("bad field name (string expected)");
            try {
                name = dev.trunkline.core.router.RouterState.checkName(text);
            } catch (dev.trunkline.core.engine.NetException e) {
                throw new LuaException(e.getMessage());
            }
        }
        Integer rgb = null;
        if (table.containsKey("rgb")) {
            if (!(table.get("rgb") instanceof Double d && d == Math.rint(d))) {
                throw new LuaException("bad field rgb (number expected)");
            }
            rgb = colour((int) (double) d);
        }
        DeviceStates.Pattern pattern = null;
        if (table.containsKey("pattern")) {
            if (!(table.get("pattern") instanceof String text)) {
                throw new LuaException("bad field pattern (string expected)");
            }
            pattern = pattern(text);
        }
        if (name != null) lamp.setName(name);
        if (pattern != null) {
            lamp.set(rgb != null ? rgb : lamp.manual() ? lamp.rgb() : SignalLampBlockEntity.WHITE, pattern);
        } else if (rgb != null) {
            lamp.colour(rgb);
        }
        return true;
    }

    /** Back to copying the device behind it. */
    @LuaFunction(mainThread = true)
    public final boolean clear() {
        lamp.clear();
        return true;
    }
}
