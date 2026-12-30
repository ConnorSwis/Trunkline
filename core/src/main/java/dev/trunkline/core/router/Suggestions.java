package dev.trunkline.core.router;

import dev.trunkline.core.addr.DeviceId;
import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.persist.Tree;
import dev.trunkline.core.registry.DnsNames;
import java.util.ArrayList;
import java.util.Map;
import java.util.TreeMap;

/**
 * What a router's network suggests to phones and browsers: a homepage, a search engine and a directory, each a
 * host name of at most 100 characters or "". Nothing is applied without the user's consent. Called under the
 * engine lock.
 *
 * <p>Owner: carrier (set by the router peripheral); read through {@code NetEngine.suggestionFor}.
 */
public final class Suggestions {
    public static final int MAX_HOST = 100;

    public record Suggestion(String home, String search, String directory) {
        public static final Suggestion NONE = new Suggestion("", "", "");
    }

    private final Map<DeviceId, Suggestion> routers = new TreeMap<>();

    public Suggestion of(DeviceId router) {
        return routers.getOrDefault(router, Suggestion.NONE);
    }

    private static String checked(String host) {
        if (host == null || host.isEmpty()) return "";
        if (host.length() > MAX_HOST || !DnsNames.isHostName(host)) {
            throw new NetException("invalid", "a suggestion is a host name such as find.craft");
        }
        return host;
    }

    /** {@link Suggestion#NONE} removes it. */
    public void set(DeviceId router, Suggestion suggestion) {
        var clean = new Suggestion(checked(suggestion.home()), checked(suggestion.search()),
                checked(suggestion.directory()));
        if (clean.equals(Suggestion.NONE)) routers.remove(router);
        else routers.put(router, clean);
    }

    public void forget(DeviceId router) {
        routers.remove(router);
    }

    public Tree save() {
        var list = new ArrayList<Tree>();
        routers.forEach((id, s) -> list.add(new Tree().put("id", id.toString()).put("home", s.home())
                .put("search", s.search()).put("directory", s.directory())));
        return new Tree().put("routers", list);
    }

    public void load(Tree tree) {
        routers.clear();
        if (!tree.has("routers")) return;
        for (var entry : tree.getTrees("routers")) {
            routers.put(DeviceId.parse(entry.getString("id")), new Suggestion(entry.getString("home"),
                    entry.getString("search"), entry.getString("directory")));
        }
    }
}
