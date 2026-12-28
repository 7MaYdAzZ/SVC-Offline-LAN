package dev.svclan.core;

import java.io.IOException;
import java.net.*;
import java.security.SecureRandom;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/** One room membership: sockets, threads, discovery, verification and audio transport. */
public final class LanSession implements AutoCloseable {

    public record Settings(String roomId, String roomKey, String playerName, int dataPort, int discoveryPort,
                           String multicastGroup, List<String> manualPeers, boolean discovery) {}

    public record Incoming(long peerId, String name, Packet.Audio audio, boolean groupMember) {}

    public record Stats(long sent, long received, long rejected, long dropped) {}

    private record Datagram(byte[] data, InetSocketAddress from) {}

    private final Settings settings;
    private final Consumer<Incoming> listener;
    private final Consumer<String> log;
    private final FrameCodec codec;
    private final long selfId = new SecureRandom().nextLong();
    private final AtomicLong sequence = new AtomicLong();
    private final AtomicLong audioSequence = new AtomicLong();
    private final AtomicLong sent = new AtomicLong(), received = new AtomicLong(),
            rejected = new AtomicLong(), dropped = new AtomicLong();
    private final PeerRegistry peers = new PeerRegistry();
    private final BlockingQueue<Datagram> inbound = new ArrayBlockingQueue<>(256);
    private final BlockingQueue<Packet.Audio> outbound = new ArrayBlockingQueue<>(16);
    private final List<Thread> threads = new ArrayList<>();
    private final ScheduledExecutorService timer;
    private final MulticastSocket data;
    private MulticastSocket discovery;
    private final InetAddress multicast;
    private volatile boolean closed;
    private volatile GroupKey group;

    public LanSession(Settings settings, Consumer<Incoming> listener, Consumer<String> log) throws IOException {
        this.settings = settings;
        this.listener = listener;
        this.log = log;
        this.codec = new FrameCodec(settings.roomId(), settings.roomKey());
        this.multicast = InetAddress.getByName(settings.multicastGroup());
        this.data = openData(settings.dataPort());
        if (settings.discovery()) openDiscovery();

        timer = Executors.newSingleThreadScheduledExecutor(r -> daemon(r, "svc-lan-timer"));
        start("svc-lan-rx", () -> receive(data));
        if (discovery != null) start("svc-lan-rx-discovery", () -> receive(discovery));
        start("svc-lan-proc", this::process);
        start("svc-lan-tx", this::transmitAudio);
        timer.scheduleWithFixedDelay(this::heartbeat, 0, 2, TimeUnit.SECONDS);
    }

    private MulticastSocket openData(int port) throws IOException {
        // Unbound first: MulticastSocket would otherwise enable address reuse and share the port.
        MulticastSocket socket = new MulticastSocket((SocketAddress) null);
        try {
            socket.setReuseAddress(false);
            socket.bind(new InetSocketAddress(port));
        } catch (SocketException e) {
            socket.close();
            log.accept("UDP port " + port + " is busy; using a random port (manual peer entries to this PC will not work)");
            socket = new MulticastSocket((SocketAddress) null);
            socket.bind(new InetSocketAddress(0));
        }
        socket.setBroadcast(true);
        socket.setTimeToLive(1);
        return socket;
    }

    private void openDiscovery() {
        try {
            discovery = new MulticastSocket((SocketAddress) null);
            discovery.setReuseAddress(true);
            discovery.bind(new InetSocketAddress(settings.discoveryPort()));
        } catch (IOException e) {
            log.accept("LAN discovery unavailable: " + e.getMessage());
            if (discovery != null) discovery.close();
            discovery = null;
            return;
        }
        for (NetworkInterface nic : interfaces()) {
            try {
                if (nic.supportsMulticast()) discovery.joinGroup(new InetSocketAddress(multicast, 0), nic);
            } catch (IOException ignored) {
                // Some virtual adapters refuse multicast; broadcast and manual peers still work.
            }
        }
    }

    private static List<NetworkInterface> interfaces() {
        List<NetworkInterface> result = new ArrayList<>();
        try {
            for (NetworkInterface nic : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (nic.isUp() && !nic.isLoopback()) result.add(nic);
            }
        } catch (SocketException ignored) {
        }
        return result;
    }

