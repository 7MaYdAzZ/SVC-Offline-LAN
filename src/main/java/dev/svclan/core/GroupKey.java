package dev.svclan.core;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.PBEKeySpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.List;
import java.util.Locale;

/**
 * Membership of one group. The key comes from room, name and password, so knowing the announced
 * id is not enough to decrypt the audio of a password protected group.
 */
public final class GroupKey {
    private final GroupInfo info;
    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    private GroupKey(String roomId, String name, String password, GroupInfo.Type type) {
        try {
            // PBEKeySpec accepts an empty password.
            PBEKeySpec spec = new PBEKeySpec(password.toCharArray(),
                    ("svc_lan_group|" + roomId + "|" + name.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8),
                    120_000, 256);
            byte[] derived = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).getEncoded();
            key = new SecretKeySpec(derived, "AES");
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(derived, "HmacSHA256"));
            long id = ByteBuffer.wrap(mac.doFinal("group-id".getBytes(StandardCharsets.UTF_8))).getLong();
            info = new GroupInfo(id == 0 ? 1 : id, name, type, !password.isEmpty());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Required crypto algorithms unavailable", e);
        }
    }

    /**
     * Joins the announced group of this name, or creates it with the requested type.
     *
     * @throws IllegalArgumentException with a message for the player
     */
    public static GroupKey join(String roomId, String name, String password, GroupInfo.Type requested,
                                List<PeerRegistry.Info> peers) {
        String clean = GroupInfo.cleanName(name);
        if (clean.isEmpty()) throw new IllegalArgumentException("Enter a group name");
        GroupInfo existing = peers.stream().filter(PeerRegistry.Info::verified).map(PeerRegistry.Info::group)
                .filter(g -> g != null && g.name().equalsIgnoreCase(clean)).findFirst().orElse(null);
        GroupKey result = new GroupKey(roomId, existing == null ? clean : existing.name(),
                password == null ? "" : password, existing == null ? requested : existing.type());
        if (existing != null && existing.id() != result.info.id()) {
            throw new IllegalArgumentException("Wrong password");
        }
        return result;
    }

    public GroupInfo info() {
        return info;
    }

    byte[] seal(byte[] plain, long peerId, long audioSequence) {
        try {
            byte[] nonce = new byte[12];
            random.nextBytes(nonce);
            byte[] sealed = cipher(Cipher.ENCRYPT_MODE, nonce, peerId, audioSequence).doFinal(plain);
            return ByteBuffer.allocate(nonce.length + sealed.length).put(nonce).put(sealed).array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Encryption failed", e);
        }
    }

    /** Null if the data was not sealed with this key for this frame. */
    byte[] open(byte[] data, long peerId, long audioSequence) {
        if (data.length < 28) return null;
        try {
            byte[] nonce = java.util.Arrays.copyOf(data, 12);
            return cipher(Cipher.DECRYPT_MODE, nonce, peerId, audioSequence).doFinal(data, 12, data.length - 12);
        } catch (GeneralSecurityException e) {
            return null;
        }
    }

    private Cipher cipher(int mode, byte[] nonce, long peerId, long audioSequence) throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(128, nonce));
        cipher.updateAAD(ByteBuffer.allocate(16).putLong(peerId).putLong(audioSequence).array());
        return cipher;
    }
}
