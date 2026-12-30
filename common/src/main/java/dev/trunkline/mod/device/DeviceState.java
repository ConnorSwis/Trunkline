package dev.trunkline.mod.device;

import dev.trunkline.core.graph.NodePos;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;

/**
 * One part of what a placed device holds, made for one block entity by {@link NetworkParts} or
 * {@link EndpointParts}. A device may have several; each has its own section of the record. What is kept is what a
 * person or program set up and everything stored, never what is only live (leases, flows, calls, counters of the
 * moment). Server thread.
 */
public interface DeviceState {
    /** Where the device was when it was parked, and where it is now. */
    record Move(NodePos from, NodePos to) {
    }

    /** The name of this part's section, such as {@code router} or {@code fax}; at most 32 of {@code a-z_}. */
    String section();

    /**
     * What is set up, without the things in slots. Called while the block entity, and the network node if there is
     * one, still exist. It must not change anything.
     */
    CompoundTag exportState(HolderLookup.Provider registries);

    /**
     * Applies an exported section to this device, which was just placed. {@code move.from()} is the old position:
     * whatever elsewhere in the world referred to it (records, plans, keys, credentials, linked computers) is moved
     * to {@code move.to()}. Fields it does not know are left alone, missing ones keep their default.
     */
    void importState(CompoundTag state, DeviceState.Move move, HolderLookup.Provider registries);

    /**
     * Whether nothing is set up or stored here, apart from {@link #contents}. A device whose parts are all default
     * and empty drops as a plain item.
     */
    boolean isDefault();

    /**
     * Factory reset in place: back to what a blank device has. The owner stays, and so do things in slots.
     * Everything elsewhere which belonged to these settings goes too.
     */
    void reset();

    /** The things in slots, by slot, empty stacks included; an empty list if this part has no slots. */
    default List<ItemStack> contents() {
        return List.of();
    }

    /** Empties the slots, after the vault has its copy, so that nothing falls out as well. */
    default void clearContents() {
    }

    /** Puts things back into the slots they came from. */
    default void setContents(List<ItemStack> contents) {
    }

    /**
     * Whether something stored here, other than things in slots, would be lost if the server stopped before the
     * record is written; the park is then on disk before the block is gone.
     */
    default boolean mustBeWritten() {
        return false;
    }

    /**
     * The device is going and the vault cannot keep it: what is stored here other than things in slots is moved
     * where no other device picks it up, rather than deleted.
     */
    default void setAside() {
    }

    /** What the owner calls the device, or "". The first part which has one names the item. */
    default String label() {
        return "";
    }
}
