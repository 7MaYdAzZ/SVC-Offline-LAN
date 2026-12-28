package dev.svclan.core;

/** A group as announced by a peer. */
public record GroupInfo(long id, String name, Type type, boolean locked) {
    /**
     * NORMAL: members hear each other at any distance and still hear nearby outsiders; outsiders hear nothing.
     * OPEN: like NORMAL, but nearby outsiders also hear members. ISOLATED: members only, both ways.
     */
    public enum Type { NORMAL, OPEN, ISOLATED }

    public static final int MAX_NAME = 24;

    public static String cleanName(String name) {
        String clean = name == null ? "" : name.replaceAll("[\\p{Cntrl}\u00a7]", "").trim();
        return clean.length() > MAX_NAME ? clean.substring(0, MAX_NAME).trim() : clean;
    }
}
