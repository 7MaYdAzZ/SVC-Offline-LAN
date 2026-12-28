package dev.svclan.core;

import java.net.InetSocketAddress;
import java.security.SecureRandom;
import java.util.*;

/**
 * Peers seen in the current session. A peer is "verified" only after echoing a random token,
 * which stops recordings of earlier sessions from being replayed as live audio.
 * All methods are synchronized; times are caller-supplied milliseconds.
 */
public final class PeerRegistry {
    public static final int MAX_PEERS = 32;
    public static final long TIMEOUT_MS = 10_000;
    public static final long UNVERIFIED_TIMEOUT_MS = 5_000;
    private static final long ADDRESS_SWITCH_MS = 3_000;

    public static final class Peer {
        public final long id;
        final long token;
        final ReplayWindow replay = new ReplayWindow();
        String name = "?";
        GroupInfo group;
        InetSocketAddress address;
        boolean verified;
        long lastSeen;
        long addressConfirmed;
        double rttMs = -1;
        long received, audioReceived, lost, lastAudioSequence = -1;

        Peer(long id, long token, InetSocketAddress address, long now) {
            this.id = id;
            this.token = token;
            this.address = address;
            this.lastSeen = now;
        }
    }

    public record Info(long id, String name, InetSocketAddress address, boolean verified,
                       double rttMs, long received, long audioReceived, long lost, GroupInfo group) {}

    private final Map<Long, Peer> peers = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();

    /** Returns the peer if this frame is new, or null if it is a replay or the table is full. */
    synchronized Peer accept(long id, long sequence, InetSocketAddress from, long now) {
        Peer peer = peers.get(id);
        if (peer == null) {
            if (peers.size() >= MAX_PEERS) return null;
            peer = new Peer(id, random.nextLong(), from, now);
            peers.put(id, peer);
        }
        if (!peer.replay.accept(sequence)) return null;
        peer.received++;
        // Unverified peers are not kept alive by traffic, so replayed frames age out.
        if (peer.verified) peer.lastSeen = now;
        return peer;
    }

    synchronized void setName(Peer peer, String name) {
        String clean = name.replaceAll("[^A-Za-z0-9_]", "");
        if (!clean.isEmpty()) peer.name = clean.substring(0, Math.min(16, clean.length()));
    }

    synchronized boolean pong(Peer peer, long token, InetSocketAddress from, double rttMs, long now) {
        if (token != peer.token) return false;
        if (!peer.verified || peer.address.equals(from) || now - peer.addressConfirmed > ADDRESS_SWITCH_MS) {
            peer.address = from;
            peer.addressConfirmed = now;
        }
        peer.verified = true;
        peer.lastSeen = now;
        peer.rttMs = Math.max(0, rttMs);
        return true;
    }

    synchronized void audio(Peer peer, long audioSequence) {
        peer.audioReceived++;
        long gap = audioSequence - peer.lastAudioSequence - 1;
        // Large jumps are restarts or long outages, not packet loss.
        if (peer.lastAudioSequence >= 0 && gap > 0 && gap < 500) peer.lost += gap;
        peer.lastAudioSequence = Math.max(peer.lastAudioSequence, audioSequence);
    }

    synchronized void remove(long id) {
        peers.remove(id);
    }

    public synchronized List<Long> expire(long now) {
        List<Long> removed = new ArrayList<>();
        peers.values().removeIf(p -> {
            boolean dead = now - p.lastSeen > (p.verified ? TIMEOUT_MS : UNVERIFIED_TIMEOUT_MS);
            if (dead) removed.add(p.id);
            return dead;
        });
        return removed;
    }

    synchronized List<Peer> all() {
        return new ArrayList<>(peers.values());
    }

    synchronized void setGroup(Peer peer, GroupInfo group) {
        peer.group = group;
    }

    synchronized List<InetSocketAddress> verifiedAddresses() {
        List<InetSocketAddress> result = new ArrayList<>();
        for (Peer p : peers.values()) if (p.verified) result.add(p.address);
        return result;
    }

    synchronized List<InetSocketAddress> memberAddresses(long groupId) {
        List<InetSocketAddress> result = new ArrayList<>();
        for (Peer p : peers.values()) {
            if (p.verified && p.group != null && p.group.id() == groupId) result.add(p.address);
        }
        return result;
    }

    synchronized InetSocketAddress addressOf(Peer peer) {
        return peer.address;
    }

    synchronized boolean isVerified(Peer peer) {
        return peer.verified;
    }

    synchronized String nameOf(Peer peer) {
        return peer.name;
    }

    public synchronized List<Info> snapshot() {
        List<Info> result = new ArrayList<>();
        for (Peer p : peers.values()) {
            result.add(new Info(p.id, p.name, p.address, p.verified, p.rttMs, p.received, p.audioReceived, p.lost, p.group));
        }
        return result;
    }
}
