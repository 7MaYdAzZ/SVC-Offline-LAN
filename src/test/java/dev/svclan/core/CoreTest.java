package dev.svclan.core;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.net.InetSocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.junit.Assert.*;

public class CoreTest {
    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final Packet.Audio AUDIO =
            new Packet.Audio(7, true, "minecraft:overworld", new Vec(1, 64, -3), new byte[]{1, 2, 3});

    @Test
    public void groupDetailsSurviveFraming() {
        FrameCodec codec = new FrameCodec("r", "");
        GroupInfo group = new GroupInfo(5, "Miners", GroupInfo.Type.ISOLATED, true);
        byte[] data = codec.encode(1, 1, new Packet.Beacon("A", group));
        assertEquals(group, ((Packet.Beacon) codec.decode(data, data.length).orElseThrow().packet()).group());
    }

    private static byte[] roundTrip(String key) {
        FrameCodec codec = new FrameCodec("server:a:25565", key);
        byte[] data = codec.encode(42, 5, AUDIO);
        FrameCodec.Frame frame = codec.decode(data, data.length).orElseThrow();
        assertEquals(42, frame.peerId());
        assertEquals(5, frame.sequence());
        Packet.Audio audio = (Packet.Audio) frame.packet();
        assertEquals(7, audio.sequence());
        assertTrue(audio.whisper());
        assertEquals(AUDIO.position(), audio.position());
        assertEquals(AUDIO.dimension(), audio.dimension());
        assertArrayEquals(AUDIO.opus(), audio.opus());
        return data;
    }

    @Test
    public void framingRoundTripsPlainAndEncrypted() {
        roundTrip("");
        roundTrip("secret");
    }

    @Test
    public void encryptionRejectsWrongKeyRoomPlaintextAndTampering() {
        byte[] sealed = roundTrip("secret");
        assertEquals(Optional.empty(), new FrameCodec("server:a:25565", "other").decode(sealed, sealed.length));
        assertEquals(Optional.empty(), new FrameCodec("server:b:25565", "secret").decode(sealed, sealed.length));
        assertEquals(Optional.empty(), new FrameCodec("server:a:25565", "").decode(sealed, sealed.length));
        FrameCodec codec = new FrameCodec("server:a:25565", "secret");
        byte[] plain = roundTrip("");
        assertTrue(codec.decode(plain, plain.length).isEmpty());
        for (int i = 0; i < sealed.length; i++) {
            byte[] bad = sealed.clone();
            bad[i] ^= 1;
            assertTrue("byte " + i, codec.decode(bad, bad.length).isEmpty());
        }
    }

    @Test
    public void truncatedAndRandomInputNeverThrows() {
        FrameCodec codec = new FrameCodec("r", "");
        byte[] data = codec.encode(1, 1, AUDIO);
        for (int n = 0; n < data.length; n++) assertTrue(codec.decode(data, n).isEmpty());
        java.util.Random random = new java.util.Random(1);
        for (int i = 0; i < 5000; i++) {
            byte[] junk = data.clone();
            junk[random.nextInt(junk.length)] = (byte) random.nextInt();
            codec.decode(junk, random.nextInt(junk.length + 1));
        }
    }

    @Test
    public void replayWindow() {
        ReplayWindow window = new ReplayWindow();
        assertTrue(window.accept(10));
        assertFalse(window.accept(10));
        assertTrue(window.accept(8));
        assertFalse(window.accept(8));
        assertTrue(window.accept(100));
        assertFalse(window.accept(36));
        assertTrue(window.accept(37));
        assertFalse(window.accept(-1));
    }

    @Test
    public void peersTimeOutAndUnverifiedOnesCannotBeKeptAlive() {
        PeerRegistry registry = new PeerRegistry();
        InetSocketAddress address = new InetSocketAddress("127.0.0.1", 1000);
        PeerRegistry.Peer verified = registry.accept(1, 0, address, 0);
        assertFalse(registry.pong(verified, verified.token + 1, address, 1, 0));
        assertTrue(registry.pong(verified, verified.token, address, 1, 0));
        registry.accept(2, 0, address, 0);
        registry.accept(2, 1, address, 4000);
        assertTrue(registry.expire(PeerRegistry.UNVERIFIED_TIMEOUT_MS).isEmpty());
        assertEquals(List.of(2L), registry.expire(PeerRegistry.UNVERIFIED_TIMEOUT_MS + 1));
        registry.accept(1, 1, address, 8000);
        assertTrue(registry.expire(8000 + PeerRegistry.TIMEOUT_MS).isEmpty());
        assertEquals(List.of(1L), registry.expire(8001 + PeerRegistry.TIMEOUT_MS));
    }

