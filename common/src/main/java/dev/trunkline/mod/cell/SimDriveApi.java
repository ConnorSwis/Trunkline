package dev.trunkline.mod.cell;

import dan200.computercraft.api.lua.IArguments;
import dan200.computercraft.api.lua.IComputerSystem;
import dan200.computercraft.api.lua.ILuaAPI;
import dan200.computercraft.api.lua.LuaException;
import dan200.computercraft.api.lua.LuaFunction;
import dev.trunkline.core.LuaValues;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.phone.PhoneConfig;
import dev.trunkline.core.phone.PhoneNames;
import dev.trunkline.mod.ModContent;
import dev.trunkline.mod.cell.web.PhoneLink;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;

/**
 * The {@code trunkline_sim} global under {@code require("trunkline.sim")}: reads, writes and blanks a SIM card
 * lying in a disk drive beside the computer. It only touches the card; the number's login at the exchange is
 * made by the Lua module. Server thread.
 *
 * <p>The drive is found in the world: CC gives an API registered by a mod no peripherals
 * ({@code IComputerSystem.getAvailablePeripheral} is always null).
 */
public final class SimDriveApi implements ILuaAPI {
    private final IComputerSystem computer;

    public SimDriveApi(IComputerSystem computer) {
        this.computer = computer;
    }

    @Override
    public String[] getNames() {
        return new String[] {"trunkline_sim"};
    }

    /** Every write puts all of sims.dat on disk, so a computer may write once a second. */
    private static final int WRITE_TICKS = 20;
    private static final Map<Integer, Long> WRITTEN = new LinkedHashMap<>();

    private void limit() {
        long now = dev.trunkline.mod.net.NetworkService.current().server().getTickCount();
        var last = WRITTEN.get(computer.getID());
        // An earlier tick than the last is another world's.
        if (last != null && now >= last && now - last < WRITE_TICKS) {
            throw new NetException("rate_limited", "one card a second; try again");
        }
        WRITTEN.remove(computer.getID());
        WRITTEN.put(computer.getID(), now);
        if (WRITTEN.size() > 256) WRITTEN.remove(WRITTEN.keySet().iterator().next());
    }

    /** A drive with a card, and the card in it. */
    private record Drive(Container container, ItemStack card) {
    }

    private Drive drive(String name) {
        var container = beside(name);
        if (container == null) throw new NetException("no_drive", "there is no disk drive on the side " + name);
        var card = container.getItem(0);
        if (!card.is(ModContent.SIM_CARD)) throw new NetException("no_sim", "there is no SIM card in the drive");
        return new Drive(container, card);
    }

    /** The CC disk drive touching that side of this computer, or null. */
    private Container beside(String side) {
        var level = computer.getLevel();
        var pos = computer.getPosition();
        var state = level.getBlockState(pos);
        // A pocket computer is wherever its holder stands, and has no sides of its own.
        if (!isComputerCraft(state) || !state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) return null;
        var front = state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        // As CC names them: a turtle's left is its own left, but a computer swaps the two, so that its left is
        // the left of whoever looks at its front (ComputerBlockEntity.remapLocalSide).
        var turtle = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath().startsWith("turtle_");
        var left = turtle ? front.getCounterClockWise() : front.getClockWise();
        var direction = switch (side) {
            case "front" -> front;
            case "back" -> front.getOpposite();
            case "left" -> left;
            case "right" -> left.getOpposite();
            case "top" -> Direction.UP;
            case "bottom" -> Direction.DOWN;
            default -> null;
        };
        if (direction == null) return null;
        var at = pos.relative(direction);
        if (!level.isLoaded(at)) return null;
        var block = BuiltInRegistries.BLOCK.getKey(level.getBlockState(at).getBlock());
        if (!block.getNamespace().equals("computercraft") || !block.getPath().equals("disk_drive")) return null;
        return level.getBlockEntity(at) instanceof Container container ? container : null;
    }

    private static boolean isComputerCraft(BlockState state) {
        return BuiltInRegistries.BLOCK.getKey(state.getBlock()).getNamespace().equals("computercraft");
    }

    private static Sims sims() {
        var service = CellService.current();
        if (service == null) throw new NetException("unavailable", "the network is not available");
        MinecraftServer server = dev.trunkline.mod.net.NetworkService.current().server();
        return Sims.get(server);
    }

    private static Object[] failure(NetException e) {
        return new Object[] {null, e.code, e.getMessage()};
    }

