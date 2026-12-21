/* SPDX-License-Identifier: EPL-2.0 */
package org.eclipse.kura.management.local.internal.configuration;

import static org.eclipse.kura.management.local.internal.configuration.ChangePlan.*;

import java.util.*;

import org.eclipse.kura.KuraException;
import org.eclipse.kura.configuration.ComponentConfiguration;
import org.eclipse.kura.configuration.ConfigurationConstraints;
import org.eclipse.kura.configuration.ConfigurationService;
import org.eclipse.kura.configuration.metatype.AD;

/** A snapshot describes fields, not an instruction to reset services that are
 * missing from the file. Never take an OCD, role or CM instance ID from it. */
final class SnapshotPlan {
    private final ComponentLifecycle components;
    private final ConfigurationService service;
    private final FactoryCatalog catalog;
    private final Set<String> singletons;
    private final Set<String> known;
    private final Map<String,LegacyChannels> channels = new HashMap<>();
    private final Set<String> dependencies = new TreeSet<>();

    SnapshotPlan(ComponentLifecycle components) throws KuraException {
        this.components = components;
        this.service = components.configuration;
        this.catalog = new FactoryCatalog(components);
        this.known = service.getConfigurableComponentPids();
        this.singletons = ComponentResource.reviewed(components.context.getProperty("kura.local.configuration.update.pids"));
    }

    private static String type(Map<String,Object> values) {
        return values.get(FACTORY) instanceof String f ? f : "";
    }

    private boolean eligible(String pid, String factory) {
        if (!ComponentResource.valid(pid)) return false;
        var def = catalog.types.get(factory);
        if (def != null && !def.kind().equals("component")) return true;
        if (catalog.hidden.contains(pid) || FactoryCatalog.restricted(pid)) return false;
        return def != null || factory.isEmpty() && singletons.contains(pid) && known.contains(pid);
    }

    // A historical snapshot can still contain PIDs whose bundles are no longer installed.
    // Build the shortcut from the same policy as import, not merely a string match in the UI.
    boolean portable(ComponentConfiguration configuration) {
        String pid = configuration.getPid();
        return known.contains(pid) && (GRAPH.equals(pid) || eligible(pid, factory(configuration)));
    }

    Map<String,List<String>> contents(LegacySnapshot archive) {
        var drivers = new ArrayList<String>();
        // Preserve file order. X-Selection is indexed by the original order, not by PID sorting.
        archive.entries.forEach((pid, values) -> {
            var factory = type(values);
            var definition = catalog.types.get(factory);
            if (definition != null && definition.driver() && eligible(pid, factory)) drivers.add(pid);
        });
        return Map.of("pids", List.copyOf(archive.entries.keySet()), "drivers", drivers);
    }

    private String member(String pid, Map<String,Map<String,Object>> selected) {
        return selected.containsKey(pid) ? type(selected.get(pid)) : catalog.instances.getOrDefault(pid, "");
    }

    private void validateDriver(String driver, Map<String,Map<String,Object>> selected) {
        check(driver != null && !driver.isBlank(), "MISSING_DRIVER");
        if (catalog.drivers.containsKey(driver)) return;
        check(selected.containsKey(driver) && catalog.require(type(selected.get(driver))).driver(), "MISSING_DRIVER");
    }

    private void graph(ChangePlan plan, Map<String,Map<String,Object>> selected, boolean wires) throws Exception {
        check(known.contains(GRAPH), "GRAPH_UNAVAILABLE");
        var graph = new WireDocument((String) selected.get(GRAPH).get("WireGraph"));
        var closure = new HashSet<>(graph.pids());
        closure.add(GRAPH);
        for (String pid : graph.pids()) {
            var def = catalog.require(member(pid, selected));
            graph.verifyPorts(pid, def);
            if (def.asset()) {
                String driver = selected.containsKey(pid) ? (String) selected.get(pid).get(DRIVER) : catalog.assets.get(pid);
                validateDriver(driver, selected);
                closure.add(driver);
            }
        }
        if (wires) check(closure.equals(selected.keySet()), "INCOMPLETE_GRAPH");
        var graphRead = plan.read(GRAPH);
        var current = new WireDocument((String) graphRead.configuration().getConfigurationProperties().get("WireGraph"));
        plan.summary.put("nodes", graph.pids().size());
        plan.summary.put("edges", graph.edges());
        var detached = current.pids().stream().filter(pid -> !graph.pids().contains(pid)).toList();
        plan.summary.put("detached",detached.size());
        if (!detached.isEmpty()) plan.summary.put("detachedPids",detached);
        if (!graph.same(current)) {
            // Lifecycle changes are explicit. Omitted nodes are detached, not deleted.
            dependencies.addAll(closure);
            plan.update(GRAPH, Map.of("WireGraph",graph.encode()),Set.of());
        } else plan.unchanged++;
    }

