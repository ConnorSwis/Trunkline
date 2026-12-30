package dev.trunkline.core.router;

import dev.trunkline.core.graph.NodeSpec;

/** What a router is for, from its {@code role} attribute. Without the attribute it is {@link #ROUTED}. */
public enum RouterRole {
    HOME, ROUTED, ACCESS, BORDER;

    public static RouterRole of(NodeSpec spec) {
        return switch (spec.attribute("role")) {
            case "home" -> HOME;
            case "access" -> ACCESS;
            case "border" -> BORDER;
            default -> ROUTED;
        };
    }
}
