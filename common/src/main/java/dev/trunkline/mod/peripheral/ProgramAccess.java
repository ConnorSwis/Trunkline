package dev.trunkline.mod.peripheral;

import dan200.computercraft.api.lua.LuaException;
import dev.trunkline.core.engine.NetEngine;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.graph.NodePos;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What the calls which let a program do what a screen does share: the proof
 * of the device password, the budget of setters and the pages of long lists.
 */
public final class ProgramAccess {
    private static final int BURST = 40;
    private static final int A_SECOND = 10;
    private static final long NANOS_EACH = 1_000_000_000L / A_SECOND;
    private static final int PAGE = 50;

    private double left = BURST;
    private long at = System.nanoTime();

    /** One change: at once 40, then 10 a second for each device. */
    public synchronized void spend() {
        long now = System.nanoTime();
        left = Math.min(BURST, left + (double) (now - at) / NANOS_EACH);
        at = now;
        if (left < 1) throw new NetException("rate_limited", "too many changes at once; wait a moment");
        left--;
    }

    /**
     * MANAGE, which a program has only by the device password. {@code what} names the device in the refusal.
     */
    public static void requireManage(NetEngine engine, int computer, NodePos pos, String what) {
        if (!engine.hasDevicePassword(pos)) {
            throw new NetException("denied", "this " + what + " has no password yet: set one on its screen or with "
                    + "/trunkline password set <x> <y> <z> <password>, then call unlock(password)");
        }
        if (!engine.isUnlocked(computer, pos)) {
            throw new NetException("denied", "the device is locked; call unlock(password) first");
        }
    }

    /** Page {@code page} (from 1) of a list, as {@code {<name>=rows, page, pages, total}}. */
    public static Map<String, Object> page(String name, List<?> rows, int page) throws LuaException {
        if (page < 1) throw new LuaException("a page is 1 or more");
        int from = (int) Math.min((long) (page - 1) * PAGE, rows.size());
        var out = new LinkedHashMap<String, Object>();
        out.put(name, List.copyOf(rows.subList(from, Math.min(from + PAGE, rows.size()))));
        out.put("page", page);
        out.put("pages", Math.max(1, (rows.size() + PAGE - 1) / PAGE));
        out.put("total", rows.size());
        return out;
    }
}
