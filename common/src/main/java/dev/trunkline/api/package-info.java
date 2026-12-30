/**
 * The public Java API of Trunkline, for other mods. Version {@value dev.trunkline.api.TrunklineApi#VERSION}.
 *
 * <p>Only this package is stable: everything else in the mod may change at any time. A new method or type keeps
 * the version; anything that could break a caller raises it.
 *
 * <ul>
 * <li>{@link dev.trunkline.api.NetworkNodeBlock}: a block of your own which is part of the network.</li>
 * <li>{@link dev.trunkline.api.TrunklineApi#get}: the network of a running server.</li>
 * <li>{@link dev.trunkline.api.ServiceHost}: a built-in computer-like host on such a block, with datagrams and
 * streams.</li>
 * <li>{@link dev.trunkline.api.TrunklineNetwork#status} and {@code diagnose}: what a block of the network is
 * doing and what is wrong with it.</li>
 * </ul>
 */
package dev.trunkline.api;
