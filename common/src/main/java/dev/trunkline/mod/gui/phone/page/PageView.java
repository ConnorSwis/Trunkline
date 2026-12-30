package dev.trunkline.mod.gui.phone.page;

/**
 * One section of the cellphone's screen which is sent on its own, when its revision changes and only while the
 * screen shows it ({@code Watch} apps "sim", "apps", "suggest"). The field lists are fixed by
 * the skeleton; a change goes through the integrator. Strings are never null ("" for none).
 */
public sealed interface PageView permits SimView, AppsView, SuggestView {
}
