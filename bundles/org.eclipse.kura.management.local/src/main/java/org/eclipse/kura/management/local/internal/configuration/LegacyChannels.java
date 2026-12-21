/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

import org.eclipse.kura.configuration.ConfigurationConstraints;
import org.eclipse.kura.configuration.metatype.AD;
import org.eclipse.kura.configuration.metatype.OCD;
import org.eclipse.kura.configuration.metatype.Scalar;
import org.eclipse.kura.driver.Driver;
import org.eclipse.kura.internal.wire.asset.WireAssetChannelDescriptor;
import org.osgi.framework.BundleContext;
import org.eclipse.kura.driver.descriptor.DriverDescriptorService;

/** Web2 CSV has no revision or asset column. Bind it to the selected asset, its driver and their live schemas. */
final class LegacyChannels {
    static final int LIMIT = 4 * 1024 * 1024;
    private static final String BAD = "INVALID_CSV";
    private final Map<String,AD> columns = new LinkedHashMap<>();
    private OCD driverDefinition;
    OCD driverDefinition() { return driverDefinition; }

    private final List<String> driverKeys = new ArrayList<>();

    static LegacyChannels forDriver(BundleContext context, String driver) throws Exception {
        for (var ref : context.getServiceReferences(Driver.class, null)) {
            if (!driver.equals(ref.getProperty("kura.service.pid"))) continue;
            var service = context.getService(ref);
            if (service == null) continue;
            try {
                return new LegacyChannels(WireAssetChannelDescriptor.get().getDescriptor(),
                        service.getChannelDescriptor().getDescriptor());
            } catch (LinkageError unavailable) {
                throw new Invalid(422,"SCHEMA_UNAVAILABLE");
            } finally { context.ungetService(ref); }
        }
        throw new Invalid(422,"MISSING_DRIVER");
    }

    static LegacyChannels forFactory(DriverDescriptorService descriptors, String factory) {
        LegacyChannels found = null;
        if (descriptors != null) {
            for (var existing : descriptors.listDriverDescriptors()) {
                if (!factory.equals(existing.getFactoryPid())) continue;
                var next = new LegacyChannels(WireAssetChannelDescriptor.get().getDescriptor(), existing.getChannelDescriptor());
                if (found == null) found = next;
                else {
                    check(found.columns.keySet().equals(next.columns.keySet()), "SCHEMA_UNAVAILABLE");
                    for (var column : found.columns.entrySet()) {
                        check(ConfigurationConstraints.sameContract(column.getValue(), next.columns.get(column.getKey())),
                                "SCHEMA_UNAVAILABLE");
                    }
                }
                if (found.driverDefinition == null && existing.getComConfig() != null) {
                    found.driverDefinition = existing.getComConfig().getDefinition();
                }
            }
        }
        if (found == null) throw new Invalid(422,"SCHEMA_UNAVAILABLE");
        return found;
    }

    LegacyChannels(Object base, Object driver) {
        add(base, false);
        add(driver, true);
        check(columns.containsKey("+name") && columns.size() <= 256, "SCHEMA_UNAVAILABLE");
    }

    private void add(Object descriptor, boolean driver) {
        if (!(descriptor instanceof List<?> list) || list.isEmpty()) throw new Invalid(422,"SCHEMA_UNAVAILABLE");
        for (Object element : list) {
            if (!(element instanceof AD ad)) throw new Invalid(422,"SCHEMA_UNAVAILABLE");
            String key = ad.getId();
            check(key != null && !key.isBlank() && !key.contains("#") && !ConfigurationView.sensitive(ad,null)
                    && key.startsWith("+") != driver && columns.put(key, ad) == null, "SCHEMA_UNAVAILABLE");
            if (driver) driverKeys.add(key);
        }
    }

    Collection<AD> descriptors() { return Collections.unmodifiableCollection(columns.values()); }

    AD attribute(String key) {
        int i = key.indexOf('#');
        if (i < 1 || i > 255 || key.indexOf('#', i+1) >= 0) return null;
        return columns.get(key.substring(i+1));
    }

