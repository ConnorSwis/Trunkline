package dev.trunkline.mod.gui.services;

import dev.trunkline.mod.gui.screen.Health;
import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * What the registry, rack and analyzer screens show, built by the server for one player. State only: the client
 * decides how to draw it and in which language.
 */
public sealed interface ServiceView {
    BlockPos pos();

    /** Whether the player may change anything here. */
    boolean manage();

    /** Sent back with every change, so that a change of something already changed is refused. */
    int revision();

    Health health();

    /** One registered name. {@code seconds} is what is left of the lease, -1 if it never ends. */
    record Domain(String name, long seconds, String address, int records, boolean mine, boolean delegated) {
    }

    enum Availability {
        FREE, TAKEN, BAD_NAME, BAD_ENDING
    }

    record Found(String name, Availability state, long seconds, String address, boolean mine) {
    }

    record Registry(BlockPos pos, boolean manage, boolean operator, int revision, Health health, String query,
            List<Found> found, List<Domain> mine, List<Domain> others, List<String> endings, boolean passwordSet,
            String deviceId, String deleted, List<Provider> providers, int credits) implements ServiceView {
        /** The registry without any provider. */
        public Registry(BlockPos pos, boolean manage, boolean operator, int revision, Health health, String query,
                List<Found> found, List<Domain> mine, List<Domain> others, List<String> endings, boolean passwordSet,
                String deviceId, String deleted) {
            this(pos, manage, operator, revision, health, query, found, mine, others, endings, passwordSet, deviceId,
                    deleted, List.of(), 0);
        }
    }

    /** One provider and its blocks of addresses. {@code credits} of the screen are the viewer's own. */
    record Provider(long asn, String name, String blocks, boolean mine, boolean retired) {
    }

    /** How many blocks of one kind the rack's chunk holds, and how many computers among them are on. */
    record Kept(String kind, int count, int running) {
    }

    /** Limits are -1 where there is none; counts a player may not see are -1. */
    record Rack(BlockPos pos, boolean manage, boolean operator, int revision, Health health, boolean enabled,
            boolean active, Health.Msg status, long seconds, int interfaces, int interfaceLimit, int owned,
            int ownerLimit, int everyone, int serverLimit, List<Kept> kept, String deviceId) implements ServiceView {
    }

    enum State {
        OK, WARN, BROKEN, UNCHECKED
    }

    /** One link of the path. {@code fix} has an empty key when there is nothing to do. */
    record Step(String icon, Health.Msg title, State state, Health.Msg detail, Health.Msg fix) {
    }

    record Fact(Health.Msg label, Health.Msg value) {
    }

    record Network(String name, int distance, int range, boolean locked, boolean tower) {
    }

    /** The analyzer's report. With {@code survey} there is no device, only the networks in range. */
    record Report(BlockPos pos, boolean manage, int revision, Health health, boolean survey, String block,
            List<Step> steps, List<Fact> facts, List<Network> networks) implements ServiceView {
    }
}
