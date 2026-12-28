package dev.svclan.client;

import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode;
import de.maxhenkel.voicechat.voice.client.MicThread;
import de.maxhenkel.voicechat.voice.client.SoundManager;
import de.maxhenkel.voicechat.voice.client.speaker.Speaker;
import dev.svclan.core.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

import java.io.IOException;
import java.util.*;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/** A running fallback: LAN session, microphone and playback. */
final class FallbackRuntime implements FallbackController.Backend {
    /** Taken on the client thread so audio threads never touch the level. */
    private record World(Vec listener, String dimension, Map<String, Vec> players) {
        static final World UNKNOWN = new World(null, null, Map.of());
    }

    private static final class Voice {
        OpusDecoder decoder;
        Speaker speaker;
        SoundManager soundManager;
        long lastSequence = -1;
        long lastUsed;

        void close() {
            try {
                if (speaker != null) speaker.close();
            } catch (RuntimeException ignored) {
                // The sound manager may already be gone on disconnect.
            }
            if (decoder != null) decoder.close();
        }
    }

    /** Kept across reconnects, forgotten on leaving the server. Never written to disk. */
    private record Membership(String name, String password, GroupInfo.Type type) {}

    private Membership membership;
    private String groupError = "";
    private final LanConfig config;
    private final Logger logger;
    private final Object encoderLock = new Object();
    private final BlockingQueue<LanSession.Incoming> playbackQueue = new ArrayBlockingQueue<>(128);
    private volatile LanSession session;
    private volatile World world = World.UNKNOWN;
    private volatile String micError = "";
    private OpusEncoder encoder;
    private long lastEncode;
    private MicThread mic;
    private Thread playback;
    private String roomId = "";

    FallbackRuntime(LanConfig config, Logger logger) {
        this.config = config;
        this.logger = logger;
    }

    @Override
    public void start() throws IOException {
        Minecraft minecraft = Minecraft.getInstance();
        ServerData server = minecraft.getCurrentServer();
        roomId = Addresses.roomId(config.roomOverride, server == null ? null : server.ip);
        synchronized (encoderLock) {
            encoder = SvcLanPlugin.api().createEncoder(OpusEncoderMode.VOIP);
        }
        playbackQueue.clear();
        micError = "";
        playback = new Thread(this::playLoop, "svc-lan-playback");
        playback.setDaemon(true);
        playback.start();
        session = new LanSession(new LanSession.Settings(roomId, config.roomKey, minecraft.getUser().getName(),
                config.dataPort, config.discoveryPort, config.multicastGroup, List.copyOf(config.manualPeers),
                config.discovery), this::enqueue, logger::warn);
        groupError = "";
        if (membership != null) joinGroup(membership.name(), membership.password(), membership.type());
        mic = SvcBridge.startMic(error -> micError = error);
        logger.info("Offline LAN voice active in {}", roomId);
    }