    private static List<List<String>> records(String source) {
        check(!source.isEmpty() && source.indexOf('\0') < 0, BAD);
        List<List<String>> result = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false, closed = false;
        int cells = 0;
        // The synthetic terminator flushes an unterminated last line, not a second empty record.
        for (int i = source.charAt(0) == '\ufeff' ? 1 : 0; i <= source.length(); i++) {
            char c = i == source.length() ? '\n' : source.charAt(i);
            if (quoted) {
                if (c != '"') field.append(c);
                else if (i + 1 < source.length() && source.charAt(i+1) == '"') { field.append(c); i++; }
                else { quoted = false; closed = true; }
            } else if (c == ',' || c == '\n' || c == '\r') {
                if (i == source.length() && row.isEmpty() && field.isEmpty() && !closed) break;
                check(row.size() < 256 && ++cells <= 150000 && field.length() <= 65536, BAD);
                row.add(field.toString());
                field.setLength(0);
                closed = false;
                if (c != ',') {
                    if (c == '\r' && i + 1 < source.length() && source.charAt(i+1) == '\n') i++;
                    check(result.size() <= 4096, BAD);
                    result.add(row);
                    row = new ArrayList<>();
                }
            } else if (c == '"' && field.isEmpty() && !closed) quoted = true;
            else { check(!closed && c != '"', BAD); field.append(c); }
        }
        check(!quoted && !result.isEmpty(), BAD);
        return result;
    }

    private static void write(StringBuilder out, List<String> row) {
        for (int i = 0; i < row.size(); i++) {
            String value = row.get(i);
            if (i > 0) out.append(',');
            if (value.contains(",") || value.contains("\"") || value.contains("\r") || value.contains("\n")
                    || !value.equals(value.strip()) || i == 0 && value.isEmpty()) {
                out.append('"').append(value.replace("\"","\"\"")).append('"');
            } else out.append(value);
        }
        out.append("\r\n");
        check(out.length() <= LIMIT, "RESOURCE_EXHAUSTED");
    }

    private static Set<String> prefixes(Map<String,Object> properties) {
        var names = new TreeSet<String>();
        for (String key : properties.keySet()) {
            int i = key.indexOf('#');
            if (i > 0) names.add(key.substring(0,i));
        }
        return names;
    }

    byte[] export(Map<String,Object> values) {
        var out = new StringBuilder();
        write(out, columns.keySet().stream().map(k -> k.startsWith("+") ? k.substring(1) : k).toList());
        for (String name : prefixes(values)) {
            var row = new ArrayList<String>();
            for (String id : columns.keySet()) {
                // Web2 de-duplicates by the name column, even when +name is just
                // a repeated default. Use the actual key before '#', so the
                // legacy reader cannot silently collapse hundreds of rows.
                check(!name.contains("+") && !name.contains(" ") && name.equals(name.trim()), "CSV_AMBIGUOUS");
                Object value = id.equals("+name") ? name : values.get(name + "#" + id);
                check(ConfigurationView.safeForExport(id, value), "PROTECTED_PROPERTY");
                String text = Objects.toString(value, "");
                // Legacy readers do not unescape spreadsheet apostrophes. Never alter an address silently.
                if (value instanceof String && text.stripLeading().matches("(?s)^[=+@\\-＝＋＠－].*"))
                    throw new Invalid(422,"UNSAFE_SPREADSHEET");
                row.add(text);
            }
            write(out, row);
        }
        byte[] bytes = out.toString().getBytes(StandardCharsets.UTF_8);
        check(bytes.length <= LIMIT, "RESOURCE_EXHAUSTED");
        return bytes;
    }

    private List<String> bind(List<String> header) {
        List<String> keys = new ArrayList<>();
        for (String name : header) {
            int count = Collections.frequency(header, name);
            check(count <= 2 && !name.isBlank(), BAD);
            String key = count == 2 && !keys.contains("+"+name) || !columns.containsKey(name) ? "+"+name : name;
            check(columns.containsKey(key) && !keys.contains(key), "CSV_COLUMNS");
            keys.add(key);
        }
        check(keys.contains("+name"), "CSV_COLUMNS");
        return keys;
    }

    private Map<String,Object> decode(List<String> keys, List<String> row, boolean emptyStrings) {
        check(keys.size() == row.size(), BAD);
        var result = new LinkedHashMap<String,Object>();
        for (var entry : columns.entrySet()) {
            String id = entry.getKey();
            AD ad = entry.getValue();
            int pos = keys.indexOf(id);
            String value = pos < 0 ? (ad.isRequired() ? ad.getDefault() : null) : row.get(pos).trim();
            if (value == null || value.isEmpty()) {
                check(!ad.isRequired(), "CSV_REQUIRED");
                if (pos < 0 || !emptyStrings || ad.getType() != Scalar.STRING) continue;
                value = "";
            }
            if (id.equals("+name")) value = value.replace(' ', '_').replace('#','_').replace('+','_');
            Object converted = LegacySnapshot.scalar(ad.getType(), value);
            check(ConfigurationConstraints.value(ad,converted) == ConfigurationConstraints.Status.SATISFIED, "CSV_VALUE");
            result.put(id,converted);
        }
        return result;
    }

