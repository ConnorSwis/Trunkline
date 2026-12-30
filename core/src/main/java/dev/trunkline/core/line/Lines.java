package dev.trunkline.core.line;

import dev.trunkline.core.addr.DeviceId;
import java.util.List;

/** The lines attached to access routers, Called under the engine lock. */
public interface Lines {
    List<LineSession> sessions(DeviceId access);

    /** The session named by its id, line or address, or null. */
    LineSession find(DeviceId access, String sessionOrLineOrAddress);

    LineSession ofCustomer(DeviceId homeRouter);

    /** The live session of a line on whichever access router serves it, or null. */
    LineSession byLine(String line);
}
