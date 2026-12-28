package dev.svclan.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonParseException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;

public final class LanConfig {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();

    public boolean enabled = true;
    public int handshakeWaitMs = 5000;
    public int dataPort = 24455;
    public int discoveryPort = 24456;
    public String multicastGroup = "239.255.77.77";
    public boolean discovery = true;
    public String roomOverride = "";
    /** Stored in plain text. Everyone in the room must use the same value. */
    public String roomKey = "";
    public List<String> manualPeers = new ArrayList<>();
    public boolean proximity = true;
    public double maxRange = 32;

    public static LanConfig load(Path file) {
        LanConfig config = null;
        if (Files.exists(file)) {
            try {
                config = GSON.fromJson(Files.readString(file, StandardCharsets.UTF_8), LanConfig.class);
            } catch (IOException | JsonParseException e) {
                // Keep the user's broken file so it can be repaired.
                try {
                    Files.move(file, file.resolveSibling(file.getFileName() + ".bak"), StandardCopyOption.REPLACE_EXISTING);
                } catch (IOException ignored) {
                }
            }
        }
        if (config == null) config = new LanConfig();
        config.sanitise();
        return config;
    }

    public void save(Path file) throws IOException {
        sanitise();
        if (file.getParent() != null) Files.createDirectories(file.getParent());
        Files.writeString(file, GSON.toJson(this), StandardCharsets.UTF_8);
    }

    void sanitise() {
        handshakeWaitMs = Math.max(1000, Math.min(60_000, handshakeWaitMs));
        if (dataPort < 1 || dataPort > 65535) dataPort = 24455;
        if (discoveryPort < 1 || discoveryPort > 65535) discoveryPort = 24456;
        if (multicastGroup == null || !multicastGroup.matches("2(2[4-9]|3\\d)(\\.\\d{1,3}){3}")) multicastGroup = "239.255.77.77";
        if (roomOverride == null) roomOverride = "";
        if (roomKey == null) roomKey = "";
        if (manualPeers == null) manualPeers = new ArrayList<>();
        manualPeers.removeIf(p -> Addresses.parse(p, dataPort) == null);
        if (manualPeers.size() > 32) manualPeers = new ArrayList<>(manualPeers.subList(0, 32));
        if (!Double.isFinite(maxRange)) maxRange = 32;
        maxRange = Math.max(1, Math.min(512, maxRange));
    }
}
