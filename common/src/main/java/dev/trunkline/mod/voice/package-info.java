/**
 * Telephone audio over Simple Voice Chat, an optional mod. Only {@code voice.svc} refers to it.
 *
 * <p>This package needs no wiring for ticks, death, disconnect or dimension changes: it registers its own
 * entrypoints. The one thing gameplay code must do, on the server thread, is say who is on which telephone,
 * through {@link dev.trunkline.mod.voice.VoiceBridge}:
 *
 * <ul>
 * <li>After a native action of a player succeeds ({@code Phones.answer}, {@code Phones.confirm} or
 * {@code Phones.dial(.., true)}), call {@code VoiceBridge.get().pickUp(hostId, callId, player, block)} with the
 * phone block's position, or null for a pocket computer the player carries. Without this nothing is relayed.
 * If it returns false, tell the player (and revoke consent or hang up).
 * <li>For the speakerphone control of a phone block, call {@code setSpeaker(hostId, player, on)} and show the
 * state from {@code speaker(hostId)}.
 * <li>Hanging up needs no call here: {@code Phones.hangup} stops the audio at once.
 * </ul>
 *
 * <p>Dying, leaving or becoming a spectator hangs the call up. Gameplay releases the audio itself before the voice
 * layer would act when a player walks more than {@code VoiceBridge.HANDSET_RANGE} blocks from a phone block (the
 * call is parked for 30 seconds, then hung up) and when a pocket computer changes hands (consent is withdrawn and
 * the call stays open). The voice layer hangs up on its own only if it still holds somebody who has lost the
 * device.
 */
package dev.trunkline.mod.voice;