    private List<Object> address(Map<String,Object> props, String prefix) {
        return driverKeys.stream().map(key -> props.get(prefix + key)).toList();
    }

    // A Web2 file can repeat a display name (for example Channel-1). Preserve
    // the existing storage key only for a unique match on driver fields.
    private record Match(String label, List<Object> address) {}

    void plan(ChangePlan plan, String pid, Map<String,Object> values, byte[] bytes, boolean emptyStrings,
            boolean replace) throws Exception {
        check(bytes.length <= LIMIT, "RESOURCE_EXHAUSTED");
        var rows = records(StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString());
        var keys = bind(rows.remove(0));
        check(!rows.isEmpty(), "CSV_EMPTY");
        Set<String> original = prefixes(values);
        var byLabel = new HashMap<String,List<String>>();
        var byAddress = new HashMap<Match,List<String>>();
        for (String prefix : original) {
            String label = Objects.toString(values.get(prefix+"#+name"), prefix);
            byLabel.computeIfAbsent(label, k -> new ArrayList<>()).add(prefix);
            var address = address(values,prefix+"#");
            byAddress.computeIfAbsent(new Match(label,address), k -> new ArrayList<>()).add(prefix);
        }
        Map<String,Object> patch = new LinkedHashMap<>();
        Set<String> drop = new HashSet<>(), matched = new HashSet<>();
        Set<String> incoming = new HashSet<>();
        // If several rows use the same label, even a key which happens to
        // equal that label is ambiguous. Resolve every such row the same way.
        var labels = new HashMap<String,Integer>();
        int nameColumn = keys.indexOf("+name");
        for (var row : rows) {
            check(keys.size() == row.size(), BAD);
            labels.merge(row.get(nameColumn).trim(), 1, Integer::sum);
        }
        int edited = 0, resolved = 0;
        for (var row : rows) {
            var entry = decode(keys, row, emptyStrings);
            String label = (String) entry.get("+name");
            check(ComponentResource.valid(label) && label.length() <= 255, BAD);
            var existing = byLabel.getOrDefault(label, List.of());
            String prefix = label;
            if (original.contains(label) && labels.getOrDefault(label, 0) <= 1) {
                // A compatible export of this instance identifies the storage
                // key. Do not replace an independent display label on reimport.
                Object display = values.get(label + "#+name");
                if (display instanceof String) entry.put("+name", display);
            } else if (existing.size() == 1) prefix = existing.get(0);
            else if (existing.size() > 1) {
                var address = address(entry,"");
                var matches = byAddress.getOrDefault(new Match(label, address), List.of());
                check(matches.size() == 1 && address.stream().anyMatch(v -> v != null && !v.toString().isBlank()), "CSV_AMBIGUOUS");
                prefix = matches.get(0);
                resolved++;
            }
            check(incoming.add(prefix), "CSV_DUPLICATE");
            if (original.contains(prefix)) matched.add(prefix);
            boolean changed = false;
            for (String id : columns.keySet()) {
                String key = prefix + '#' + id;
                if (entry.containsKey(id)) {
                    if (!Objects.deepEquals(entry.get(id),values.get(key))) {
                        patch.put(key, entry.get(id));
                        changed = true;
                    }
                } else if (values.containsKey(key)) {
                    drop.add(key);
                    changed = true;
                }
            }
            if (changed && original.contains(prefix)) edited++;
        }
        if (replace) for (var key : values.keySet()) {
            int i = key.indexOf('#');
            if (i < 1 || incoming.contains(key.substring(0,i))) continue;
            check(columns.containsKey(key.substring(i+1)), "SCHEMA_UNAVAILABLE");
            drop.add(key);
        }
        var edits = new TreeMap<String,String>();
        if (replace) for (String name : original) {
            if (!incoming.contains(name)) edits.put(name,"delete");
        }
        for (String name : incoming) {
            if (!original.contains(name)) edits.put(name,"create");
        }
        for (String field : patch.keySet()) edits.putIfAbsent(field.substring(0,field.indexOf('#')), "update");
        for (String field : drop) edits.putIfAbsent(field.substring(0,field.indexOf('#')), "update");
        plan.summary.put("channelChanges", edits);
        plan.summary.put("channels", incoming.size() + (replace ? 0 : original.size() - matched.size()));
        plan.summary.put("replace", replace);
        plan.summary.put("addedChannels", incoming.size() - matched.size());
        plan.summary.put("removedChannels", replace ? original.size() - matched.size() : 0);
        plan.summary.put("editedChannels", edited);
        plan.summary.put("matchedChannels",resolved);
        plan.update(pid, patch, drop);
    }
}
