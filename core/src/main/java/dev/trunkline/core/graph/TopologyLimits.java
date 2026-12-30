package dev.trunkline.core.graph;

/** The physical-layer numbers the topology needs. */
public record TopologyLimits(int copperRun, int fiberRun, boolean backboneEnabled, int apRange, int towerRange,
        int mastRange, int maxMasts) {
    public int run(Medium medium) {
        return medium == Medium.FIBER ? fiberRun : copperRun;
    }
}
