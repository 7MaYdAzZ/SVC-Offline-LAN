package dev.svclan.core;

public final class Proximity {
    private Proximity() {}

    /**
     * Unknown coordinates or dimension never silence anyone. Whispering halves the range.
     */
    public static boolean audible(Vec listener, String listenerDimension, Vec speaker, String speakerDimension,
                                  boolean whisper, double maxRange) {
        if (listenerDimension != null && speakerDimension != null && !listenerDimension.equals(speakerDimension)) {
            return false;
        }
        if (listener == null || speaker == null) return true;
        return listener.distanceTo(speaker) <= range(maxRange, whisper);
    }

    public static double range(double maxRange, boolean whisper) {
        return whisper ? maxRange / 2 : maxRange;
    }
}
