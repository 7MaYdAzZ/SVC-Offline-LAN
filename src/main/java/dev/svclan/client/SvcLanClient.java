package dev.svclan.client;

import dev.svclan.core.FallbackController;
import dev.svclan.core.LanConfig;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.lwjgl.sdl.SDLScancode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;

public final class SvcLanClient implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("svc_lan");

    private static Path configFile;
    private static LanConfig config;
    private static volatile FallbackRuntime runtime;
    private static FallbackController controller;

    static LanConfig config() {
        return config;
    }

    static FallbackRuntime runtime() {
        return runtime;
    }

    static FallbackController controller() {
        return controller;
    }

    static void saveAndReconnect() {
        try {
            config.save(configFile);
        } catch (IOException e) {
            LOGGER.warn("Could not save config", e);
        }
        controller.reconnect(config.enabled);
    }

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    @Override
    public void onInitializeClient() {
        configFile = FabricLoader.getInstance().getConfigDir().resolve("svc_lan.json");
        config = LanConfig.load(configFile);
        runtime = new FallbackRuntime(config, LOGGER);
        controller = new FallbackController(runtime, LOGGER::warn);

        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("svc_lan", "main"));
        KeyMapping open = KeyMappingHelper.registerKeyMapping(
                new KeyMapping("key.svc_lan.open", SDLScancode.SDL_SCANCODE_K, category));

        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) ->
                client.execute(() -> {
                    HudIcons.install(LOGGER);
                    runtime.leaveGroup();
                    controller.onJoin(now(), config.handshakeWaitMs, config.enabled);
                }));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
                client.execute(() -> {
                    controller.onDisconnect();
                    runtime.leaveGroup();
                }));
        ClientTickEvents.START_CLIENT_TICK.register(this::tick);
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            while (open.consumeClick()) client.gui.setScreen(new LanScreen(client.gui.screen()));
        });
        Runtime.getRuntime().addShutdownHook(new Thread(runtime::closeSession, "svc-lan-shutdown"));
    }

    private void tick(Minecraft client) {
        if (controller.state() == FallbackController.State.DISCONNECTED) return;
        controller.tick(now(), SvcBridge.serverHasVoiceChat());
        runtime.tick(client);
    }
}