    public int localPort() {
        return data.getLocalPort();
    }

    public boolean encrypted() {
        return codec.encrypted();
    }

    public List<PeerRegistry.Info> peers() {
        return peers.snapshot();
    }

    public Stats stats() {
        return new Stats(sent.get(), received.get(), rejected.get(), dropped.get());
    }

    /** Null leaves the current group. */
    public void setGroup(GroupKey newGroup) {
        group = newGroup;
        // Tell the others now instead of at the next heartbeat.
        if (!closed) timer.execute(this::heartbeat);
    }

    public GroupInfo group() {
        GroupKey current = group;
        return current == null ? null : current.info();
    }

    /** Never blocks: the oldest queued frame is dropped when the queue is full. */
    public void sendAudio(byte[] opus, boolean whisper, String dimension, Vec position) {
        if (closed || opus.length == 0 || opus.length > Packet.MAX_OPUS) return;
        Packet.Audio audio = new Packet.Audio(audioSequence.getAndIncrement(), whisper, dimension, position, opus);
        while (!outbound.offer(audio)) {
            if (outbound.poll() != null) dropped.incrementAndGet();
        }
    }

    private void transmitAudio() {
        while (!closed) {
            try {
                Packet.Audio audio = outbound.take();
                GroupKey current = group;
                boolean membersOnly = current != null && current.info().type() != GroupInfo.Type.OPEN;
                List<InetSocketAddress> targets = membersOnly
                        ? peers.memberAddresses(current.info().id()) : peers.verifiedAddresses();
                if (targets.isEmpty()) continue;
                // One sequence number and one encryption, shared by all recipients.
                if (current != null) {
                    byte[] payload = membersOnly ? current.seal(audio.opus(), selfId, audio.sequence()) : audio.opus();
                    audio = new Packet.Audio(audio.sequence(), audio.whisper(), audio.dimension(), audio.position(),
                            current.info().id(), membersOnly, payload);
                }
                byte[] frame = frame(audio);
                for (InetSocketAddress target : targets) send(frame, target);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                log.accept("Audio send failed: " + e);
            }
        }
    }

    private byte[] frame(Packet packet) {
        return codec.encode(selfId, sequence.getAndIncrement(), packet);
    }

    private void send(byte[] frame, InetSocketAddress target) {
        try {
            data.send(new DatagramPacket(frame, frame.length, target));
            sent.incrementAndGet();
        } catch (IOException | IllegalArgumentException e) {
            dropped.incrementAndGet();
        }
    }

