package dev.svclan.core;

import org.junit.Test;

import java.net.DatagramSocket;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

/** Real sockets over loopback, connected through a manual peer entry. */
public class LanSessionTest {

    private static int freePort() throws Exception {
        try (DatagramSocket s = new DatagramSocket(0)) {
            return s.getLocalPort();
        }
    }

    private static LanSession session(String name, String key, int port, List<String> manual,
                                      LinkedBlockingQueue<LanSession.Incoming> sink) throws Exception {
        return new LanSession(new LanSession.Settings("server:t:1", key, name, port, freePort(),
                "239.255.77.77", manual, false), sink::add, s -> {});
    }

    private static void await(BooleanSupplier condition) throws InterruptedException {
        long end = System.currentTimeMillis() + 8000;
        while (!condition.getAsBoolean()) {
            assertTrue("timed out", System.currentTimeMillis() < end);
            Thread.sleep(20);
        }
    }

    private static boolean verified(LanSession s) {
        return s.peers().stream().anyMatch(PeerRegistry.Info::verified);
    }

    @Test
    public void twoPeersVerifyExchangeAudioAndLeaveCleanly() throws Exception {
        LinkedBlockingQueue<LanSession.Incoming> heard = new LinkedBlockingQueue<>();
        int port = freePort();
        LanSession alice = session("Alice", "k", port, List.of(), new LinkedBlockingQueue<>());
        LanSession bob = session("Bob", "k", freePort(), List.of("127.0.0.1:" + port), heard);
        LanSession eve = session("Eve", "wrong", freePort(), List.of("127.0.0.1:" + port), new LinkedBlockingQueue<>());
        try {
            await(() -> verified(alice) && verified(bob));
            assertEquals(1, alice.peers().size());
            alice.sendAudio(new byte[]{9, 8, 7}, false, "o", new Vec(1, 2, 3));
            LanSession.Incoming in = heard.poll(5, TimeUnit.SECONDS);
            assertNotNull(in);
            assertEquals("Alice", in.name());
            assertArrayEquals(new byte[]{9, 8, 7}, in.audio().opus());
            assertTrue(eve.peers().isEmpty());
            await(() -> alice.stats().rejected() > 0);
            alice.close();
            await(() -> bob.peers().isEmpty());
            assertTrue(alice.threadsStopped());
        } finally {
            alice.close();
            bob.close();
            eve.close();
        }
        assertTrue(bob.threadsStopped());
    }

    private static boolean sees(LanSession s, String name, GroupInfo group) {
        return s.peers().stream().anyMatch(p -> p.name().equals(name) && p.verified()
                && java.util.Objects.equals(p.group(), group));
    }

    @Test
    public void groupsControlWhoReceivesAudio() throws Exception {
        LinkedBlockingQueue<LanSession.Incoming> a = new LinkedBlockingQueue<>(), b = new LinkedBlockingQueue<>(),
                c = new LinkedBlockingQueue<>();
        int pa = freePort(), pb = freePort();
        try (LanSession alice = session("Alice", "", pa, List.of(), a);
             LanSession bob = session("Bob", "", pb, List.of("127.0.0.1:" + pa), b);
             LanSession carol = session("Carol", "", freePort(), List.of("127.0.0.1:" + pa, "127.0.0.1:" + pb), c)) {
            await(() -> alice.peers().size() == 2 && bob.peers().size() == 2 && carol.peers().size() == 2
                    && allVerified(alice) && allVerified(bob) && allVerified(carol));

            for (GroupInfo.Type type : GroupInfo.Type.values()) {
                String name = "g" + type;
                GroupKey mine = GroupKey.join("server:t:1", name, "pw", type, alice.peers());
                alice.setGroup(mine);
                await(() -> sees(bob, "Alice", mine.info()));
                try {
                    GroupKey.join("server:t:1", name, "nope", type, bob.peers());
                    fail("wrong password accepted");
                } catch (IllegalArgumentException expected) {
                    assertEquals("Wrong password", expected.getMessage());
                }
                // The second member adopts the existing type, whatever was asked for.
                bob.setGroup(GroupKey.join("server:t:1", name, "pw", GroupInfo.Type.NORMAL, bob.peers()));
                assertEquals(type, bob.group().type());
                await(() -> sees(alice, "Bob", mine.info()) && sees(carol, "Bob", mine.info())
                        && sees(carol, "Alice", mine.info()));
                b.clear();
                c.clear();
                alice.sendAudio(new byte[]{4, 5}, false, null, null);
                LanSession.Incoming atBob = b.poll(5, TimeUnit.SECONDS);
                assertNotNull(atBob);
                assertTrue(atBob.groupMember());
                assertArrayEquals(new byte[]{4, 5}, atBob.audio().opus());
                LanSession.Incoming atCarol = c.poll(500, TimeUnit.MILLISECONDS);
                if (type == GroupInfo.Type.OPEN) {
                    assertNotNull(atCarol);
                    assertFalse(atCarol.groupMember());
                } else {
                    assertNull(atCarol);
                }
                b.clear();
                carol.sendAudio(new byte[]{6}, false, null, null);
                LanSession.Incoming outsider = b.poll(500, TimeUnit.MILLISECONDS);
                if (type == GroupInfo.Type.ISOLATED) assertNull(outsider);
                else assertFalse(outsider.groupMember());
                alice.setGroup(null);
                bob.setGroup(null);
                await(() -> sees(alice, "Bob", null) && sees(bob, "Alice", null) && sees(carol, "Alice", null));
            }
        }
    }

    private static boolean allVerified(LanSession s) {
        return s.peers().stream().allMatch(PeerRegistry.Info::verified);
    }

    @Test
    public void busyPortFallsBackToARandomOne() throws Exception {
        int port = freePort();
        try (LanSession a = session("A", "", port, List.of(), new LinkedBlockingQueue<>());
             LanSession b = session("B", "", port, List.of(), new LinkedBlockingQueue<>())) {
            assertEquals(port, a.localPort());
            assertNotEquals(port, b.localPort());
        }
    }
}
