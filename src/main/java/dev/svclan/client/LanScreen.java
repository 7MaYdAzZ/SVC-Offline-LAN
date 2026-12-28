package dev.svclan.client;

import dev.svclan.core.LanConfig;
import dev.svclan.core.LanSession;
import dev.svclan.core.PeerRegistry;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

final class LanScreen extends Screen {
    private static final int WHITE = 0xFFFFFFFF, GREY = 0xFFAAAAAA, RED = 0xFFFF6666;
    private static final int WIDTH = 300, FIELD_Y = 46, ROW = 18;
    private static final String[] LABELS = {"manual_peers", "room", "key", "range", "wait"};

    private final Screen parent;
    private final EditBox[] fields = new EditBox[LABELS.length];
    private String[] draft;
    private boolean enabled, proximity;

    LanScreen(Screen parent) {
        super(Component.translatable("screen.svc_lan.title"));
        this.parent = parent;
        LanConfig config = SvcLanClient.config();
        enabled = config.enabled;
        proximity = config.proximity;
        draft = new String[]{String.join(", ", config.manualPeers), config.roomOverride, config.roomKey,
                String.valueOf((int) config.maxRange), String.valueOf(config.handshakeWaitMs / 1000)};
    }

    @Override
    protected void init() {
        int left = (width - WIDTH) / 2;
        for (int i = 0; i < fields.length; i++) {
            int index = i;
            fields[i] = new EditBox(font, left + 90, FIELD_Y + i * ROW, WIDTH - 90, 16,
                    Component.translatable("screen.svc_lan." + LABELS[i]));
            fields[i].setMaxLength(i == 0 ? 512 : 64);
            fields[i].setValue(draft[i]);
            // Keep typed text across window resizes.
            fields[i].setResponder(value -> draft[index] = value);
            addRenderableWidget(fields[i]);
        }
        int y = height - 44;
        addRenderableWidget(Button.builder(toggle("enabled", enabled), b -> {
            enabled = !enabled;
            b.setMessage(toggle("enabled", enabled));
        }).bounds(left, y, WIDTH / 3 - 2, 20).build());
        addRenderableWidget(Button.builder(toggle("proximity", proximity), b -> {
            proximity = !proximity;
            b.setMessage(toggle("proximity", proximity));
        }).bounds(left + WIDTH / 3 + 1, y, WIDTH / 3 - 2, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.svc_lan.groups"),
                        b -> minecraft.gui.setScreen(new GroupScreen(this)))
                .bounds(left + 2 * (WIDTH / 3) + 2, y, WIDTH / 3 - 2, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.svc_lan.save"), b -> save())
                .bounds(left, y + 22, WIDTH / 3 - 2, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.svc_lan.reconnect"),
                        b -> SvcLanClient.controller().reconnect(SvcLanClient.config().enabled))
                .bounds(left + WIDTH / 3 + 1, y + 22, WIDTH / 3 - 2, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("gui.done"), b -> onClose())
                .bounds(left + 2 * (WIDTH / 3) + 2, y + 22, WIDTH / 3 - 2, 20).build());
    }

    private static Component toggle(String name, boolean on) {
        return Component.translatable("screen.svc_lan." + name + (on ? ".on" : ".off"));
    }

    private void save() {
        LanConfig config = SvcLanClient.config();
        // The running fallback reads this object, so lists are replaced, never edited.
        config.manualPeers = new ArrayList<>(Arrays.stream(draft[0].split("[,\\s]+")).filter(s -> !s.isEmpty()).toList());
        config.roomOverride = draft[1].trim();
        config.roomKey = draft[2];
        config.maxRange = number(draft[3], config.maxRange);
        config.handshakeWaitMs = (int) (number(draft[4], config.handshakeWaitMs / 1000.0) * 1000);
        config.enabled = enabled;
        config.proximity = proximity;
        SvcLanClient.saveAndReconnect();
        // Show what was actually accepted: invalid entries are dropped and numbers clamped.
        fields[0].setValue(String.join(", ", config.manualPeers));
        fields[3].setValue(String.valueOf((int) config.maxRange));
        fields[4].setValue(String.valueOf(config.handshakeWaitMs / 1000));
    }

    private static double number(String text, double fallback) {
        try {
            return Double.parseDouble(text.trim());
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        super.extractRenderState(graphics, mouseX, mouseY, delta);
        int left = (width - WIDTH) / 2;
        FallbackRuntime runtime = SvcLanClient.runtime();
        LanSession session = runtime.session();

        line(graphics, title.getString(), left, 6, WHITE);
        String state = "State: " + SvcLanClient.controller().state().name().toLowerCase(Locale.ROOT);
        if (session != null) {
            state += ", " + runtime.roomId() + ", UDP " + session.localPort()
                    + (session.encrypted() ? ", encrypted" : ", NOT encrypted");
        }
        line(graphics, state, left, 18, WHITE);
        String problem = SvcBridge.onboardingPending()
                ? "Finish Simple Voice Chat's setup first (press its menu key)"
                : !SvcLanClient.controller().error().isEmpty() ? SvcLanClient.controller().error()
                : runtime.micError();
        if (!problem.isEmpty()) {
            line(graphics, problem, left, 30, RED);
        } else if (session != null) {
            LanSession.Stats stats = session.stats();
            line(graphics, "Packets: " + stats.sent() + " out, " + stats.received() + " in, "
                    + stats.rejected() + " rejected, " + stats.dropped() + " dropped", left, 30, GREY);
        }
        for (int i = 0; i < LABELS.length; i++) {
            line(graphics, Component.translatable("screen.svc_lan." + LABELS[i]).getString(), left, FIELD_Y + 4 + i * ROW, GREY);
        }

        int y = FIELD_Y + LABELS.length * ROW + 4;
        List<PeerRegistry.Info> peers = session == null ? List.of() : session.peers();
        long active = peers.stream().filter(PeerRegistry.Info::verified).count();
        line(graphics, "Peers: " + active + " active, " + peers.size() + " discovered", left, y, WHITE);
        for (PeerRegistry.Info peer : peers) {
            y += 10;
            if (y > height - 56) break;
            String rtt = peer.verified() ? String.format(Locale.ROOT, "%.0f ms", peer.rttMs()) : "connecting";
            line(graphics, peer.name() + "  " + peer.address().getHostString() + ":" + peer.address().getPort()
                    + "  " + rtt + "  audio " + peer.audioReceived() + "  lost " + peer.lost(), left, y, GREY);
        }
    }

    private void line(GuiGraphicsExtractor graphics, String text, int x, int y, int color) {
        graphics.text(font, Component.literal(text), x, y, color, true);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        minecraft.gui.setScreen(parent);
    }
}
