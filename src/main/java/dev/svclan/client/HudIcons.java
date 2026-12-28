package dev.svclan.client;

import dev.svclan.core.FallbackController;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;

/** Replaces SVC's HUD icon while the fallback is in charge. */
final class HudIcons {
    private static final Identifier SVC_HUD = Identifier.fromNamespaceAndPath("voicechat", "hud");
    private static final Identifier TALKING = Identifier.fromNamespaceAndPath("svc_lan", "textures/gui/talking.png");
    private static final Identifier MUTED = Identifier.fromNamespaceAndPath("voicechat", "icons/microphone_off");
    private static final Identifier DEAFENED = Identifier.fromNamespaceAndPath("voicechat", "icons/speaker_off");
    private static boolean installed;

    private HudIcons() {}

    /** Call once every mod has initialised: SVC's element has to exist before it can be wrapped. */
    static void install(Logger logger) {
        if (installed) return;
        installed = true;
        try {
            HudElementRegistry.replaceElement(SVC_HUD, original -> (graphics, delta) -> {
                FallbackController.State state = SvcLanClient.controller().state();
                if (state == FallbackController.State.ACTIVE) draw(graphics);
                else if (state != FallbackController.State.WAITING) original.extractRenderState(graphics, delta);
            });
        } catch (IllegalArgumentException e) {
            logger.warn("Could not replace Simple Voice Chat's HUD icon: {}", e.getMessage());
        }
    }

    private static void draw(GuiGraphicsExtractor graphics) {
        SvcBridge.HudSettings hud = SvcBridge.hud();
        if (!hud.visible()) return;
        boolean deafened = SvcBridge.disabled();
        boolean muted = !deafened && SvcBridge.showMuted();
        if (!deafened && !muted && !SvcLanClient.runtime().talking()) return;

        // Same placement rules as SVC: negative positions count from the right or bottom edge.
        Minecraft minecraft = Minecraft.getInstance();
        graphics.pose().pushMatrix();
        if (hud.x() < 0) graphics.pose().translate(minecraft.getWindow().getGuiScaledWidth(), 0F);
        if (hud.y() < 0) graphics.pose().translate(0F, minecraft.getWindow().getGuiScaledHeight());
        graphics.pose().translate(hud.x(), hud.y());
        graphics.pose().scale(hud.scale(), hud.scale());
        int x = hud.x() < 0 ? -16 : 0, y = hud.y() < 0 ? -16 : 0;
        if (deafened || muted) {
            graphics.blitSprite(RenderPipelines.GUI_TEXTURED, deafened ? DEAFENED : MUTED, x, y, 16, 16);
        } else {
            // The whole 64x64 image scaled into 16x16.
            graphics.blit(RenderPipelines.GUI_TEXTURED, TALKING, x, y, 0, 0, 16, 16, 64, 64, 64, 64);
        }
        graphics.pose().popMatrix();
    }
}