    @Test
    public void replayedFramesDoNotRefreshAndTableIsBounded() {
        PeerRegistry registry = new PeerRegistry();
        InetSocketAddress address = new InetSocketAddress("127.0.0.1", 1000);
        assertNotNull(registry.accept(1, 3, address, 0));
        assertNull(registry.accept(1, 3, address, 9000));
        for (int i = 2; i <= PeerRegistry.MAX_PEERS; i++) assertNotNull(registry.accept(i, 0, address, 0));
        assertNull(registry.accept(999, 0, address, 0));
    }

    @Test
    public void proximity() {
        Vec a = new Vec(0, 0, 0), b = new Vec(20, 0, 0);
        assertTrue(Proximity.audible(a, "o", b, "o", false, 32));
        assertFalse(Proximity.audible(a, "o", b, "o", true, 32));
        assertFalse(Proximity.audible(a, "o", b, "nether", false, 32));
        assertTrue(Proximity.audible(null, "o", b, "o", false, 1));
        assertTrue(Proximity.audible(a, null, null, null, false, 1));
    }

    @Test
    public void roomIdsAndAddresses() {
        assertEquals("server:mc.example.org:25565", Addresses.roomId("", "MC.example.org."));
        assertEquals("server:10.0.0.1:2000", Addresses.roomId(null, "10.0.0.1:2000"));
        assertEquals("server:fe80::1:25565", Addresses.roomId("", "fe80::1"));
        assertEquals("room:friends", Addresses.roomId(" friends ", "x"));
        assertEquals("server:local", Addresses.roomId("", null));
        assertNull(Addresses.parse("host:70000", 1));
        assertNull(Addresses.parse("", 1));
        assertEquals(24455, Addresses.parse("127.0.0.1", 24455).getPort());
    }

    @Test
    public void configClampsAndSurvivesCorruption() throws Exception {
        Path file = tmp.getRoot().toPath().resolve("svc_lan.json");
        LanConfig config = new LanConfig();
        config.maxRange = 10_000;
        config.manualPeers.add("10.1.2.3:24455");
        config.manualPeers.add("bad:port");
        config.save(file);
        LanConfig loaded = LanConfig.load(file);
        assertEquals(512, loaded.maxRange, 0);
        assertEquals(List.of("10.1.2.3:24455"), loaded.manualPeers);
        Files.writeString(file, "{nope");
        assertEquals(32, LanConfig.load(file).maxRange, 0);
        assertTrue(Files.exists(file.resolveSibling("svc_lan.json.bak")));
    }

    @Test
    public void controllerWaitsActivatesAndYields() {
        int[] running = {0};
        FallbackController c = new FallbackController(new FallbackController.Backend() {
            public void start() {
                running[0] = 1;
            }

            public void stop() {
                running[0] = 0;
            }
        }, s -> {});
        c.onJoin(0, 5000, true);
        c.tick(4999, false);
        assertEquals(FallbackController.State.WAITING, c.state());
        c.tick(5000, false);
        assertEquals(1, running[0]);
        c.reconnect(true);
        assertEquals(1, running[0]);
        c.tick(6000, true);
        assertEquals(FallbackController.State.YIELDED, c.state());
        assertEquals(0, running[0]);
        c.reconnect(true);
        c.tick(20_000, false);
        assertEquals(0, running[0]);
        c.onDisconnect();
        c.onJoin(0, 5000, true);
        c.tick(100, true);
        c.tick(9000, false);
        assertEquals(0, running[0]);
        c.onJoin(0, 5000, false);
        c.tick(9000, false);
        assertEquals(FallbackController.State.OFF, c.state());
    }

    @Test
    public void controllerReportsStartFailure() {
        FallbackController c = new FallbackController(new FallbackController.Backend() {
            public void start() {
                throw new NoSuchMethodError("changed");
            }

            public void stop() {
            }
        }, s -> {});
        c.onJoin(0, 0, true);
        c.tick(1, false);
        assertEquals(FallbackController.State.FAILED, c.state());
        assertEquals("changed", c.error());
    }
}
