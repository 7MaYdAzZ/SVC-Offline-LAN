package dev.svclan.core;

/** Accepts each sequence number once; tolerates reordering of up to 63 frames. */
public final class ReplayWindow {
    private long highest = -1;
    private long seen;

    public boolean accept(long sequence) {
        if (sequence < 0) return false;
        if (sequence > highest) {
            long shift = sequence - highest;
            seen = shift >= 64 ? 0 : seen << shift;
            seen |= 1;
            highest = sequence;
            return true;
        }
        long age = highest - sequence;
        if (age >= 64 || (seen & (1L << age)) != 0) return false;
        seen |= 1L << age;
        return true;
    }
}
