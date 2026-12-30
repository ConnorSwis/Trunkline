package dev.trunkline.mod.gui.phone;

import java.util.List;
import net.minecraft.core.BlockPos;

/**
 * What the screen of a phone block shows. {@code manage} is whether this player may set its number; {@code busy}
 * is whether somebody else is talking on it. The password is never sent.
 */
public record DeskView(BlockPos pos, boolean manage, boolean busy, String number, String domain, String exchange,
        String account, boolean registered, boolean online, String address, PhoneView.CallRow call,
        List<PhoneView.RecentRow> recents, boolean passwordSet, String signup, CallViews.CallsRow calls) {
    public DeskView withoutSeconds() {
        return new DeskView(pos, manage, busy, number, domain, exchange, account, registered, online, address,
                call.timeless(), recents, passwordSet, signup, calls);
    }
}
