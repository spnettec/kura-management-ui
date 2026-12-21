// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.wires;

import static org.eclipse.kura.management.local.internal.wires.WireWorkspace.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

import org.osgi.framework.ServiceReference;
import org.osgi.util.tracker.ServiceTrackerCustomizer;

/** Track references only. Never activate a component just to display its name. */
final class ServiceDirectory implements ServiceTrackerCustomizer<Object, ServiceReference<Object>> {
    private final Map<ServiceReference<Object>, Item> services = new HashMap<>();
    private final Runnable invalidate;
    private volatile Snapshot current;

    ServiceDirectory(Runnable invalidate) {
        this.invalidate = invalidate;
    }

    private static String property(ServiceReference<?> ref, String key, String fallback) {
        return ref.getProperty(key) instanceof String s && !s.isBlank() ? s : fallback;
    }

    @Override
    public ServiceReference<Object> addingService(ServiceReference<Object> ref) {
        modifiedService(ref, ref);
        return ref;
    }

    @Override
    public synchronized void modifiedService(ServiceReference<Object> ref, ServiceReference<Object> ignored) {
        String pid = property(ref, "kura.service.pid", null);
        if (pid == null || GRAPH.equals(pid)) {
            removedService(ref, ignored);
            return;
        }
        List<String> classes = List.of((String[]) ref.getProperty("objectClass"));
        String kind = classes.contains(DRIVER) ? "driver" : classes.contains(ASSET) ? "asset" : "wire";
        services.put(ref, new Item(pid, property(ref, "kura.service.name", pid), kind,
                property(ref, "service.factoryPid", ""), property(ref, "driver.pid", "")));
        current = null;
        invalidate.run();
    }

    @Override
    public synchronized void removedService(ServiceReference<Object> ref, ServiceReference<Object> ignored) {
        if (services.remove(ref) != null) {
            current = null;
            invalidate.run();
        }
    }

    Snapshot snapshot() {
        Snapshot ready = current;
        if (ready != null) { return ready; }
        synchronized (this) {
            if (current == null) {
                // Coalesce startup/registration bursts, retain fallbacks for duplicate PIDs.
                var all = new TreeMap<String, Item>();
                services.values().forEach(i -> all.merge(i.pid(), i,
                        (a,b) -> priority(a) >= priority(b) ? a : b));
                current = new Snapshot(Collections.unmodifiableMap(all));
            }
            return current;
        }
    }

    private static int priority(Item item) {
        return switch (item.kind()) { case "driver" -> 2; case "asset" -> 1; default -> 0; };
    }

    static final class Snapshot {
        final Map<String, Item> items;
        private final List<Item> drivers = new ArrayList<>();
        private final List<Item> assets = new ArrayList<>();
        private final Map<String,List<Item>> byDriver = new HashMap<>();

        Snapshot(Map<String, Item> items) {
            this.items = items;
            for (var item : items.values()) {
                if (item.kind().equals("driver")) { drivers.add(item); }
                if (item.kind().equals("asset")) {
                    assets.add(item);
                    byDriver.computeIfAbsent(item.driver(), d -> new ArrayList<>()).add(item);
                }
            }
        }

        Map<String, Object> page(String driver, String search, int page) {
            String q = search == null ? "" : search.strip().toLowerCase(Locale.ROOT);
            List<Item> source = driver == null ? drivers : driver.isEmpty() ? assets : byDriver.getOrDefault(driver, List.of());
            List<Item> matches = q.isEmpty() ? source : source.stream().filter(i -> i.matches(q)).toList();
            int start = (int) Math.min(matches.size(), (long) page * PAGE);
            var visible = matches.subList(start, Math.min(matches.size(), start + PAGE));
            Map<String,Integer> counts = new HashMap<>();
            visible.forEach(i -> counts.put(i.pid(), byDriver.getOrDefault(i.pid(), List.of()).size()));
            return Map.of("drivers", drivers.size(), "assets", assets.size(), "items", visible,
                    "counts", counts, "total", matches.size(), "page", page, "size", PAGE);
        }
    }
}
