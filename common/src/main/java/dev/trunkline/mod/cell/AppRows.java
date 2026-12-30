package dev.trunkline.mod.cell;

import dev.trunkline.mod.cell.web.PhoneFill;
import dev.trunkline.mod.cell.web.WebApps;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** The rows a {@code <phone-list>} repeats over, newest first. Contacts are by name. */
final class AppRows implements PhoneFill.Source {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ROOT);

    private final PhoneData data;
    private final WebApps apps;
    private final UUID phone;
    private final String app;

    AppRows(PhoneData data, WebApps apps, String app) {
        this.data = data;
        this.apps = apps;
        this.phone = data.id;
        this.app = app;
    }

    private static String time(long epochSeconds) {
        return TIME.format(Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault()));
    }

    private static Map<String, String> row(String... pairs) {
        var out = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return out;
    }

    /** Who was not proven to be who they claim to be is marked, and never called by a contact's name. */
    private static String mark(boolean proven) {
        return proven ? "" : "(unverified)";
    }

    @Override
    public String name(String number) {
        var name = data.nameOf(number);
        return name == null ? number : name;
    }

    @Override
    public List<Map<String, String>> rows(String of, String peer, String key) {
        var out = new ArrayList<Map<String, String>>();
        switch (of) {
            case "contacts" -> {
                for (var c : data.contacts()) {
                    out.add(row("id", Integer.toString(c.id()), "name", c.name(), "number", c.number(), "note",
                            c.note()));
                }
            }
            case "recents" -> {
                for (var r : data.recents()) {
                    out.add(row("id", Integer.toString(r.id()), "number", r.peer(), "name",
                            r.outgoing() || r.verified() ? name(r.peer()) : r.peer(), "time",
                            time(r.at()), "direction",
                            r.outgoing() ? "Outgoing" : r.answered() ? "Incoming" : "Missed", "mark", mark(r.outgoing() || r.verified())));
                }
            }
            case "threads" -> {
                var threads = new LinkedHashMap<String, Map<String, String>>();
                var unread = new LinkedHashMap<String, Integer>();
                for (var m : data.messages()) {
                    var before = threads.remove(m.peer());
                    unread.merge(m.peer(), m.read() ? 0 : 1, Integer::sum);
                    var last = before == null ? "" : before.get("mark");
                    var mark = m.outgoing() ? last : mark(m.signed());
                    // The list of conversations says when the newest text of one did not go out.
                    threads.put(m.peer(), row("number", m.peer(), "name", mark.isEmpty() ? name(m.peer()) : m.peer(),
                            "text", m.text(), "time", time(m.at()), "mark", mark,
                            "state", m.outgoing() && m.state() == PhoneData.Delivery.FAILED ? "not sent" : ""));
                }
                threads.forEach((number, thread) -> {
                    int count = unread.get(number);
                    thread.put("unread", count == 0 ? "" : Integer.toString(count));
                    out.addFirst(thread);
                });
            }
            case "messages" -> {
                for (var m : data.conversation(peer == null ? "" : peer)) {
                    out.addFirst(row("id", Integer.toString(m.key()), "number", m.peer(), "name",
                            m.outgoing() ? "You" : m.signed() ? name(m.peer()) : m.peer(), "text", m.text(), "time", time(m.at()),
                            "direction", m.outgoing() ? "Sent" : "Received", "state",
                            m.state().name().toLowerCase(Locale.ROOT), "mark", mark(m.outgoing() || m.signed())));
                }
            }
            case "store" -> {
                return apps.stored(phone, app, key == null ? "" : key);
            }
            default -> {
            }
        }
        return out;
    }
}
