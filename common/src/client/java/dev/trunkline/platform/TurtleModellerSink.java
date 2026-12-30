package dev.trunkline.platform;

import dan200.computercraft.api.client.turtle.TurtleUpgradeModeller;
import dan200.computercraft.api.turtle.ITurtleUpgrade;
import dan200.computercraft.api.upgrades.UpgradeType;

/** How a loader registers the model of a turtle upgrade; the pairs are named once, in ClientLifecycle. */
public interface TurtleModellerSink {
    <T extends ITurtleUpgrade> void add(UpgradeType<T> type, TurtleUpgradeModeller<T> modeller);
}
