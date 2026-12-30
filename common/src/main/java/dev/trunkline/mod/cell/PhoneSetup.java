package dev.trunkline.mod.cell;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.host.HostStack;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.secure.SiteCert;
import dev.trunkline.mod.cell.web.OwnerKeys;
import dev.trunkline.mod.cell.web.WebFetch;
import dev.trunkline.mod.cell.web.WebUrl;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Random;

/**
 * "Set up this phone" (platform contract section 6): asks the site which showed a {@code trunkline:join} link what
 * it would add, and after the holder's click exchanges the code for it. Only that host is ever asked, over https,
 * and nothing it sends can name a domain which the host is not part of. Kept in memory only. Server thread.
 */
public final class PhoneSetup {
    private static final int MAX_REPLY = 4096;
    private static final long TIMEOUT = 400;

    /** {@code phase} is "", "looking", "ready", "taking", "done" or "failed"; the results are "", "pending", "ok" or why not. */
    public record State(String phase, String host, String domain, String name, String number,
            String error, String numberResult) {
        static final State NONE = new State("", "", "", "", "", "", "");
    }

    /** What the site handed over; only what was chosen is there. */
    record Grant(String domain, String name, String number, String numberAccount, String numberPassword) {
        @Override
        public String toString() {
            return "Grant[domain=" + domain + "]";
        }
    }

    private final Random random;
    private final OwnerKeys keys;

    private String phase = "";
    private String host = "";
    private String page = "";
    private String code = "";
    private String domain = "";
    private String name = "";
    private String number = "";
    private String error = "";
    private String numberResult = "";
    private boolean wantNumber;
    private WebFetch fetch;
    private long deadline;

    PhoneSetup(Random random, OwnerKeys keys) {
        this.random = random;
        this.keys = keys;
    }

    public State state() {
        return new State(phase, host, domain, name, number, error, numberResult);
    }

    /** The page the link was on; it has to be on screen still when the holder confirms. */
    String page() {
        return page;
    }

    String code() {
        return code;
    }

    void look(HostStack stack, String target, String linkCode, long now) {
        var url = WebUrl.parse(target);
        if (url == null || !url.secure()) throw new NetException("insecure", "only over https");
        if (phase.equals("taking")) throw new NetException("busy", "still setting up");
        close();
        page = target;
        host = url.host();
        code = linkCode;
        var body = new LinkedHashMap<String, Object>();
        body.put("op", "look");
        body.put("code", code);
        post(stack, body, now);
        phase = "looking";
    }

    void take(HostStack stack, long now) {
        if (!phase.equals("ready")) throw new NetException("not_shown", "nothing to set up");
        wantNumber = !number.isEmpty();
        if (!wantNumber) throw new NetException("invalid", "there is nothing to add");
        var body = new LinkedHashMap<String, Object>();
        body.put("op", "take");
        body.put("code", code);
        body.put("number", wantNumber);
        post(stack, body, now);
        phase = "taking";
        error = "";
    }

    private void post(HostStack stack, Map<String, Object> body, long now) {
        var at = WebUrl.parse("https://" + host + "/account");
        fetch = new WebFetch(stack, at, "POST", Json.writeBytes(body), "application/json", null, MAX_REPLY, random,
                keys);
        deadline = now + TIMEOUT;
    }

    /** Returns what was granted, once, when the take has been answered. */
    Grant tick(long now) {
        if (fetch == null) return null;
        fetch.tick(now);
        if (!fetch.done() && now < deadline) return null;
        var done = fetch.done();
        var response = done ? fetch.response() : null;
        var failure = !done ? "timeout" : response == null ? fetch.error() : null;
        fetch.close();
        fetch = null;
        Map<?, ?> reply = null;
        if (response != null) {
            try {
                if (Json.parse(response.body(), MAX_REPLY) instanceof Map<?, ?> map) reply = map;
            } catch (Json.JsonException | NumberFormatException e) {
                // Not a site of this kind.
            }
            if (reply == null || response.status() != 200 || !Boolean.TRUE.equals(reply.get("ok"))) {
                failure = reply != null && reply.get("code") instanceof String why && why.matches("[a-z_]{1,32}")
                        ? why : "not_a_service";
            }
        }
        if (failure != null) {
            // A full account keeps the code: something else can still be chosen.
            phase = phase.equals("taking") && failure.equals("limit") ? "ready" : "failed";
            error = failure;
            return null;
        }
        return phase.equals("looking") ? looked(reply) : taken(reply);
    }

    /** The members' domain has to be the one the certificate proved, or the one that host is part of. */
    private boolean mine(String other) {
        return other.contains(".") && other.length() <= 128 && other.matches("[a-z0-9.-]+")
                && (host.equals(other) || SiteCert.isSiteName(host) && other.equals(SiteCert.registeredDomain(host)));
    }

    private static String text(Object value, String pattern) {
        return value instanceof String s && s.matches(pattern) ? s : "";
    }

    private Grant looked(Map<?, ?> reply) {
        var claimed = text(reply.get("domain"), "[a-z0-9.-]{3,128}");
        var person = text(reply.get("name"), "[a-z][a-z0-9_-]{0,15}");
        if (!mine(claimed) || person.isEmpty()) {
            phase = "failed";
            error = "not_a_service";
            return null;
        }
        domain = claimed;
        name = person;
        number = text(reply.get("number"), "[0-9]{1,16}");
        phase = "ready";
        error = "";
        return null;
    }

    private Grant taken(Map<?, ?> reply) {
        String granted = "", account = "", numberPassword = "";
        if (wantNumber && reply.get("number") instanceof Map<?, ?> m) {
            granted = text(m.get("number"), "[0-9]{1,16}");
            account = name.equals(m.get("account")) ? name : "";
            numberPassword = text(m.get("password"), "[0-9a-f]{32}");
            if (!granted.equals(number) || account.isEmpty() || numberPassword.isEmpty()) granted = "";
        }
        return new Grant(domain, name, granted, account, numberPassword);
    }

    void numberResult(String problem) {
        numberResult = problem == null ? "ok" : problem;
    }

    /** Forgets everything, the code included. */
    void close() {
        if (fetch != null) fetch.close();
        fetch = null;
        phase = host = page = code = domain = name = number = error = "";
        numberResult = "";
    }
}
