package dev.trunkline.mod.cell.approve;

import dev.trunkline.core.engine.NetException;
import dev.trunkline.core.json.Json;
import dev.trunkline.core.security.Crypto;
import dev.trunkline.mod.cell.web.NotifyTransport;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.SecureRandom;
import java.security.spec.NamedParameterSpec;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * The phone's side of "confirm": one question at a time, opened
 * by the holder's click on a link of an installed app's page. The phone itself fetches the text from that app's
 * site, shows it on its own sheet, and signs exactly that text with the app's key after the holder's tap. Nothing
 * here opens or answers by itself. Server thread only.
 */
public final class ConfirmClient {
    static final String PREFIX = "trunkline-confirm-v1";
    private static final String PATH = "/.trunkline/confirm/";
    private static final int TIMEOUT = 200;
    public static final int MAX_REPLY = 4096;
    public static final int MAX_TEXT = 500;
    public static final int MAX_LINES = 12;
    /** The longest a request may still wait. */
    private static final long MAX_LIFE = 630_000;

    /**
     * {@code state} is "", "loading", "ready", "sending", "done" or "failed"; {@code code} says why it failed;
     * {@code next} is the path on the app's site to open after it, or "".
     */
    public record Question(String state, String id, String app, String name, String host, String keyHash,
            String text, long expires, String answer, String code, String next) {
        public static final Question NONE = new Question("", "", "", "", "", "", "", 0, "", "", "");

        private Question to(String state, String code, String next) {
            return new Question(state, id, app, name, host, keyHash, text, expires, answer, code, next);
        }
    }

    private final NotifyTransport transport;
    private final LongSupplier clock;
    private Question question = Question.NONE;
    private NotifyTransport.Call call;
    private long deadline;
    /** The tick the text arrived. */
    private long readyAt;

    public ConfirmClient(NotifyTransport transport, LongSupplier clock) {
        this.transport = transport;
        this.clock = clock;
    }

    public Question question() {
        return question;
    }

    public long readyAt() {
        return readyAt;
    }

    /** {@code app} is the installed app's id, and {@code keyHash} the owner key it was installed under. */
    public void open(String app, String name, String host, String keyHash, String id, long now) {
        if (!id.matches("[0-9a-f]{32}")) throw new NetException("invalid", "not a request");
        cancel();
        question = new Question("loading", id, app, name, host, keyHash, "", 0, "", "", "");
        start("GET", null, now);
    }

    /** Drops what is on screen. Before the holder's answer nothing has been sent but the question for the text. */
    public void cancel() {
        if (call != null) call.close();
        call = null;
        question = Question.NONE;
    }

    /** The question with this id if it still waits for an answer; else why it cannot be answered. */
    public Question answerable(String id) {
        if (!question.id.equals(id) || question.state.isEmpty() || clock.getAsLong() >= question.expires
                && question.state.equals("ready")) {
            throw new NetException("expired", "that request is gone");
        }
        if (!question.state.equals("ready")) throw new NetException("answered", "already answered");
        return question;
    }

    /** The holder's tap. {@code seed} is the app's key, which goes nowhere from here. */
    public void answer(String id, boolean yes, byte[] seed, long now) {
        var asked = answerable(id);
        var answer = yes ? "yes" : "no";
        var body = new LinkedHashMap<String, Object>();
        body.put("v", 1);
        body.put("id", id);
        body.put("answer", answer);
        body.put("key", Crypto.toHex(publicKey(seed)));
        body.put("sig", Crypto.toHex(Crypto.ed25519Sign(seed,
                signed(asked.host, id, answer, asked.expires, asked.text))));
        question = new Question("sending", id, asked.app, asked.name, asked.host, asked.keyHash, asked.text,
                asked.expires, answer, "", "");
        start("POST", Json.writeBytes(body), now);
    }

    /** What the key signs; the text is last, so its newlines are unambiguous. */
    static byte[] signed(String host, String id, String answer, long expires, String text) {
        return String.join("\n", PREFIX, host, id, answer, Long.toString(expires), text)
                .getBytes(StandardCharsets.UTF_8);
    }

