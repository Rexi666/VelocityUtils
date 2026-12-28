package org.rexi.velocityUtils.utils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.UUID;

public final class CommandAuth {
    public static final String CHANNEL = "velocityutils:serverexecute";
    private static final byte[] DOMAIN = (CHANNEL + "/v1").getBytes(StandardCharsets.US_ASCII);
    private static final int HEADER = 1 + 8 + 16 + 8;
    private static final int TAG = 32;
    private static final int MAX_BYTES = 8192;
    private static final long WINDOW_MS = 30_000L;
    private static final byte HELLO = 1, COMMAND = 2, ACK = 3, PROBE = 4;
    private final SecretKeySpec key;

    public static String generateSecret() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private CommandAuth(byte[] secret) {
        key = new SecretKeySpec(secret, "HmacSHA256");
    }

    public static CommandAuth from(String value) {
        if (value == null || value.isBlank()) return null;
        String encoded = value.strip();
        if (encoded.length() != 44) return null;
        try {
            byte[] decoded = Base64.getDecoder().decode(encoded);
            if (decoded.length != 32 || !Base64.getEncoder().encodeToString(decoded).equals(encoded)) return null;
            return new CommandAuth(decoded);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    private byte[] mac(byte[] data, int length) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update(DOMAIN);
            mac.update(data, 0, length);
            return mac.doFinal();
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HmacSHA256 unavailable", ex);
        }
    }

    private byte[] sign(byte type, UUID session, long sequence, byte[] payload) {
        ByteBuffer packet = ByteBuffer.allocate(HEADER + payload.length + TAG);
        packet.put(type).putLong(System.currentTimeMillis())
                .putLong(session.getMostSignificantBits()).putLong(session.getLeastSignificantBits())
                .putLong(sequence).put(payload);
        packet.put(mac(packet.array(), packet.position()));
        return packet.array();
    }

    private ByteBuffer authenticated(byte[] packet, byte type) {
        if (packet == null || packet.length < HEADER + TAG || packet.length > HEADER + TAG + MAX_BYTES
                || packet[0] != type) return null;
        int length = packet.length - TAG;
        if (!MessageDigest.isEqual(mac(packet, length), Arrays.copyOfRange(packet, length, packet.length))) return null;
        ByteBuffer body = ByteBuffer.wrap(packet, 0, length);
        body.get();
        return body;
    }

    private ByteBuffer verify(byte[] packet, byte type, long now) {
        ByteBuffer body = authenticated(packet, type);
        if (body == null) return null;
        long issued = body.getLong();
        return issued < now - WINDOW_MS || issued > now + WINDOW_MS ? null : body;
    }

    // Diagnostic only: a valid MAC with an expired timestamp must never create a route.
    public boolean hasClockSkew(byte[] packet) {
        ByteBuffer body = authenticated(packet, HELLO);
        if (body == null || body.remaining() != 32) return false;
        long issued = body.getLong();
        long now = System.currentTimeMillis();
        return issued < now - WINDOW_MS || issued > now + WINDOW_MS;
    }

    public byte[] hello(UUID session) {
        return sign(HELLO, session, 0, new byte[0]);
    }

    public UUID readHello(byte[] packet) {
        ByteBuffer body = verify(packet, HELLO, System.currentTimeMillis());
        if (body == null || body.remaining() != 24) return null;
        UUID session = new UUID(body.getLong(), body.getLong());
        return body.getLong() == 0 ? session : null;
    }

    public byte[] acknowledgement(UUID session) {
        return sign(ACK, session, 0, new byte[0]);
    }

    public byte[] probe() {
        return sign(PROBE, UUID.randomUUID(), 0, new byte[0]);
    }

    public static boolean validCommand(String text) {
        return text != null && !text.isBlank() && text.length() <= MAX_BYTES
                && text.chars().noneMatch(Character::isISOControl)
                && text.getBytes(StandardCharsets.UTF_8).length <= MAX_BYTES;
    }

    public byte[] command(UUID session, long sequence, String text) {
        if (!validCommand(text) || sequence <= 0) throw new IllegalArgumentException("Invalid command");
        return sign(COMMAND, session, sequence, text.getBytes(StandardCharsets.UTF_8));
    }

    /** One receiver per backend player connection. A new connection gets a fresh session. */
    public final class Receiver {
        private final UUID session = UUID.randomUUID();
        private long lastSequence;
        private boolean confirmed;

        public boolean confirmed() { return confirmed; }

        public boolean acknowledge(byte[] packet) {
            ByteBuffer body = verify(packet, ACK, System.currentTimeMillis());
            if (body == null || body.remaining() != 24
                    || !session.equals(new UUID(body.getLong(), body.getLong()))
                    || body.getLong() != 0) return false;
            confirmed = true;
            return true;
        }

        public boolean isProbe(byte[] packet) {
            ByteBuffer body = verify(packet, PROBE, System.currentTimeMillis());
            return body != null && body.remaining() == 24;
        }

        public byte[] greeting() { return hello(session); }

        public synchronized String accept(byte[] packet) {
            return accept(packet, System.currentTimeMillis());
        }

        synchronized String accept(byte[] packet, long now) {
            ByteBuffer body = verify(packet, COMMAND, now);
            if (body == null || !session.equals(new UUID(body.getLong(), body.getLong()))) return null;
            long sequence = body.getLong();
            if (sequence <= lastSequence) return null;
            String text = StandardCharsets.UTF_8.decode(body).toString();
            if (!validCommand(text)) return null;
            lastSequence = sequence;
            confirmed = true;
            return text;
        }
    }
}
