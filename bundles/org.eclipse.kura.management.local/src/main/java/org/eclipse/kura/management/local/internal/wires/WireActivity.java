// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.wires;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Hashtable;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;

import org.osgi.framework.BundleContext;
import org.osgi.framework.ServiceRegistration;
import org.osgi.service.wireadmin.Wire;
import org.osgi.service.wireadmin.WireAdminEvent;
import org.osgi.service.wireadmin.WireAdminListener;
import org.osgi.service.wireadmin.WireConstants;

import com.google.gson.Gson;

import jakarta.ws.rs.ServiceUnavailableException;

/** Live edge activity only. Never forward Wire values, credentials or channel payloads. */
final class WireActivity implements WireAdminListener {
    // Jersey 3 buffers the first 8192 bytes even on flush(). Commit with a single SSE
    // comment, so an idle stream and the very first trace reach the browser immediately.
    private static final byte[] READY = (": ready" + " ".repeat(8192) + "\n\n")
            .getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_STREAMS = 12;
    private static final int MAX_EDGES = 4096;
    private static final Gson JSON = new Gson();
    private final BundleContext context;
    private final CopyOnWriteArrayList<Subscription> clients = new CopyOnWriteArrayList<>();
    // A subscription stays in clients while the browser reauthorizes (still bounded by MAX_STREAMS).
    private final Map<String,Subscription> renewing = new LinkedHashMap<>();
    private final LongAdder received = new LongAdder();
    private final LongAdder dropped = new LongAdder();
    private ServiceRegistration<WireAdminListener> listener;
    private volatile boolean closed;

    WireActivity(BundleContext context) { this.context = context; }

    record Link(String emitter, int emitterPort, String receiver, int receiverPort) {
        static Link from(Wire wire) {
            if (wire == null) { return null; }
            var props = wire.getProperties();
            if (props == null || !(props.get("emitter.kura.service.pid") instanceof String source)
                    || !(props.get("receiver.kura.service.pid") instanceof String target)
                    || !(props.get("emitter.port") instanceof Number out)
                    || !(props.get("receiver.port") instanceof Number in)) { return null; }
            return new Link(source, out.intValue(), target, in.intValue());
        }
    }
    record Pulse(Link link, long count) {}
    record Batch(List<Pulse> pulses, long dropped) {}

    static final class Subscription {
        private final Map<Link,Long> counts = new LinkedHashMap<>();
        private long dropped;
        synchronized boolean offer(Link link) {
            if (counts.size() >= MAX_EDGES && !counts.containsKey(link)) {
                dropped++;
                return false;
            }
            counts.merge(link, 1L, Long::sum);
            return true;
        }
        synchronized Batch drain() {
            var batch = new Batch(counts.entrySet().stream()
                    .map(e -> new Pulse(e.getKey(), e.getValue())).toList(), dropped);
            counts.clear();
            dropped = 0;
            return batch;
        }
    }

    @Override
    public void wireAdminEvent(WireAdminEvent event) {
        if (event.getType() != WireAdminEvent.WIRE_TRACE) { return; }
        Link link = Link.from(event.getWire());
        if (link == null) { return; }
        received.increment();
        for (Subscription s : clients) {
            if (!s.offer(link)) { dropped.increment(); }
        }
    }

    synchronized Subscription subscribe(String resumeId) {
        if (!closed && resumeId != null) {
            var existing = renewing.remove(resumeId);
            if (existing != null) { return existing; }
        }
        if (closed || clients.size() >= MAX_STREAMS) { throw new ServiceUnavailableException(3L); }
        if (listener == null) {
            var props = new Hashtable<String,Object>();
            props.put(WireConstants.WIREADMIN_EVENTS, WireAdminEvent.WIRE_TRACE);
            listener = context.registerService(WireAdminListener.class, this, props);
        }
        var client = new Subscription();
        clients.add(client);
        return client;
    }

    // A remote reader exchanges a single-use cursor for a bounded batch.
    // Separate cursor namespaces keep browser SSE renewals isolated.
    synchronized Map<String,Object> remote(String cursor) {
        var client = subscribe(cursor.isEmpty() ? null : "remote:" + UUID.fromString(cursor));
        String next = UUID.randomUUID().toString();
        String key = "remote:" + next;
        renewing.put(key, client);
        CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS).execute(() -> expire(key));
        return Map.of("cursor", next, "batch", client.drain());
    }

    synchronized String handoff(Subscription client) {
        if (closed) { return null; }
        String id = UUID.randomUUID().toString();
        renewing.put(id, client);
        CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS).execute(() -> expire(id));
        return id;
    }

    synchronized void expire(String id) {
        var orphan = renewing.remove(id);
        if (orphan != null) { unsubscribe(orphan); }
    }

    synchronized void unsubscribe(Subscription client) {
        clients.remove(client);
        if (clients.isEmpty() && listener != null) {
            listener.unregister();
            listener = null;
        }
    }

    synchronized void close() {
        closed = true;
        renewing.clear();
        for (var client : clients) { unsubscribe(client); }
    }

    synchronized Map<String,Object> status() {
        return Map.of("subscribers",clients.size(),"listening",listener != null,
                "received",received.sum(),"dropped",dropped.sum());
    }

    void stream(OutputStream out, String resumeId) throws IOException {
        var client = subscribe(resumeId != null && resumeId.startsWith("remote:") ? null : resumeId);
        String handoffId = null;
        try {
            // Bound the lifetime of a permission decision. The next request rechecks the session.
            long start = System.nanoTime();
            out.write(READY);
            out.flush();
            int quiet = 0;
            while (!closed && System.nanoTime() - start < TimeUnit.SECONDS.toNanos(45)) {
                Thread.sleep(100);
                Batch batch = client.drain();
                if (batch.pulses.isEmpty() && ++quiet < 10) { continue; }
                String frame = batch.pulses.isEmpty() ? ": heartbeat\n\n" : "data: " + JSON.toJson(batch) + "\n\n";
                try {
                    out.write(frame.getBytes(StandardCharsets.UTF_8));
                    out.flush();
                } catch (IOException disconnected) {
                    // The response is committed. Normal navigation closes the browser stream.
                    return;
                }
                quiet = 0;
            }
            // Only a planned rotation can transfer the undrained counts. The next request
            // must pass normal authentication, XSRF and role checks before claiming the id.
            handoffId = handoff(client);
            if (handoffId != null) {
                out.write(("id: " + handoffId + "\n\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            if (handoffId == null) { unsubscribe(client); }
        }
    }
}
