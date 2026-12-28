package dev.svclan.core;

import java.net.InetSocketAddress;
import java.util.Locale;

public final class Addresses {
    private Addresses() {}

    /** Splits "host", "host:port", "[v6]:port" or bare v6 into host and port; null if invalid. */
    private static String[] split(String entry, int defaultPort) {
        if (entry == null) return null;
        String s = entry.trim(), host = s, port = String.valueOf(defaultPort);
        if (s.startsWith("[")) {
            int end = s.indexOf(']');
            if (end < 0) return null;
            host = s.substring(1, end);
            String rest = s.substring(end + 1);
            if (rest.startsWith(":")) port = rest.substring(1);
            else if (!rest.isEmpty()) return null;
        } else if (s.indexOf(':') >= 0 && s.indexOf(':') == s.lastIndexOf(':')) {
            host = s.substring(0, s.indexOf(':'));
            port = s.substring(s.indexOf(':') + 1);
        }
        if (host.isEmpty()) return null;
        try {
            int p = Integer.parseInt(port);
            return p < 1 || p > 65535 ? null : new String[]{host, String.valueOf(p)};
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static InetSocketAddress parse(String entry, int defaultPort) {
        String[] parts = split(entry, defaultPort);
        return parts == null ? null : new InetSocketAddress(parts[0], Integer.parseInt(parts[1]));
    }

    /** Room identity: the manual override if set, else the normalised server host:port. No DNS or Mojang lookups. */
    public static String roomId(String override, String serverAddress) {
        if (override != null && !override.isBlank()) return "room:" + override.trim();
        String[] parts = split(serverAddress, 25565);
        if (parts == null) return "server:local";
        String host = parts[0].toLowerCase(Locale.ROOT);
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        return "server:" + host + ":" + parts[1];
    }
}