    /** The public key of an Ed25519 seed: the generator takes its private key from the random source. */
    public static byte[] publicKey(byte[] seed) {
        try {
            var generator = KeyPairGenerator.getInstance("Ed25519");
            generator.initialize(NamedParameterSpec.ED25519, new SecureRandom() {
                @Override
                public void nextBytes(byte[] out) {
                    System.arraycopy(seed, 0, out, 0, out.length);
                }
            });
            var encoded = generator.generateKeyPair().getPublic().getEncoded();
            return Arrays.copyOfRange(encoded, encoded.length - 32, encoded.length);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Whether a text may be shown: 1 to 500 characters on at most 12 lines, nothing invisible and nothing which
     * changes the order or colour of what is read. A text which is not is refused, never cleaned.
     */
    public static boolean allowed(String text) {
        if (text == null || text.isEmpty() || text.codePointCount(0, text.length()) > MAX_TEXT
                || text.chars().filter(c -> c == '\n').count() >= MAX_LINES) {
            return false;
        }
        return text.codePoints().allMatch(c -> {
            if (c == '\n') return true;
            int type = Character.getType(c);
            // The last group prints as nothing although Unicode calls it a mark or a letter.
            return !Character.isISOControl(c) && c != '\u00A7' && type != Character.FORMAT
                    && type != Character.LINE_SEPARATOR && type != Character.PARAGRAPH_SEPARATOR
                    && type != Character.SURROGATE && c != 0x034F && c != 0x115F && c != 0x1160 && c != 0x3164
                    && c != 0xFFA0 && (c < 0xFE00 || c > 0xFE0F) && (c < 0xE0000 || c > 0xE0FFF)
                    && (c < 0x180B || c > 0x180F) && c != 0x17B4 && c != 0x17B5;
        });
    }

    private void start(String method, byte[] body, long now) {
        deadline = now + TIMEOUT;
        try {
            var expected = question.keyHash;
            call = transport.open(question.host, method, PATH + question.id, body, MAX_REPLY, expected::equals);
        } catch (NetException e) {
            question = question.to("failed", e.code, "");
        }
    }

    /** True if something the screen shows has changed. */
    public boolean tick(long now) {
        if (question.state.equals("ready") && clock.getAsLong() >= question.expires) {
            question = question.to("failed", "expired", "");
            return true;
        }
        if (call == null) return false;
        call.tick(now);
        if (!call.done() && now < deadline) return false;
        var error = call.done() ? call.error() : "timeout";
        int status = call.done() ? call.status() : 0;
        var body = call.done() ? call.body() : null;
        call.close();
        call = null;
        if (error != null) {
            question = question.to("failed", error, "");
            return true;
        }
        Map<?, ?> reply = null;
        try {
            if (body != null && Json.parse(body, MAX_REPLY) instanceof Map<?, ?> map) reply = map;
        } catch (Json.JsonException | NumberFormatException e) {
            // Not a site of this kind.
        }
        boolean ok = reply != null && status == 200 && Boolean.TRUE.equals(reply.get("ok"));
        if (!ok) {
            var code = reply != null && reply.get("code") instanceof String text && text.matches("[a-z_]{1,32}")
                    ? text : "not_a_service";
            question = question.to("failed", code, "");
        } else if (question.state.equals("sending")) {
            question = question.to("done", "", nextPath(reply.get("next")));
        } else {
            question = fetched(reply);
            if (question.state.equals("ready")) readyAt = now;
        }
        return true;
    }

    private Question fetched(Map<?, ?> reply) {
        long time = clock.getAsLong();
        if (!(reply.get("v") instanceof Number v) || v.longValue() != 1 || !question.id.equals(reply.get("id"))
                || !(reply.get("expires") instanceof Number expires) || !(reply.get("text") instanceof String text)) {
            return question.to("failed", "invalid", "");
        }
        long until = expires.longValue();
        if (until <= time) return question.to("failed", "expired", "");
        if (until > time + MAX_LIFE || !allowed(text)) return question.to("failed", "invalid", "");
        return new Question("ready", question.id, question.app, question.name, question.host, question.keyHash, text,
                until, "", "", "");
    }

    /** A path on the same site, or "". */
    private static String nextPath(Object value) {
        return value instanceof String path && path.length() <= 128 && path.startsWith("/") && !path.startsWith("//")
                && path.indexOf('\\') < 0 && path.chars().allMatch(c -> c > 0x20 && c < 0x7F) ? path : "";
    }
}
