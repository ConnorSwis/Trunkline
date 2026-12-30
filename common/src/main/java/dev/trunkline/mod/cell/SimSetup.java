package dev.trunkline.mod.cell;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * What a written SIM sets up on a phone besides its number: a name, Wi-Fi networks, a home page, contacts and the
 * apps it offers. World data of {@link Sims}; never sent to a client.
 */
public record SimSetup(String name, List<Wifi> wifi, String home, List<Contact> contacts, List<String> apps) {
    public static final int MAX_WIFI = 8;
    public static final int MAX_CONTACTS = 16;
    public static final int MAX_APPS = 4;

    public SimSetup(String name, List<Wifi> wifi, String home, List<Contact> contacts) {
        this(name, wifi, home, contacts, List.of());
    }

    public static final SimSetup NONE = new SimSetup("", List.of(), "", List.of());

    public record Wifi(String name, String password) {
        @Override
        public String toString() {
            return "Wifi[" + name + "]";
        }
    }

    public record Contact(String name, String number) {
    }

    public SimSetup {
        wifi = List.copyOf(wifi);
        contacts = List.copyOf(contacts);
        apps = List.copyOf(apps);
    }

    @Override
    public String toString() {
        return "SimSetup[" + name + "]";
    }

    CompoundTag save() {
        var tag = new CompoundTag();
        tag.putString("name", name);
        tag.putString("home", home);
        var networks = new ListTag();
        for (var network : wifi) {
            var entry = new CompoundTag();
            entry.putString("name", network.name());
            entry.putString("password", network.password());
            networks.add(entry);
        }
        tag.put("wifi", networks);
        var people = new ListTag();
        for (var contact : contacts) {
            var entry = new CompoundTag();
            entry.putString("name", contact.name());
            entry.putString("number", contact.number());
            people.add(entry);
        }
        tag.put("contacts", people);
        var hosts = new ListTag();
        for (var host : apps) hosts.add(StringTag.valueOf(host));
        tag.put("apps", hosts);
        return tag;
    }

    static SimSetup load(CompoundTag tag) {
        var wifi = new ArrayList<Wifi>();
        var networks = tag.getList("wifi", Tag.TAG_COMPOUND);
        for (int i = 0; i < networks.size() && i < MAX_WIFI; i++) {
            var entry = networks.getCompound(i);
            wifi.add(new Wifi(entry.getString("name"), entry.getString("password")));
        }
        var contacts = new ArrayList<Contact>();
        var people = tag.getList("contacts", Tag.TAG_COMPOUND);
        for (int i = 0; i < people.size() && i < MAX_CONTACTS; i++) {
            var entry = people.getCompound(i);
            contacts.add(new Contact(entry.getString("name"), entry.getString("number")));
        }
        var apps = new ArrayList<String>();
        var hosts = tag.getList("apps", Tag.TAG_STRING);
        for (int i = 0; i < hosts.size() && i < MAX_APPS; i++) apps.add(hosts.getString(i));
        return new SimSetup(tag.getString("name"), wifi, tag.getString("home"), contacts, apps);
    }
}