    void prepare(ChangePlan plan, LegacySnapshot archive, boolean wires, String selection) throws Exception {
        Map<String,Map<String,Object>> selected = archive.entries;
        if (!wires) {
            plan.summary.put("pids",List.copyOf(archive.entries.keySet()));
            if (selection != null) {
                check(selection.matches("[01]+") && selection.length() == selected.size(), "INVALID_SELECTION");
                selected = new LinkedHashMap<>();
                int i = 0;
                for (var entry : archive.entries.entrySet()) {
                    if (selection.charAt(i++) == '1') selected.put(entry.getKey(), entry.getValue());
                }
                check(!selected.isEmpty(), "INVALID_SELECTION");
            }
        }
        check(!wires || selected.containsKey(GRAPH), "INCOMPLETE_GRAPH");
        plan.summary.put("total", selected.size());
        int protectedFields = archive.protectedFields;
        if (selection != null && protectedFields != 0) {
            protectedFields = 0;
            for (var properties : selected.values()) {
                for (Object value : properties.values()) if (value == null) protectedFields++;
            }
        }
        plan.summary.put("protectedFields",protectedFields);
        if (selected.containsKey(GRAPH)) graph(plan,selected,wires);

        // Drivers before dependent factories, topology only after all creations.
        List<String> order = new ArrayList<>(selected.keySet());
        order.remove(GRAPH);
        var source = selected;
        order.sort(Comparator.comparing(pid -> source.get(pid).containsKey(DRIVER)));
        for (String pid : order) {
            var values = selected.get(pid);
            String factory = type(values);
            FactoryCatalog.Type def = catalog.types.get(factory);
            if (!eligible(pid, factory)) {
                if (wires) throw new Invalid(422, "FACTORY_UNAVAILABLE");
                plan.excluded.add(pid);
                continue;
            }
            check(!values.containsKey("kura.service.pid") || pid.equals(values.get("kura.service.pid")), "INVALID_PID");
            boolean create = !known.contains(pid);
            check(!create || def != null && ComponentLifecycle.newId(pid), "INVALID_PID");
            var current = create ? service.getDefaultComponentConfiguration(factory) : service.getComponentConfiguration(pid);
            if (!create) {
                check(current != null && factory.equals(factory(current)), "FACTORY_MISMATCH");
                if (def == null) check(ComponentResource.ordinary(current), "PROTECTED_PROPERTY");
                if (!different(values,current.getConfigurationProperties())) { plan.unchanged++; continue; }
                current = plan.read(pid).configuration();
                check(factory.equals(factory(current)), "FACTORY_MISMATCH");
            }
            String driver = null;
            if (def != null && def.asset()) {
                driver = (String) values.get(DRIVER);
                validateDriver(driver, selected);
                dependencies.add(driver);
                if (!create) check(driver.equals(current.getConfigurationProperties().get(DRIVER)), "DRIVER_MISMATCH");
            }
            var patch = patch(current, values, create, driver, driver == null ? "" : member(driver, selected));
            if (create) plan.create(factory,pid,patch);
            else plan.update(pid, patch, Set.of());
        }
        for (String pid : dependencies) {
            if (known.contains(pid) && !plan.guards.containsKey(pid)) plan.read(pid);
        }
        if (latest(service) != plan.snapshot) throw new Invalid(409,"CONFLICT");
    }

    private static boolean different(Map<String,Object> source, Map<String,Object> current) {
        for (var entry : source.entrySet()) {
            if (entry.getValue() != null && !INTERNAL.contains(entry.getKey())
                    && !Objects.deepEquals(current.get(entry.getKey()), entry.getValue())) return true;
        }
        return false;
    }

    private Map<String,Object> patch(ComponentConfiguration config, Map<String,Object> source,
            boolean create, String driver, String driverFactory) throws Exception {
        Map<String,Object> patch = new LinkedHashMap<>();
        Map<String,AD> fields = new HashMap<>();
        if (config != null && config.getDefinition() != null && config.getDefinition().getAD() != null) {
            for (var ad : config.getDefinition().getAD()) fields.put(ad.getId(), ad);
        }
        for (var entry : source.entrySet()) {
            String key = entry.getKey();
            Object value = entry.getValue();
            if (value == null || INTERNAL.contains(key) || !create
                    && Objects.deepEquals(config.getConfigurationProperties().get(key), value)) continue;
            check(ConfigurationView.safeForExport(key,value), "PROTECTED_PROPERTY");
            if (key.equals(ConfigurationService.KURA_SERVICE_NAME) || key.equals(ConfigurationService.KURA_SERVICE_DESC)) {
                check(value instanceof String text && text.length() <= 1024, "INVALID_VALUE");
            } else if (key.equals(DRIVER)) {
                check(create && driver != null && driver.equals(value), "DRIVER_MISMATCH");
            } else {
                AD ad = fields.get(key);
                if (driver != null && key.contains("#") && ad == null) {
                    boolean live = catalog.drivers.containsKey(driver);
                    String lookup = live ? "pid/" + driver : "factory/" + driverFactory;
                    if (!channels.containsKey(lookup)) {
                        channels.put(lookup, live ? LegacyChannels.forDriver(components.context,driver)
                                : LegacyChannels.forFactory(components.driverTypes,driverFactory));
                    }
                    ad = channels.get(lookup).attribute(key);
                }
                check(ad != null && !ConfigurationView.sensitive(ad,value), "SCHEMA_MISMATCH");
                check(ConfigurationConstraints.value(ad,value) == ConfigurationConstraints.Status.SATISFIED, "INVALID_VALUE");
            }
            patch.put(key,value);
        }
        return patch;
    }
}