    @Override
    public void stop() {
        if (mic != null) {
            SvcBridge.stopMic(mic);
            mic = null;
        }
        closeSession();
        if (playback != null) {
            playback.interrupt();
            try {
                playback.join(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            playback = null;
        }
        synchronized (encoderLock) {
            if (encoder != null) encoder.close();
            encoder = null;
        }
    }

    /** Client thread. */
    void joinGroup(String name, String password, GroupInfo.Type type) {
        LanSession current = session;
        if (current == null) return;
        try {
            GroupKey key = GroupKey.join(roomId, name, password, type, current.peers());
            current.setGroup(key);
            membership = new Membership(key.info().name(), password, key.info().type());
            groupError = "";
        } catch (IllegalArgumentException e) {
            groupError = e.getMessage();
        }
    }

    void leaveGroup() {
        membership = null;
        groupError = "";
        LanSession current = session;
        if (current != null) current.setGroup(null);
    }

    String groupError() {
        return groupError;
    }

    boolean talking() {
        MicThread current = mic;
        return session != null && current != null && current.isTalking();
    }

    /** Safe from any thread; also used by the JVM shutdown hook. */
    void closeSession() {
        LanSession current = session;
        session = null;
        if (current != null) current.close();
    }

    LanSession session() {
        return session;
    }

    String roomId() {
        return roomId;
    }

    String micError() {
        return micError;
    }

    /** Client thread. */
    void tick(Minecraft minecraft) {
        if (session == null) return;
        if (minecraft.level == null || minecraft.player == null) {
            world = World.UNKNOWN;
            return;
        }
        Map<String, Vec> players = new HashMap<>();
        for (Player player : minecraft.level.players()) {
            players.put(player.getName().getString(), vec(player.getEyePosition()));
        }
        world = new World(vec(minecraft.player.getEyePosition()),
                minecraft.level.dimension().identifier().toString(), players);
    }

    private static Vec vec(Vec3 v) {
        return new Vec(v.x, v.y, v.z);
    }

    /** SVC microphone thread. */
    void onMicFrame(short[] pcm, boolean whisper) {
        LanSession current = session;
        if (current == null || pcm.length == 0) return;
        byte[] opus;
        synchronized (encoderLock) {
            if (encoder == null) return;
            long now = System.nanoTime();
            if (now - lastEncode > TimeUnit.MILLISECONDS.toNanos(200)) encoder.resetState();
            lastEncode = now;
            opus = encoder.encode(pcm);
        }
        World snapshot = world;
        // Coordinates are only shared while proximity is on.
        current.sendAudio(opus, whisper, snapshot.dimension(), config.proximity ? snapshot.listener() : null);
    }

    private void enqueue(LanSession.Incoming incoming) {
        while (!playbackQueue.offer(incoming)) playbackQueue.poll();
    }

    private void playLoop() {
        Map<Long, Voice> voices = new HashMap<>();
        try {
            while (!Thread.currentThread().isInterrupted()) {
                LanSession.Incoming in = playbackQueue.poll(500, TimeUnit.MILLISECONDS);
                long now = System.nanoTime();
                voices.values().removeIf(v -> {
                    boolean idle = now - v.lastUsed > TimeUnit.SECONDS.toNanos(10);
                    if (idle) v.close();
                    return idle;
                });
                if (in == null) continue;
                try {
                    play(voices, in, now);
                } catch (Exception e) {
                    logger.warn("Playback failed for {}: {}", in.name(), e.toString());
                    Voice broken = voices.remove(in.peerId());
                    if (broken != null) broken.close();
                }
            }
        } catch (InterruptedException ignored) {
        } finally {
            voices.values().forEach(Voice::close);
        }
    }

    private void play(Map<Long, Voice> voices, LanSession.Incoming in, long now) throws Exception {
        SoundManager soundManager = SvcBridge.soundManager();
        if (soundManager == null || SvcBridge.disabled()) return;
        Packet.Audio audio = in.audio();
        World snapshot = world;
        // The position the server reports to us wins over the one the sender claims.
        Vec speakerPos = snapshot.players().getOrDefault(in.name(), audio.position());
        // Group members are heard at any distance, without direction.
        if (!in.groupMember() && config.proximity && !Proximity.audible(snapshot.listener(), snapshot.dimension(), speakerPos,
                audio.dimension(), audio.whisper(), config.maxRange)) {
            return;
        }
        Voice voice = voices.computeIfAbsent(in.peerId(), id -> new Voice());
        voice.lastUsed = now;
        if (voice.decoder == null) voice.decoder = SvcLanPlugin.api().createDecoder();
        if (voice.speaker == null || voice.soundManager != soundManager) {
            // SVC replaces its sound manager when the output device changes.
            if (voice.speaker != null) voice.speaker.close();
            voice.speaker = null;
            voice.speaker = SvcBridge.speaker(soundManager, new UUID(0x5356434C414EL, in.peerId()));
            voice.soundManager = soundManager;
        }
        long lost = voice.lastSequence < 0 ? 0 : audio.sequence() - voice.lastSequence - 1;
        if (lost < 0) return;
        if (lost > 5) {
            voice.decoder.resetState();
            lost = 0;
        }
        voice.lastSequence = audio.sequence();
        boolean positional = !in.groupMember() && config.proximity && snapshot.listener() != null && speakerPos != null;
        Vec3 position = positional ? new Vec3(speakerPos.x(), speakerPos.y(), speakerPos.z()) : null;
        float range = (float) Proximity.range(config.maxRange, audio.whisper());
        for (short[] frame : voice.decoder.decode(audio.opus(), (int) lost + 1)) {
            voice.speaker.play(frame, SvcBridge.volume(), position, null, positional ? range : 0F);
        }
    }
}
