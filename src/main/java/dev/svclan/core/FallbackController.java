package dev.svclan.core;

import java.util.function.Consumer;

/**
 * Decides when the fallback runs: wait for Simple Voice Chat's server secret, activate if none
 * arrives, and yield permanently (until disconnect) as soon as one does. Client thread only.
 */
public final class FallbackController {
    public enum State { DISCONNECTED, WAITING, ACTIVE, YIELDED, OFF, FAILED }

    public interface Backend {
        void start() throws Exception;

        /** Must be safe to call when not started or after a partial start. */
        void stop();
    }

    private final Backend backend;
    private final Consumer<String> log;
    private State state = State.DISCONNECTED;
    private long deadline;
    private String error = "";

    public FallbackController(Backend backend, Consumer<String> log) {
        this.backend = backend;
        this.log = log;
    }

    public State state() {
        return state;
    }

    public String error() {
        return error;
    }

    public void onJoin(long now, long waitMs, boolean enabled) {
        backend.stop();
        error = "";
        deadline = now + waitMs;
        state = enabled ? State.WAITING : State.OFF;
    }

    public void tick(long now, boolean serverHasVoiceChat) {
        if (state == State.DISCONNECTED || state == State.YIELDED) return;
        if (serverHasVoiceChat) {
            backend.stop();
            state = State.YIELDED;
        } else if (state == State.WAITING && now >= deadline) {
            activate();
        }
    }

    /** Restarts after a settings change. While still waiting or yielded, nothing changes. */
    public void reconnect(boolean enabled) {
        if (state == State.DISCONNECTED || state == State.YIELDED) return;
        boolean waiting = state == State.WAITING;
        backend.stop();
        error = "";
        if (!enabled) state = State.OFF;
        else if (!waiting) activate();
    }

    public void onDisconnect() {
        backend.stop();
        state = State.DISCONNECTED;
    }

    private void activate() {
        try {
            backend.start();
            state = State.ACTIVE;
        } catch (Exception | LinkageError e) {
            // LinkageError: Simple Voice Chat internals changed in an incompatible version.
            backend.stop();
            error = String.valueOf(e.getMessage());
            state = State.FAILED;
            log.accept("Fallback failed to start: " + e);
        }
    }
}
