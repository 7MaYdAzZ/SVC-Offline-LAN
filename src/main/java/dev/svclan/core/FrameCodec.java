package dev.svclan.core;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Optional;

/**
 * Frame layout: magic(4) type(1) flags(1) roomTag(8) peerId(8) sequence(8), followed by
 * either the plain body or nonce(12) + AES-256-GCM ciphertext and tag. The header is authenticated.
 */
public final class FrameCodec {
    public static final int HEADER = 30;
    public static final int MAX_FRAME = 1400;
    private static final int MAGIC = 0x53564C32; // "SVL2"
    private static final int ENCRYPTED = 1;
    private static final int NONCE = 12;

    public record Frame(long peerId, long sequence, Packet packet) {}

    private final byte[] roomTag;
    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    public FrameCodec(String roomId, String roomKey) {
        try {
            if (roomKey == null || roomKey.isEmpty()) {
                key = null;
                roomTag = Arrays.copyOf(MessageDigest.getInstance("SHA-256")
                        .digest(("svc_lan|" + roomId).getBytes(StandardCharsets.UTF_8)), 8);
            } else {
                PBEKeySpec spec = new PBEKeySpec(roomKey.toCharArray(),
                        ("svc_lan|" + roomId).getBytes(StandardCharsets.UTF_8), 120_000, 256);
                key = new SecretKeySpec(SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
                        .generateSecret(spec).getEncoded(), "AES");
                Mac mac = Mac.getInstance("HmacSHA256");
                mac.init(new SecretKeySpec(key.getEncoded(), "HmacSHA256"));
                roomTag = Arrays.copyOf(mac.doFinal("room-tag".getBytes(StandardCharsets.UTF_8)), 8);
            }
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Required crypto algorithms unavailable", e);
        }
    }

    public boolean encrypted() {
        return key != null;
    }

    public byte[] encode(long peerId, long sequence, Packet packet) {
        byte[] header = ByteBuffer.allocate(HEADER).putInt(MAGIC).put(packet.type())
                .put((byte) (key == null ? 0 : ENCRYPTED)).put(roomTag).putLong(peerId).putLong(sequence).array();
        byte[] body = packet.encodeBody();
        if (key != null) {
            try {
                byte[] nonce = new byte[NONCE];
                random.nextBytes(nonce);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, nonce));
                cipher.updateAAD(header);
                byte[] sealed = cipher.doFinal(body);
                body = ByteBuffer.allocate(NONCE + sealed.length).put(nonce).put(sealed).array();
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException("Encryption failed", e);
            }
        }
        return ByteBuffer.allocate(HEADER + body.length).put(header).put(body).array();
    }

    /** Returns empty for anything that is not a valid frame of this room and key. */
    public Optional<Frame> decode(byte[] data, int length) {
        if (length < HEADER || length > MAX_FRAME) return Optional.empty();
        ByteBuffer in = ByteBuffer.wrap(data, 0, length);
        if (in.getInt() != MAGIC) return Optional.empty();
        byte type = in.get();
        byte flags = in.get();
        byte[] tag = new byte[8];
        in.get(tag);
        long peerId = in.getLong();
        long sequence = in.getLong();
        // A keyed room never accepts plaintext, and the reverse.
        if (flags != (key == null ? 0 : ENCRYPTED) || !Arrays.equals(tag, roomTag)) return Optional.empty();
        byte[] body = new byte[in.remaining()];
        in.get(body);
        try {
            if (key != null) {
                if (body.length < NONCE + 16) return Optional.empty();
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, body, 0, NONCE));
                cipher.updateAAD(data, 0, HEADER);
                body = cipher.doFinal(body, NONCE, body.length - NONCE);
            }
            return Optional.of(new Frame(peerId, sequence, Packet.decodeBody(type, body)));
        } catch (GeneralSecurityException | IOException e) {
            return Optional.empty();
        }
    }
}