    /** What is on the card: {blank, replaced, number, domain, exchange, name, wifi, home, contacts, apps, id}. */
    @LuaFunction(mainThread = true)
    public final Object[] read(String side) {
        try {
            var drive = drive(side);
            var card = sims().read(drive.card());
            var out = new LinkedHashMap<String, Object>();
            var ref = drive.card().get(SimCardItem.SIM);
            out.put("id", ref == null ? "" : ref.simId().toString());
            out.put("blank", card.blank());
            out.put("replaced", card.replaced());
            out.put("number", card.number());
            out.put("domain", card.domain());
            out.put("exchange", card.exchange());
            var setup = card.setup();
            out.put("name", setup.name());
            out.put("home", setup.home());
            out.put("wifi", list(setup.wifi().stream().map(SimSetup.Wifi::name).toList()));
            var contacts = new LinkedHashMap<Integer, Object>();
            for (var contact : setup.contacts()) {
                contacts.put(contacts.size() + 1, Map.of("name", contact.name(), "number", contact.number()));
            }
            out.put("contacts", contacts);
            out.put("apps", list(setup.apps()));
            return new Object[] {LuaValues.fresh(out)};
        } catch (NetException e) {
            return failure(e);
        }
    }

    private static Map<Integer, Object> list(List<?> values) {
        var out = new LinkedHashMap<Integer, Object>();
        for (var value : values) out.put(out.size() + 1, value);
        return out;
    }

    /**
     * {@code write(side, {number, account, password, exchange, domain?, name?, home?, wifi?, contacts?, apps?})}.
     * Returns the card's id.
     */
    @LuaFunction(mainThread = true)
    public final Object[] write(IArguments args) throws LuaException {
        var side = args.getString(0);
        var card = args.getTable(1);
        try {
            var drive = drive(side);
            var config = new PhoneConfig(text(card, "number", 32, false), optional(card, "domain"),
                    text(card, "exchange", 128, false), text(card, "account", 64, false),
                    text(card, "password", 128, false).getBytes(StandardCharsets.UTF_8));
            var setup = setup(card);
            limit();
            sims().write(drive.card(), config, setup);
            drive.container().setChanged();
            return new Object[] {drive.card().get(SimCardItem.SIM).simId().toString()};
        } catch (NetException e) {
            return failure(e);
        }
    }

    /** Blanks the card; returns the id it had ("" for a blank one). */
    @LuaFunction(mainThread = true)
    public final Object[] erase(String side) {
        try {
            var drive = drive(side);
            var id = sims().erase(drive.card());
            drive.container().setChanged();
            return new Object[] {id == null ? "" : id.toString()};
        } catch (NetException e) {
            return failure(e);
        }
    }

    private static SimSetup setup(Map<?, ?> card) {
        var wifi = new ArrayList<SimSetup.Wifi>();
        for (var entry : entries(card, "wifi", SimSetup.MAX_WIFI)) {
            var password = entry.get("password") == null ? "" : text(entry, "password", 64, true);
            wifi.add(new SimSetup.Wifi(text(entry, "name", 32, false), password));
        }
        var contacts = new ArrayList<SimSetup.Contact>();
        for (var entry : entries(card, "contacts", SimSetup.MAX_CONTACTS)) {
            var number = text(entry, "number", 128, false);
            if (PhoneNames.parse(number) == null) throw PhoneData.invalid("a contact needs a number: " + number);
            contacts.add(new SimSetup.Contact(text(entry, "name", PhoneData.MAX_NAME, false), number));
        }
        var apps = new ArrayList<String>();
        var list = card.get("apps");
        if (list != null) {
            if (!(list instanceof Map<?, ?> map) || map.size() > SimSetup.MAX_APPS) {
                throw PhoneData.invalid("apps is a list of at most " + SimSetup.MAX_APPS + " sites");
            }
            for (int i = 1; i <= map.size(); i++) {
                if (!(map.get((double) i) instanceof String host) || !PhoneLink.isAppHost(host)) {
                    throw PhoneData.invalid("an app is a site's name, such as dial.town.craft");
                }
                apps.add(host);
            }
        }
        return new SimSetup(text(card, "name", PhoneData.MAX_NAME, true), wifi,
                text(card, "home", PhoneData.MAX_URL, true), contacts, apps);
    }

    /** A list of tables, as Lua hands it over: keys 1, 2, 3. */
    private static List<Map<?, ?>> entries(Map<?, ?> card, String key, int max) {
        var out = new ArrayList<Map<?, ?>>();
        var value = card.get(key);
        if (value == null) return out;
        if (!(value instanceof Map<?, ?> map) || map.size() > max) {
            throw PhoneData.invalid(key + " is a list of at most " + max);
        }
        for (int i = 1; i <= map.size(); i++) {
            if (!(map.get((double) i) instanceof Map<?, ?> entry)) throw PhoneData.invalid(key + " is a list of tables");
            out.add(entry);
        }
        return out;
    }

    private static String text(Map<?, ?> table, String key, int max, boolean optional) {
        var value = table.get(key);
        if (value != null && !(value instanceof String)) throw PhoneData.invalid(key + " is text");
        return PhoneData.line(key, (String) value, max, optional);
    }

    private static String optional(Map<?, ?> table, String key) {
        var text = text(table, key, 128, true);
        return text.isEmpty() ? null : text;
    }
}
