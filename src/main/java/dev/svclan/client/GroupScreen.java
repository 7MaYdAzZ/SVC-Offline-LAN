package dev.svclan.client;

import dev.svclan.core.GroupInfo;
import dev.svclan.core.LanSession;
import dev.svclan.core.PeerRegistry;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class GroupScreen extends Screen {
    private static final int WHITE = 0xFFFFFFFF, GREY = 0xFFAAAAAA, RED = 0xFFFF6666;
    private static final int WIDTH = 300, ROWS = 4;

    private final Screen parent;
    private final Button[] rows = new Button[ROWS];
    private final GroupInfo[] listed = new GroupInfo[ROWS];
    private EditBox name, password;
    private Button leave;
    private String nameDraft = "", passwordDraft = "";
    private GroupInfo.Type type = GroupInfo.Type.NORMAL;

    GroupScreen(Screen parent) {
        super(Component.translatable("screen.svc_lan.group_title"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int left = (width - WIDTH) / 2;
        name = field(left, 34, "group_name", GroupInfo.MAX_NAME, nameDraft);
        name.setResponder(value -> nameDraft = value);
        password = field(left, 52, "group_password", 64, passwordDraft);
        password.setResponder(value -> passwordDraft = value);

        addRenderableWidget(Button.builder(typeLabel(), b -> {
            type = GroupInfo.Type.values()[(type.ordinal() + 1) % GroupInfo.Type.values().length];
            b.setMessage(typeLabel());
        }).bounds(left, 72, WIDTH / 3 - 2, 20).build());
        addRenderableWidget(Button.builder(Component.translatable("screen.svc_lan.group_join"),
                        b -> SvcLanClient.runtime().joinGroup(nameDraft, passwordDraft, type))
                .bounds(left + WIDTH / 3 + 1, 72, WIDTH / 3 - 2, 20).build());
        leave = Button.builder(Component.translatable("screen.svc_lan.group_leave"),
                        b -> SvcLanClient.runtime().leaveGroup())
                .bounds(left + 2 * (WIDTH / 3) + 2, 72, WIDTH / 3 - 2, 20).build();
        addRenderableWidget(leave);

        for (int i = 0; i < ROWS; i++) {
            int index = i;
            rows[i] = Button.builder(Component.literal(""), b -> pick(listed[index]))
                    .bounds(left, 116 + i * 20, WIDTH, 18).build();
            rows[i].visible = false;
            addRenderableWidget(rows[i]);
        }
        addRenderableWidget(Button.builder(Component.translatable("gui.back"), b -> onClose())
                .bounds(left, height - 22, WIDTH, 20).build());
    }

    private EditBox field(int left, int y, String key, int max, String value) {
        EditBox box = new EditBox(font, left + 70, y, WIDTH - 70, 16, Component.translatable("screen.svc_lan." + key));
        box.setMaxLength(max);
        box.setValue(value);
        addRenderableWidget(box);
        return box;
    }

    private Component typeLabel() {
        return Component.literal("Type: " + label(type));
    }

    private static String label(GroupInfo.Type type) {
        return switch (type) {
            case NORMAL -> "Normal";
            case OPEN -> "Open";
            case ISOLATED -> "Isolated";
        };
    }

    private void pick(GroupInfo group) {
        if (group == null) return;
        name.setValue(group.name());
        type = group.type();
        // A locked group needs its password first: type it, then press Join.
        if (!group.locked()) {
            password.setValue("");
            SvcLanClient.runtime().joinGroup(group.name(), "", group.type());
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        FallbackRuntime runtime = SvcLanClient.runtime();
        LanSession session = runtime.session();
        GroupInfo mine = session == null ? null : session.group();
        List<PeerRegistry.Info> peers = session == null ? List.of() : session.peers();

        // Name -> group and member count, including our own.
        Map<Long, GroupInfo> groups = new LinkedHashMap<>();
        Map<Long, Integer> counts = new LinkedHashMap<>();
        List<String> members = new ArrayList<>();
        if (mine != null) {
            groups.put(mine.id(), mine);
            counts.put(mine.id(), 1);
            members.add("you");
        }
        for (PeerRegistry.Info peer : peers) {
            GroupInfo group = peer.group();
            if (!peer.verified() || group == null) continue;
            groups.putIfAbsent(group.id(), group);
            counts.merge(group.id(), 1, Integer::sum);
            if (mine != null && group.id() == mine.id()) members.add(peer.name());
        }
        List<GroupInfo> list = new ArrayList<>(groups.values());
        for (int i = 0; i < ROWS; i++) {
            listed[i] = i < list.size() ? list.get(i) : null;
            rows[i].visible = listed[i] != null;
            if (listed[i] != null) {
                GroupInfo g = listed[i];
                rows[i].setMessage(Component.literal(g.name() + "  [" + label(g.type()) + (g.locked() ? ", password" : "")
                        + "]  " + counts.get(g.id())));
            }
        }
        leave.active = mine != null;

        super.extractRenderState(graphics, mouseX, mouseY, delta);
        int left = (width - WIDTH) / 2;
        line(graphics, title.getString(), left, 6, WHITE);
        if (session == null) {
            line(graphics, "Groups work once the LAN fallback is active", left, 20, RED);
        } else if (!runtime.groupError().isEmpty()) {
            line(graphics, runtime.groupError(), left, 20, RED);
        } else {
            line(graphics, mine == null ? "Not in a group" : "In: " + mine.name() + " (" + label(mine.type()) + ")",
                    left, 20, GREY);
        }
        line(graphics, Component.translatable("screen.svc_lan.group_name").getString(), left, 38, GREY);
        line(graphics, Component.translatable("screen.svc_lan.group_password").getString(), left, 56, GREY);
        line(graphics, list.isEmpty() ? "No groups in this room yet" : "Groups in this room:", left, 104, WHITE);
        if (!members.isEmpty()) {
            String text = "Members: " + String.join(", ", members);
            line(graphics, font.width(text) > WIDTH ? "Members: " + members.size() : text, left, 200, GREY);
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
