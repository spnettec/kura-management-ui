// SPDX-License-Identifier: EPL-2.0
package org.eclipse.kura.management.local.internal.wires;

import static org.eclipse.kura.management.local.internal.wires.WireWorkspace.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ConfigurationService;

/** Bounded, revision-scoped, display-only data. Writes always read the authoritative revision. */
final class DetailCache {
    private static final int MAX_ENTRIES = 32;
    private static final int MAX_FIELDS = 16000;
    private static final long MAX_AGE = TimeUnit.SECONDS.toNanos(3);
    private record Key(String pid, String locale) {}
    private final LinkedHashMap<Key, Entry> entries = new LinkedHashMap<>(16, .75f, true);
    private final LongSupplier clock;
    private long generation;
    private int weight;

    DetailCache(LongSupplier clock) { this.clock = clock; }

    record Channel(String name, List<Field> fields) {}
    record Index(Item item, String revision, List<Field> base, List<Channel> channels, int weight) {
        Detail page(int page, String query) {
            var matches = query.isEmpty() ? channels : channels.stream()
                    .filter(c -> c.name.toLowerCase(Locale.ROOT).contains(query)).toList();
            var visible = new LinkedHashMap<String,List<Field>>();
            int start = (int) Math.min(matches.size(), (long) page * PAGE);
            for (int i = start; i < Math.min(matches.size(), start + PAGE); i++) {
                Channel c = matches.get(i);
                visible.put(c.name, c.fields);
            }
            return new Detail(item, revision, base, visible, matches.size(), page, PAGE);
        }
    }

    private record Entry(Index index, long time) {}
    interface Reader { View read(String pid) throws KuraException; }

    synchronized void clear() {
        generation++;
        entries.clear();
        weight = 0;
    }

    Index get(Item item, Reader reader, boolean fresh) throws KuraException {
        return get(item, reader, fresh, null, null);
    }

    Index get(Item item, Reader reader, boolean fresh, String locale, ConfigurationService configuration) throws KuraException {
        var key = new Key(item.pid(), locale);
        // No cache lock while calling ConfigurationService (including synchronous CM callbacks).
        long stamp;
        long now = clock.getAsLong();
        Entry prior;
        synchronized (this) {
            // A forced reread also invalidates translations and outstanding loads of this PID.
            if (fresh) {
                generation++;
                entries.entrySet().removeIf(e -> {
                    if (!e.getKey().pid.equals(item.pid())) return false;
                    weight -= e.getValue().index.weight;
                    return true;
                });
            }
            stamp = generation;
            prior = entries.get(key);
            if (!fresh && prior != null && prior.index.item.equals(item) && now - prior.time < MAX_AGE) {
                return prior.index;
            }
        }
        var view = reader.read(item.pid());
        Index index = !fresh && prior != null && prior.index.item.equals(item)
                && prior.index.revision.equals(view.revision()) ? prior.index : buildIndex(item, view, locale, configuration);
        synchronized (this) {
            if (stamp != generation || entries.get(key) != prior) { return index; }
            if (prior != null) { entries.remove(key); weight -= prior.index.weight; }
            if (index.revision == null || index.weight > MAX_FIELDS) { return index; }
            entries.put(key, new Entry(index, now));
            weight += index.weight;
            while (weight > MAX_FIELDS || entries.size() > MAX_ENTRIES) {
                weight -= entries.pollFirstEntry().getValue().index.weight;
            }
        }
        return index;
    }
}
