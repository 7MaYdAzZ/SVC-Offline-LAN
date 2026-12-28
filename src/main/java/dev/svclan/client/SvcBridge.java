package dev.svclan.client;

import de.maxhenkel.voicechat.VoicechatClient;
import de.maxhenkel.voicechat.gui.onboarding.OnboardingManager;
import de.maxhenkel.voicechat.voice.client.ClientManager;
import de.maxhenkel.voicechat.voice.client.ClientVoicechat;
import de.maxhenkel.voicechat.voice.client.MicrophoneActivationType;
import de.maxhenkel.voicechat.voice.client.MicThread;
import de.maxhenkel.voicechat.voice.client.SoundManager;
import de.maxhenkel.voicechat.voice.client.speaker.Speaker;
import de.maxhenkel.voicechat.voice.client.speaker.SpeakerException;
import de.maxhenkel.voicechat.voice.client.speaker.SpeakerManager;

import java.util.UUID;
import java.util.function.Consumer;

/**
 * Every use of Simple Voice Chat internals (not its public API) lives here. They were read from
 * the 26.3 branch (2.6.23, commit 5ec419c) and can change in any SVC release.
 */
final class SvcBridge {
    private SvcBridge() {}

    /** True once SVC has received a secret from this server. */
    static boolean serverHasVoiceChat() {
        ClientVoicechat client = ClientManager.getClient();
        // SVC creates a new client per join and only sets this once the secret has arrived.
        return client != null && client.getInitializationData() != null;
    }

    static boolean onboardingPending() {
        return OnboardingManager.isOnboarding();
    }

    /** Deafened, disabled, or audio output not ready. */
    static boolean disabled() {
        return ClientManager.getPlayerStateManager().isDisabled();
    }

    record HudSettings(boolean visible, int x, int y, float scale) {}

    /** The position, size and visibility the player chose for SVC's own HUD icon. */
    static HudSettings hud() {
        var c = VoicechatClient.CLIENT_CONFIG;
        return new HudSettings(!c.hideIcons.get() && c.showHudIcons.get(), c.hudIconPosX.get(), c.hudIconPosY.get(),
                c.hudIconScale.get().floatValue());
    }

    /** Muted while using voice activation, the case in which SVC shows its muted icon. */
    static boolean showMuted() {
        return ClientManager.getPlayerStateManager().isMuted()
                && VoicechatClient.CLIENT_CONFIG.microphoneActivationType.get().equals(MicrophoneActivationType.VOICE);
    }

    static SoundManager soundManager() {
        ClientVoicechat client = ClientManager.getClient();
        return client == null ? null : client.getSoundManager();
    }

    static float volume() {
        return VoicechatClient.CLIENT_CONFIG.voiceChatVolume.get().floatValue();
    }

    static Speaker speaker(SoundManager soundManager, UUID channel) throws SpeakerException {
        return SpeakerManager.createSpeaker(soundManager, channel);
    }

    /**
     * SVC's microphone thread without a server connection, as its mic test does. It applies
     * device selection, activation, mute and denoising, then raises ClientSoundEvent.
     */
    static MicThread startMic(Consumer<String> onError) {
        MicThread mic = new MicThread(null, null, e -> onError.accept(String.valueOf(e.getMessage())));
        mic.start();
        return mic;
    }

    static void stopMic(MicThread mic) {
        mic.close();
        try {
            mic.join(500);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
