package org.eclipse.kura.web.client.util;

import java.util.Collections;
import org.eclipse.kura.web.shared.model.GwtConfigComponent;
import com.google.gwt.user.client.rpc.AsyncCallback;

/** One captured write followed only by bounded paired reads; acknowledgement is never undone. */
public final class ConfigurationSave {
    public interface Backend {
        void write(GwtConfigComponent submitted, AsyncCallback<Void> callback);
        void read(String pid, AsyncCallback<GwtConfigComponent> callback);
    }
    public interface Delay { void later(int delayMillis, Runnable action); }
    private interface ReadCallback extends AsyncCallback<GwtConfigComponent> { boolean pending(); }
    /** Readers with view side effects must discard expired replies before changing that view. */
    public static boolean isReadPending(AsyncCallback<GwtConfigComponent> callback) {
        return !(callback instanceof ReadCallback) || ((ReadCallback) callback).pending();
    }
    public interface Observer {
        void acknowledged();
        void ready(GwtConfigComponent observed);
        void observationFailed(Throwable failure);
        void writeFailed(Throwable failure);
    }
    private final GwtConfigComponent submitted;
    private final Backend backend;
    private final Delay delay;
    private final Observer observer;
    private int phase; // 0 = write, 1 = acknowledged/read-only observation, 2 = terminal
    private int reads;
    private ConfigurationSave(GwtConfigComponent submitted, Backend backend, Delay delay, Observer observer) {
        this.submitted = new GwtConfigComponent(submitted); this.backend = backend;
        this.delay = delay; this.observer = observer;
    }
    public static void submit(GwtConfigComponent submitted, Backend backend, Delay delay, Observer observer) {
        new ConfigurationSave(submitted, backend, delay, observer).write();
    }
    private void write() {
        try {
            this.backend.write(new GwtConfigComponent(this.submitted), new AsyncCallback<Void>() {
                @Override public void onFailure(Throwable failure) {
                    if (phase != 0) { return; } phase = 2; observer.writeFailed(failure);
                }
                @Override public void onSuccess(Void ignored) {
                    if (phase != 0) { return; } phase = 1; observer.acknowledged(); read();
                }
            });
        } catch (RuntimeException failure) {
            if (this.phase == 0) { this.phase = 2; this.observer.writeFailed(failure); }
            else if (this.phase == 1) { this.phase = 2; this.observer.observationFailed(failure); }
        }
    }
    private void read() {
        if (this.phase != 1) { return; }
        ++this.reads;
          AsyncCallback<GwtConfigComponent> callback = new ReadCallback() {
            private boolean completed;
              @Override public boolean pending() { return !this.completed && phase == 1; }
            @Override public void onFailure(Throwable failure) {
                if (this.completed || phase != 1) { return; } this.completed = true;
                  if (reads < 5) { delay.later(200, () -> read()); }
                else { phase = 2; observer.observationFailed(failure); }
            }
            @Override public void onSuccess(GwtConfigComponent observed) {
                if (this.completed || phase != 1) { return; }
                GwtConfigComponent paired = ConfigurationBaseline.select(submitted.getComponentId(),
                        Collections.singletonList(observed));
                if (paired == null) { onFailure(new IllegalStateException("Paired configuration read unavailable")); return; }
                this.completed = true; phase = 2; observer.ready(paired);
            }
        };
          // A transport/provider that never calls back must not leave the saved view busy forever.
          // This deadline belongs only to observation after acknowledgement, never to the write.
          this.delay.later(2000, () -> callback.onFailure(new IllegalStateException("Configuration readback timed out")));
          try { this.backend.read(this.submitted.getComponentId(), callback); }
        catch (RuntimeException failure) { callback.onFailure(failure); }
    }
}
