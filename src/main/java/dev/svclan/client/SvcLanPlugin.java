package dev.svclan.client;

import de.maxhenkel.voicechat.api.VoicechatApi;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.events.ClientSoundEvent;
import de.maxhenkel.voicechat.api.events.EventRegistration;

/** Public SVC API: codecs and captured microphone audio. */
public final class SvcLanPlugin implements VoicechatPlugin {
    private static volatile VoicechatApi api;

    static VoicechatApi api() {
        VoicechatApi result = api;
        if (result == null) throw new IllegalStateException("Simple Voice Chat has not initialised its plugins");
        return result;
    }

    @Override
    public String getPluginId() {
        return "svc_lan";
    }

    @Override
    public void initialize(VoicechatApi voicechatApi) {
        api = voicechatApi;
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        // Low priority so that voice-changing add-ons run first.
        registration.registerEvent(ClientSoundEvent.class, event -> {
            FallbackRuntime runtime = SvcLanClient.runtime();
            if (runtime != null) runtime.onMicFrame(event.getRawAudio(), event.isWhispering());
        }, -100);
    }
}
