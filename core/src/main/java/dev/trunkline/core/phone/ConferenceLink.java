package dev.trunkline.core.phone;

/**
 * Two members of one conference who may hear each other now: the member of {@code first} and the member of
 * {@code second} (in each call, the party which is not {@code hostId}). Only listed while both calls are live,
 * consented, unheld and the newcomer has been announced for a second.
 */
public record ConferenceLink(int hostId, ActiveCall first, ActiveCall second) {
}
