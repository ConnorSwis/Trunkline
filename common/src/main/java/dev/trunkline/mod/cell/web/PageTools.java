package dev.trunkline.mod.cell.web;

import java.util.List;

/**
 * What a page asks of the phone: its {@code <section id>} screens and its {@code <phone-list>} rows, both as ranges
 * of the page's blocks. Null on a page which uses neither.
 */
public record PageTools(List<Screen> screens, List<Repeat> lists) {
    /** One {@code <section id>}; blocks {@code from} up to {@code to} belong to it. */
    public record Screen(String id, int from, int to) {
    }

    /** One {@code <phone-list>}: the blocks repeated per row. {@code peer}, {@code key}, {@code page} may hold args. */
    public record Repeat(String of, String peer, String key, String page, int from, int to) {
    }
}