    private void receive(MulticastSocket socket) {
        byte[] buffer = new byte[FrameCodec.MAX_FRAME + 1];
        while (!closed) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                socket.receive(packet);
                Datagram datagram = new Datagram(Arrays.copyOf(buffer, packet.getLength()),
                        (InetSocketAddress) packet.getSocketAddress());
                while (!inbound.offer(datagram)) {
                    if (inbound.poll() != null) dropped.incrementAndGet();
                }
            } catch (IOException e) {
                if (closed || socket.isClosed()) return;
            }
        }
    }

    private void process() {
        while (!closed) {
            try {
                handle(inbound.take());
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                log.accept("Packet handling failed: " + e);
            }
        }
    }

    private void handle(Datagram datagram) {
        Optional<FrameCodec.Frame> decoded = codec.decode(datagram.data(), datagram.data().length);
        if (decoded.isEmpty()) {
            rejected.incrementAndGet();
            return;
        }
        FrameCodec.Frame frame = decoded.get();
        if (frame.peerId() == selfId) return;
        long now = now();
        boolean known = peers.all().stream().anyMatch(p -> p.id == frame.peerId());
        if (frame.packet() instanceof Packet.Bye && !known) return;
        PeerRegistry.Peer peer = peers.accept(frame.peerId(), frame.sequence(), datagram.from(), now);
        if (peer == null) return;
        received.incrementAndGet();

        switch (frame.packet()) {
            case Packet.Beacon beacon -> {
                peers.setName(peer, beacon.name());
                peers.setGroup(peer, beacon.group());
                if (!peers.isVerified(peer)) ping(peer, datagram.from());
            }
            case Packet.Ping ping -> {
                peers.setName(peer, ping.name());
                peers.setGroup(peer, ping.group());
                send(frame(new Packet.Pong(ping.token(), ping.sentNanos(), frame.peerId())), datagram.from());
                if (!known) ping(peer, datagram.from());
            }
            case Packet.Pong pong -> {
                if (pong.targetPeerId() == selfId) {
                    peers.pong(peer, pong.token(), datagram.from(), (System.nanoTime() - pong.sentNanos()) / 1e6, now);
                }
            }
            case Packet.Audio audio -> {
                if (!peers.isVerified(peer)) return;
                // Without a key, at least require audio to come from the verified host.
                if (!codec.encrypted() && !peers.addressOf(peer).getAddress().equals(datagram.from().getAddress())) return;
                peers.audio(peer, audio.sequence());
                deliver(peer, audio);
            }
            case Packet.Bye bye -> {
                if (codec.encrypted() || peers.addressOf(peer).equals(datagram.from())) peers.remove(peer.id);
            }
        }
    }

    private void deliver(PeerRegistry.Peer peer, Packet.Audio audio) {
        GroupKey mine = group;
        boolean member = mine != null && audio.groupId() == mine.info().id();
        if (audio.sealed()) {
            // Sealed audio is for that group's members only.
            if (!member) return;
            byte[] opus = mine.open(audio.opus(), peer.id, audio.sequence());
            if (opus == null) return;
            audio = new Packet.Audio(audio.sequence(), audio.whisper(), audio.dimension(), audio.position(),
                    audio.groupId(), false, opus);
        } else if (member && mine.info().type() != GroupInfo.Type.OPEN) {
            member = false;
        }
        if (!member && mine != null && mine.info().type() == GroupInfo.Type.ISOLATED) return;
        listener.accept(new Incoming(peer.id, peers.nameOf(peer), audio, member));
    }

    private void ping(PeerRegistry.Peer peer, InetSocketAddress target) {
        send(frame(new Packet.Ping(peer.token, System.nanoTime(), settings.playerName(), group())), target);
    }

    private void heartbeat() {
        try {
            peers.expire(now());
            for (PeerRegistry.Peer peer : peers.all()) ping(peer, peers.addressOf(peer));
            byte[] beacon = frame(new Packet.Beacon(settings.playerName(), group()));
            for (String entry : settings.manualPeers()) {
                InetSocketAddress target = Addresses.parse(entry, settings.dataPort());
                if (target != null && !target.isUnresolved()) send(beacon, target);
            }
            if (discovery != null) announce(beacon);
        } catch (RuntimeException e) {
            // An exception would silently cancel the schedule.
            log.accept("Heartbeat failed: " + e);
        }
    }

    private void announce(byte[] beacon) {
        for (NetworkInterface nic : interfaces()) {
            try {
                if (nic.supportsMulticast()) {
                    data.setNetworkInterface(nic);
                    send(beacon, new InetSocketAddress(multicast, settings.discoveryPort()));
                }
            } catch (IOException ignored) {
            }
            for (InterfaceAddress address : nic.getInterfaceAddresses()) {
                if (address.getBroadcast() != null) {
                    send(beacon, new InetSocketAddress(address.getBroadcast(), settings.discoveryPort()));
                }
            }
        }
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    private static Thread daemon(Runnable task, String name) {
        Thread thread = new Thread(task, name);
        thread.setDaemon(true);
        return thread;
    }

    private void start(String name, Runnable task) {
        Thread thread = daemon(task, name);
        threads.add(thread);
        thread.start();
    }

    @Override
    public synchronized void close() {
        if (closed) return;
        byte[] bye = frame(new Packet.Bye());
        for (InetSocketAddress target : peers.verifiedAddresses()) send(bye, target);
        closed = true;
        timer.shutdownNow();
        data.close();
        if (discovery != null) discovery.close();
        threads.forEach(Thread::interrupt);
        for (Thread thread : threads) {
            try {
                thread.join(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    boolean threadsStopped() {
        return threads.stream().noneMatch(Thread::isAlive) && timer.isShutdown();
    }
}
